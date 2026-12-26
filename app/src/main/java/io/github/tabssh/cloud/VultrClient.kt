package io.github.tabssh.cloud

import io.github.tabssh.R
import io.github.tabssh.storage.database.entities.ConnectionProfile
import io.github.tabssh.utils.logging.Logger
import io.github.tabssh.utils.uiText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Wave 5.2 — Vultr instance inventory.
 *
 * Endpoint: https://api.vultr.com/v2/instances?per_page=200
 * Auth:     Authorization: Bearer <api-key>
 *
 * `main_ip` is the public IPv4 (string); `region` is a slug like `nyc`.
 *
 * Pagination: `meta.links.next` is a cursor string; append as
 * `&cursor=<URLencoded>` to the next request. Empty string = last page.
 */
class VultrClient : CloudProvider {

    override val type = CloudProviderType.VULTR

    private val http: OkHttpClient = io.github.tabssh.network.SharedHttpClient.client.newBuilder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .callTimeout(45, TimeUnit.SECONDS)
        .build()

    override suspend fun fetchInventory(
        bearerToken: String,
        accountName: String
    ): List<ImportCandidate> = withContext(Dispatchers.IO) {
        val out = mutableListOf<ImportCandidate>()
        var cursor: String? = null
        while (true) {
            val url = buildString {
                append("https://api.vultr.com/v2/instances?per_page=200")
                if (cursor != null) append("&cursor=").append(URLEncoder.encode(cursor, "UTF-8"))
            }
            val root = doGet(url, bearerToken)
            val instances = root.optJSONArray("instances") ?: break
            for (i in 0 until instances.length()) {
                val inst = instances.optJSONObject(i) ?: continue
                val label = inst.optString("label").ifBlank { inst.optString("hostname", "vultr-${inst.optString("id", "?")}") }
                val region = inst.optString("region", "")
                val mainIp = inst.optString("main_ip", "")
                if (mainIp.isBlank() || mainIp == "0.0.0.0") {
                    Logger.d("VultrClient", "Instance $label has no main_ip — skipping")
                    continue
                }
                out += ImportCandidate(
                    profile = ConnectionProfile(
                        id = UUID.randomUUID().toString(),
                        name = label,
                        host = mainIp,
                        port = 22,
                        username = "root",
                        authType = "password",
                        advancedSettings = cloudAdvancedSettings(
                            "cloud_source" to "vultr:$accountName",
                            "cloud_region" to region
                        ),
                        createdAt = System.currentTimeMillis()
                    ),
                    sourceLabel = "Vultr / ${region.ifBlank { "?" }}"
                )
            }
            cursor = root.optJSONObject("meta")?.optJSONObject("links")?.optString("next")?.takeIf { it.isNotBlank() }
            if (cursor == null) break
        }
        Logger.i("VultrClient", "Fetched ${out.size} Vultr instances for account=$accountName")
        out
    }

    override suspend fun fetchLiveInstances(bearerToken: String): List<CloudInstanceState> =
        withContext(Dispatchers.IO) {
            val out = mutableListOf<CloudInstanceState>()
            var cursor: String? = null
            while (true) {
                val url = buildString {
                    append("https://api.vultr.com/v2/instances?per_page=200")
                    if (cursor != null) append("&cursor=").append(URLEncoder.encode(cursor, "UTF-8"))
                }
                val root = doGet(url, bearerToken)
                val instances = root.optJSONArray("instances") ?: break
                for (i in 0 until instances.length()) {
                    val inst = instances.optJSONObject(i) ?: continue
                    val rawStatus = inst.optString("power_status",
                        inst.optString("status", "unknown"))
                    val normStatus = CloudInstanceState.normalizeStatus(rawStatus)
                    val mainIp = inst.optString("main_ip", "").ifBlank { null }
                        ?.takeIf { it != "0.0.0.0" }
                    val region = inst.optString("region", "").ifBlank { null }
                    out += CloudInstanceState(
                        id = inst.optString("id", ""),
                        name = inst.optString("label").ifBlank {
                            inst.optString("hostname", "vultr-${inst.optString("id", "?")}")
                        },
                        ip = mainIp,
                        privateIp = inst.optString("internal_ip", "").ifBlank { null },
                        status = normStatus,
                        rawStatus = rawStatus,
                        region = region
                    )
                }
                cursor = root.optJSONObject("meta")?.optJSONObject("links")?.optString("next")?.takeIf { it.isNotBlank() }
                if (cursor == null) break
            }
            out
        }

    override suspend fun startInstance(bearerToken: String, instanceId: String): Boolean =
        postVultrAction(bearerToken, "/v2/instances/$instanceId/start")

    override suspend fun stopInstance(bearerToken: String, instanceId: String): Boolean =
        postVultrAction(bearerToken, "/v2/instances/$instanceId/halt")

    override suspend fun restartInstance(bearerToken: String, instanceId: String): Boolean =
        postVultrAction(bearerToken, "/v2/instances/$instanceId/reboot")

    /** Vultr has no separate hard reset — same reboot endpoint. */
    override suspend fun forceRestartInstance(bearerToken: String, instanceId: String): Boolean =
        postVultrAction(bearerToken, "/v2/instances/$instanceId/reboot")

    private fun doGet(url: String, bearerToken: String): JSONObject {
        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $bearerToken")
            .header("Accept", "application/json")
            .get()
            .build()
        val body = http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                if (resp.code == 401 || resp.code == 403) {
                    throw CloudAuthException(uiText(R.string.err_cloud_vultr_rejected, resp.code))
                }
                throw IllegalStateException(uiText(R.string.err_cloud_vultr_http, resp.code, resp.message))
            }
            readCloudResponseBody(resp.body)
        }
        return JSONObject(body)
    }

    private suspend fun postVultrAction(bearerToken: String, path: String): Boolean =
        withContext(Dispatchers.IO) {
            val body = "{}".toRequestBody("application/json".toMediaTypeOrNull())
            val req = Request.Builder()
                .url("https://api.vultr.com$path")
                .header("Authorization", "Bearer $bearerToken")
                .header("Accept", "application/json")
                .post(body)
                .build()
            http.newCall(req).execute().use { resp ->
                if (resp.code == 401 || resp.code == 403) {
                    throw CloudAuthException(uiText(R.string.err_cloud_vultr_rejected, resp.code))
                }
                resp.code == 204 || resp.isSuccessful
            }
        }
}
