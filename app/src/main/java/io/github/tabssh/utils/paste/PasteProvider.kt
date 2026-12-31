package io.github.tabssh.utils.paste

import io.github.tabssh.R
import io.github.tabssh.network.readAtMost
import io.github.tabssh.network.readBoundedText
import io.github.tabssh.utils.UiTextResolver
import io.github.tabssh.utils.logging.Logger
import io.github.tabssh.utils.uiText
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

/**
 * What an upload produced. [service] and [serverUrl] say where the paste lives (filled in by the
 * provider, or by the wrapper that built it); [deleteToken] is a token issued for this one paste
 * and [ownerToken] says the server's Cairnbin owner token covers it instead.
 */
data class PasteResult(
    val url: String,
    val service: String? = null,
    val serverUrl: String? = null,
    val remoteId: String? = null,
    val deleteToken: String? = null,
    val ownerToken: Boolean = false
)

interface PasteProvider {
    /** Upload [content] and return the public URL. Throws on failure. */
    suspend fun upload(title: String, content: String): String

    /** Like [upload] but keeps what the server returned so the paste can be tracked and deleted. */
    suspend fun create(title: String, content: String): PasteResult = PasteResult(upload(title, content))
}

/** Fills in the service and server of a result that the wrapped provider left blank. */
internal class LabelledPasteProvider(
    private val inner: PasteProvider,
    private val service: String,
    private val serverUrl: String
) : PasteProvider {
    override suspend fun upload(title: String, content: String): String = inner.upload(title, content)

    override suspend fun create(title: String, content: String): PasteResult {
        val result = inner.create(title, content)
        return if (result.service != null) result else result.copy(service = service, serverUrl = serverUrl.trimEnd('/'))
    }
}

internal val sharedHttpClient: OkHttpClient by lazy {
    io.github.tabssh.network.SharedHttpClient.client.newBuilder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()
}

class MicroBinProvider(private val baseUrl: String, private val uiTextResolver: UiTextResolver) : PasteProvider {
    override suspend fun upload(title: String, content: String): String = withContext(Dispatchers.IO) {
        val base = baseUrl.trimEnd('/')
        val textType = "text/plain".toMediaType()
        // MicroBin: POST /upload (multipart/form-data).
        // Server returns 302 → /upload/{slug}. OkHttp follows the redirect;
        // response.request.url is the final view URL — that is the shareable link.
        // expiration=0 means "never expire" (stored as Unix timestamp 0 in the DB).
        // uploader_password must be present even when no server password is set.
        // privacy=0 → public paste.
        val requestBody = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("content", null, content.toRequestBody(textType))
            .addFormDataPart("title", null, title.toRequestBody(textType))
            .addFormDataPart("expiration", null, "0".toRequestBody(textType))
            .addFormDataPart("burn_after", null, "0".toRequestBody(textType))
            .addFormDataPart("syntax_highlight", null, "plain".toRequestBody(textType))
            .addFormDataPart("privacy", null, "0".toRequestBody(textType))
            .addFormDataPart("uploader_password", null, "".toRequestBody(textType))
            .addFormDataPart("encrypt_client", null, "false".toRequestBody(textType))
            .addFormDataPart("encrypted_random_key", null, "".toRequestBody(textType))
            .addFormDataPart("random_key", null, "".toRequestBody(textType))
            .addFormDataPart("plain_key", null, "".toRequestBody(textType))
            .build()
        val request = Request.Builder()
            .url("$base/upload")
            .post(requestBody)
            .build()
        sharedHttpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw Exception(uiTextResolver.uiText(R.string.paste_error_http, "MicroBin", response.code))
            response.request.url.toString().also { url ->
                if (!url.startsWith("http")) throw Exception(uiTextResolver.uiText(R.string.paste_error_unexpected, "MicroBin", url))
            }
        }
    }
}

