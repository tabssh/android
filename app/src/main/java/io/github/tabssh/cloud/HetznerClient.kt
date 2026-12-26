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
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Wave 5.2 — Hetzner Cloud server inventory.
 *
 * Endpoint: https://api.hetzner.cloud/v1/servers?per_page=200
 * Auth:     Authorization: Bearer <api-token>
 *
 * `public_net.ipv4.ip` is the canonical address; `public_net.ipv6.ip`
 * exists only as a /64 prefix on Hetzner — useless for SSH without
 * picking a specific host inside the prefix — so we skip v6.
 */
class HetznerClient : CloudProvider {

    override val type = CloudProviderType.HETZNER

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
        // Hetzner paginates via meta.pagination.next_page (int, null/0 when done).
        var page: Int? = 1
        while (page != null) {
            val root = doGet("https://api.hetzner.cloud/v1/servers?per_page=200&page=$page", bearerToken)
            val servers = root.optJSONArray("servers") ?: break
            for (i in 0 until servers.length()) {
                val s = servers.optJSONObject(i) ?: continue
                val name = s.optString("name", "hetzner-${s.optInt("id", 0)}")
                // The `datacenter` field was removed from the Server resource; `location` is current.
                val location = s.optJSONObject("location")?.optString("name").orEmpty()
                val ip = publicV4(s)
                if (ip.isNullOrBlank()) {
                    Logger.d("HetznerClient", "Server $name has no public v4 address — skipping")
                    continue
                }
                out += ImportCandidate(
                    profile = ConnectionProfile(
                        id = UUID.randomUUID().toString(),
                        name = name,
                        host = ip,
                        port = 22,
                        username = "root",
                        authType = "password",
                        advancedSettings = cloudAdvancedSettings(
                            "cloud_source" to "hetzner:$accountName",
                            "cloud_region" to location
                        ),
                        createdAt = System.currentTimeMillis()
                    ),
                    sourceLabel = "Hetzner / ${location.ifBlank { "?" }}"
                )
            }
            val next = root.optJSONObject("meta")?.optJSONObject("pagination")?.optInt("next_page", 0) ?: 0
            page = if (next > 0) next else null
        }
        Logger.i("HetznerClient", "Fetched ${out.size} Hetzner servers for account=$accountName")
        out
    }

    override suspend fun fetchLiveInstances(bearerToken: String): List<CloudInstanceState> =
        withContext(Dispatchers.IO) {
            val out = mutableListOf<CloudInstanceState>()
            var page: Int? = 1
            while (page != null) {
                val root = doGet("https://api.hetzner.cloud/v1/servers?per_page=200&page=$page", bearerToken)
                val servers = root.optJSONArray("servers") ?: break
                for (i in 0 until servers.length()) {
                    val s = servers.optJSONObject(i) ?: continue
                    val rawStatus = s.optString("status", "unknown")
                    val normStatus = when (rawStatus) {
                        "running" -> "running"
                        "off" -> "stopped"
                        "starting" -> "starting"
                        "stopping" -> "stopping"
                        else -> "unknown"
                    }
                    val location = s.optJSONObject("location")
                        ?.optString("name")
                    val publicIp = publicV4(s)
                    val privateIp = s.optJSONArray("private_net")
                        ?.optJSONObject(0)?.optString("ip")?.ifBlank { null }
                    out += CloudInstanceState(
                        id = s.optInt("id", 0).toString(),
                        name = s.optString("name", "hetzner-${s.optInt("id", 0)}"),
                        ip = publicIp?.ifBlank { null },
                        privateIp = privateIp,
                        status = normStatus,
                        rawStatus = rawStatus,
                        region = location
                    )
                }
                val next = root.optJSONObject("meta")?.optJSONObject("pagination")?.optInt("next_page", 0) ?: 0
                page = if (next > 0) next else null
            }
            out
        }

    override suspend fun startInstance(bearerToken: String, instanceId: String): Boolean =
        postServerAction(bearerToken, instanceId, "poweron")

    /**
     * `shutdown` sends an ACPI request so the guest OS shuts down cleanly;
     * `poweroff` is the hard cut. Stop is defined as graceful, so use
     * `shutdown` here.
     */
    override suspend fun stopInstance(bearerToken: String, instanceId: String): Boolean =
        postServerAction(bearerToken, instanceId, "shutdown")

    override suspend fun restartInstance(bearerToken: String, instanceId: String): Boolean =
        postServerAction(bearerToken, instanceId, "reboot")

    /** Hetzner reset = hard power cycle, equivalent to force restart. */
    override suspend fun forceRestartInstance(bearerToken: String, instanceId: String): Boolean =
        postServerAction(bearerToken, instanceId, "reset")

    /**
     * Public IPv4 from `public_net.ipv4.ip`, or null when the server has no
     * public address. Hetzner reports "none" as the unspecified address
     * `0.0.0.0` rather than omitting the field, so treat that as absent.
     */
    private fun publicV4(server: JSONObject): String? {
        val ip = server.optJSONObject("public_net")
            ?.optJSONObject("ipv4")?.optString("ip")?.trim()
        return ip?.takeIf { it.isNotEmpty() && it != "0.0.0.0" }
    }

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
                    throw CloudAuthException(uiText(R.string.err_cloud_hetzner_rejected, resp.code))
                }
                throw IllegalStateException(uiText(R.string.err_cloud_hetzner_http, resp.code, resp.message))
            }
            readCloudResponseBody(resp.body)
        }
        return JSONObject(body)
    }

    private suspend fun postServerAction(
        bearerToken: String,
        instanceId: String,
        action: String
    ): Boolean = withContext(Dispatchers.IO) {
        val body = "{}".toRequestBody("application/json".toMediaTypeOrNull())
        val req = Request.Builder()
            .url("https://api.hetzner.cloud/v1/servers/$instanceId/actions/$action")
            .header("Authorization", "Bearer $bearerToken")
            .header("Accept", "application/json")
            .post(body)
            .build()
        http.newCall(req).execute().use { resp ->
            if (resp.code == 401 || resp.code == 403) {
                throw CloudAuthException(uiText(R.string.err_cloud_hetzner_rejected, resp.code))
            }
            resp.code == 201 || resp.isSuccessful
        }
    }
}
