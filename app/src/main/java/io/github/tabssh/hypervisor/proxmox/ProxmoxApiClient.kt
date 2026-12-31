package io.github.tabssh.hypervisor.proxmox
import io.github.tabssh.R
import io.github.tabssh.hypervisor.spice.SpiceConnectionParams
import io.github.tabssh.utils.UiTextResolver
import io.github.tabssh.utils.logging.Logger
import io.github.tabssh.utils.uiText
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.Headers
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import org.json.JSONObject

/*
 * Upper bounds on the hypervisor-supplied SPICE descriptor fields. The
 * hypervisor is a trust boundary (see IDEA.md § Trust boundaries), so
 * nothing unbounded from its JSON is handed to the native SPICE bridge.
 * A PVE cluster CA chain is a few kilobytes; 64 KiB is a generous ceiling.
 */
private const val MAX_SPICE_HOST_LEN = 255
private const val MAX_SPICE_SUBJECT_LEN = 1024
private const val MAX_SPICE_CA_LEN = 65536

/**
 * Proxmox VE API Client
 */
class ProxmoxApiClient(
    private val host: String,
    private val port: Int = 8006,
    private val username: String,
    private val password: String,
    private val realm: String = "pam",
    // Direct client construction validates through the platform CA store;
    // saved profiles may explicitly disable certificate validation.
    private val verifySsl: Boolean = true,
    private val pinnedCertSha256: String? = null,
    /** Legacy compatibility callback; certificate pins are no longer captured. */
    private val onPinCaptured: (() -> Unit)? = null,
    private val authType: String = "password",
    private val uiTextResolver: UiTextResolver
) {

    private val baseUrl = "https://$host:$port/api2/json"
    private val client: OkHttpClient

    // Written by authenticate() on one IO thread and read by every later call
    // on other IO dispatcher threads — publication must be visible across them.
    @Volatile
    private var authTicket: String? = null

    @Volatile
    private var csrfToken: String? = null

    @Volatile
    private var apiTokenAuthorization: String? = null

    // Login name and issue time of the current ticket, kept so it can be renewed silently.
    @Volatile
    private var ticketUser: String? = null

    @Volatile
    private var ticketIssuedAtMs = 0L

    internal enum class SnapshotTaskState {
        RUNNING,
        SUCCEEDED,
        FAILED,
        UNKNOWN
    }

    internal companion object {
        // Proxmox tickets last 2 hours and may be renewed with themselves as the password until then.
        private const val TICKET_RENEW_AFTER_MS = 90L * 60 * 1000

        /** True once a ticket issued [ageMs] ago is old enough to renew before Proxmox expires it. */
        fun ticketNeedsRenewal(ageMs: Long): Boolean = ageMs >= TICKET_RENEW_AFTER_MS

        /** Proxmox accepts either a bare user name plus realm or a complete user id. */
        internal fun fullUserId(username: String, realm: String): String = if ('@' in username) username else "$username@$realm"

        /**
         * Ceiling on any Proxmox API response we buffer. A PVE JSON answer is
         * kilobytes; anything past 8 MiB is a broken or hostile endpoint and
         * must not be allowed to allocate the heap unbounded.
         */
        internal const val MAX_RESPONSE_BYTES = 8L * 1024 * 1024

        /** Longest server-supplied error text reproduced in a user-facing message. */
        internal const val MAX_ERROR_TEXT_LEN = 200

        /** Maximum time to wait for a Proxmox snapshot task to finish. */
        internal const val SNAPSHOT_TASK_TIMEOUT_MS = 5L * 60 * 1000

        private const val SNAPSHOT_TASK_POLL_INTERVAL_MS = 1_000L
        private const val SNAPSHOT_TASK_POLL_CALL_TIMEOUT_MS = 10_000L

        /** Extract a bounded UPID from a Proxmox task-creating response. */
        internal fun taskIdFromResponse(response: JSONObject): String? {
            val taskId = response.optString("data").trim()
            return taskId.takeIf {
                it.startsWith("UPID:") && it.length <= 1024 && it.none { character -> character.isISOControl() }
            }
        }

        /** Interpret the terminal state of a Proxmox task status response. */
        internal fun snapshotTaskState(status: String?, exitStatus: String?): SnapshotTaskState = when (status?.lowercase()) {
            "running" -> SnapshotTaskState.RUNNING
            "stopped" -> if (exitStatus == "OK") SnapshotTaskState.SUCCEEDED else SnapshotTaskState.FAILED
            else -> SnapshotTaskState.UNKNOWN
        }

        /**
         * Percent-encode one path segment. Node and snapshot names are
         * interpolated into the REST path, and a name containing `/`, `?`,
         * `#`, or a space would otherwise silently retarget the request at a
         * different endpoint. `URLEncoder` is form-encoding, so its `+`-for-space
         * is corrected here.
         */
        internal fun encodePathSegment(value: String): String = java.net.URLEncoder.encode(value, "UTF-8").replace("+", "%20")

        /**
         * Reduce server-supplied text to something safe to put in a log line or
         * an error dialog: control characters (including the newlines that would
         * let a hostile body forge extra log records) become spaces, runs of
         * whitespace collapse, and the result is truncated.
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
    }

    /** Legacy compatibility accessor; always null with the current TLS policy. */
    private val capturedPin = io.github.tabssh.crypto.tls.HypervisorTrustManagerFactory.CapturedPin()
    fun getCapturedCertSha256(): String? = capturedPin.sha256

    data class ProxmoxNode(
        val node: String,
        val status: String,
        val cpu: Double,
        val maxcpu: Int,
        val mem: Long,
        val maxmem: Long,
        val uptime: Long
    )

    data class ProxmoxVM(
        val vmid: Int,
        val name: String,
        val node: String,
        val type: String,
        val status: String,
        val cpu: Double,
        val maxcpu: Int,
        val mem: Long,
        val maxmem: Long,
        val uptime: Long,
        // IP address from guest agent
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
            Logger.w("ProxmoxAPI", "cancelAll: ${e.message}")
        }
    }

    suspend fun authenticate(requestSecondFactor: suspend () -> String? = { null }): Boolean = withContext(Dispatchers.IO) {
        try {
            if (authType == "proxmox_api_token") {
                val tokenUser = username.substringBefore('!').let {
                    if ('@' in it) it else "$it@$realm"
                }
                val tokenId = username.substringAfter('!', "")
                if (tokenUser.isBlank() || tokenUser.length > 128 || tokenId.isBlank() || tokenId.length > 128 ||
                    password.isBlank() || password.length > 1024 ||
                    tokenUser.any { it.isISOControl() } || tokenId.any { it.isISOControl() } ||
                    password.any { it.isISOControl() }
                ) {
                    Logger.e("ProxmoxAPI", "API token credentials are incomplete or invalid")
                    return@withContext false
                }
                apiTokenAuthorization = "PVEAPIToken=$tokenUser!$tokenId=$password"
                val authenticated = try {
                    apiGet("/cluster/resources?type=vm")
                    true
                } catch (e: CancellationException) {
                    apiTokenAuthorization = null
                    throw e
                } catch (e: Exception) {
                    apiTokenAuthorization = null
                    Logger.e("ProxmoxAPI", "API token authentication failed", e)
                    false
                }
                if (authenticated) Logger.i("ProxmoxAPI", "API token authentication successful")
                return@withContext authenticated
            }

            val loginName = fullUserId(username, realm)
            ticketUser = loginName
            val firstResponse = postTicket(
                FormBody.Builder().add("username", loginName).add("password", password).build()
            ) ?: return@withContext false
            val firstData = firstResponse.optJSONObject("data") ?: return@withContext false
            if (firstData.optBoolean("NeedTFA")) {
                val challengeTicket = firstData.optString("ticket").takeIf { it.isNotBlank() }
                    ?: return@withContext false
                if (isPasskeyOnlyChallenge(challengeTicket)) throw PasskeyNotSupportedException(uiTextResolver)
                val response = requestSecondFactor() ?: return@withContext false
                val kind = response.substringBefore(':')
                val code = response.substringAfter(':', "")
                if (kind !in setOf("totp", "recovery") || code.isBlank() || code.any { it.isISOControl() }) {
                    return@withContext false
                }
                val secondResponse = postTicket(
                    FormBody.Builder()
                        .add("username", loginName)
                        .add("tfa-challenge", challengeTicket)
                        .add("password", "$kind:$code")
                        .build()
                ) ?: return@withContext false
                setSession(secondResponse.optJSONObject("data") ?: return@withContext false)
            } else {
                setSession(firstData)
            }
            Logger.i("ProxmoxAPI", "Authentication successful")
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: PasskeyNotSupportedException) {
            throw e
        } catch (e: Exception) {
            Logger.e("ProxmoxAPI", "Authentication error", e)
            false
        }
    }

    /**
     * True when the TFA challenge offers WebAuthn but neither TOTP nor a recovery key, so the
     * only way in is a passkey, which a native app cannot use for a third-party hostname.
     */
    internal fun isPasskeyOnlyChallenge(challengeTicket: String): Boolean {
        val text = challengeTicket.lowercase()
        return "webauthn" in text && "totp" !in text && "recovery" !in text
    }

    private fun postTicket(body: RequestBody): JSONObject? {
        val request = Request.Builder().url("$baseUrl/access/ticket").post(body).build()
        return client.newCall(request).execute().use { response ->
            val responseBody = readBounded(response)
            if (response.isSuccessful && responseBody != null) {
                JSONObject(responseBody)
            } else {
                Logger.e("ProxmoxAPI", "Authentication failed: ${response.code}")
                null
            }
        }
    }

    private fun setSession(data: JSONObject) {
        authTicket = data.getString("ticket")
        csrfToken = data.getString("CSRFPreventionToken")
        ticketIssuedAtMs = System.currentTimeMillis()
    }

    /**
     * Renews an ageing login ticket by posting it back as the password, which Proxmox accepts
     * without a second factor until it expires. Silent: a failure leaves the old ticket in place.
     */
    private fun renewTicketIfStale() {
        val user = ticketUser ?: return
        if (apiTokenAuthorization != null || authTicket == null) return
        if (!ticketNeedsRenewal(System.currentTimeMillis() - ticketIssuedAtMs)) return
        synchronized(this) {
            val current = authTicket ?: return
            if (!ticketNeedsRenewal(System.currentTimeMillis() - ticketIssuedAtMs)) return
            try {
                val data = postTicket(
                    FormBody.Builder().add("username", user).add("password", current).build()
                )?.optJSONObject("data")
                if (data != null && !data.optBoolean("NeedTFA")) {
                    setSession(data)
                    Logger.i("ProxmoxAPI", "Login ticket renewed")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w("ProxmoxAPI", "Ticket renewal failed: ${e.javaClass.simpleName}")
            }
        }
    }

    suspend fun getNodes(): List<ProxmoxNode> = withContext(Dispatchers.IO) {
        try {
            val json = apiGet("/nodes")
            val nodes = mutableListOf<ProxmoxNode>()

            val data = json.getJSONArray("data")
            for (i in 0 until data.length()) {
                val node = data.getJSONObject(i)
                nodes.add(
                    ProxmoxNode(
                        node = node.getString("node"),
                        status = node.getString("status"),
                        cpu = node.optDouble("cpu", 0.0),
                        maxcpu = node.optInt("maxcpu", 1),
                        mem = node.optLong("mem", 0),
                        maxmem = node.optLong("maxmem", 1),
                        uptime = node.optLong("uptime", 0)
                    )
                )
            }

            Logger.d("ProxmoxAPI", "Retrieved ${nodes.size} nodes")
            nodes
        } catch (e: CancellationException) {
            throw e
        }
    }

    suspend fun getAllVMs(): List<ProxmoxVM> = withContext(Dispatchers.IO) {
        try {
            val json = apiGet("/cluster/resources?type=vm")
            val vms = mutableListOf<ProxmoxVM>()

            val data = json.getJSONArray("data")
            for (i in 0 until data.length()) {
                val vm = data.getJSONObject(i)
                vms.add(
                    ProxmoxVM(
                        vmid = vm.getInt("vmid"),
                        name = vm.optString("name", "VM-${vm.getInt("vmid")}"),
                        node = vm.getString("node"),
                        type = vm.getString("type"),
                        status = vm.getString("status"),
                        cpu = vm.optDouble("cpu", 0.0),
                        maxcpu = vm.optInt("maxcpu", 1),
                        mem = vm.optLong("mem", 0),
                        maxmem = vm.optLong("maxmem", 1),
                        uptime = vm.optLong("uptime", 0)
                    )
                )
            }

            Logger.d("ProxmoxAPI", "Retrieved ${vms.size} VMs")
            vms
        } catch (e: CancellationException) {
            throw e
        }
    }

    suspend fun startVM(node: String, vmid: Int, type: String = "qemu"): Boolean = withContext(Dispatchers.IO) {
        try {
            val n = encodePathSegment(node)
            val endpoint = if (type == "lxc") "/nodes/$n/lxc/$vmid/status/start" else "/nodes/$n/qemu/$vmid/status/start"
            apiPost(endpoint)
            Logger.i("ProxmoxAPI", "Started VM $vmid")
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e("ProxmoxAPI", "Failed to start VM", e)
            false
        }
    }

    suspend fun stopVM(node: String, vmid: Int, type: String = "qemu"): Boolean = withContext(Dispatchers.IO) {
        try {
            val n = encodePathSegment(node)
            val endpoint = if (type == "lxc") "/nodes/$n/lxc/$vmid/status/stop" else "/nodes/$n/qemu/$vmid/status/stop"
            apiPost(endpoint)
            Logger.i("ProxmoxAPI", "Stopped VM $vmid")
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e("ProxmoxAPI", "Failed to stop VM", e)
            false
        }
    }

    suspend fun shutdownVM(node: String, vmid: Int, type: String = "qemu"): Boolean = withContext(Dispatchers.IO) {
        try {
            val n = encodePathSegment(node)
            val endpoint = if (type == "lxc") "/nodes/$n/lxc/$vmid/status/shutdown" else "/nodes/$n/qemu/$vmid/status/shutdown"
            apiPost(endpoint)
            Logger.i("ProxmoxAPI", "Shutdown VM $vmid")
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e("ProxmoxAPI", "Failed to shutdown VM", e)
            false
        }
    }

    /**
     * Get VM IP address from QEMU guest agent
     */
    suspend fun getVMIPAddress(node: String, vmid: Int, type: String = "qemu"): String? = withContext(Dispatchers.IO) {
        try {
            if (type == "lxc") {
                // For LXC containers, get IP from config
                val json = apiGet("/nodes/${encodePathSegment(node)}/lxc/$vmid/interfaces")
                val data = json.optJSONArray("data")
                if (data != null && data.length() > 0) {
                    for (i in 0 until data.length()) {
                        val iface = data.getJSONObject(i)
                        val inet = iface.optString("inet").takeIf { it.isNotEmpty() }
                        if (inet != null && !inet.startsWith("127.")) {
                            // Remove CIDR notation
                            return@withContext inet.split("/")[0]
                        }
                    }
                }
            } else {
                // For QEMU VMs, use guest agent
                try {
                    val json = apiGet("/nodes/${encodePathSegment(node)}/qemu/$vmid/agent/network-get-interfaces")
                    val result = json.optJSONObject("data")?.optJSONObject("result")
                    val interfaces = result?.optJSONArray("result")

                    if (interfaces != null) {
                        for (i in 0 until interfaces.length()) {
                            val iface = interfaces.getJSONObject(i)
                            val ipAddresses = iface.optJSONArray("ip-addresses")
                            if (ipAddresses != null) {
                                for (j in 0 until ipAddresses.length()) {
                                    val ipObj = ipAddresses.getJSONObject(j)
                                    val ipType = ipObj.optString("ip-address-type")
                                    val ip = ipObj.optString("ip-address")
                                    if (ipType == "ipv4" && !ip.startsWith("127.")) {
                                        return@withContext ip
                                    }
                                }
                            }
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Logger.d("ProxmoxAPI", "Guest agent not available for VM $vmid: ${e.message}")
                }
            }
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.d("ProxmoxAPI", "Failed to get IP for VM $vmid", e)
            null
        }
    }

    suspend fun rebootVM(node: String, vmid: Int, type: String = "qemu"): Boolean = withContext(Dispatchers.IO) {
        try {
            val n = encodePathSegment(node)
            val endpoint = if (type == "lxc") "/nodes/$n/lxc/$vmid/status/reboot" else "/nodes/$n/qemu/$vmid/status/reboot"
            apiPost(endpoint)
            Logger.i("ProxmoxAPI", "Rebooted VM $vmid")
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e("ProxmoxAPI", "Failed to reboot VM", e)
            false
        }
    }

    /**
     * Hard reset a VM (immediate power cycle, like pressing reset button)
     * Unlike reboot, this does not wait for graceful shutdown.
     */
    suspend fun resetVM(node: String, vmid: Int, type: String = "qemu"): Boolean = withContext(Dispatchers.IO) {
        // PVE has no /nodes/{node}/lxc/{vmid}/status/reset endpoint — reset is qemu-only.
        if (type == "lxc") {
            Logger.e("ProxmoxAPI", "Reset is not supported for LXC container $vmid — use stop/start instead")
            return@withContext false
        }
        try {
            val n = encodePathSegment(node)
            apiPost("/nodes/$n/qemu/$vmid/status/reset")
            Logger.i("ProxmoxAPI", "Reset VM $vmid (hard reset)")
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e("ProxmoxAPI", "Failed to reset VM", e)
            false
        }
    }

    data class ProxmoxSnapshot(
        val name: String,
        // Epoch seconds; absent (null) while a snapshot is still being created
        val snaptime: Long?,
        val description: String?
    )

    /**
     * List snapshots for a VM or container.
     * The synthetic "current" entry (live state, no snaptime) is skipped.
     */
    suspend fun listSnapshots(node: String, vmid: Int, type: String = "qemu"): List<ProxmoxSnapshot> = withContext(Dispatchers.IO) {
        try {
            val n = encodePathSegment(node)
            val endpoint = if (type == "lxc") "/nodes/$n/lxc/$vmid/snapshot" else "/nodes/$n/qemu/$vmid/snapshot"
            val json = apiGet(endpoint)
            val snapshots = mutableListOf<ProxmoxSnapshot>()

            val data = json.getJSONArray("data")
            for (i in 0 until data.length()) {
                val snap = data.getJSONObject(i)
                val name = snap.getString("name")
                val snaptime = if (snap.has("snaptime")) snap.getLong("snaptime") else null
                // Proxmox always appends a synthetic "current" entry for the live state — not a real snapshot
                if (name == "current" && snaptime == null) continue
                snapshots.add(
                    ProxmoxSnapshot(
                        name = name,
                        snaptime = snaptime,
                        description = snap.optString("description").takeIf { it.isNotBlank() }
                    )
                )
            }

            Logger.d("ProxmoxAPI", "Retrieved ${snapshots.size} snapshots for VM $vmid")
            snapshots
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e("ProxmoxAPI", "Failed to list snapshots", e)
            throw e
        }
    }

    /** Create a snapshot and wait until Proxmox reports its UPID task succeeded. */
    suspend fun createSnapshot(node: String, vmid: Int, type: String = "qemu", name: String): Boolean = withContext(Dispatchers.IO) {
        try {
            val n = encodePathSegment(node)
            val endpoint = if (type == "lxc") "/nodes/$n/lxc/$vmid/snapshot" else "/nodes/$n/qemu/$vmid/snapshot"
            val taskId = apiPost(endpoint, mapOf("snapname" to name)).let(::requireSnapshotTaskId)
            waitForSnapshotTask(n, taskId)
            Logger.i("ProxmoxAPI", "Created snapshot '$name' for VM $vmid")
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e("ProxmoxAPI", "Failed to create snapshot", e)
            false
        }
    }

    /** Roll back a VM to a snapshot and wait until Proxmox reports success. */
    suspend fun rollbackSnapshot(node: String, vmid: Int, type: String = "qemu", name: String): Boolean = withContext(Dispatchers.IO) {
        try {
            val n = encodePathSegment(node)
            val s = encodePathSegment(name)
            val endpoint = if (type == "lxc") "/nodes/$n/lxc/$vmid/snapshot/$s/rollback" else "/nodes/$n/qemu/$vmid/snapshot/$s/rollback"
            val taskId = apiPost(endpoint).let(::requireSnapshotTaskId)
            waitForSnapshotTask(n, taskId)
            Logger.i("ProxmoxAPI", "Rolled back VM $vmid to snapshot '$name'")
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e("ProxmoxAPI", "Failed to rollback snapshot", e)
            false
        }
    }

    /** Delete a snapshot and wait until Proxmox reports its UPID task succeeded. */
    suspend fun deleteSnapshot(node: String, vmid: Int, type: String = "qemu", name: String): Boolean = withContext(Dispatchers.IO) {
        try {
            val n = encodePathSegment(node)
            val s = encodePathSegment(name)
            val endpoint = if (type == "lxc") "/nodes/$n/lxc/$vmid/snapshot/$s" else "/nodes/$n/qemu/$vmid/snapshot/$s"
            val taskId = apiDelete(endpoint).let(::requireSnapshotTaskId)
            waitForSnapshotTask(n, taskId)
            Logger.i("ProxmoxAPI", "Deleted snapshot '$name' for VM $vmid")
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e("ProxmoxAPI", "Failed to delete snapshot", e)
            false
        }
    }

    /**
     * Terminal proxy result containing ticket and WebSocket URL
     */
    data class TermProxyResult(
        // PVEAuthCookie value (used for the HTTP-upgrade Cookie header).
        val authCookie: String,
        // Per-session termproxy ticket (the value of the `vncticket` query
        // param AND the password half of the WS first-frame auth handshake).
        val termproxyTicket: String,
        // Full Proxmox userid (`user@realm`) — username half of the WS auth
        // handshake. Termproxy expects `<userid>:<termproxyTicket>\n` as the
        // first frame after WS open or it closes the connection within ~10s.
        val userid: String,
        val port: Int,
        val websocketUrl: String
    ) {
        /**
         * Redacted rendering. Every string field here is a live credential:
         * [authCookie] is the PVE session ticket, [termproxyTicket] is the
         * console password, and [websocketUrl] carries the same ticket as a
         * query parameter. The generated data-class `toString()` printed all
         * three into any log line, crash report or debugger dump that touched
         * the object.
         */
        override fun toString(): String = "TermProxyResult(authCookie=${if (authCookie.isEmpty()) "<none>" else "xxxxx"}, " +
            "termproxyTicket=${if (termproxyTicket.isEmpty()) "<none>" else "xxxxx"}, " +
            "userid=$userid, port=$port, " +
            "websocketUrl=${Logger.urlForLogging(websocketUrl)})"
    }

    /**
     * Get terminal proxy for VM console access.
     * This provides serial console access that works even without VM network.
     *
     * @param node Proxmox node name
     * @param vmid VM ID
     * @param type VM type: "qemu" or "lxc"
     * @return TermProxyResult with ticket and WebSocket URL
     * @throws Exception on API failure (message contains Proxmox error detail)
     */
    suspend fun getTermProxy(node: String, vmid: Int, type: String = "qemu"): TermProxyResult = withContext(Dispatchers.IO) {
        try {
            // Use termproxy for serial console (text-based, mobile-friendly)
            val n = encodePathSegment(node)
            val endpoint = if (type == "lxc") {
                "/nodes/$n/lxc/$vmid/termproxy"
            } else {
                "/nodes/$n/qemu/$vmid/termproxy"
            }

            val json = apiPost(endpoint)
            val data = json.optJSONObject("data")

            if (data != null) {
                val ticket = data.getString("ticket")
                val termProxyPort = data.getInt("port")

                // Build WebSocket URL for terminal proxy
                // Format: wss://host:apiPort/api2/json/nodes/{node}/{type}/{vmid}/vncwebsocket?port={termProxyPort}&vncticket={ticket}
                val encodedTicket = java.net.URLEncoder.encode(ticket, "UTF-8")
                val wsEndpoint = if (type == "lxc") {
                    "/nodes/$n/lxc/$vmid/vncwebsocket"
                } else {
                    "/nodes/$n/qemu/$vmid/vncwebsocket"
                }
                // Use this.port (hypervisor API port, usually 8006) for base URL
                val websocketUrl = "wss://$host:${this@ProxmoxApiClient.port}/api2/json$wsEndpoint?port=$termProxyPort&vncticket=$encodedTicket"

                Logger.i("ProxmoxAPI", "Got termproxy ticket for VM $vmid on port $termProxyPort")

                TermProxyResult(
                    authCookie = authTicket ?: "",
                    termproxyTicket = ticket,
                    userid = fullUserId(username, realm),
                    port = termProxyPort,
                    websocketUrl = websocketUrl
                )
            } else {
                // Proxmox returns {"data":null} when the VM has no serial device
                // configured (termproxy requires a serial interface). Extract the
                // actual error text from whichever field Proxmox used. The errors
                // field is typically a JSONObject keyed by endpoint; pull the first
                // value so downstream callers can do a simple string match.
                // The extracted text reaches the console UI, so it is sanitised
                // (bounded, control characters stripped) like every other
                // hypervisor-supplied error string.
                val errMsg = sanitizeServerText(
                    json.optString("errors", "").takeIf { it.isNotBlank() }
                        ?: json.optJSONObject("errors")?.let { errObj ->
                            val key = errObj.keys().takeIf { it.hasNext() }?.next()
                            key?.let { errObj.optString(it, "").takeIf { v -> v.isNotBlank() } }
                                ?: errObj.toString().takeIf { it.isNotBlank() }
                        }
                        ?: json.optString("message", "").takeIf { it.isNotBlank() }
                ).takeIf { it.isNotBlank() }
                    // Null data with no error text still means no serial device —
                    // use a message that triggers the friendly hint downstream.
                    ?: uiTextResolver.uiText(R.string.err_hv_termproxy_no_serial)
                throw IOException(errMsg)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e("ProxmoxAPI", "Failed to get termproxy", e)
            throw e
        }
    }

    /**
     * Get VNC proxy for VM console access (alternative to termproxy).
     * VNC provides graphical console but is less mobile-friendly.
     *
     * @param node Proxmox node name
     * @param vmid VM ID
     * @param type VM type: "qemu" or "lxc"
     * @return TermProxyResult with ticket and WebSocket URL, or null on failure
     */
    suspend fun getVNCProxy(node: String, vmid: Int, type: String = "qemu"): TermProxyResult? = withContext(Dispatchers.IO) {
        try {
            val n = encodePathSegment(node)
            val endpoint = if (type == "lxc") {
                "/nodes/$n/lxc/$vmid/vncproxy"
            } else {
                "/nodes/$n/qemu/$vmid/vncproxy"
            }

            // websocket=1 tells Proxmox to configure its internal VNC proxy for
            // WebSocket transport; without it the port is opened for raw TCP only.
            val json = apiPost(endpoint, mapOf("websocket" to "1"))
            val data = json.optJSONObject("data")

            if (data != null) {
                val ticket = data.getString("ticket")
                val vncPort = data.getInt("port")

                val encodedTicket = java.net.URLEncoder.encode(ticket, "UTF-8")
                val wsEndpoint = if (type == "lxc") {
                    "/nodes/$n/lxc/$vmid/vncwebsocket"
                } else {
                    "/nodes/$n/qemu/$vmid/vncwebsocket"
                }
                // Use the API port (this.port, e.g. 8006) for the WebSocket outer connection,
                // not the VNC port from the response (which is an internal Proxmox port)
                val websocketUrl = "wss://$host:${this@ProxmoxApiClient.port}/api2/json$wsEndpoint?port=$vncPort&vncticket=$encodedTicket"

                Logger.i("ProxmoxAPI", "Got vncproxy ticket for VM $vmid on port $vncPort")

                TermProxyResult(
                    authCookie = authTicket ?: "",
                    termproxyTicket = ticket,
                    userid = fullUserId(username, realm),
                    port = vncPort,
                    websocketUrl = websocketUrl
                )
            } else {
                Logger.e("ProxmoxAPI", "No data in vncproxy response")
                null
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Do NOT collapse to null here. Swallowing the exception made a 403
            // (no VM.Console permission), a 501 (no VNC device), a TLS failure
            // and a socket timeout all indistinguishable from "server returned
            // no data", so the console strategy chain could not tell the user
            // what actually went wrong. null is now reserved for a 200 response
            // with an empty `data` object.
            Logger.e("ProxmoxAPI", "Failed to get vncproxy", e)
            throw e
        }
    }

    /**
     * Result of a `/nodes/{node}/qemu/{vmid}/spiceproxy` call.
     *
     * Proxmox returns the same JSON that its web UI hands to `remote-viewer`
     * (the `.vv` config, minus the INI serialisation). We hold on to every
     * field that the SPICE client needs to open a session, plus the metadata
     * that surfaces in the console UI title bar.
     *
     * The [caCert] byte array is the PEM-encoded PVE cluster CA cert that
     * signed the SPICE server's TLS cert. Proxmox escapes the newlines as
     * the literal two-character sequence `\n` — we un-escape before storing
     * so the JNI layer can feed the bytes straight into `g_tls_certificate_new`.
     *
     * @property host SPICE endpoint hostname (Proxmox proxy host).
     * @property port Plain-text SPICE port; may be 0 when Proxmox only
     *   exposes TLS. Never both zero — that combination is rejected upstream.
     * @property tlsPort TLS SPICE port; may be 0 when TLS is disabled.
     * @property password Per-session SPICE ticket.
     * @property caCert PEM bytes of the CA cert to verify [host] against,
     *   or null when Proxmox did not return a `ca` field (extremely rare —
     *   `spiceproxy` always issues one for standard clusters).
     * @property hostSubject Expected cert subject line; feed straight to
     *   libspice's `host-subject` property.
     * @property title Human-readable session title (`title` field from the
     *   API — usually `"VM <vmid> - <name>"`).
     * @property proxy HTTP proxy URL for the SPICE session (the `proxy` field
     *   from the API, e.g. `http://pve-host:3128`). [host] is a `pvespiceproxy:...`
     *   token, not a resolvable name: the client must reach it by an HTTP CONNECT
     *   through this proxy, so it is passed on to libspice's `proxy` property.
     */
    data class SPICEProxyResult(
        val host: String,
        val port: Int,
        val tlsPort: Int,
        val password: String,
        val caCert: ByteArray?,
        val hostSubject: String?,
        val title: String?,
        val proxy: String?
    ) {
        /**
         * Convert to [SpiceConnectionParams] ready for [io.github.tabssh
         * .hypervisor.spice.SpiceClient]. TLS remains encrypted, but the
         * descriptor CA is not used as a durable server identity because
         * infrastructure certificates can rotate independently.
         */
        fun toConnectionParams(): SpiceConnectionParams = SpiceConnectionParams(
            host = host,
            port = port,
            tlsPort = tlsPort,
            password = password,
            caCert = caCert,
            hostSubject = hostSubject,
            tlsVerify = false,
            proxy = proxy
        )

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is SPICEProxyResult) return false
            return host == other.host && port == other.port &&
                tlsPort == other.tlsPort && password == other.password &&
                (
                    caCert?.contentEquals(other.caCert) == true ||
                        (caCert == null && other.caCert == null)
                    ) &&
                hostSubject == other.hostSubject &&
                title == other.title && proxy == other.proxy
        }

        /**
         * Redacted rendering. The compiler-generated data-class `toString`
         * would print the per-session SPICE ticket verbatim, and this object
         * is passed through error paths that log their arguments.
         */
        override fun toString(): String = "SPICEProxyResult(host=$host, port=$port, tlsPort=$tlsPort, " +
            "password=${if (password.isEmpty()) "<none>" else "xxxxx"}, " +
            "caCert=${caCert?.let { "${it.size} bytes" } ?: "null"}, " +
            "hostSubject=$hostSubject, title=$title, proxy=$proxy)"

        override fun hashCode(): Int {
            var r = host.hashCode()
            r = 31 * r + port
            r = 31 * r + tlsPort
            r = 31 * r + password.hashCode()
            r = 31 * r + (caCert?.contentHashCode() ?: 0)
            r = 31 * r + (hostSubject?.hashCode() ?: 0)
            r = 31 * r + (title?.hashCode() ?: 0)
            r = 31 * r + (proxy?.hashCode() ?: 0)
            return r
        }
    }

    /**
     * Fetch a SPICE proxy ticket for a QEMU guest.
     *
     * Only qemu type is supported — Proxmox does not offer SPICE for LXC.
     * The Proxmox web UI passes the client's `Host:` header as the `proxy`
     * form parameter so the returned `.vv` config points remote-viewer at
     * the same address the user browsed to. We do the same: pass this API
     * client's [host] value, which is the address the user configured for
     * this hypervisor connection.
     *
     * Returns null only for a 200 response whose `data` object is missing,
     * empty, or not a usable SPICE descriptor (VM configured without a SPICE
     * display, out-of-range ports, oversized fields). Transport, auth and
     * permission failures propagate as exceptions — same contract as
     * [getVNCProxy], so the console strategy chain can tell the user what
     * actually went wrong instead of seeing every failure as "no SPICE".
     *
     * Every field below is hypervisor-supplied and therefore untrusted: the
     * ports are range-checked and the CA PEM and host-subject are size-bounded
     * before anything reaches the JNI layer.
     */
    suspend fun getSPICEProxy(node: String, vmid: Int): SPICEProxyResult? = withContext(Dispatchers.IO) {
        try {
            val json = apiPost(
                "/nodes/${encodePathSegment(node)}/qemu/$vmid/spiceproxy",
                mapOf("proxy" to host)
            )
            val data = json.optJSONObject("data")
            if (data == null) {
                Logger.e("ProxmoxAPI", "No data in spiceproxy response — VM $vmid likely not configured for SPICE")
                return@withContext null
            }
            val respHost = data.optString("host")
                .takeIf { it.isNotBlank() && it.length <= MAX_SPICE_HOST_LEN } ?: run {
                Logger.e("ProxmoxAPI", "spiceproxy response missing or oversized host")
                return@withContext null
            }
            val plainPort = data.optString("port").toIntOrNull() ?: 0
            val tlsPort = data.optString("tls-port").toIntOrNull() ?: 0
            if (plainPort !in 0..65535 || tlsPort !in 0..65535) {
                Logger.e(
                    "ProxmoxAPI",
                    "spiceproxy response has out-of-range ports (plain=$plainPort, tls=$tlsPort)"
                )
                return@withContext null
            }
            if (plainPort == 0 && tlsPort == 0) {
                Logger.e("ProxmoxAPI", "spiceproxy response has neither port nor tls-port")
                return@withContext null
            }
            val password = data.optString("password").takeIf { it.isNotBlank() } ?: run {
                Logger.e("ProxmoxAPI", "spiceproxy response missing password/ticket")
                return@withContext null
            }
            /*
             * Proxmox emits the CA PEM with literal backslash-n between
             * lines rather than real newlines — it embeds the value in a
             * .vv INI file for remote-viewer where a real newline would
             * terminate the key. Un-escape before handing to libspice so
             * the PEM decoder can find the BEGIN/END lines.
             */
            val caRaw = data.optString("ca")
            if (caRaw.length > MAX_SPICE_CA_LEN) {
                Logger.e("ProxmoxAPI", "spiceproxy CA cert is ${caRaw.length} chars — refusing")
                return@withContext null
            }
            val caPem = caRaw.takeIf { it.isNotBlank() }?.replace("\\n", "\n")
            val caCert = caPem?.toByteArray(Charsets.US_ASCII)
            val hostSubject = data.optString("host-subject")
                .takeIf { it.isNotBlank() && it.length <= MAX_SPICE_SUBJECT_LEN }
            val title = data.optString("title").takeIf { it.isNotBlank() }
            val proxy = data.optString("proxy").takeIf { it.isNotBlank() }
            Logger.i(
                "ProxmoxAPI",
                "Got spiceproxy ticket for VM $vmid (host=$respHost, plain=$plainPort, tls=$tlsPort)"
            )
            SPICEProxyResult(
                host = respHost,
                port = plainPort,
                tlsPort = tlsPort,
                password = password,
                caCert = caCert,
                hostSubject = hostSubject,
                title = title,
                proxy = proxy
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Same reasoning as getVNCProxy: a 403 (no VM.Console permission),
            // a TLS failure and a socket timeout must not all look like
            // "this VM has no SPICE display" to the strategy chain.
            Logger.e("ProxmoxAPI", "Failed to get spiceproxy", e)
            throw e
        }
    }

    /**
     * Read at most [MAX_RESPONSE_BYTES] of a response body. `string()` buffers
     * whatever the peer sends before we ever inspect it, so a hostile or broken
     * PVE endpoint could exhaust the heap with one reply.
     */
    private fun readBounded(response: Response): String? = response.body?.source()?.let { source ->
        source.request(MAX_RESPONSE_BYTES + 1L)
        if (source.buffer.size > MAX_RESPONSE_BYTES) {
            Logger.w("ProxmoxAPI", "Response exceeded $MAX_RESPONSE_BYTES bytes — rejecting")
            throw IOException(uiTextResolver.uiText(R.string.err_hv_pve_too_large))
        }
        source.readByteString().utf8()
    }

    private fun requireSnapshotTaskId(response: JSONObject): String = taskIdFromResponse(response)
        ?: throw IOException(uiTextResolver.uiText(R.string.err_hv_pve_task_id))

    /** Poll a Proxmox UPID until it succeeds, fails, or reaches the deadline. */
    private suspend fun waitForSnapshotTask(node: String, taskId: String) {
        val startedAtMs = System.nanoTime() / 1_000_000L
        val endpoint = "/nodes/$node/tasks/${encodePathSegment(taskId)}/status"
        while (true) {
            val elapsedMs = System.nanoTime() / 1_000_000L - startedAtMs
            val remainingMs = SNAPSHOT_TASK_TIMEOUT_MS - elapsedMs
            if (remainingMs <= 0) {
                throw java.net.SocketTimeoutException(
                    uiTextResolver.uiText(R.string.err_hv_pve_task_timeout, SNAPSHOT_TASK_TIMEOUT_MS / 60_000L)
                )
            }

            val task = apiGet(
                endpoint,
                callTimeoutMs = minOf(SNAPSHOT_TASK_POLL_CALL_TIMEOUT_MS, remainingMs)
            ).optJSONObject("data") ?: throw IOException(uiTextResolver.uiText(R.string.err_hv_pve_task_status))
            val status = task.optString("status").takeIf { it.isNotBlank() }
            val exitStatus = task.optString("exitstatus").takeIf { it.isNotBlank() }
            when (snapshotTaskState(status, exitStatus)) {
                SnapshotTaskState.SUCCEEDED -> return

                SnapshotTaskState.RUNNING -> delay(minOf(SNAPSHOT_TASK_POLL_INTERVAL_MS, remainingMs))

                SnapshotTaskState.FAILED -> {
                    val detail = sanitizeServerText(exitStatus).ifBlank { "unknown status" }
                    throw IOException(uiTextResolver.uiText(R.string.err_hv_pve_task_failed, detail))
                }

                SnapshotTaskState.UNKNOWN -> throw IOException(uiTextResolver.uiText(R.string.err_hv_pve_task_status))
            }
        }
    }

    private fun apiGet(endpoint: String, callTimeoutMs: Long? = null): JSONObject {
        val builder = Request.Builder().url("$baseUrl$endpoint")
        addAuth(builder)
        val request = builder.get().build()

        val call = client.newCall(request)
        callTimeoutMs?.let { call.timeout().timeout(it, java.util.concurrent.TimeUnit.MILLISECONDS) }
        return call.execute().use { response ->
            val responseBody = readBounded(response)
            if (response.isSuccessful && responseBody != null) {
                JSONObject(responseBody)
            } else {
                throw IOException(uiTextResolver.uiText(R.string.err_hv_api_failed, response.code))
            }
        }
    }

    /** True when this client authenticates with an API token rather than a login ticket. */
    val usesApiToken: Boolean get() = authType == "proxmox_api_token"

    /**
     * Headers for a console WebSocket upgrade: the API token header for token auth, otherwise the
     * ticket cookie. A token has no ticket, so an empty cookie would be rejected with 401.
     */
    fun consoleAuthHeaders(): Map<String, String> {
        renewTicketIfStale()
        val tokenAuthorization = apiTokenAuthorization
        return if (tokenAuthorization != null) {
            mapOf("Authorization" to tokenAuthorization)
        } else {
            mapOf("Cookie" to "PVEAuthCookie=${authTicket ?: ""}")
        }
    }

    private fun addAuth(builder: Request.Builder) {
        renewTicketIfStale()
        val tokenAuthorization = apiTokenAuthorization
        if (tokenAuthorization != null) {
            builder.addHeader("Authorization", tokenAuthorization)
        } else {
            builder.addHeader("Cookie", "PVEAuthCookie=$authTicket")
        }
    }

    private fun apiDelete(endpoint: String): JSONObject {
        val builder = Request.Builder().url("$baseUrl$endpoint")
        addAuth(builder)
        if (apiTokenAuthorization == null) builder.addHeader("CSRFPreventionToken", csrfToken ?: "")
        val request = builder.delete().build()

        return client.newCall(request).execute().use { response ->
            val responseBody = readBounded(response)
            if (response.isSuccessful && responseBody != null) {
                JSONObject(responseBody)
            } else {
                val errorDetail = proxmoxErrorDetail(responseBody)
                throw IOException(if (errorDetail.isBlank()) uiTextResolver.uiText(R.string.err_hv_api_failed, response.code) else errorDetail)
            }
        }
    }

    /**
     * Extract Proxmox's own error text from a failed response body so callers
     * surface the reason (e.g. "snapshot name too long") rather than a status code.
     * `errors` may be a flat string or a JSONObject keyed by endpoint
     * (e.g. `{"vmid":"serial interface not defined"}`); both forms are unwrapped.
     *
     * The result is shown to the user and written to the log, so it is passed
     * through [sanitizeServerText] — the body is hypervisor-controlled and may
     * be an unbounded HTML error page or carry embedded newlines.
     */
    private fun proxmoxErrorDetail(responseBody: String?): String = sanitizeServerText(
        try {
            val body = JSONObject(responseBody ?: "{}")
            body.optString("errors", "").takeIf { it.isNotBlank() }
                ?: body.optJSONObject("errors")?.let { errObj ->
                    val key = errObj.keys().takeIf { it.hasNext() }?.next()
                    key?.let { errObj.optString(it, "").takeIf { v -> v.isNotBlank() } }
                        ?: errObj.toString().takeIf { it.isNotBlank() }
                }
                ?: responseBody
        } catch (e: Exception) {
            Logger.w("ProxmoxApiClient", "proxmoxErrorDetail failed: ${e.javaClass.simpleName}: ${e.message}")
            responseBody
        }
    )

    private fun apiPost(endpoint: String, formParams: Map<String, String> = emptyMap()): JSONObject {
        // Proxmox API expects application/x-www-form-urlencoded, not JSON
        val formBody = FormBody.Builder().apply {
            formParams.forEach { (k, v) -> add(k, v) }
        }.build()

        val builder = Request.Builder().url("$baseUrl$endpoint")
        addAuth(builder)
        if (apiTokenAuthorization == null) builder.addHeader("CSRFPreventionToken", csrfToken ?: "")
        val request = builder.post(formBody).build()

        return client.newCall(request).execute().use { response ->
            val responseBody = readBounded(response)
            if (response.isSuccessful && responseBody != null) {
                JSONObject(responseBody)
            } else {
                val errorDetail = proxmoxErrorDetail(responseBody)
                throw IOException(if (errorDetail.isBlank()) uiTextResolver.uiText(R.string.err_hv_api_failed, response.code) else errorDetail)
            }
        }
    }
}

/** Thrown by [ProxmoxApiClient.authenticate] when the account's only second factor is a passkey. */
class PasskeyNotSupportedException(uiTextResolver: UiTextResolver) : Exception(uiTextResolver.uiText(R.string.err_hv_pve_passkey))