class LenpasteProvider(private val baseUrl: String, private val uiTextResolver: UiTextResolver) : PasteProvider {
    override suspend fun upload(title: String, content: String): String = create(title, content).url

    override suspend fun create(title: String, content: String): PasteResult = withContext(Dispatchers.IO) {
        val base = baseUrl.trimEnd('/')
        // Lenpaste API v1: POST /api/v1/new
        // Returns JSON: {"id":"<pasteId>"} — NO url field on the original server.
        // Paste view URL is constructed as ${base}/${id}. A Cairnbin server's Lenpaste layer also
        // answers a "deleteToken", which authorises DELETE /api/remove for this paste.
        val requestBody = FormBody.Builder()
            .add("title", title)
            .add("body", content)
            .build()
        val request = Request.Builder()
            .url("$base/api/v1/new")
            .post(requestBody)
            .build()
        val responseBody = sharedHttpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw Exception(uiTextResolver.uiText(R.string.paste_error_http, "Lenpaste", response.code))
            response.body?.readBoundedText(1024 * 1024L) ?: throw Exception(uiTextResolver.uiText(R.string.paste_error_empty, "Lenpaste"))
        }
        val json = JSONObject(responseBody)
        val id = json.getString("id")
        val url = "$base/$id"
        if (!url.startsWith("http")) throw Exception(uiTextResolver.uiText(R.string.paste_error_unexpected, "Lenpaste", id))
        PasteResult(
            url = url,
            service = PasteServices.LENPASTE,
            serverUrl = base,
            remoteId = id,
            deleteToken = json.optString("deleteToken").takeIf { it.isNotBlank() }
        )
    }
}

class StikkedProvider(private val baseUrl: String, private val uiTextResolver: UiTextResolver) : PasteProvider {
    override suspend fun upload(title: String, content: String): String = withContext(Dispatchers.IO) {
        val base = baseUrl.trimEnd('/')
        val requestBody = FormBody.Builder()
            .add("text", content)
            .add("title", title)
            .add("lang", "text")
            .add("expire", "0")
            .build()
        val request = Request.Builder()
            .url("$base/api/create")
            .post(requestBody)
            .build()
        sharedHttpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw Exception(uiTextResolver.uiText(R.string.paste_error_http, "Stikked", response.code))
            val url = response.body?.readBoundedText(1024 * 1024L)?.trim() ?: throw Exception(uiTextResolver.uiText(R.string.paste_error_empty, "Stikked"))
            if (!url.startsWith("http")) throw Exception(uiTextResolver.uiText(R.string.paste_error_unexpected, "Stikked", url))
            url
        }
    }
}

class PastebinProvider(private val apiKey: String, private val baseUrl: String, private val uiTextResolver: UiTextResolver) : PasteProvider {
    override suspend fun upload(title: String, content: String): String = withContext(Dispatchers.IO) {
        val base = baseUrl.trimEnd('/')
        val requestBody = FormBody.Builder()
            .add("api_dev_key", apiKey)
            .add("api_option", "paste")
            .add("api_paste_code", content)
            .add("api_paste_name", title)
            .add("api_paste_private", "1")
            .add("api_paste_expire_date", "1W")
            .build()
        val request = Request.Builder()
            .url("$base/api/api_post.php")
            .post(requestBody)
            .build()
        val responseText = sharedHttpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw Exception(uiTextResolver.uiText(R.string.paste_error_http, "Pastebin", response.code))
            response.body?.readBoundedText(1024 * 1024L)?.trim() ?: throw Exception(uiTextResolver.uiText(R.string.paste_error_empty, "Pastebin"))
        }
        if (responseText.startsWith("Bad API request")) throw Exception(responseText)
        responseText
    }
}

/** Where a Cairnbin owner token is kept between uploads, one per server base URL. */
interface CairnbinTokenStore {
    fun get(baseUrl: String): String?
    fun set(baseUrl: String, token: String?)
}

