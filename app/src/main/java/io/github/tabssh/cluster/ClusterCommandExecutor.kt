package io.github.tabssh.cluster

import io.github.tabssh.R
import io.github.tabssh.TabSSHApplication
import io.github.tabssh.ssh.connection.SSHConnection
import io.github.tabssh.storage.database.entities.ConnectionProfile
import io.github.tabssh.utils.Format
import io.github.tabssh.utils.TerminalText
import io.github.tabssh.utils.localized
import io.github.tabssh.utils.logging.Logger
import io.github.tabssh.utils.recordConnection
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit

/**
 * Execute commands on multiple servers simultaneously
 */
class ClusterCommandExecutor(private val app: TabSSHApplication) {

    data class ExecutionResult(
        val profile: ConnectionProfile,
        val success: Boolean,
        val output: String,
        val error: String? = null,
        val executionTimeMs: Long,
        /** True for a host that is still running; [output] is what it has printed so far. */
        val running: Boolean = false
    )

    data class ExecutionProgress(
        val total: Int,
        val completed: Int,
        val inProgress: Int,
        val succeeded: Int,
        val failed: Int,
        val results: List<ExecutionResult> = emptyList()
    )

    private val _live = MutableStateFlow<Map<String, String>>(emptyMap())

    /** What each still-running host has printed so far, by connection id. */
    val live: StateFlow<Map<String, String>> = _live.asStateFlow()

    private val _progress = MutableStateFlow(ExecutionProgress(0, 0, 0, 0, 0))
    val progress: StateFlow<ExecutionProgress> = _progress.asStateFlow()

    /**
     * Tracks the currently-running fan-out so [cancelAll] can interrupt the
     * coroutineScope mid-flight (e.g. the user taps the Cancel button while
     * SSH connects are still being established). Previously this field was
     * declared but never assigned, so `cancelAll()` was a silent no-op and
     * the UI's Cancel button did nothing.
     *
     * `@Volatile` because the assignment in [executeOnCluster] happens on
     * an IO worker but the cancel call comes from the UI thread.
     */
    @Volatile
    private var executionJob: Job? = null

    suspend fun executeOnCluster(
        connections: List<ConnectionProfile>,
        command: String,
        timeoutMs: Long = 60000L,
        maxConcurrent: Int = 10
    ): List<ExecutionResult> = withContext(Dispatchers.IO) {
        
        // Log the program name + shape only — full command lines can carry
        // secrets passed as arguments.
        Logger.i("ClusterCommand", "Executing on ${connections.size} servers: ${Logger.commandForLogging(command)}")
        
        val results = mutableListOf<ExecutionResult>()
        
        _live.value = emptyMap()
        _progress.value = ExecutionProgress(
            total = connections.size,
            completed = 0,
            inProgress = 0,
            succeeded = 0,
            failed = 0
        )

        // Wave 4.e — Live streaming: emit a fresh ExecutionProgress as soon as
        // each host finishes, not when the whole maxConcurrent batch does.
        // Concurrency is still bounded by maxConcurrent via a Semaphore so we
        // don't fan out 10000 hosts at once on a phone.
        val sem = Semaphore(maxConcurrent.coerceAtLeast(1))
        val mutex = Mutex()

        try {
            coroutineScope {
                // Publish the parent Job so cancelAll() can interrupt the
                // whole fan-out, not just observe it as a no-op.
                executionJob = coroutineContext[Job]
                val deferreds = connections.map { profile ->
                    async {
                        sem.withPermit {
                            val r = executeOnSingleServer(profile, command, timeoutMs)
                            mutex.withLock {
                                results.add(r)
                                val succeeded = results.count { it.success }
                                val failed = results.count { !it.success }
                                _progress.value = ExecutionProgress(
                                    total = connections.size,
                                    completed = results.size,
                                    inProgress = connections.size - results.size,
                                    succeeded = succeeded,
                                    failed = failed,
                                    results = results.toList()
                                )
                            }
                        }
                    }
                }
                deferreds.awaitAll()
            }
        } finally {
            executionJob = null
        }

        Logger.i("ClusterCommand", "Complete: ${results.count { it.success }}/${connections.size} succeeded")

        results
    }

