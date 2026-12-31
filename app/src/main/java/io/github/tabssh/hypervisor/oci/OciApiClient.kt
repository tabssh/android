package io.github.tabssh.hypervisor.oci

import io.github.tabssh.R
import io.github.tabssh.utils.UiTextResolver
import io.github.tabssh.utils.logging.Logger
import io.github.tabssh.utils.uiText
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

/**
 * OCI Compute (and Identity, for credential validation) API client.
 *
 * Endpoint base depends on the service:
 *   - Identity: `https://identity.<region>.oci.oraclecloud.com`
 *   - Compute / Networking (VNICs): `https://iaas.<region>.oraclecloud.com`
 *
 * All requests carry an HTTP Signature (`OciSigner`) — see
 * `signingrequests.htm`. TLS validation uses Android's platform CA and
 * hostname checks by default; leaf certificates are not pinned.
 *
 * Mirrors the shape of `ProxmoxApiClient`: simple suspend functions per
 * call, no callback hell.
 */
class OciApiClient(
    private val tenancyOcid: String,
    private val userOcid: String,
    private val fingerprint: String,
    private val region: String,
    private val keyMaterial: OciKeyMaterial,
    private val verifySsl: Boolean = true,
    @Suppress("unused") private val pinnedCertSha256: String? = null,
    @Suppress("unused") private val onPinCaptured: (() -> Unit)? = null,
    private val uiTextResolver: UiTextResolver
) {

    internal companion object {
        /**
         * Ceiling on a single response body we buffer. An instance page is
         * tens of kilobytes; the endpoint is still a trust boundary, and
         * `body.string()` would read whatever it is sent until the heap is
         * gone. Matches the bound used by the other hypervisor clients.
         */
        private const val MAX_RESPONSE_BYTES = 8L * 1024 * 1024

        /**
         * Hard stop on `opc-next-page` following. A server that keeps handing
         * back a next-page token — whether by bug or by malice — would
         * otherwise spin this loop forever while the accumulated list grows.
         * 100 items per page makes this a 20 000-instance ceiling.
         */
        private const val MAX_PAGES = 200

        /**
         * Return [value] unchanged if it is a well-formed OCID, otherwise
         * throw. OCIDs are interpolated straight into request paths, so a
         * value carrying `/` or `?` would retarget the request at another
         * resource or endpoint.
         */
        internal fun requireValidOcid(value: String, uiTextResolver: UiTextResolver): String {
            require(
                value.startsWith("ocid1.") && value.length <= 255 &&
                    value.all { it.isLetterOrDigit() || it == '.' || it == '-' || it == '_' }
            ) {
                uiTextResolver.uiText(R.string.err_hv_oci_ocid)
            }
            return value
        }

        internal fun requireSuccessfulListStatus(code: Int, uiTextResolver: UiTextResolver) {
            if (code !in 200..299) {
                throw java.io.IOException(uiTextResolver.uiText(R.string.err_hv_oci_list_http_fmt, code))
            }
        }

        /** Treat a missing resource as absent, but propagate other HTTP failures. */
        internal fun requireResourceStatus(code: Int, uiTextResolver: UiTextResolver) {
            if (code !in 200..299 && code != 404) {
                throw IOException(uiTextResolver.uiText(R.string.err_hv_api_failed, code))
            }
        }

        /** Reject pagination that cannot produce a complete, finite inventory. */
        internal fun validateNextPageToken(
            nextPageToken: String?,
            seenTokens: MutableSet<String>,
            pageCount: Int,
            maxPages: Int = MAX_PAGES,
            uiTextResolver: UiTextResolver
        ) {
            if (nextPageToken == null) return
            if (nextPageToken.isBlank()) {
                throw IOException(uiTextResolver.uiText(R.string.err_hv_oci_pagination_invalid))
            }
            if (!seenTokens.add(nextPageToken)) {
                throw IOException(uiTextResolver.uiText(R.string.err_hv_oci_pagination_repeated))
            }
            if (pageCount >= maxPages) {
                throw IOException(uiTextResolver.uiText(R.string.err_hv_oci_pagination_limit, maxPages))
            }
        }
    }

    private val identityHost = "identity.$region.oci.oraclecloud.com"
    private val iaasHost = "iaas.$region.oraclecloud.com"
    private val identityBaseUrl = "https://$identityHost/20160918"
    private val iaasBaseUrl = "https://$iaasHost/20160918"

    private val identityCapturedPin = io.github.tabssh.crypto.tls.HypervisorTrustManagerFactory.CapturedPin()
    private val iaasCapturedPin = io.github.tabssh.crypto.tls.HypervisorTrustManagerFactory.CapturedPin()

    /** Always null: current TLS clients do not capture leaf pins. */
    fun getCapturedCertSha256(): String? = null

    private val signer = OciSigner(tenancyOcid, userOcid, fingerprint, keyMaterial)

    // Separate HTTP clients so each endpoint has its own hostname validation.
    // Bounded timeouts so a stalled OCI endpoint cannot hang the UI forever.
    private val identityClient: OkHttpClient = io.github.tabssh.network.SharedHttpClient.isolatedBuilder()
        .connectTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
        .writeTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
        .callTimeout(60, java.util.concurrent.TimeUnit.SECONDS)
        .also { b ->
            io.github.tabssh.crypto.tls.HypervisorTrustManagerFactory.installTrust(
                b,
                verifySsl,
                null,
                identityCapturedPin,
                identityHost,
                443
            )
        }
        .addInterceptor(signer.asInterceptor())
        .build()

    private val iaasClient: OkHttpClient = io.github.tabssh.network.SharedHttpClient.isolatedBuilder()
        .connectTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
        .writeTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
        .callTimeout(60, java.util.concurrent.TimeUnit.SECONDS)
        .also { b ->
            io.github.tabssh.crypto.tls.HypervisorTrustManagerFactory.installTrust(
                b,
                verifySsl,
                null,
                iaasCapturedPin,
                iaasHost,
                443
            )
        }
        .addInterceptor(signer.asInterceptor())
        .build()

    /** Cancel any in-flight calls on both clients. Safe from Activity.onDestroy(). */
    fun cancelAll() {
        try {
            identityClient.dispatcher.cancelAll()
        } catch (swallowed: Exception) {
            io.github.tabssh.utils.logging.Logger.d("OciApiClient", "Ignored ${swallowed.javaClass.simpleName}: ${swallowed.message}", swallowed)
        }
        try {
            iaasClient.dispatcher.cancelAll()
        } catch (swallowed: Exception) {
            io.github.tabssh.utils.logging.Logger.d("OciApiClient", "Ignored ${swallowed.javaClass.simpleName}: ${swallowed.message}", swallowed)
        }
    }

    /**
     * Read at most [MAX_RESPONSE_BYTES] from [response], rejecting anything
     * larger instead of buffering it. `body.string()` is unbounded.
     */
    private fun readBounded(response: okhttp3.Response): String {
        val source = response.body?.source() ?: return ""
        source.request(MAX_RESPONSE_BYTES + 1L)
        if (source.buffer.size > MAX_RESPONSE_BYTES) {
            Logger.w("OciAPI", "Response exceeded $MAX_RESPONSE_BYTES bytes — rejecting")
            throw java.io.IOException(uiTextResolver.uiText(R.string.err_hv_oci_too_large))
        }
        return source.readByteString().utf8()
    }

    /**
     * Describe an error body by size only. The text is server-controlled and
     * can carry resource identifiers, so the log records how much came back
     * rather than what it said.
     */
    private fun errorBodySummary(response: okhttp3.Response): String {
        val length = try {
            readBounded(response).length
        } catch (e: java.io.IOException) {
            Logger.d("OciAPI", "error body unreadable: ${e.message}")
            return "<unreadable body>"
        }
        return if (length == 0) "<no body>" else "<$length-char body>"
    }

    /** Parse [raw] as a JSON array, reporting a malformed reply as an [java.io.IOException]. */
    private fun jsonArrayOf(raw: String, what: String): JSONArray = try {
        JSONArray(raw)
    } catch (e: org.json.JSONException) {
        throw java.io.IOException(uiTextResolver.uiText(R.string.err_hv_oci_bad_array, what), e)
    }

    /** Parse [raw] as a JSON object, reporting a malformed reply as an [java.io.IOException]. */
    private fun jsonObjectOf(raw: String, what: String): JSONObject = try {
        JSONObject(raw)
    } catch (e: org.json.JSONException) {
        throw java.io.IOException(uiTextResolver.uiText(R.string.err_hv_oci_bad_object, what), e)
    }

    /**
     * Live credential check — pulls the IAM user record. Returns true on
     * 200, false on 401/403/404/etc. Throws on transport errors, and on a
     * malformed stored user OCID, so the onboarding flow can distinguish
     * "key wrong" (false) from "no network" / "bad config" (exception).
     */
    suspend fun validateCredentials(): Boolean = withContext(Dispatchers.IO) {
        try {
            val request = Request.Builder()
                .url("$identityBaseUrl/users/${requireValidOcid(userOcid, uiTextResolver)}".toHttpUrl())
                .get()
                .build()
            identityClient.newCall(request).execute().use { resp ->
                val ok = resp.isSuccessful
                if (!ok) {
                    Logger.w("OciAPI", "validateCredentials HTTP ${resp.code}: ${errorBodySummary(resp)}")
                }
                ok
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e("OciAPI", "validateCredentials transport error", e)
            throw e
        }
    }

    /**
     * List all Compute instances in a compartment, following `opc-next-page`
     * pagination until the header is absent. Each page requests up to 100
     * items (OCI's documented maximum per page for this endpoint). Pages are
     * accumulated in memory; most tenancies have < 1 000 instances per
     * compartment so memory pressure is negligible. A repeated page token or
     * an additional page beyond [MAX_PAGES] fails the request instead of
     * returning incomplete data.
     *
     * HTTP errors throw so the manager can show its retryable error state;
     * returning a partial or empty list would misreport an API failure as a
     * successful refresh with no instances.
     */
    suspend fun listInstances(compartmentOcid: String): List<OciInstance> = withContext(Dispatchers.IO) {
        val validatedCompartmentOcid = requireValidOcid(compartmentOcid, uiTextResolver)
        val accumulated = mutableListOf<OciInstance>()
        var pageToken: String? = null
        val seenTokens = mutableSetOf<String>()
        var pages = 0

        do {
            currentCoroutineContext().ensureActive()
            pages++
            val urlBuilder = "$iaasBaseUrl/instances".toHttpUrl().newBuilder()
                .addQueryParameter("compartmentId", validatedCompartmentOcid)
                .addQueryParameter("limit", "100")
            if (pageToken != null) {
                urlBuilder.addQueryParameter("page", pageToken)
            }
            val request = Request.Builder().url(urlBuilder.build()).get().build()
            val nextPage: String? = iaasClient.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) {
                    Logger.e("OciAPI", "listInstances HTTP ${resp.code}: ${errorBodySummary(resp)}")
                    requireSuccessfulListStatus(resp.code, uiTextResolver)
                }
                accumulated.addAll(parseInstances(jsonArrayOf(readBounded(resp), "listInstances")))
                resp.header("opc-next-page")
            }
            // Never present a partial page sequence as a complete inventory.
            validateNextPageToken(nextPage, seenTokens, pages, uiTextResolver = uiTextResolver)
            pageToken = nextPage
        } while (pageToken != null)

        accumulated
    }

    suspend fun getInstance(instanceOcid: String): OciInstance? = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url("$iaasBaseUrl/instances/${requireValidOcid(instanceOcid, uiTextResolver)}".toHttpUrl())
            .get().build()
        iaasClient.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) {
                Logger.w("OciAPI", "getInstance HTTP ${resp.code}")
                requireResourceStatus(resp.code, uiTextResolver)
                return@withContext null
            }
            parseInstance(jsonObjectOf(readBounded(resp), "getInstance"))
        }
    }

    /**
     * POST /instances/{id}?action={action} — start/stop/softstop/reset/
     * softreset. OCI returns the updated Instance resource on 200. We
     * just return whether the request succeeded.
     */
    suspend fun instanceAction(
        instanceOcid: String,
        action: OciInstanceAction
    ): Boolean = withContext(Dispatchers.IO) {
        val url = "$iaasBaseUrl/instances/${requireValidOcid(instanceOcid, uiTextResolver)}".toHttpUrl().newBuilder()
            .addQueryParameter("action", action.wireValue)
            .build()
        // OCI's InstanceAction API takes NO request body — sending the literal
        // "{}" (a 2-byte JSON payload) was previously rejected by OCI's
        // request validator with HTTP 400, since this endpoint declares no
        // request-body schema at all. A genuinely zero-length body still
        // gets a correct Content-Length/x-content-sha256 signed (OciSigner
        // triggers its body-digest triplet purely off the POST/PUT/PATCH
        // method, computed over whatever bytes are actually present — an
        // empty ByteArray hashes/sizes correctly), matching what OCI expects
        // for a body-less POST action.
        val body = "".toRequestBody("application/json".toMediaTypeOrNull())
        val request = Request.Builder().url(url).post(body).build()
        iaasClient.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) {
                Logger.e(
                    "OciAPI",
                    "instanceAction(${action.wireValue}) HTTP ${resp.code}: " +
                        errorBodySummary(resp)
                )
                false
            } else {
                Logger.i("OciAPI", "instanceAction(${action.wireValue}) succeeded for $instanceOcid")
                true
            }
        }
    }

    /**
     * Resolve an instance's primary public + private IP by walking VNIC
     * attachments → VNICs. Returns `(publicIp, privateIp)`; either may be
     * null. The "primary" VNIC is the only one we look at.
     */
    suspend fun getInstancePublicIp(
        instanceOcid: String,
        compartmentOcid: String
    ): Pair<String?, String?> = withContext(Dispatchers.IO) {
        val validatedInstanceOcid = requireValidOcid(instanceOcid, uiTextResolver)
        val validatedCompartmentOcid = requireValidOcid(compartmentOcid, uiTextResolver)
        try {
            var pageToken: String? = null
            var pageCount = 0
            val seenTokens = mutableSetOf<String>()
            while (true) {
                currentCoroutineContext().ensureActive()
                pageCount++
                val vaUrlBuilder = "$iaasBaseUrl/vnicAttachments".toHttpUrl().newBuilder()
                    .addQueryParameter("compartmentId", validatedCompartmentOcid)
                    .addQueryParameter("instanceId", validatedInstanceOcid)
                    .addQueryParameter("limit", "100")
                if (pageToken != null) vaUrlBuilder.addQueryParameter("page", pageToken)
                val vaUrl = vaUrlBuilder.build()
                val (attachments, nextPage) = iaasClient.newCall(Request.Builder().url(vaUrl).get().build())
                    .execute().use { r ->
                        if (!r.isSuccessful) {
                            throw IOException(uiTextResolver.uiText(R.string.err_hv_api_failed, r.code))
                        }
                        jsonArrayOf(readBounded(r), "vnicAttachments") to r.header("opc-next-page")
                    }

                // 2. Walk every attachment page; a primary VNIC can follow secondary VNICs.
                for (i in 0 until attachments.length()) {
                    currentCoroutineContext().ensureActive()
                    val att = attachments.optJSONObject(i) ?: continue
                    val vnicId = att.optString("vnicId").takeIf { it.isNotEmpty() } ?: continue
                    val vnicUrl = "$iaasBaseUrl/vnics/${requireValidOcid(vnicId, uiTextResolver)}".toHttpUrl()
                    val vnic = iaasClient.newCall(Request.Builder().url(vnicUrl).get().build())
                        .execute().use { r ->
                            if (!r.isSuccessful) {
                                throw IOException(uiTextResolver.uiText(R.string.err_hv_api_failed, r.code))
                            }
                            jsonObjectOf(readBounded(r), "vnic")
                        }
                    if (!vnic.optBoolean("isPrimary", false)) continue
                    val pub = vnic.optString("publicIp").takeIf { it.isNotEmpty() }
                    val priv = vnic.optString("privateIp").takeIf { it.isNotEmpty() }
                    return@withContext pub to priv
                }
                validateNextPageToken(nextPage, seenTokens, pageCount, uiTextResolver = uiTextResolver)
                pageToken = nextPage ?: break
            }
            null to null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w("OciAPI", "getInstancePublicIp failed for $instanceOcid", e)
            throw e
        }
    }

    private fun parseInstances(arr: JSONArray): List<OciInstance> {
        val out = mutableListOf<OciInstance>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            out += parseInstance(obj)
        }
        return out
    }

    private fun parseInstance(obj: JSONObject): OciInstance = OciInstance(
        id = obj.optString("id"),
        displayName = obj.optString("displayName", obj.optString("id")),
        lifecycleState = obj.optString("lifecycleState", "UNKNOWN"),
        region = obj.optString("region").takeIf { it.isNotEmpty() },
        availabilityDomain = obj.optString("availabilityDomain"),
        compartmentId = obj.optString("compartmentId"),
        shape = obj.optString("shape"),
        timeCreated = obj.optString("timeCreated")
    )
}
