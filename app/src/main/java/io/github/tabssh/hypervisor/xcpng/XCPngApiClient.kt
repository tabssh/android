package io.github.tabssh.hypervisor.xcpng

import io.github.tabssh.R
import io.github.tabssh.hypervisor.console.ConsoleProtocolException
import io.github.tabssh.utils.UiTextResolver
import io.github.tabssh.utils.isFalsey
import io.github.tabssh.utils.isTruthy
import io.github.tabssh.utils.logging.Logger
import io.github.tabssh.utils.uiText
import java.io.IOException
import java.io.StringReader
import java.net.URI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory

/**
 * XCP-ng/XenServer API Client
 * Uses XML-RPC based API
 *
 * Supports both direct XCP-ng/XenServer connections and Xen Orchestra connections
 */
class XCPngApiClient(
    private val host: String,
    private val port: Int = 443,
    private val username: String,
    private val password: String,
    private val verifySsl: Boolean = false,
    private val pinnedCertSha256: String? = null,
    /** Legacy compatibility callback; certificate pins are no longer captured. */
    private val onPinCaptured: (() -> Unit)? = null,
    private val uiTextResolver: UiTextResolver
) {

    internal companion object {
        /**
         * Cap on a single XML-RPC response body. XAPI answers are a few KiB;
         * anything past 8 MiB is a broken or hostile endpoint.
         */
        const val MAX_RESPONSE_BYTES = 8L * 1024 * 1024

        /** Parse a nonnegative XAPI numeric result without silently coercing malformed data. */
        internal fun parseNonNegativeLong(value: String): Long? = value.toLongOrNull()?.takeIf { it >= 0L }

        /** Parse a nonnegative XAPI integer that fits in the VM's CPU-count field. */
        internal fun parseNonNegativeInt(value: String): Int? = value.toIntOrNull()?.takeIf { it >= 0 }

        /** Decode XAPI boolean values and reject unrecognized server data. */
        internal fun parseBooleanValue(value: Any): Boolean? = when (value) {
            is Boolean -> value

            else -> value.toString().let { text ->
                when {
                    text.isTruthy() -> true
                    text.isFalsey() -> false
                    else -> null
                }
            }
        }

        /** Parse an XAPI array result, preserving a real empty array as empty. */
        internal fun parseStringArray(value: Any): List<String>? {
            val values = value as? List<*> ?: return null
            if (values.any { it !is String || it.isBlank() }) return null
            return values.filterIsInstance<String>()
        }

        /**
         * Ensure an XAPI console URL carries the authenticated `session_id`.
         *
         * `console.get_location` returns a bare WebSocket location with no
         * credential; XAPI answers that with 401 unless the session is supplied.
         * Returns [url] untouched when it already carries a session or when
         * there is no session to add.
         */
        internal fun consoleUrlWithSession(url: String, sessionId: String?): String {
            if (sessionId.isNullOrBlank()) return url
            val (parsed, scheme) = webSocketHttpUrl(url)
            if (parsed.queryParameter("session_id") != null) return url
            return restoreWebSocketScheme(
                parsed.newBuilder().addQueryParameter("session_id", sessionId).build(),
                scheme
            )
        }

        internal fun consoleUrl(host: String, ref: String, sessionId: String?): String = restoreWebSocketScheme(
            "https://$host/console".toHttpUrl().newBuilder()
                .addQueryParameter("ref", ref)
                .apply { sessionId?.takeIf(String::isNotBlank)?.let { addQueryParameter("session_id", it) } }
                .build(),
            "wss"
        )

        private fun webSocketHttpUrl(url: String): Pair<HttpUrl, String> {
            val scheme = URI(url).scheme ?: throw IllegalArgumentException("WebSocket URL has no scheme")
            val httpScheme = when {
                scheme.equals("ws", ignoreCase = true) -> "http"
                scheme.equals("wss", ignoreCase = true) -> "https"
                else -> throw IllegalArgumentException("Unsupported WebSocket URL scheme: $scheme")
            }
            val httpUrl = url.replaceFirst(Regex("(?i)^${Regex.escape(scheme)}:"), "$httpScheme:").toHttpUrl()
            return httpUrl to scheme
        }

        private fun restoreWebSocketScheme(url: HttpUrl, scheme: String): String {
            val httpScheme = if (scheme.equals("wss", ignoreCase = true)) "https" else "http"
            return url.toString().replaceFirst("$httpScheme:", "$scheme:")
        }
    }

    /** Instance-side shorthand for [consoleUrlWithSession] using the live session. */
    private fun withSessionId(url: String): String = consoleUrlWithSession(url, sessionId)

    private val baseUrl = "https://$host:$port"
    private val client: OkHttpClient

    // @Volatile: written by login() on whichever IO thread authenticated and
    // read by every later call, including console-URL construction running on
    // a different dispatcher thread.
    @Volatile private var sessionId: String? = null

    private val capturedPin = io.github.tabssh.crypto.tls.HypervisorTrustManagerFactory.CapturedPin()
    fun getCapturedCertSha256(): String? = capturedPin.sha256

    data class XenVM(
        val uuid: String,
        val name: String,
        val powerState: String,
        val memory: Long,
        val vcpus: Int,
        val isTemplate: Boolean,
        // IP from guest metrics
        val ipAddress: String? = null
    )

    data class XenHost(
        val uuid: String,
        val name: String,
        val hostname: String,
        val enabled: Boolean,
        val memoryTotal: Long,
        val memoryFree: Long
    )

    init {
        val builder = io.github.tabssh.network.SharedHttpClient.isolatedBuilder()
            .connectTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
            .writeTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
            .callTimeout(60, java.util.concurrent.TimeUnit.SECONDS)
        io.github.tabssh.crypto.tls.HypervisorTrustManagerFactory.installTrust(
            builder,
            verifySsl,
            pinnedCertSha256,
            capturedPin,
            host,
            port,
            onPinCaptured = onPinCaptured
        )
        client = builder.build()
    }

    /** Cancel any in-flight HTTP calls. Safe to call from Activity.onDestroy(). */
    fun cancelAll() {
        try {
            client.dispatcher.cancelAll()
        } catch (e: Exception) {
            Logger.w("XCPngAPI", "cancelAll: ${e.message}")
        }
    }

    suspend fun authenticate(): Boolean = withContext(Dispatchers.IO) {
        try {
            Logger.d("XCPngAPI", "Attempting authentication to $baseUrl")

            val xmlRequest = """
                <?xml version="1.0"?>
                <methodCall>
                    <methodName>session.login_with_password</methodName>
                    <params>
                        <param><value>${xmlEscape(username)}</value></param>
                        <param><value>${xmlEscape(password)}</value></param>
                    </params>
                </methodCall>
            """.trimIndent()

            val response = xmlRpcCall(xmlRequest)

            Logger.d("XCPngAPI", "Auth response length: ${response.length}")

            // Detect HTML response (likely Xen Orchestra web interface)
            if (response.trim().startsWith("<!DOCTYPE") || response.trim().startsWith("<html")) {
                Logger.e("XCPngAPI", "Received HTML instead of XML-RPC - this is likely a Xen Orchestra instance")
                Logger.d("XCPngAPI", "Response: ${response.take(200)}")
                throw IllegalStateException(uiTextResolver.uiText(R.string.err_hv_xcp_html))
            }

            // XAPI wraps every result in a {Status, Value|ErrorDescription} struct;
            // xapiValue unwraps it and throws on Status=Failure or an XML-RPC fault.
            val session = xapiValue(response)
            if (session is String && session.startsWith("OpaqueRef:")) {
                sessionId = session
                // The session ref IS the credential for every later XAPI call —
                // never log any part of it.
                Logger.i("XCPngAPI", "Authentication successful, session: xxxxx")
                true
            } else {
                Logger.e("XCPngAPI", "Authentication failed - unexpected response format")
                Logger.d("XCPngAPI", "Response: ${response.take(500)}")
                false
            }
        } catch (e: IOException) {
            Logger.e("XCPngAPI", "Network error during authentication: ${e.message}", e)
            false
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e("XCPngAPI", "Authentication error: ${e.message}", e)
            false
        }
    }

    suspend fun getAllVMs(): List<XenVM> = withContext(Dispatchers.IO) {
        try {
            val coroutineContext = currentCoroutineContext()
            coroutineContext.ensureActive()
            // Get all VM references
            val vmsXml = xmlRpcCall(buildXmlRequest("VM.get_all", emptyList()))
            val vmRefs = parseRequiredArrayResponse(vmsXml)

            val vms = mutableListOf<XenVM>()

            // Get details for each VM
            vmRefs.forEach { vmRef ->
                coroutineContext.ensureActive()
                val nameXml = xmlRpcCall(buildXmlRequest("VM.get_name_label", listOf(vmRef)))
                coroutineContext.ensureActive()
                val powerXml = xmlRpcCall(buildXmlRequest("VM.get_power_state", listOf(vmRef)))
                coroutineContext.ensureActive()
                val memoryXml = xmlRpcCall(buildXmlRequest("VM.get_memory_dynamic_max", listOf(vmRef)))
                coroutineContext.ensureActive()
                val vcpusXml = xmlRpcCall(buildXmlRequest("VM.get_VCPUs_max", listOf(vmRef)))
                coroutineContext.ensureActive()
                val templateXml = xmlRpcCall(buildXmlRequest("VM.get_is_a_template", listOf(vmRef)))

                val name = parseStringResponse(nameXml)
                val powerState = parseStringResponse(powerXml)
                val memory = parseIntResponse(memoryXml)
                val vcpus = parseNonNegativeInt(parseStringResponse(vcpusXml))
                    ?: throw IOException(uiTextResolver.uiText(R.string.err_xml_bad_number))
                val isTemplate = parseBooleanResponse(templateXml)

                if (!isTemplate) {
                    vms.add(XenVM(vmRef, name, powerState, memory, vcpus, isTemplate))
                }
            }

            Logger.d("XCPngAPI", "Retrieved ${vms.size} VMs")
            vms
        } catch (e: CancellationException) {
            throw e
        }
    }

    suspend fun startVM(uuid: String): Boolean = withContext(Dispatchers.IO) {
        try {
            // VM.start(start_paused, force) take XML-RPC booleans, not strings;
            // xapiValue throws on Status=Failure so a rejected start returns false.
            xapiValue(xmlRpcCall(buildXmlRequest("VM.start", listOf(uuid, false, false))))
            Logger.i("XCPngAPI", "Started VM $uuid")
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e("XCPngAPI", "Failed to start VM", e)
            false
        }
    }

    suspend fun shutdownVM(uuid: String): Boolean = withContext(Dispatchers.IO) {
        try {
            xapiValue(xmlRpcCall(buildXmlRequest("VM.clean_shutdown", listOf(uuid))))
            Logger.i("XCPngAPI", "Shutdown VM $uuid")
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e("XCPngAPI", "Failed to shutdown VM", e)
            false
        }
    }

    suspend fun rebootVM(uuid: String): Boolean = withContext(Dispatchers.IO) {
        try {
            xapiValue(xmlRpcCall(buildXmlRequest("VM.clean_reboot", listOf(uuid))))
            Logger.i("XCPngAPI", "Rebooted VM $uuid")
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e("XCPngAPI", "Failed to reboot VM", e)
            false
        }
    }

    suspend fun hardShutdownVM(uuid: String): Boolean = withContext(Dispatchers.IO) {
        try {
            xapiValue(xmlRpcCall(buildXmlRequest("VM.hard_shutdown", listOf(uuid))))
            Logger.i("XCPngAPI", "Hard shutdown VM $uuid")
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e("XCPngAPI", "Failed to hard shutdown VM", e)
            false
        }
    }

    /**
     * Hard reboot a VM (immediate power cycle, like pressing reset button)
     * Unlike clean_reboot, this does not wait for graceful shutdown.
     */
    suspend fun hardRebootVM(uuid: String): Boolean = withContext(Dispatchers.IO) {
        try {
            xapiValue(xmlRpcCall(buildXmlRequest("VM.hard_reboot", listOf(uuid))))
            Logger.i("XCPngAPI", "Hard reboot VM $uuid")
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e("XCPngAPI", "Failed to hard reboot VM", e)
            false
        }
    }

    private fun buildXmlRequest(method: String, params: List<Any>): String {
        val paramsXml = params.joinToString("") { param ->
            // XML-RPC booleans are typed elements encoding 1/0 — a bare "false"
            // string is truthy to the server-side boolean coercion.
            when (param) {
                is Boolean -> "<param><value><boolean>${if (param) "1" else "0"}</boolean></value></param>"
                else -> "<param><value>${xmlEscape(param.toString())}</value></param>"
            }
        }

        return """
            <?xml version="1.0"?>
            <methodCall>
                <methodName>${xmlEscape(method)}</methodName>
                <params>
                    <param><value>${xmlEscape(sessionId.orEmpty())}</value></param>
                    $paramsXml
                </params>
            </methodCall>
        """.trimIndent()
    }

    // XML-RPC values must be escaped: a bare '&', '<', or '>' inside a value
    // breaks the parser server-side (XML well-formedness violation) and an
    // attacker-controlled password containing "</value><value>OpaqueRef:..."
    // could otherwise smuggle a forged session id past the auth call. Apply
    // to every user-supplied or response-derived string interpolated into
    // request bodies.
    private fun xmlEscape(s: String): String {
        val sb = StringBuilder(s.length)
        for (ch in s) {
            when (ch) {
                '&' -> sb.append("&amp;")
                '<' -> sb.append("&lt;")
                '>' -> sb.append("&gt;")
                '"' -> sb.append("&quot;")
                '\'' -> sb.append("&apos;")
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    private fun xmlRpcCall(xml: String): String {
        val requestBody = xml.toRequestBody("text/xml".toMediaType())

        val request = Request.Builder()
            .url(baseUrl)
            .post(requestBody)
            .header("Content-Type", "text/xml")
            .build()

        try {
            return client.newCall(request).execute().use { response ->
                // Bounded read: a hostile or broken endpoint can answer an
                // XML-RPC POST with an endless body, and string() would buffer
                // all of it into the heap before we ever look at it.
                val responseBody = response.body?.source()?.let { source ->
                    source.request(MAX_RESPONSE_BYTES + 1L)
                    val truncated = source.buffer.size > MAX_RESPONSE_BYTES
                    if (truncated) {
                        Logger.w("XCPngAPI", "XML-RPC response exceeded ${MAX_RESPONSE_BYTES} bytes — rejecting")
                        throw IOException(uiTextResolver.uiText(R.string.err_xml_too_large))
                    }
                    source.readByteString().utf8()
                }
                if (response.isSuccessful && responseBody != null) {
                    responseBody
                } else {
                    val errorMsg = uiTextResolver.uiText(R.string.err_xml_call_failed, response.code, response.message)
                    Logger.e("XCPngAPI", "$errorMsg - Body: ${responseBody?.take(200)}")
                    throw IOException(errorMsg)
                }
            }
        } catch (e: IOException) {
            Logger.e("XCPngAPI", "Network error during XML-RPC call: ${e.message}")
            throw e
        }
    }

    /**
     * Parse an XML-RPC methodResponse and unwrap the XAPI result envelope.
     *
     * XAPI wraps every response in `<value><struct>` with members `Status`
     * ("Success"/"Failure"), `Value` (present on success) and
     * `ErrorDescription` (array of strings on failure). Throws [IOException]
     * on an XML-RPC `<fault>`, on Status=Failure (message carries the joined
     * ErrorDescription), or on malformed/truncated XML. Returns the `Value`
     * member as String / Boolean / List / Map, or "" for void results.
     */
    private fun xapiValue(xml: String): Any {
        val root = parseMethodResponse(xml)
        if (root !is Map<*, *>) {
            throw ConsoleProtocolException(uiTextResolver.uiText(R.string.err_xml_bad_shape, root.javaClass.simpleName))
        }
        val status = root["Status"]
        if (status != "Success") {
            val error = (root["ErrorDescription"] as? List<*>)
                ?.joinToString(" ") { it.toString() }
                ?: uiTextResolver.uiText(R.string.err_hv_unknown_error_low)
            throw IOException(uiTextResolver.uiText(R.string.err_xml_xapi_failure, error))
        }
        return root["Value"] ?: ""
    }

    // Returns the value of the first <param> in a methodResponse, throwing on
    // a <fault> element (transport-level XML-RPC error, distinct from the
    // XAPI Status=Failure envelope handled by xapiValue).
    private fun parseMethodResponse(xml: String): Any {
        val parser = XmlPullParserFactory.newInstance().newPullParser()
        parser.setInput(StringReader(xml))
        var event = parser.eventType
        var inFault = false
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG) {
                when (parser.name) {
                    "fault" -> inFault = true

                    "value" -> {
                        val value = parseXmlRpcValue(parser)
                        if (inFault) {
                            val fault = value as? Map<*, *>
                            throw IOException(uiTextResolver.uiText(R.string.err_xml_fault, fault?.get("faultString") ?: value))
                        }
                        return value
                    }
                }
            }
            event = parser.next()
        }
        throw IOException(uiTextResolver.uiText(R.string.err_xml_no_value))
    }

    // Parses the content of a <value> element the parser is currently on.
    // Handles bare text, <string>, <boolean>, numeric scalars (returned as
    // String — callers convert), <array><data> and <struct>.
    private fun parseXmlRpcValue(parser: XmlPullParser): Any {
        val text = StringBuilder()
        while (true) {
            when (parser.next()) {
                XmlPullParser.TEXT -> text.append(parser.text)

                XmlPullParser.START_TAG -> {
                    when (parser.name) {
                        "string", "int", "i4", "i8", "double", "dateTime.iso8601", "base64" -> {
                            val scalar = readElementText(parser)
                            skipToValueEnd(parser)
                            return scalar
                        }

                        "boolean" -> {
                            val raw = readElementText(parser).trim()
                            skipToValueEnd(parser)
                            return raw.isTruthy()
                        }

                        "array" -> {
                            val items = parseXmlRpcArray(parser)
                            skipToValueEnd(parser)
                            return items
                        }

                        "struct" -> {
                            val members = parseXmlRpcStruct(parser)
                            skipToValueEnd(parser)
                            return members
                        }

                        else -> throw IOException(uiTextResolver.uiText(R.string.err_xml_bad_type, parser.name))
                    }
                }

                XmlPullParser.END_TAG -> {
                    if (parser.name == "value") return text.toString()
                }

                XmlPullParser.END_DOCUMENT -> throw IOException(uiTextResolver.uiText(R.string.err_xml_cut_value))
            }
        }
    }

    // Consumes events until the enclosing </value> so parseXmlRpcValue always
    // leaves the parser positioned right after the value it returned.
    private fun skipToValueEnd(parser: XmlPullParser) {
        var depth = 0
        while (true) {
            when (parser.next()) {
                XmlPullParser.START_TAG -> depth++

                XmlPullParser.END_TAG -> {
                    if (depth == 0 && parser.name == "value") return
                    depth--
                }

                XmlPullParser.END_DOCUMENT -> throw IOException(uiTextResolver.uiText(R.string.err_xml_cut_value))
            }
        }
    }

    private fun parseXmlRpcArray(parser: XmlPullParser): List<Any> {
        val items = mutableListOf<Any>()
        while (true) {
            when (parser.next()) {
                XmlPullParser.START_TAG -> {
                    if (parser.name == "value") items.add(parseXmlRpcValue(parser))
                }

                XmlPullParser.END_TAG -> {
                    if (parser.name == "array") return items
                }

                XmlPullParser.END_DOCUMENT -> throw IOException(uiTextResolver.uiText(R.string.err_xml_cut_array))
            }
        }
    }

    private fun parseXmlRpcStruct(parser: XmlPullParser): Map<String, Any> {
        val members = mutableMapOf<String, Any>()
        var name: String? = null
        while (true) {
            when (parser.next()) {
                XmlPullParser.START_TAG -> when (parser.name) {
                    "name" -> name = readElementText(parser)

                    "value" -> {
                        val value = parseXmlRpcValue(parser)
                        if (name != null) {
                            members[name] = value
                            name = null
                        }
                    }
                }

                XmlPullParser.END_TAG -> {
                    if (parser.name == "struct") return members
                }

                XmlPullParser.END_DOCUMENT -> throw IOException(uiTextResolver.uiText(R.string.err_xml_cut_struct))
            }
        }
    }

    // Reads the text content of the element the parser just opened and
    // consumes its END_TAG. The pull parser decodes XML entities itself.
    private fun readElementText(parser: XmlPullParser): String {
        val text = StringBuilder()
        while (true) {
            when (parser.next()) {
                XmlPullParser.TEXT -> text.append(parser.text)
                XmlPullParser.END_TAG -> return text.toString()
                XmlPullParser.START_TAG -> throw ConsoleProtocolException(uiTextResolver.uiText(R.string.err_xml_bad_element, parser.name))
                XmlPullParser.END_DOCUMENT -> throw IOException(uiTextResolver.uiText(R.string.err_xml_cut_element))
            }
        }
    }

    private fun parseStringResponse(xml: String): String = xapiValue(xml).toString()

    private fun parseIntResponse(xml: String): Long = parseNonNegativeLong(parseStringResponse(xml))
        ?: throw IOException(uiTextResolver.uiText(R.string.err_xml_bad_number))

    private fun parseBooleanResponse(xml: String): Boolean = parseBooleanValue(xapiValue(xml))
        ?: throw IOException(uiTextResolver.uiText(R.string.err_xml_bad_boolean))

    private fun parseArrayResponse(xml: String): List<String> = parseStringArray(xapiValue(xml))
        ?: throw IOException(uiTextResolver.uiText(R.string.err_xml_bad_array_shape))

    private fun parseRequiredArrayResponse(xml: String): List<String> = parseStringArray(xapiValue(xml))
        ?: throw IOException(uiTextResolver.uiText(R.string.err_xml_bad_array_shape))

    /**
     * Get console URL for VM.
     * Uses XenAPI to get console reference and location.
     *
     * @param vmRef VM reference (OpaqueRef:...)
     * @return WebSocket URL for console, or null on failure
     */
    suspend fun getConsoleUrl(vmRef: String): String? = withContext(Dispatchers.IO) {
        try {
            val coroutineContext = currentCoroutineContext()
            coroutineContext.ensureActive()
            Logger.d("XCPngAPI", "Getting console for VM: $vmRef")

            // Get console references for this VM
            val consolesResponse = xmlRpcCall(buildXmlRequest("VM.get_consoles", listOf(vmRef)))
            val consoleRefs = parseArrayResponse(consolesResponse)

            if (consoleRefs.isEmpty()) {
                Logger.w("XCPngAPI", "No consoles found for VM")
                return@withContext null
            }

            // Get the first console (typically VNC or text console)
            val consoleRef = consoleRefs.firstOrNull { it.startsWith("OpaqueRef:") }
            if (consoleRef == null) {
                Logger.w("XCPngAPI", "No valid console reference found")
                return@withContext null
            }

            Logger.d("XCPngAPI", "Found console ref: $consoleRef")

            // Get console location (URL)
            coroutineContext.ensureActive()
            val locationResponse = xmlRpcCall(buildXmlRequest("console.get_location", listOf(consoleRef)))
            val location = parseStringResponse(locationResponse)

            if (location.isNotEmpty()) {
                // The location might be HTTP, convert to WebSocket if needed
                val wsUrl = if (location.startsWith("http://")) {
                    withSessionId(location.replace("http://", "ws://"))
                } else if (location.startsWith("https://")) {
                    withSessionId(location.replace("https://", "wss://"))
                } else {
                    // Assume it's already a proper URL, construct WebSocket URL
                    consoleUrl(host, consoleRef, sessionId)
                }

                // Log scheme+host+path only — the query string carries the
                // live session_id credential.
                Logger.i("XCPngAPI", "Console URL: ${Logger.urlForLogging(wsUrl)}")
                wsUrl
            } else {
                // Fallback: construct console URL manually
                val fallbackUrl = consoleUrl(host, consoleRef, sessionId)
                Logger.i("XCPngAPI", "Using fallback console URL: ${Logger.urlForLogging(fallbackUrl)}")
                fallbackUrl
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e("XCPngAPI", "Failed to get console URL", e)
            null
        }
    }

    /**
     * Resolved XCP-ng console handle: the wire URL plus the protocol the
     * remote endpoint speaks once the WebSocket is open.
     *
     * XAPI consoles advertise one of `"rfb"` (graphical, RFB / VNC),
     * `"vt100"` (text serial), or `"rdp"` (Windows guests with the XenServer
     * tools installed).  `"rfb"` and `"vt100"` are the only ones this client
     * currently consumes.
     */
    data class ConsoleInfo(val url: String, val protocol: String)

    /**
     * Find the first console on [vmRef] whose XAPI `protocol` field matches
     * [protocol] (case-insensitive) and return its WebSocket URL.  Returns
     * null when the VM exposes no console of that protocol — let the caller
     * decide whether to fall back to a different protocol.
     *
     * Used by [io.github.tabssh.hypervisor.console.HypervisorConsoleManager]
     * to assemble an "rfb first, vt100 second" strategy chain: VMs configured
     * for graphical display get the VNC path automatically, headless / serial
     * VMs fall through to the text console without any user-visible toast.
     */
    suspend fun getConsoleByProtocol(vmRef: String, protocol: String): ConsoleInfo? = withContext(Dispatchers.IO) {
        try {
            val coroutineContext = currentCoroutineContext()
            coroutineContext.ensureActive()
            val consolesResponse = xmlRpcCall(buildXmlRequest("VM.get_consoles", listOf(vmRef)))
            val consoleRefs = parseArrayResponse(consolesResponse)
                .filter { it.startsWith("OpaqueRef:") }
            for (ref in consoleRefs) {
                coroutineContext.ensureActive()
                val proto = parseStringResponse(
                    xmlRpcCall(buildXmlRequest("console.get_protocol", listOf(ref)))
                )
                if (!proto.equals(protocol, ignoreCase = true)) continue
                coroutineContext.ensureActive()
                val location = parseStringResponse(
                    xmlRpcCall(buildXmlRequest("console.get_location", listOf(ref)))
                )
                val url = when {
                    location.startsWith("http://") -> withSessionId(location.replace("http://", "ws://"))
                    location.startsWith("https://") -> withSessionId(location.replace("https://", "wss://"))
                    location.isNotEmpty() -> withSessionId(location)
                    else -> consoleUrl(host, ref, sessionId)
                }
                // Log scheme+host+path only — the query string carries the
                // live session_id credential.
                Logger.i("XCPngAPI", "Resolved $proto console for VM: ${Logger.urlForLogging(url)}")
                return@withContext ConsoleInfo(url, proto.lowercase())
            }
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w("XCPngAPI", "getConsoleByProtocol($protocol) failed: ${e.message}")
            null
        }
    }

    /**
     * Get VM reference by UUID
     */
    suspend fun getVMRefByUUID(uuid: String): String? = withContext(Dispatchers.IO) {
        try {
            val response = xmlRpcCall(buildXmlRequest("VM.get_by_uuid", listOf(uuid)))
            val ref = parseStringResponse(response)
            if (ref.startsWith("OpaqueRef:")) ref else null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e("XCPngAPI", "Failed to get VM ref for UUID $uuid", e)
            null
        }
    }
}
