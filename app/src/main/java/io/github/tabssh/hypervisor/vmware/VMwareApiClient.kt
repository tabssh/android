package io.github.tabssh.hypervisor.vmware

import io.github.tabssh.R
import io.github.tabssh.utils.UiTextResolver
import io.github.tabssh.utils.logging.Logger
import io.github.tabssh.utils.uiText
import java.io.IOException
import java.io.StringReader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory

/**
 * VMware vSphere REST API Client
 */
class VMwareApiClient(
    private val host: String,
    private val username: String,
    private val password: String,
    // Direct client construction validates through the platform CA store;
    // saved profiles may explicitly disable certificate validation.
    private val verifySsl: Boolean = true,
    private val pinnedCertSha256: String? = null,
    /** Legacy compatibility callback; certificate pins are no longer captured. */
    private val onPinCaptured: (() -> Unit)? = null,
    private val bearerToken: String? = null,
    private val port: Int = 443,
    private val uiTextResolver: UiTextResolver
) {

    private val baseUrl = "https://$host:$port/api"
    private val client: OkHttpClient

    /** OAuth sessions use vCenter's REST bearer-token API; vim25 SOAP still requires password login. */
    val supportsSoapPasswordLogin: Boolean
        get() = bearerToken.isNullOrBlank()

    // authenticate() writes this on one IO thread; every later request reads it
    // from another IO dispatcher thread, so the write must be visible to them.
    @Volatile
    private var sessionId: String? = null

    private val capturedPin = io.github.tabssh.crypto.tls.HypervisorTrustManagerFactory.CapturedPin()
    fun getCapturedCertSha256(): String? = capturedPin.sha256

    internal companion object {
        /**
         * Ceiling on a single response body we buffer into memory. vSphere
         * inventory answers are kilobytes; the server is a trust boundary, so
         * an unbounded read would let a hostile or broken endpoint exhaust the
         * app's heap. Matches the bound used by the other hypervisor clients.
         */
        private const val MAX_RESPONSE_BYTES = 8L * 1024 * 1024

        /** Longest server-supplied diagnostic reproduced in a message or log. */
        internal const val MAX_ERROR_TEXT_LEN = 200

        /** Longest plausible vmware-api-session-id; real tokens are ~32 hex chars. */
        internal const val MAX_SESSION_ID_LEN = 256

        /**
         * Reduce server-supplied text to something safe to place in an
         * exception message or a log line: control characters (including the
         * newlines that would let it forge extra log records) become spaces,
         * runs of whitespace collapse, and the result is length-bounded.
         */
        internal fun sanitizeServerText(text: String?): String {
            if (text.isNullOrEmpty()) return ""
            val cleaned = buildString(text.length) {
                for (ch in text) {
                    append(if (ch.isISOControl()) ' ' else ch)
                }
            }.replace(Regex("\\s+"), " ").trim()
            return if (cleaned.length <= MAX_ERROR_TEXT_LEN) {
                cleaned
            } else {
                cleaned.take(MAX_ERROR_TEXT_LEN) + "…"
            }
        }

        /**
         * Accept a session token only if it is a plausible opaque identifier.
         * The value is echoed back in a request header, so a body containing
         * CR/LF or other control characters must never reach the header
         * builder; returns null when the response is not a usable token.
         */
        internal fun parseSessionId(responseBody: String?): String? {
            val raw = responseBody?.trim()?.removeSurrounding("\"")?.trim() ?: return null
            if (raw.isEmpty() || raw.length > MAX_SESSION_ID_LEN) return null
            if (raw.any { it.isISOControl() || it.isWhitespace() }) return null
            return raw
        }

        /**
         * Return [value] unchanged if it is a well-formed managed-object
         * reference (e.g. `vm-1042`), otherwise throw. MoRefs are interpolated
         * into REST paths, so a value carrying `/`, `?`, or `..` would let a
         * caller-supplied or server-supplied id retarget the request.
         */
        internal fun requireValidMoRef(value: String, uiTextResolver: UiTextResolver): String {
            require(
                value.isNotEmpty() && value.length <= 128 &&
                    value.all { it.isLetterOrDigit() || it == '-' || it == '_' || it == '.' }
            ) {
                uiTextResolver.uiText(R.string.err_hv_vmware_ref)
            }
            require(!value.contains("..")) { uiTextResolver.uiText(R.string.err_hv_vmware_ref) }
            return value
        }

        /**
         * Unwrap the `{"value": …}` envelope used by the legacy `/rest` API.
         * vSphere 7.0+ `/api` returns the payload bare, and appliances vary by
         * version, so both shapes are accepted for the same endpoint.
         */
        internal fun unwrapValueArray(raw: String): JSONArray {
            val trimmed = raw.trim()
            if (trimmed.startsWith("[")) return JSONArray(trimmed)
            return JSONObject(trimmed).getJSONArray("value")
        }

        /** Object-shaped counterpart of [unwrapValueArray]. */
        internal fun unwrapValueObject(raw: String): JSONObject {
            val obj = JSONObject(raw.trim())
            return obj.optJSONObject("value") ?: obj
        }
    }

    data class VMwareVM(
        val vm: String,
        val name: String,
        val powerState: String,
        val cpuCount: Int,
        val memoryMB: Long,
        // IP from guest info
        val ipAddress: String? = null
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
            Logger.w("VMwareAPI", "cancelAll: ${e.message}")
        }
    }

    suspend fun authenticate(): Boolean = withContext(Dispatchers.IO) {
        try {
            val suppliedToken = bearerToken
            if (!suppliedToken.isNullOrBlank()) {
                if (suppliedToken.length > 8192 || suppliedToken.any { it.isISOControl() }) return@withContext false
                val request = authenticatedRequestBuilder("$baseUrl/vcenter/vm").get().build()
                client.newCall(request).execute().use { response ->
                    if (response.isSuccessful) {
                        Logger.i("VMwareAPI", "OAuth authentication successful")
                        true
                    } else {
                        Logger.e("VMwareAPI", "OAuth authentication failed: ${response.code}")
                        false
                    }
                }
            } else {
                val credentials = "$username:$password"
                val encodedCredentials = android.util.Base64.encodeToString(
                    credentials.toByteArray(),
                    android.util.Base64.NO_WRAP
                )

                val request = Request.Builder()
                    .url("$baseUrl/session")
                    .post("".toRequestBody())
                    .addHeader("Authorization", "Basic $encodedCredentials")
                    .build()

                client.newCall(request).execute().use { response ->
                    val token = parseSessionId(readBounded(response))
                    if (response.isSuccessful && token != null) {
                        sessionId = token
                        Logger.i("VMwareAPI", "Authentication successful")
                        true
                    } else {
                        Logger.e("VMwareAPI", "Authentication failed: ${response.code}")
                        false
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e("VMwareAPI", "Authentication error", e)
            false
        }
    }

    suspend fun getAllVMs(): List<VMwareVM> = withContext(Dispatchers.IO) {
        try {
            val coroutineContext = currentCoroutineContext()
            coroutineContext.ensureActive()
            val vms = mutableListOf<VMwareVM>()

            val vmArray = unwrapValueArray(apiGet("/vcenter/vm"))
            for (i in 0 until vmArray.length()) {
                coroutineContext.ensureActive()
                val vm = vmArray.getJSONObject(i)

                // Get detailed info for each VM
                val vmId = requireValidMoRef(vm.getString("vm"), uiTextResolver)
                val detail = unwrapValueObject(apiGet("/vcenter/vm/$vmId"))

                vms.add(
                    VMwareVM(
                        vm = vmId,
                        name = vm.getString("name"),
                        powerState = vm.getString("power_state"),
                        cpuCount = detail.getJSONObject("cpu").getInt("count"),
                        memoryMB = detail.getJSONObject("memory").getLong("size_MiB")
                    )
                )
            }

            Logger.d("VMwareAPI", "Retrieved ${vms.size} VMs")
            vms
        } catch (e: CancellationException) {
            throw e
        }
    }

    suspend fun startVM(vmId: String): Boolean = withContext(Dispatchers.IO) {
        try {
            apiPost("/vcenter/vm/${requireValidMoRef(vmId, uiTextResolver)}/power?action=start")
            Logger.i("VMwareAPI", "Started VM $vmId")
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e("VMwareAPI", "Failed to start VM", e)
            false
        }
    }

    suspend fun stopVM(vmId: String): Boolean = withContext(Dispatchers.IO) {
        try {
            apiPost("/vcenter/vm/${requireValidMoRef(vmId, uiTextResolver)}/power?action=stop")
            Logger.i("VMwareAPI", "Stopped VM $vmId")
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e("VMwareAPI", "Failed to stop VM", e)
            false
        }
    }

    suspend fun resetVM(vmId: String): Boolean = withContext(Dispatchers.IO) {
        try {
            apiPost("/vcenter/vm/${requireValidMoRef(vmId, uiTextResolver)}/power?action=reset")
            Logger.i("VMwareAPI", "Reset VM $vmId")
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e("VMwareAPI", "Failed to reset VM", e)
            false
        }
    }

    /**
     * GET an API endpoint. Transparently handles session expiry: vSphere
     * session tokens time out after the server's idle timeout (default
     * 30 min), after which every call returns 401 until we re-authenticate.
     * On 401 we call [authenticate] once and retry the request; if the
     * retry still fails or we have no session at all, the error propagates.
     */
    private suspend fun apiGet(endpoint: String, isRetry: Boolean = false): String {
        val request = authenticatedRequestBuilder("$baseUrl$endpoint").get().build()

        client.newCall(request).execute().use { response ->
            // The 401 branch must decide before the body is read: the previous
            // form closed the response here and then fell through to read from
            // the closed body when re-authentication failed.
            if (response.code == 401 && !isRetry && sessionId != null) {
                Logger.d("VMwareAPI", "Session expired on GET $endpoint — re-authenticating")
                if (authenticate()) return apiGet(endpoint, isRetry = true)
                throw IOException(uiTextResolver.uiText(R.string.err_hv_api_401))
            }
            val responseBody = readBounded(response)
            if (response.isSuccessful && responseBody != null) return responseBody
            throw IOException(uiTextResolver.uiText(R.string.err_hv_api_failed, response.code))
        }
    }

    /**
     * POST to an API endpoint. Same re-auth-once-on-401 semantics as
     * [apiGet] — see that function's doc for the rationale.
     */
    private suspend fun apiPost(endpoint: String, body: String = "", isRetry: Boolean = false): String {
        val requestBody = body.toRequestBody("application/json".toMediaType())

        val request = authenticatedRequestBuilder("$baseUrl$endpoint").post(requestBody).build()

        client.newCall(request).execute().use { response ->
            if (response.code == 401 && !isRetry && sessionId != null) {
                Logger.d("VMwareAPI", "Session expired on POST $endpoint — re-authenticating")
                if (authenticate()) return apiPost(endpoint, body, isRetry = true)
                throw IOException(uiTextResolver.uiText(R.string.err_hv_api_401))
            }
            val responseBody = readBounded(response)
            if (response.isSuccessful) return responseBody ?: ""
            throw IOException(uiTextResolver.uiText(R.string.err_hv_api_failed, response.code))
        }
    }

    private fun authenticatedRequestBuilder(url: String): Request.Builder {
        val request = Request.Builder().url(url)
        val token = bearerToken
        if (!token.isNullOrBlank()) {
            request.addHeader("Authorization", "Bearer $token")
        } else {
            request.addHeader("vmware-api-session-id", sessionId ?: "")
        }
        return request
    }

    /**
     * Read at most [MAX_RESPONSE_BYTES] from [response], rejecting anything
     * larger instead of buffering it. `body.string()` is unbounded, so a
     * hostile or malfunctioning endpoint could otherwise stream until the
     * process dies.
     */
    private fun readBounded(response: Response): String? = response.body?.source()?.let { source ->
        source.request(MAX_RESPONSE_BYTES + 1L)
        if (source.buffer.size > MAX_RESPONSE_BYTES) {
            Logger.w("VMwareAPI", "Response exceeded $MAX_RESPONSE_BYTES bytes — rejecting")
            throw IOException(uiTextResolver.uiText(R.string.err_vmw_too_large))
        }
        source.readByteString().utf8()
    }

    // ── VNC-via-vmx console (vim25 SOAP) ──────────────────────────────────────

    /** Connection details for a VM's RemoteDisplay VNC server, read from the vmx via vim25 SOAP. */
    data class VncConsoleInfo(
        val host: String,
        val port: Int,
        val password: String?
    )

    /** One vim25 SOAP response: body plus the vmware_soap_session cookie when the server set one. */
    private data class SoapResponse(val body: String, val sessionCookie: String?)

    /**
     * Read the RemoteDisplay.vnc.* options from the VM's vmx via the vim25 SOAP endpoint
     * (/sdk) and resolve the ESXi host that runs the VM. The vSphere REST API does not
     * expose extraConfig, so this is the only supported read path. Throws [IOException]
     * with a user-actionable message when VNC is not enabled on the VM.
     */
    suspend fun getVncConsoleInfo(vmId: String): VncConsoleInfo = withContext(Dispatchers.IO) {
        val coroutineContext = currentCoroutineContext()
        coroutineContext.ensureActive()
        // ServiceInstance is the one well-known MoRef; everything else is resolved from it
        val content = soapCall(
            soapEnvelope(
                "<vim25:RetrieveServiceContent>" +
                    "<vim25:_this type=\"ServiceInstance\">ServiceInstance</vim25:_this>" +
                    "</vim25:RetrieveServiceContent>"
            ),
            cookie = null
        )
        // Resolve the SessionManager MoRef instead of hardcoding ha-sessionmgr (fails on vCenter)
        val sessionManager = parseTagText(content.body, "sessionManager")
            ?: throw IOException(uiTextResolver.uiText(R.string.err_vmw_no_session_manager))
        val propertyCollector = parseTagText(content.body, "propertyCollector")
            ?: throw IOException(uiTextResolver.uiText(R.string.err_vmw_no_collector))

        coroutineContext.ensureActive()
        val login = soapCall(
            soapEnvelope(
                "<vim25:Login>" +
                    "<vim25:_this type=\"SessionManager\">${xmlEscape(sessionManager)}</vim25:_this>" +
                    "<vim25:userName>${xmlEscape(username)}</vim25:userName>" +
                    "<vim25:password>${xmlEscape(password)}</vim25:password>" +
                    "</vim25:Login>"
            ),
            cookie = null
        )
        val cookie = login.sessionCookie
            ?: throw IOException(uiTextResolver.uiText(R.string.err_vmw_no_cookie))

        try {
            coroutineContext.ensureActive()
            val props = soapCall(
                soapEnvelope(
                    "<vim25:RetrievePropertiesEx>" +
                        "<vim25:_this type=\"PropertyCollector\">${xmlEscape(propertyCollector)}</vim25:_this>" +
                        "<vim25:specSet>" +
                        "<vim25:propSet>" +
                        "<vim25:type>VirtualMachine</vim25:type>" +
                        "<vim25:pathSet>config.extraConfig</vim25:pathSet>" +
                        "<vim25:pathSet>runtime.host</vim25:pathSet>" +
                        "</vim25:propSet>" +
                        "<vim25:objectSet>" +
                        "<vim25:obj type=\"VirtualMachine\">${xmlEscape(vmId)}</vim25:obj>" +
                        "</vim25:objectSet>" +
                        "</vim25:specSet>" +
                        "<vim25:options/>" +
                        "</vim25:RetrievePropertiesEx>"
                ),
                cookie
            )
            val (extraConfig, hostRef) = parseVmDisplayProps(props.body)

            val enabled = extraConfig["RemoteDisplay.vnc.enabled"]
            val port = extraConfig["RemoteDisplay.vnc.port"]?.trim()?.toIntOrNull()
            if (!"TRUE".equals(enabled, ignoreCase = true) || port == null || port !in 1..65535) {
                throw IOException(
                    uiTextResolver.uiText(R.string.err_hv_vmware_vnc_off)
                )
            }
            val vncPassword = extraConfig["RemoteDisplay.vnc.password"]?.takeIf { it.isNotEmpty() }

            // On vCenter the VNC server listens on the ESXi host running the VM, not on
            // vCenter itself; resolve the HostSystem name and fall back to our own host.
            val consoleHost = resolveHostSystemName(hostRef, propertyCollector, cookie) ?: host
            Logger.i("VMwareAPI", "VNC console for $vmId at $consoleHost:$port")
            VncConsoleInfo(host = consoleHost, port = port, password = vncPassword)
        } finally {
            try {
                soapCall(
                    soapEnvelope(
                        "<vim25:Logout>" +
                            "<vim25:_this type=\"SessionManager\">${xmlEscape(sessionManager)}</vim25:_this>" +
                            "</vim25:Logout>"
                    ),
                    cookie
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w("VMwareAPI", "vim25 Logout failed: ${e.message}")
            }
        }
    }

    /**
     * Resolve the display name of the HostSystem MoRef from runtime.host. Returns null
     * (caller falls back to this client's host) when the ref is missing or lookup fails —
     * on standalone ESXi the API host and the VNC host are the same machine anyway.
     */
    private fun resolveHostSystemName(hostRef: String?, propertyCollector: String, cookie: String): String? {
        if (hostRef.isNullOrBlank()) return null
        return try {
            val resp = soapCall(
                soapEnvelope(
                    "<vim25:RetrievePropertiesEx>" +
                        "<vim25:_this type=\"PropertyCollector\">${xmlEscape(propertyCollector)}</vim25:_this>" +
                        "<vim25:specSet>" +
                        "<vim25:propSet>" +
                        "<vim25:type>HostSystem</vim25:type>" +
                        "<vim25:pathSet>name</vim25:pathSet>" +
                        "</vim25:propSet>" +
                        "<vim25:objectSet>" +
                        "<vim25:obj type=\"HostSystem\">${xmlEscape(hostRef)}</vim25:obj>" +
                        "</vim25:objectSet>" +
                        "</vim25:specSet>" +
                        "<vim25:options/>" +
                        "</vim25:RetrievePropertiesEx>"
                ),
                cookie
            )
            parseHostSystemName(resp.body)?.trim()?.takeIf { it.isNotEmpty() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w("VMwareAPI", "HostSystem name lookup failed, falling back to $host: ${e.message}")
            null
        }
    }

    /** POST one SOAP envelope to https://host/sdk using the configured TLS policy. */
    private fun soapCall(envelope: String, cookie: String?): SoapResponse {
        val builder = Request.Builder()
            .url("https://$host/sdk")
            .post(envelope.toRequestBody("text/xml; charset=utf-8".toMediaType()))
            .addHeader("SOAPAction", "\"urn:vim25/5.5\"")
        if (cookie != null) builder.addHeader("Cookie", cookie)
        client.newCall(builder.build()).execute().use { response ->
            val body = readBounded(response) ?: ""
            if (!response.isSuccessful) {
                // The faultstring is server-controlled and reaches a dialog and
                // the log, so it is bounded and stripped of control characters.
                val fault = sanitizeServerText(parseTagText(body, "faultstring"))
                val detail = if (fault.isNotEmpty()) ": $fault" else ""
                throw IOException(uiTextResolver.uiText(R.string.err_vmw_soap_failed, response.code, detail))
            }
            val sessionCookie = response.headers("Set-Cookie")
                .firstOrNull { it.startsWith("vmware_soap_session") }
                ?.substringBefore(';')
            return SoapResponse(body, sessionCookie)
        }
    }

    /** Build the standard vim25 SOAP envelope around one operation body. */
    private fun soapEnvelope(body: String): String = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>" +
        "<soapenv:Envelope xmlns:soapenv=\"http://schemas.xmlsoap.org/soap/envelope/\" " +
        "xmlns:vim25=\"urn:vim25\">" +
        "<soapenv:Body>$body</soapenv:Body>" +
        "</soapenv:Envelope>"

    /** Escape the five XML special characters for safe embedding in a SOAP envelope. */
    private fun xmlEscape(s: String): String = s
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")

    /**
     * Build a pull parser for one SOAP response. Document-type declarations
     * are explicitly refused so a hostile endpoint cannot smuggle an internal
     * DTD subset (entity-expansion / external-entity surface) into a reply we
     * parse; the feature is off by default in KXmlParser, but stating it here
     * makes the response a fixed, well-known shape rather than a factory
     * default we inherit.
     */
    private fun newParser(xml: String): XmlPullParser {
        val parser = XmlPullParserFactory.newInstance().newPullParser()
        try {
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
        } catch (e: org.xmlpull.v1.XmlPullParserException) {
            Logger.d("VMwareAPI", "Parser does not expose FEATURE_PROCESS_DOCDECL: ${e.message}")
        }
        parser.setInput(StringReader(xml))
        return parser
    }

    /** Return the text of the first element named [tag] anywhere in [xml], or null. */
    private fun parseTagText(xml: String, tag: String): String? {
        return try {
            val parser = newParser(xml)
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG && parser.name == tag) return parser.nextText()
                event = parser.next()
            }
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w("VMwareAPI", "XML parse for <$tag> failed: ${e.message}")
            null
        }
    }

    /**
     * Parse a RetrievePropertiesEx response for a VirtualMachine: collects the
     * config.extraConfig OptionValue key/value pairs and the runtime.host MoRef value.
     */
    private fun parseVmDisplayProps(xml: String): Pair<Map<String, String>, String?> {
        val extraConfig = mutableMapOf<String, String>()
        var hostRef: String? = null
        var currentProp: String? = null
        var currentKey: String? = null
        val parser = newParser(xml)
        try {
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG) {
                    when (parser.name) {
                        // Each propSet carries <name>config.extraConfig|runtime.host</name>
                        "name" -> currentProp = parser.nextText()

                        "key" -> if (currentProp == "config.extraConfig") currentKey = parser.nextText()

                        "value" -> if (currentProp == "config.extraConfig" && currentKey != null) {
                            extraConfig[currentKey] = parser.nextText()
                            currentKey = null
                        }

                        // runtime.host's <val> is a text-only ManagedObjectReference
                        "val" -> if (currentProp == "runtime.host") hostRef = parser.nextText()
                    }
                }
                event = parser.next()
            }
        } catch (e: org.xmlpull.v1.XmlPullParserException) {
            throw IOException(uiTextResolver.uiText(R.string.err_vmw_bad_vm, sanitizeServerText(e.message)))
        }
        return Pair(extraConfig, hostRef)
    }

    /** Parse a RetrievePropertiesEx response for a HostSystem's name property. */
    private fun parseHostSystemName(xml: String): String? {
        var currentProp: String? = null
        val parser = newParser(xml)
        try {
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG) {
                    when (parser.name) {
                        "name" -> currentProp = parser.nextText()
                        "val" -> if (currentProp == "name") return parser.nextText()
                    }
                }
                event = parser.next()
            }
        } catch (e: org.xmlpull.v1.XmlPullParserException) {
            throw IOException(uiTextResolver.uiText(R.string.err_vmw_bad_host, sanitizeServerText(e.message)))
        }
        return null
    }

    // ── Guest power ops & snapshots (vim25 SOAP) ──────────────────────────────

    /** One snapshot in a VM's snapshot tree, flattened by [listSnapshots]. */
    data class VMwareSnapshot(
        val snapshot: String,
        val name: String,
        val createTime: Long
    )

    /**
     * Ask the guest OS to shut down cleanly via vim25 ShutdownGuest. Requires VMware Tools
     * running in a powered-on guest; a SOAP fault is rethrown with that context attached.
     */
    suspend fun shutdownVM(vmId: String): Unit = withContext(Dispatchers.IO) {
        try {
            withSoapSession { _, cookie ->
                soapCall(
                    soapEnvelope(
                        "<vim25:ShutdownGuest>" +
                            "<vim25:_this type=\"VirtualMachine\">${xmlEscape(vmId)}</vim25:_this>" +
                            "</vim25:ShutdownGuest>"
                    ),
                    cookie
                )
            }
            Logger.i("VMwareAPI", "Guest shutdown requested for $vmId")
        } catch (e: IOException) {
            throw IOException(uiTextResolver.uiText(R.string.err_hv_vmware_shutdown, guestOpHint(e), e.message))
        }
    }

    /**
     * Ask the guest OS to reboot cleanly via vim25 RebootGuest. Requires VMware Tools
     * running in a powered-on guest; a SOAP fault is rethrown with that context attached.
     * The REST-based [resetVM] remains the hard power-cycle path.
     */
    suspend fun rebootGuest(vmId: String): Unit = withContext(Dispatchers.IO) {
        try {
            withSoapSession { _, cookie ->
                soapCall(
                    soapEnvelope(
                        "<vim25:RebootGuest>" +
                            "<vim25:_this type=\"VirtualMachine\">${xmlEscape(vmId)}</vim25:_this>" +
                            "</vim25:RebootGuest>"
                    ),
                    cookie
                )
            }
            Logger.i("VMwareAPI", "Guest reboot requested for $vmId")
        } catch (e: IOException) {
            throw IOException(uiTextResolver.uiText(R.string.err_hv_vmware_restart, guestOpHint(e), e.message))
        }
    }

    /**
     * VMware-Tools hint for a failed guest power operation, added only when the
     * fault actually says so. Appending it unconditionally told users to check
     * VMware Tools when the real cause was an auth failure, a TLS error, or a
     * network timeout.
     */
    private fun guestOpHint(e: IOException): String {
        val fault = e.message.orEmpty()
        val toolsFault = fault.contains("ToolsUnavailable", ignoreCase = true) ||
            fault.contains("InvalidPowerState", ignoreCase = true) ||
            fault.contains("InvalidState", ignoreCase = true)
        return if (toolsFault) " — " + uiTextResolver.uiText(R.string.err_cloud_help_vmtools) else ""
    }

    /**
     * Create a snapshot of the VM without memory capture or quiesce. Returns true when the
     * server accepts the request and returns a task MoRef; the task is not polled.
     */
    suspend fun createSnapshot(vmId: String, name: String): Boolean = withContext(Dispatchers.IO) {
        withSoapSession { _, cookie ->
            val resp = soapCall(
                soapEnvelope(
                    "<vim25:CreateSnapshot_Task>" +
                        "<vim25:_this type=\"VirtualMachine\">${xmlEscape(vmId)}</vim25:_this>" +
                        "<vim25:name>${xmlEscape(name)}</vim25:name>" +
                        "<vim25:description/>" +
                        "<vim25:memory>false</vim25:memory>" +
                        "<vim25:quiesce>false</vim25:quiesce>" +
                        "</vim25:CreateSnapshot_Task>"
                ),
                cookie
            )
            parseTagText(resp.body, "returnval") != null
        }
    }

    /** List all snapshots of a VM as a flat list; VMs with no snapshot property return an empty list. */
    suspend fun listSnapshots(vmId: String): List<VMwareSnapshot> = withContext(Dispatchers.IO) {
        withSoapSession { propertyCollector, cookie ->
            val resp = soapCall(
                soapEnvelope(
                    "<vim25:RetrievePropertiesEx>" +
                        "<vim25:_this type=\"PropertyCollector\">${xmlEscape(propertyCollector)}</vim25:_this>" +
                        "<vim25:specSet>" +
                        "<vim25:propSet>" +
                        "<vim25:type>VirtualMachine</vim25:type>" +
                        "<vim25:pathSet>snapshot</vim25:pathSet>" +
                        "</vim25:propSet>" +
                        "<vim25:objectSet>" +
                        "<vim25:obj type=\"VirtualMachine\">${xmlEscape(vmId)}</vim25:obj>" +
                        "</vim25:objectSet>" +
                        "</vim25:specSet>" +
                        "<vim25:options/>" +
                        "</vim25:RetrievePropertiesEx>"
                ),
                cookie
            )
            parseSnapshotTree(resp.body)
        }
    }

    /** Revert the VM to the given VirtualMachineSnapshot MoRef. True when the task was accepted. */
    suspend fun revertSnapshot(snapshotRef: String): Boolean = withContext(Dispatchers.IO) {
        withSoapSession { _, cookie ->
            val resp = soapCall(
                soapEnvelope(
                    "<vim25:RevertToSnapshot_Task>" +
                        "<vim25:_this type=\"VirtualMachineSnapshot\">${xmlEscape(snapshotRef)}</vim25:_this>" +
                        "</vim25:RevertToSnapshot_Task>"
                ),
                cookie
            )
            parseTagText(resp.body, "returnval") != null
        }
    }

    /** Delete one snapshot (children kept, disks consolidated). True when the task was accepted. */
    suspend fun deleteSnapshot(snapshotRef: String): Boolean = withContext(Dispatchers.IO) {
        withSoapSession { _, cookie ->
            val resp = soapCall(
                soapEnvelope(
                    "<vim25:RemoveSnapshot_Task>" +
                        "<vim25:_this type=\"VirtualMachineSnapshot\">${xmlEscape(snapshotRef)}</vim25:_this>" +
                        "<vim25:removeChildren>false</vim25:removeChildren>" +
                        "<vim25:consolidate>true</vim25:consolidate>" +
                        "</vim25:RemoveSnapshot_Task>"
                ),
                cookie
            )
            parseTagText(resp.body, "returnval") != null
        }
    }

    /**
     * Run [block] inside a logged-in vim25 SOAP session: RetrieveServiceContent → Login,
     * then Logout in a finally so the server-side session never leaks. [block] receives
     * the resolved PropertyCollector MoRef and the vmware_soap_session cookie.
     */
    private suspend fun <T> withSoapSession(block: (propertyCollector: String, cookie: String) -> T): T = withContext(Dispatchers.IO) {
        val coroutineContext = currentCoroutineContext()
        coroutineContext.ensureActive()
        if (!supportsSoapPasswordLogin) {
            throw IOException(uiTextResolver.uiText(R.string.err_hv_vmware_oauth_only))
        }
        val content = soapCall(
            soapEnvelope(
                "<vim25:RetrieveServiceContent>" +
                    "<vim25:_this type=\"ServiceInstance\">ServiceInstance</vim25:_this>" +
                    "</vim25:RetrieveServiceContent>"
            ),
            cookie = null
        )
        val sessionManager = parseTagText(content.body, "sessionManager")
            ?: throw IOException(uiTextResolver.uiText(R.string.err_vmw_no_session_manager))
        val propertyCollector = parseTagText(content.body, "propertyCollector")
            ?: throw IOException(uiTextResolver.uiText(R.string.err_vmw_no_collector))
        coroutineContext.ensureActive()
        val login = soapCall(
            soapEnvelope(
                "<vim25:Login>" +
                    "<vim25:_this type=\"SessionManager\">${xmlEscape(sessionManager)}</vim25:_this>" +
                    "<vim25:userName>${xmlEscape(username)}</vim25:userName>" +
                    "<vim25:password>${xmlEscape(password)}</vim25:password>" +
                    "</vim25:Login>"
            ),
            cookie = null
        )
        val cookie = login.sessionCookie
            ?: throw IOException(uiTextResolver.uiText(R.string.err_vmw_no_cookie))
        try {
            coroutineContext.ensureActive()
            block(propertyCollector, cookie)
        } finally {
            try {
                soapCall(
                    soapEnvelope(
                        "<vim25:Logout>" +
                            "<vim25:_this type=\"SessionManager\">${xmlEscape(sessionManager)}</vim25:_this>" +
                            "</vim25:Logout>"
                    ),
                    cookie
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w("VMwareAPI", "vim25 Logout failed: ${e.message}")
            }
        }
    }

    /**
     * Flatten the VirtualMachineSnapshotTree in a RetrievePropertiesEx response. Each
     * rootSnapshotList/childSnapshotList element opens one tree node whose snapshot MoRef,
     * name, and createTime arrive in schema order, so a node emits on its createTime and
     * nested children simply restart the field collection afterwards.
     */
    private fun parseSnapshotTree(xml: String): List<VMwareSnapshot> {
        val snapshots = mutableListOf<VMwareSnapshot>()
        var inNode = false
        var ref: String? = null
        var name: String? = null
        val parser = newParser(xml)
        try {
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG) {
                    when (parser.name) {
                        "rootSnapshotList", "childSnapshotList" -> {
                            inNode = true
                            ref = null
                            name = null
                        }

                        "snapshot" -> if (inNode && ref == null) ref = parser.nextText()

                        "name" -> if (inNode && name == null) name = parser.nextText()

                        "createTime" -> if (inNode && ref != null && name != null) {
                            snapshots.add(VMwareSnapshot(ref, name, parseXsdDateTime(parser.nextText())))
                            ref = null
                            name = null
                        }
                    }
                }
                event = parser.next()
            }
        } catch (e: org.xmlpull.v1.XmlPullParserException) {
            throw IOException(uiTextResolver.uiText(R.string.err_vmw_bad_snapshot, sanitizeServerText(e.message)))
        }
        return snapshots
    }

    /** Parse a vim25 xsd:dateTime (e.g. 2024-01-02T03:04:05.123456Z or with a ±hh:mm offset) into epoch millis; 0 when unparseable. */
    private fun parseXsdDateTime(value: String): Long = try {
        // Drop fractional seconds — sub-second precision is irrelevant for display
        val cleaned = value.trim().replace(Regex("\\.\\d+"), "")
        val format = if (cleaned.endsWith("Z")) "yyyy-MM-dd'T'HH:mm:ss'Z'" else "yyyy-MM-dd'T'HH:mm:ssXXX"
        val parser = java.text.SimpleDateFormat(format, java.util.Locale.US)
        if (cleaned.endsWith("Z")) parser.timeZone = java.util.TimeZone.getTimeZone("UTC")
        parser.parse(cleaned)?.time ?: 0L
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.w("VMwareAPI", "Unparseable xsd:dateTime '${sanitizeServerText(value)}': ${e.message}")
        0L
    }

    /**
     * Detect if this is vCenter or standalone ESXi
     * vCenter has datacenter management, standalone ESXi does not
     */
    suspend fun isVCenter(): Boolean = withContext(Dispatchers.IO) {
        return@withContext try {
            // Try to list datacenters - this is vCenter-specific
            apiGet("/vcenter/datacenter")
            Logger.d("VMwareAPI", "Datacenter endpoint accessible - this is vCenter")
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Datacenter endpoint not available - this is standalone ESXi
            Logger.d("VMwareAPI", "Datacenter endpoint not available - this is standalone ESXi")
            false
        }
    }
}
