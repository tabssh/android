package io.github.tabssh.protocols.tor

import android.content.Context
import io.github.tabssh.utils.logging.Logger
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import java.util.IdentityHashMap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Owns the lifecycle of the single bundled tor process.
 *
 * A NetworkRoute with `built_in_tor = true` acquires a usage lease at connect
 * time; the returned loopback SOCKS port is then used exactly like any other
 * SOCKS5 proxy. The process is shared across all Tor-routed connections and
 * kept running while one or more active route users hold a lease.
 */
class TorManager private constructor(private val appContext: Context) {

    private val lock = Any()
    private val activeUsers = Collections.newSetFromMap(IdentityHashMap<Any, Boolean>())

    @Volatile
    private var session: TorNativeClient.Session? = null

    @Volatile
    private var socksPort: Int = 0

    private val _status = MutableStateFlow<TorStatus>(TorStatus.Stopped)

    /** Live tor state — process spawned vs. actually bootstrapped/usable. */
    val status: StateFlow<TorStatus> = _status.asStateFlow()

    /** True when a bundled tor binary exists for this device's ABI. */
    fun isAvailable(): Boolean = TorNativeClient.isAvailable(appContext)

    /**
     * Ensure tor is running and bootstrapped, returning its loopback SOCKS
     * port. Idempotent: a healthy existing process is reused.
     *
     * @throws IllegalStateException if the tor binary is not bundled or the
     *         process fails to bootstrap within [BOOTSTRAP_TIMEOUT_MS].
     */
    fun ensureStarted(): Int {
        synchronized(lock) {
            val existing = session
            if (existing != null && existing.isAlive() && socksPort > 0) {
                _status.value = TorStatus.Connected
                return socksPort
            }
            _status.value = TorStatus.Starting
            var started: TorNativeClient.Session? = null
            try {
                // Clean up a dead session before restarting.
                existing?.close()
                session = null
                socksPort = 0

                val port = findFreeLoopbackPort()
                val dataDir = File(appContext.filesDir, TOR_DATA_DIR)
                started = TorNativeClient.spawn(appContext, port, dataDir, { percent ->
                    _status.value = TorStatus.Bootstrapping(percent)
                })
                var bootstrapped = started.awaitBootstrap(BOOTSTRAP_TIMEOUT_MS)
                if (!bootstrapped && !started.isAlive()) {
                    // Tor died right away: a battery tuning option this build does not accept is the
                    // likely cause, so try once more with only the essential options.
                    Logger.w(TAG, "tor exited during start (${started.recentLog().lines().lastOrNull().orEmpty()}); retrying without tuning")
                    started.close()
                    started = TorNativeClient.spawn(appContext, port, dataDir, { percent ->
                        _status.value = TorStatus.Bootstrapping(percent)
                    }, tuned = false)
                    bootstrapped = started.awaitBootstrap(BOOTSTRAP_TIMEOUT_MS)
                }
                if (!bootstrapped) {
                    Logger.w(TAG, "Tor did not bootstrap (alive=${started.isAlive()}); last output:\n${started.recentLog()}")
                    val reason = if (started.isAlive()) {
                        "Tor did not finish bootstrapping within ${BOOTSTRAP_TIMEOUT_MS / 1000}s" +
                            started.recentLog().lines().lastOrNull { it.isNotBlank() }?.let { " (last tor output: $it)" }.orEmpty()
                    } else {
                        "Tor exited during start: " + started.recentLog().lines().lastOrNull { it.isNotBlank() }.orEmpty()
                    }
                    throw IllegalStateException(reason)
                }
                session = started
                socksPort = port
                _status.value = TorStatus.Connected
                Logger.i(TAG, "Tor bootstrapped; loopback SOCKS on 127.0.0.1:$port")
                return port
            } catch (e: Exception) {
                try {
                    started?.close()
                } catch (swallowed: Exception) {
                    io.github.tabssh.utils.logging.Logger.d("TorManager", "Ignored ${swallowed.javaClass.simpleName}: ${swallowed.message}", swallowed)
                }
                session = null
                socksPort = 0
                Logger.e(TAG, "Tor startup failed", e)
                val reason = appContext.getString(io.github.tabssh.R.string.error_mapper_generic)
                _status.value = TorStatus.Failed(reason)
                if (e is IllegalStateException && e.message == reason) throw e
                throw IllegalStateException(reason, e)
            }
        }
    }