/**
 * Cairnbin REST upload. A token is never required to create a paste: the server answers a
 * request without a valid token by issuing a new owner token in the response, which is kept
 * and reused (it also authorises deleting the paste). A rejected stored token is dropped and
 * the upload is repeated once without it so the server can issue a fresh one.
 */
class CairnbinProvider(
    private val baseUrl: String,
    private val tokens: CairnbinTokenStore? = null,
    private val client: OkHttpClient = sharedHttpClient,
    private val uiTextResolver: UiTextResolver
) : PasteProvider {

    override suspend fun upload(title: String, content: String): String = create(title, content).url

    override suspend fun create(title: String, content: String): PasteResult = withContext(Dispatchers.IO) {
        val base = baseUrl.trimEnd('/')
        // The REST API lives under /api/v1 and takes no CSRF token; /pastes is the browser form route.
        val payload = JSONObject()
            .put("content", content)
            .put("title", title)
            .put("language", "text")
            .put("expires_in", "never")
            .toString()
        val stored = tokens?.get(base)?.takeIf { it.isNotBlank() }
        var reply = postWithRetry(base, payload, stored)
        if (stored != null && reply.tokenRejected()) {
            Logger.w(TAG, "upload: stored owner token was rejected (HTTP ${reply.code}); retrying without it")
            tokens?.set(base, null)
            reply = postWithRetry(base, payload, null)
        }
        if (reply.code !in 200..299) {
            throw Exception(reply.failureMessage())
        }
        val data = JSONObject(reply.body).optJSONObject("data")
        val link = data?.optString("link").orEmpty()
        if (!link.startsWith("http")) throw Exception(uiTextResolver.uiText(R.string.paste_error_unexpected, "Cairnbin", link.take(80)))
        // Present only when the server issued a new token; a still-valid one is kept as is.
        data?.optString("owner_token")?.takeIf { it.isNotBlank() }?.let {
            tokens?.set(base, it)
            Logger.i(TAG, "upload: stored a new owner token")
        }
        PasteResult(
            url = link,
            service = PasteServices.CAIRNBIN,
            serverUrl = base,
            remoteId = data?.optString("id")?.takeIf { it.isNotBlank() } ?: link.trimEnd('/').substringAfterLast('/'),
            ownerToken = tokens?.get(base) != null
        )
    }

    private class Reply(val code: Int, val body: String, val retryAfterSeconds: Long? = null) {
        /**
         * 401/403, or an error body naming the token, means the token sent was not accepted. A 503 is the
         * server being in maintenance, which no token changes, so it is never read as a token problem.
         */
        fun tokenRejected(): Boolean = code != 503 && (code == 401 || code == 403 || (code !in 200..299 && body.contains("token", ignoreCase = true)))

        /** How long to wait before asking again, or null when the server asks for longer than is worth waiting here. */
        fun retryDelayMs(): Long? {
            val seconds = retryAfterSeconds ?: return DEFAULT_RETRY_DELAY_MS
            return (seconds * 1000).takeIf { seconds in 0..MAX_RETRY_WAIT_S }
        }

        fun failureMessage(): String = when {
            code != 503 -> "Cairnbin upload failed: HTTP $code"
            retryAfterSeconds != null -> "Cairnbin upload failed: HTTP 503, the server is in maintenance (retry in ${retryAfterSeconds}s)"
            else -> "Cairnbin upload failed: HTTP 503, the server is unavailable"
        }
    }

    /**
     * [post], asked again a short while later when the server answers 503. A 503 is maintenance or a
     * restart, which usually clears within seconds; the wait follows the server's Retry-After and a server
     * that asks for longer than [MAX_RETRY_WAIT_S] is not waited for, so the caller can use another server.
     */
    private suspend fun postWithRetry(base: String, payload: String, token: String?): Reply {
        var reply = post(base, payload, token)
        var attempt = 0
        while (reply.code == 503 && attempt < MAX_UNAVAILABLE_RETRIES) {
            val wait = reply.retryDelayMs() ?: break
            Logger.w(TAG, "upload: server unavailable (HTTP 503); retrying in ${wait}ms")
            delay(wait)
            attempt++
            reply = post(base, payload, token)
        }
        return reply
    }

    private fun post(base: String, payload: String, token: String?): Reply {
        val builder = Request.Builder()
            .url("$base/api/v1/pastes")
            .header("Accept", "application/json")
            .post(payload.toRequestBody("application/json".toMediaType()))
        if (token != null) builder.header("Authorization", "Bearer $token")
        return client.newCall(builder.build()).execute().use { response ->
            Reply(
                response.code,
                response.body?.readBoundedText(1024 * 1024L).orEmpty(),
                response.header("Retry-After")?.trim()?.toLongOrNull()
            )
        }
    }

    private companion object {
        const val TAG = "CairnbinProvider"

        /** Times a 503 is retried before the upload fails. */
        const val MAX_UNAVAILABLE_RETRIES = 2

        /** Wait used when a 503 names no Retry-After. */
        const val DEFAULT_RETRY_DELAY_MS = 2_000L

        /** Longest Retry-After worth waiting for with the user watching; a longer one fails at once. */
        const val MAX_RETRY_WAIT_S = 10L
    }
}

