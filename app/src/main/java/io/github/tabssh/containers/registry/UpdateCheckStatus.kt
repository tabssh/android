package io.github.tabssh.containers.registry

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * What the last update-check cycle actually did per host, so the Updates page can say so instead
 * of showing an old pending list as if it had just been confirmed. In memory only: it describes
 * this process's most recent cycle.
 */
object UpdateCheckStatus {

    enum class Outcome {
        /** Containers were listed and checked against their registries. */
        CHECKED,

        /** No usable SSH session to the host — its list is the last known state, not confirmed. */
        NO_CONNECTION,

        /** Connected, but the container list could not be read. */
        LIST_FAILED,

        /** The device has no validated internet connection, so nothing was checked. */
        NO_NETWORK,

        /** The host took longer than the per-host limit, so its check was stopped. */
        TIMED_OUT
    }

    /** A running cycle: when it began, how many hosts it covers, how many are done, and what each other host is doing. */
    data class Progress(
        val startedAt: Long,
        val total: Int,
        val finished: Int,
        val active: Map<Long, String>
    )

    data class HostResult(
        val outcome: Outcome,
        val checkedAt: Long,
        /** Containers whose registry or inspect check failed this cycle. */
        val failedChecks: Int = 0,
        val firstFailure: String? = null,
        /** Pending updates removed because the host could not be checked, so they could not be confirmed. */
        val removedUpdates: Int = 0
    )

    private val _results = MutableStateFlow<Map<Long, HostResult>>(emptyMap())
    val results: StateFlow<Map<Long, HostResult>> = _results.asStateFlow()

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()

    private val _progress = MutableStateFlow<Progress?>(null)

    /** Live progress of the running cycle, or null when no cycle is running. */
    val progress: StateFlow<Progress?> = _progress.asStateFlow()

    @Volatile
    private var cancelAction: (() -> Unit)? = null

    fun setRunning(value: Boolean) {
        _running.value = value
        if (!value) {
            _progress.value = null
            cancelAction = null
        }
    }

    /** Starts progress tracking for a cycle over [total] hosts. */
    fun begin(total: Int) {
        _progress.value = Progress(System.currentTimeMillis(), total, 0, emptyMap())
    }

    /** Records what [hostId] is doing right now (for example "connecting" or "checking nginx (2/7)"). */
    fun activity(hostId: Long, text: String) {
        _progress.value = _progress.value?.let { it.copy(active = it.active + (hostId to text)) }
    }

    /** Marks [hostId] as finished, whatever its outcome. */
    fun hostFinished(hostId: Long) {
        _progress.value = _progress.value?.let { it.copy(finished = it.finished + 1, active = it.active - hostId) }
    }

    /** Registers what stops the running cycle; cleared when the cycle ends. */
    fun onCancel(action: (() -> Unit)?) {
        cancelAction = action
    }

    /** Stops the running cycle, if any. Returns false when nothing was running. */
    fun requestCancel(): Boolean {
        val action = cancelAction ?: return false
        action()
        return true
    }

    fun record(hostId: Long, result: HostResult) {
        _results.value = _results.value + (hostId to result)
    }
}