    // Tor is kept for a grace period after the last user leaves, so short sessions one after another
    // reuse one process instead of paying a cold start (and its battery cost) every time.
    private val stopScheduler = java.util.concurrent.Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "tor-idle-stop").apply { isDaemon = true }
    }

    private var pendingStop: java.util.concurrent.ScheduledFuture<*>? = null

    /** Start Tor and hold it until this owner releases its usage lease. */
    fun acquireUsage(owner: Any): Int = synchronized(lock) {
        pendingStop?.cancel(false)
        pendingStop = null
        val port = ensureStarted()
        activeUsers.add(owner)
        port
    }

    /** Release one route user's lease; Tor stops after [IDLE_GRACE_MS] with no user. */
    fun releaseUsage(owner: Any) {
        synchronized(lock) {
            activeUsers.remove(owner)
            if (activeUsers.isEmpty()) {
                pendingStop?.cancel(false)
                pendingStop = stopScheduler.schedule({
                    synchronized(lock) {
                        if (activeUsers.isEmpty()) {
                            Logger.i(TAG, "No Tor user for ${IDLE_GRACE_MS / 1000}s; stopping tor")
                            stopLocked()
                        }
                    }
                }, IDLE_GRACE_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
            }
        }
    }

    /** Bootstrap Tor and verify its SOCKS5 listener; stop a temporary check process. */
    fun checkStatus() {
        synchronized(lock) {
            check(isAvailable()) { "Bundled Tor is not available for this device" }
            val temporary = activeUsers.isEmpty()
            try {
                val port = ensureStarted()
                Socket().use { socket ->
                    socket.connect(InetSocketAddress("127.0.0.1", port), SOCKS_CHECK_TIMEOUT_MS)
                    socket.soTimeout = SOCKS_CHECK_TIMEOUT_MS
                    socket.getOutputStream().write(byteArrayOf(5, 1, 0))
                    socket.getOutputStream().flush()
                    val response = ByteArray(2)
                    var offset = 0
                    while (offset < response.size) {
                        val read = socket.getInputStream().read(response, offset, response.size - offset)
                        check(read > 0) { "Tor SOCKS listener closed during status check" }
                        offset += read
                    }
                    check(response[0] == 5.toByte() && response[1] == 0.toByte()) {
                        "Tor SOCKS listener returned an invalid response"
                    }
                }
                if (temporary) stopLocked()
            } catch (e: Exception) {
                if (temporary) stopLocked()
                Logger.e(TAG, "Tor status check failed", e)
                val reason = appContext.getString(io.github.tabssh.R.string.error_mapper_generic)
                _status.value = TorStatus.Failed(reason)
                throw IllegalStateException(reason, e)
            }
        }
    }

    /** Stop the tor process if running. Safe to call when already stopped. */
    fun stop() {
        synchronized(lock) {
            pendingStop?.cancel(false)
            pendingStop = null
            activeUsers.clear()
            stopLocked()
        }
    }

    private fun stopLocked() {
        session?.close()
        session = null
        socksPort = 0
        _status.value = TorStatus.Stopped
    }

    fun isRunning(): Boolean = session?.isAlive() == true

    /**
     * Bind an ephemeral port on the loopback interface, then release it, so tor
     * can claim it. The brief race window is acceptable: the port is on
     * 127.0.0.1 and reclaimed microseconds later by our own child.
     */
    private fun findFreeLoopbackPort(): Int = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }

    companion object {
        private const val TAG = "TorManager"
        private const val TOR_DATA_DIR = "tor"
        private const val BOOTSTRAP_TIMEOUT_MS = 90_000L

        /** How long tor stays up after its last user leaves. */
        private const val IDLE_GRACE_MS = 5 * 60 * 1000L
        private const val SOCKS_CHECK_TIMEOUT_MS = 5_000

        @Volatile
        private var instance: TorManager? = null

        fun getInstance(context: Context): TorManager = instance ?: synchronized(this) {
            instance ?: TorManager(context.applicationContext).also { instance = it }
        }
    }
}