class HastebinProvider(private val baseUrl: String, private val uiTextResolver: UiTextResolver) : PasteProvider {
    override suspend fun upload(title: String, content: String): String = withContext(Dispatchers.IO) {
        val base = baseUrl.trimEnd('/')
        // haste-server: POST /documents with the raw body, answers {"key":"..."}
        val request = Request.Builder()
            .url("$base/documents")
            .post(content.toRequestBody("text/plain".toMediaType()))
            .build()
        val body = sharedHttpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw Exception(uiTextResolver.uiText(R.string.paste_error_http, "Hastebin", response.code))
            response.body?.readBoundedText(1024 * 1024L) ?: throw Exception(uiTextResolver.uiText(R.string.paste_error_empty, "Hastebin"))
        }
        val key = JSONObject(body).optString("key")
        if (key.isBlank()) throw Exception(uiTextResolver.uiText(R.string.paste_error_no_key))
        "$base/$key"
    }
}

class DpasteProvider(private val baseUrl: String, private val uiTextResolver: UiTextResolver) : PasteProvider {
    override suspend fun upload(title: String, content: String): String = withContext(Dispatchers.IO) {
        val base = baseUrl.trimEnd('/')
        val requestBody = FormBody.Builder()
            .add("content", content)
            .add("lexer", "_text")
            .add("format", "url")
            .add("expires", "604800")
            .build()
        val request = Request.Builder().url("$base/api/").post(requestBody).build()
        sharedHttpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw Exception(uiTextResolver.uiText(R.string.paste_error_http, "dpaste", response.code))
            // The v2 API answers the bare URL, sometimes JSON-quoted
            val url = response.body?.readBoundedText(1024 * 1024L)?.trim()?.trim('"')
                ?: throw Exception(uiTextResolver.uiText(R.string.paste_error_empty, "dpaste"))
            if (!url.startsWith("http")) throw Exception(uiTextResolver.uiText(R.string.paste_error_unexpected, "dpaste", url))
            url
        }
    }
}