    private suspend fun executeOnSingleServer(
        selected: ConnectionProfile,
        command: String,
        timeoutMs: Long
    ): ExecutionResult {
        val startTime = System.currentTimeMillis()
        // The picker holds the profile as it was when the list was built. Reload it so the route, jump host,
        // identity and other settings saved since then apply, exactly as for a normal connect.
        val profile = try {
            app.database.connectionDao().getConnectionById(selected.id) ?: selected
        } catch (e: Exception) {
            Logger.w("ClusterCommand", "Could not reload ${selected.name}: ${e.message}")
            selected
        }
        
        // Hoist connection + scope so the finally{} block guarantees teardown
        // even if connect()/executeCommand() throws (network error, auth, timeout).
        // Previously a throw from connect() leaked the JSch Session and the
        // SupervisorJob scope until process death.
        var connection: SSHConnection? = null
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        return try {
            run {
                val c = SSHConnection(profile, scope, app)
                connection = c
                // Inherit the app-wide host-key callbacks (set on
                // SSHSessionManager by TabSSHApplication). Without them
                // JSch rejects any host whose fingerprint isn't already
                // pinned in host_keys, which made cluster commands fail
                // for any not-yet-trusted server in the list. Now the
                // standard "host key changed" / "first time seeing this
                // host" dialog fires inline and the user can accept on
                // the spot — same UX as a normal connect.
                c.hostKeyChangedCallback = app.sshSessionManager.hostKeyChangedCallback
                c.newHostKeyCallback = app.sshSessionManager.newHostKeyCallback
                // Connecting has its own budget. The command is limited only by silence (timeoutMs),
                // so a long command that keeps printing is never cut off while it is working.
                val connected = withTimeout(CONNECT_BUDGET_MS) { c.connect() }
                if (!connected) {
                    throw IllegalStateException(c.errorMessage.value ?: app.localized(R.string.cluster_error_connect))
                }
                app.recordConnection(profile.id)
                // Kept raw: a redraw or escape sequence can be split across two chunks
                val raw = StringBuilder()
                val result = c.executeInTerminal(command, timeoutMs) { chunk ->
                    raw.append(chunk)
                    if (raw.length > MAX_LIVE_CHARS) raw.delete(0, raw.length - MAX_LIVE_CHARS)
                    _live.update { current -> current + (profile.id to TerminalText.plain(raw.toString())) }
                }

                val executionTime = System.currentTimeMillis() - startTime

                ExecutionResult(
                    profile = profile,
                    success = result.exitStatus == 0,
                    output = result.output,
                    error = if (result.exitStatus == 0) {
                        null
                    } else {
                        app.localized(R.string.cluster_error_exit_status, result.exitStatus)
                    },
                    executionTimeMs = executionTime
                )
            }
        } catch (e: io.github.tabssh.ssh.connection.CommandPasswordPromptException) {
            ExecutionResult(
                profile = profile,
                success = false,
                output = e.partialOutput,
                error = app.localized(R.string.cluster_error_password_prompt),
                executionTimeMs = System.currentTimeMillis() - startTime
            )
        } catch (e: io.github.tabssh.ssh.connection.CommandIdleTimeoutException) {
            ExecutionResult(
                profile = profile,
                success = false,
                output = e.partialOutput,
                error = app.localized(R.string.cluster_error_no_output, Format.duration(app.localized(), timeoutMs)),
                executionTimeMs = System.currentTimeMillis() - startTime
            )
        } catch (e: TimeoutCancellationException) {
            ExecutionResult(
                profile = profile,
                success = false,
                output = "",
                error = app.localized(
                    R.string.cluster_error_connect_timeout,
                    Format.duration(app.localized(), CONNECT_BUDGET_MS)
                ),
                executionTimeMs = System.currentTimeMillis() - startTime
            )
        } catch (e: CancellationException) {
            // Structured cancellation (cancelAll()) must propagate. Swallowing it
            // here let the coroutine complete normally, so awaitAll() never
            // fast-aborted and cancelAll() had no effect. TimeoutCancellation is
            // a CancellationException too, so it stays caught above this.
            throw e
        } catch (e: Exception) {
            val executionTime = System.currentTimeMillis() - startTime
            Logger.e("ClusterCommand", "Failed on ${profile.name}", e)
            
            ExecutionResult(
                profile = profile,
                success = false,
                output = "",
                error = e.message ?: app.localized(R.string.ssh_err_msg_unexpected),
                executionTimeMs = executionTime
            )
        } finally {
            // NonCancellable: guarantee JSch teardown even when the outer
            // coroutine is cancelled (e.g. cancelAll() fires mid-connect).
            _live.update { it - profile.id }
            withContext(NonCancellable) {
                try {
                    connection?.disconnect()
                } catch (e: Exception) {
                    Logger.w("ClusterCommand", "Disconnect after error failed: ${e.message}")
                }
            }
            scope.cancel()
        }
    }

    private companion object {
        /** Live output kept per host; the end of a long stream is what matters. */
        const val MAX_LIVE_CHARS = 20_000

        /** Time allowed to open the SSH session; the command itself is limited by silence, not by this. */
        const val CONNECT_BUDGET_MS = 45_000L
    }

    fun cancelAll() {
        executionJob?.cancel()
        Logger.i("ClusterCommand", "All executions cancelled")
    }
}