class NullPointerProvider(private val baseUrl: String, private val uiTextResolver: UiTextResolver) : PasteProvider {
    override suspend fun upload(title: String, content: String): String = withContext(Dispatchers.IO) {
        val base = baseUrl.trimEnd('/')
        // 0x0.st style: multipart "file" part, answers the bare URL. 0x0.st rejects
        // requests without a User-Agent; the shared client adds tabssh/{version} to every request.
        val requestBody = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("file", "tabssh.txt", content.toRequestBody("text/plain".toMediaType()))
            .addFormDataPart("expires", "168")
            .build()
        val request = Request.Builder()
            .url("$base/")
            .post(requestBody)
            .build()
        sharedHttpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw Exception(uiTextResolver.uiText(R.string.paste_error_http, "0x0.st", response.code))
            val url = response.body?.readBoundedText(1024 * 1024L)?.trim()
                ?: throw Exception(uiTextResolver.uiText(R.string.paste_error_empty, "0x0.st"))
            if (!url.startsWith("http")) throw Exception(uiTextResolver.uiText(R.string.paste_error_unexpected, "0x0.st", url))
            url
        }
    }
}

class TermbinProvider(private val hostPort: String, private val uiTextResolver: UiTextResolver) : PasteProvider {
    override suspend fun upload(title: String, content: String): String = withContext(Dispatchers.IO) {
        val (host, port) = parseHostPort(hostPort)
        Socket().use { socket ->
            socket.connect(InetSocketAddress(host, port), 15_000)
            socket.soTimeout = 15_000
            // termbin/fiche protocol: stream the content, close the write side, read the URL
            socket.getOutputStream().apply {
                write(content.toByteArray(Charsets.UTF_8))
                flush()
            }
            socket.shutdownOutput()
            val reply = socket.getInputStream().readAtMost(4096).toString(Charsets.UTF_8)
                .trim().trim('\u0000')
            if (!reply.startsWith("http")) throw Exception(uiTextResolver.uiText(R.string.paste_error_unexpected, "termbin", reply))
            reply
        }
    }

    companion object {
        private const val DEFAULT_PORT = 9999

        /** Accepts "host", "host:port" or a URL; defaults to port 9999. */
        internal fun parseHostPort(raw: String): Pair<String, Int> {
            val authority = raw.trim().substringAfter("://").substringBefore('/')
            val host = authority.substringBeforeLast(':', authority)
            val port = authority.substringAfterLast(':', "").toIntOrNull() ?: DEFAULT_PORT
            return host to port
        }
    }
}

/** Picks the real provider per upload by probing the server (see [PasteDetector]). */
class AutoPasteProvider(
    private val baseUrl: String,
    private val uiTextResolver: UiTextResolver,
    private val providerFor: (String) -> PasteProvider
) : PasteProvider {
    override suspend fun upload(title: String, content: String): String = providerFor(PasteDetector.detect(baseUrl, uiTextResolver)).upload(title, content)

    override suspend fun create(title: String, content: String): PasteResult = providerFor(PasteDetector.detect(baseUrl, uiTextResolver)).create(title, content)
}

/** Keystore-backed token store; one owner token per server URL. */
internal class PreferenceCairnbinTokens(
    private val prefs: io.github.tabssh.storage.preferences.PreferenceManager
) : CairnbinTokenStore {
    override fun get(baseUrl: String): String? = prefs.getCairnbinToken(baseUrl)
    override fun set(baseUrl: String, token: String?) = prefs.setCairnbinToken(baseUrl, token)
}

/**
 * Uploads with [primary]; when it fails for any reason (dead service, network, server error)
 * the same upload is repeated once on [fallback], so a paste still gets created while the
 * fallback server is up. If both fail, the primary's error is reported.
 */
class FallbackPasteProvider(
    private val primary: PasteProvider,
    private val fallback: PasteProvider
) : PasteProvider {
    override suspend fun upload(title: String, content: String): String = create(title, content).url

    override suspend fun create(title: String, content: String): PasteResult = try {
        primary.create(title, content)
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.w("FallbackPasteProvider", "upload failed (${e.message}); retrying on the fallback server")
        try {
            fallback.create(title, content)
        } catch (f: kotlinx.coroutines.CancellationException) {
            throw f
        } catch (f: Exception) {
            Logger.w("FallbackPasteProvider", "fallback upload failed too: ${f.message}")
            throw e
        }
    }
}

object PasteProviderFactory {
    fun create(prefs: io.github.tabssh.storage.preferences.PreferenceManager, uiTextResolver: UiTextResolver): PasteProvider = createForService(prefs.getPasteService(), prefs, uiTextResolver)

    /**
     * Build a provider for [serviceId] (any id in [PasteServices.ALL]). A specific type
     * always wins and uses its own configured server URL; only [PasteServices.AUTO]
     * probes the server to learn the type.
     */
    fun createForService(
        serviceId: String,
        prefs: io.github.tabssh.storage.preferences.PreferenceManager,
        uiTextResolver: UiTextResolver
    ): PasteProvider {
        val id = PasteServices.normalise(serviceId)
        val url = prefs.getPasteUrl(id)
        val primary = if (id == PasteServices.AUTO) {
            AutoPasteProvider(url, uiTextResolver) { detected -> build(detected, url, prefs, uiTextResolver) }
        } else {
            build(id, url, prefs, uiTextResolver)
        }
        val fallbackUrl = prefs.getPasteFallbackUrl() ?: return primary
        // An untouched fallback only serves the built-in public servers, so a server the user configured
        // themselves never has its content resent to a third party; a fallback the user saved applies to all.
        val isDefaultServer = url.trimEnd('/').equals(PasteServices.defaultUrl(id).trimEnd('/'), ignoreCase = true)
        if (!prefs.isPasteFallbackExplicit() && !isDefaultServer) return primary
        // Nothing to fall back to when the chosen server already is the fallback server.
        if (PasteDetector.hostOf(url).equals(PasteDetector.hostOf(fallbackUrl), ignoreCase = true)) return primary
        return FallbackPasteProvider(primary, CairnbinProvider(fallbackUrl, PreferenceCairnbinTokens(prefs), uiTextResolver = uiTextResolver))
    }

    internal fun build(
        type: String,
        url: String,
        prefs: io.github.tabssh.storage.preferences.PreferenceManager,
        uiTextResolver: UiTextResolver
    ): PasteProvider = LabelledPasteProvider(buildRaw(type, url, prefs, uiTextResolver), type, url)

    private fun buildRaw(
        type: String,
        url: String,
        prefs: io.github.tabssh.storage.preferences.PreferenceManager,
        uiTextResolver: UiTextResolver
    ): PasteProvider = when (type) {
        PasteServices.CAIRNBIN -> CairnbinProvider(url, PreferenceCairnbinTokens(prefs), uiTextResolver = uiTextResolver)
        PasteServices.MICROBIN -> MicroBinProvider(url, uiTextResolver)
        PasteServices.LENPASTE -> LenpasteProvider(url, uiTextResolver)
        PasteServices.STIKKED -> StikkedProvider(url, uiTextResolver)
        PasteServices.PASTEBIN -> PastebinProvider(prefs.getPastebinApiKey().ifBlank { "anonymous" }, url, uiTextResolver)
        PasteServices.HASTEBIN -> HastebinProvider(url, uiTextResolver)
        PasteServices.DPASTE -> DpasteProvider(url, uiTextResolver)
        PasteServices.NULLPOINTER -> NullPointerProvider(url, uiTextResolver)
        PasteServices.TERMBIN -> TermbinProvider(url, uiTextResolver)
        else -> throw IllegalArgumentException(uiTextResolver.uiText(R.string.paste_error_service, type))
    }

    /** Human-readable label shown in the service picker. */
    fun labelForService(
        serviceId: String,
        prefs: io.github.tabssh.storage.preferences.PreferenceManager
    ): String {
        val id = PasteServices.normalise(serviceId)
        val label = PasteServices.byId(id)?.label ?: id
        val suffix = if (id == PasteServices.PASTEBIN) " (API key required on pastebin.com)" else ""
        return "$label  —  ${prefs.getPasteUrl(id)}$suffix"
    }
}
