package io.github.tabssh.background

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.PowerManager
import androidx.work.*
import io.github.tabssh.R
import io.github.tabssh.TabSSHApplication
import io.github.tabssh.containers.ContainerSessionManager
import io.github.tabssh.containers.registry.HostUpdateScanner
import io.github.tabssh.containers.registry.RegistryClient
import io.github.tabssh.containers.registry.StackPruner
import io.github.tabssh.containers.registry.UpdateApplier
import io.github.tabssh.containers.registry.UpdateCheckStatus
import io.github.tabssh.containers.registry.UpdateChecker
import io.github.tabssh.containers.transport.ContainerResult
import io.github.tabssh.containers.transport.ContainerTransport
import io.github.tabssh.containers.transport.SshExecRunner
import io.github.tabssh.containers.transport.TransportCapabilityDetector
import io.github.tabssh.crypto.storage.RegistryCredentialStore
import io.github.tabssh.storage.database.entities.ContainerAutoUpdatePolicy
import io.github.tabssh.storage.database.entities.ContainerHost
import io.github.tabssh.utils.NotificationHelper
import io.github.tabssh.utils.logging.Logger
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Periodic app-driven container image update checker.
 *
 * The worker wakes hourly; each container host is only checked when its own
 * resolved interval has elapsed ([UpdateCheckGate]). Settings come from three
 * tiers, most specific wins ([UpdateSettingsResolver]): global preferences,
 * per-host overrides on [ContainerHost], and per-image / per-compose-stack
 * overrides on [ContainerAutoUpdatePolicy]. Containers without an override row
 * are checked under the inherited settings; the worker creates the row it needs
 * to track their pending-update state.
 *
 * ## Connections
 *
 * A host is reached through the UI's cached session, an already-live SSH
 * connection, or — for hosts linked to a saved connection — a monitoring
 * connection the worker dials itself and closes afterwards. Hosts it cannot
 * reach (custom endpoint or cloud-linked hosts with no live session) are
 * skipped and retried on a later wake. Registry HTTPS calls are direct.
 *
 * ## Outcomes
 *
 * - New pending update → one [NotificationHelper.notifyContainerUpdatesAvailable] per cycle
 *   covering every host (removed again once nothing is pending), plus the DB badge state.
 * - Resolved auto-apply on → [UpdateApplier] updates it unattended and the cycle's results
 *   are posted as one [NotificationHelper.notifyContainerUpdatesApplied]. Compose
 *   containers are updated through compose as a whole project, never with
 *   `docker run`; standalone containers never through compose.
 *
 * ## Gating
 *
 * Network required (no battery-not-low constraint — it can defer checks for
 * days), a validated-internet gate and the battery-saver opt-in pref.
 */
class ContainerUpdateCheckWorker(
    private val appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    companion object {
        private const val TAG = "ContainerUpdateCheckWorker"

        /** Unique work name used with [ExistingPeriodicWorkPolicy.UPDATE]. */
        const val WORK_NAME = "container_update_check"

        /**
         * Unique work name this worker used in the development build. Still referenced so the
         * startup sweep can cancel the orphaned periodic registration before the new one is
         * enqueued — see TabSSHApplication.cancelLegacyDockerUpdateWork().
         */
        const val LEGACY_WORK_NAME = "docker_update_check"

        /** Default check cadence (twice daily) — registry digests move slowly; 12 h is plenty. */
        const val INTERVAL_HOURS = 12L

        /** Hard cap on hosts checked concurrently per cycle — never unbounded fan-out. */
        private const val MAX_CONCURRENT_HOSTS = 2

        /** How long to wait for a background SSH connect (an unknown host key can never be accepted here). */
        private const val CONNECT_TIMEOUT_MS = 45_000L

        /** Longest one host may take, from connecting to its last container, before its check is stopped. */
        const val HOST_LIMIT_MS = 8 * 60_000L

        /** How often the worker wakes; each host's own interval decides whether it is actually checked. */
        private const val WAKE_INTERVAL_HOURS = 1L

        /**
         * Enqueue the periodic worker. Safe to call multiple times —
         * [ExistingPeriodicWorkPolicy.UPDATE] swaps in the current definition without
         * resetting the schedule.
         */
        fun schedule(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            val request = PeriodicWorkRequestBuilder<ContainerUpdateCheckWorker>(
                WAKE_INTERVAL_HOURS,
                TimeUnit.HOURS
            )
                .setConstraints(constraints)
                .setBackoffCriteria(
                    BackoffPolicy.EXPONENTIAL,
                    WorkRequest.MIN_BACKOFF_MILLIS,
                    TimeUnit.MILLISECONDS
                )
                .build()

            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.UPDATE,
                request
            )
            Logger.d(TAG, "Periodic container update check scheduled (wakes every $WAKE_INTERVAL_HOURS h, network required)")
        }

        /**
         * Hosts grouped by the SSH connection they are read through. Hosts of one group are checked one after another,
         * so one host finishing never closes the connection another is still using.
         */
        internal fun groupByConnection(hosts: List<ContainerHost>): List<List<ContainerHost>> = hosts.groupBy { it.linkedConnectionId ?: it.ephemeralProfileId() }.values.toList()

        /**
         * Whether a connection this worker dialled may be closed: not once a terminal took it over (no longer
         * monitoring-only) or a container screen's session runs over it.
         */
        internal fun mayCloseOwnedConnection(monitoringOnly: Boolean, usedBySession: Boolean): Boolean = monitoringOnly && !usedBySession

        /** Input key: run every host now, ignoring each host's interval (the Check all now button). */
        private const val KEY_FORCE = "force"

        /** Unique name of the one-shot manual run. */
        private const val CHECK_NOW_WORK_NAME = "container_update_check_now"

        /** Run one full check cycle right away, regardless of each host's interval. */
        fun checkNow(context: Context) {
            val request = OneTimeWorkRequestBuilder<ContainerUpdateCheckWorker>()
                .setConstraints(
                    Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
                )
                .setInputData(workDataOf(KEY_FORCE to true))
                .build()
            WorkManager.getInstance(context)
                .enqueueUniqueWork(CHECK_NOW_WORK_NAME, ExistingWorkPolicy.KEEP, request)
        }

        /** Stop the check that is running now (manual or scheduled) without cancelling the periodic schedule. */
        fun cancelRunningCheck(): Boolean = UpdateCheckStatus.requestCancel()

        /** Cancel the periodic worker (master toggle switched off). */
        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)
            Logger.d(TAG, "Periodic container update check cancelled")
        }
    }

    /**
     * True only when the active network passed Android's own internet
     * validation probe — same rationale as [HostAvailabilityWorker].
     */
    private fun isInternetAvailable(): Boolean {
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    override suspend fun doWork(): Result {
        // No container hosts means nothing to check: not an error, no notification, and no need to
        // probe the network or battery state.
        val force = inputData.getBoolean(KEY_FORCE, false)
        val app = applicationContext.applicationContext as TabSSHApplication
        val hosts = app.database.containerHostDao().getAllList()
        if (hosts.isEmpty()) {
            Logger.d(TAG, "Skipping run: no container hosts")
            return Result.success()
        }

        // Gate 0: validated internet — registry HTTPS calls need a real route.
        if (!isInternetAvailable()) {
            Logger.d(TAG, "Skipping run: no validated internet connection")
            val at = System.currentTimeMillis()
            val dao = app.database.containerAutoUpdatePolicyDao()
            hosts.forEach {
                // A check the user asked for that cannot reach anything confirms nothing, so the pending
                // updates are removed and reported. A scheduled run offline leaves the list alone: it
                // checked nothing, and wiping it each night would re-alert on the next good check.
                val removed = if (force) HostUpdateScanner.discardAllUnconfirmed(dao, it.name, it.id) else 0
                UpdateCheckStatus.record(
                    it.id,
                    UpdateCheckStatus.HostResult(UpdateCheckStatus.Outcome.NO_NETWORK, at, removedUpdates = removed)
                )
            }
            return Result.success()
        }
        UpdateCheckStatus.setRunning(true)
        try {
            return coroutineScope {
                val cycle = async { runCycle(app, force, hosts) }
                UpdateCheckStatus.onCancel { cycle.cancel() }
                try {
                    cycle.await()
                } catch (e: CancellationException) {
                    // The user's Cancel stops only the cycle; when the worker itself was stopped, propagate.
                    if (!currentCoroutineContext().isActive) throw e
                    Logger.i(TAG, "Container update check cancelled by the user")
                    Result.success()
                }
            }
        } finally {
            UpdateCheckStatus.setRunning(false)
        }
    }

    private suspend fun runCycle(app: TabSSHApplication, force: Boolean, hosts: List<ContainerHost>): Result {
        val preferencesManager = app.preferencesManager

        // Gate 1: battery saver mode (same opt-in pref as monitoring).
        val pm = appContext.getSystemService(Context.POWER_SERVICE) as PowerManager
        // Battery Saver is the system power-save mode, not the per-app battery optimization
        // exemption; a manual "Check now" is the user asking explicitly, so it always runs.
        if (!force && pm.isPowerSaveMode && !preferencesManager.isMonitoringRunInBatterySaverEnabled()) {
            Logger.i(
                TAG,
                "Skipping scheduled run: system Battery Saver is on and monitoring in Battery Saver is off " +
                    "(a manual check still runs)"
            )
            return Result.success()
        }

        val db = app.database
        val global = HostUpdateScanner.GlobalSettings(
            enabled = preferencesManager.isContainerUpdateCheckEnabled(),
            autoApply = preferencesManager.isContainerAutoApplyEnabled(),
            intervalHours = preferencesManager.getContainerUpdateIntervalHours().toLong()
        )
        val allPolicies = db.containerAutoUpdatePolicyDao().getAllList().groupBy { it.containerHostId }

        val checker = UpdateChecker(
            app.uiTextResolver,
            db.containerAutoUpdatePolicyDao(),
            db.registryCredentialDao(),
            RegistryClient(app.uiTextResolver)
        ) { credentialId -> RegistryCredentialStore.retrieve(appContext, credentialId) }
        val applier = UpdateApplier(app.uiTextResolver, db.containerAutoUpdatePolicyDao())

        // Bounded fan-out: at most MAX_CONCURRENT_HOSTS hosts in flight at
        // once; each host is gated by its resolved enable/interval settings.
        val hostSemaphore = Semaphore(MAX_CONCURRENT_HOSTS)
        val now = System.currentTimeMillis()
        val outcome = CycleOutcome()
        val due = hosts.filter { host ->
            val hostPolicies = allPolicies[host.id].orEmpty()
            // A host is worth a pass when checks are on for it, or when one of its
            // images/stacks switches them back on over a host/global "off".
            val hostEnabled = host.updateEnabledOverride ?: global.enabled
            // A manual check also visits a disabled host that still lists pending updates, so
            // those entries are confirmed against the host (or dropped) instead of lingering.
            val hasPending = hostPolicies.any { it.pendingUpdateDigest != null }
            when {
                !hostEnabled && hostPolicies.none { it.enabledOverride == true } && !(force && hasPending) -> false

                !force && !UpdateCheckGate.isHostDue(
                    true,
                    host.lastUpdateCheck,
                    host.updateCheckIntervalHours,
                    global.intervalHours,
                    now
                ) -> {
                    Logger.d(TAG, "Host ${host.name} not due — skipping")
                    false
                }

                else -> true
            }
        }
        UpdateCheckStatus.begin(due.size)
        coroutineScope {
            for (group in groupByConnection(due)) {
                launch {
                    hostSemaphore.withPermit {
                        for (host in group) {
                            val hostPolicies = allPolicies[host.id].orEmpty()
                            try {
                                val checked = withTimeoutOrNull(HOST_LIMIT_MS) {
                                    checkHost(app, host, hostPolicies, global, checker, applier, outcome)
                                }
                                if (checked == null) {
                                    Logger.w(TAG, "Host ${host.name} exceeded ${HOST_LIMIT_MS / 60_000} minutes; check stopped")
                                    UpdateCheckStatus.record(
                                        host.id,
                                        UpdateCheckStatus.HostResult(UpdateCheckStatus.Outcome.TIMED_OUT, System.currentTimeMillis())
                                    )
                                }
                                // Only a completed pass advances the per-host clock —
                                // a skipped host retries on the next hourly run.
                                if (checked == true) {
                                    db.containerHostDao().updateLastUpdateCheck(host.id, System.currentTimeMillis())
                                }
                            } finally {
                                UpdateCheckStatus.hostFinished(host.id)
                            }
                        }
                    }
                }
            }
        }

        postCycleNotifications(db.containerAutoUpdatePolicyDao().getPendingList(), outcome)
        Logger.d(TAG, "Container update check complete")
        return Result.success()
    }

    /** What one check cycle did, gathered across concurrently checked hosts. */
    private class CycleOutcome {
        @Volatile var foundNew = false
        val updated = java.util.concurrent.atomic.AtomicInteger()
        val failed = java.util.concurrent.atomic.AtomicInteger()
        val firstFailure = java.util.concurrent.atomic.AtomicReference<String?>(null)
    }

    /**
     * One alert for everything pending across all hosts (only when the cycle found something new,
     * so a known update never re-alerts), none when nothing is pending, and one summary for the
     * unattended updates the cycle ran.
     */
    private fun postCycleNotifications(
        pending: List<ContainerAutoUpdatePolicy>,
        outcome: CycleOutcome
    ) {
        if (pending.isEmpty()) {
            NotificationHelper.cancelContainerUpdatesAvailable(appContext)
        } else if (outcome.foundNew) {
            NotificationHelper.notifyContainerUpdatesAvailable(
                appContext,
                pending.size,
                pending.map { it.containerHostId }.toSet().size
            )
        }
        NotificationHelper.notifyContainerUpdatesApplied(
            appContext,
            outcome.updated.get(),
            outcome.failed.get(),
            outcome.firstFailure.get()
        )
    }

    /**
     * Get a transport for [host]: the UI's cached session, then an already-live SSH
     * connection, then (saved-connection hosts only) a connection this worker dials
     * itself. [onOwnedConnection] receives the profile id of a connection the worker
     * opened so the caller can close it afterwards; null means skip this host.
     */
    private suspend fun acquireTransport(
        app: TabSSHApplication,
        host: ContainerHost,
        onOwnedConnection: (String) -> Unit,
        onOwnedTransport: (ContainerTransport) -> Unit
    ): ContainerTransport? {
        app.containerSessionManager.cached(host.id)?.let { return it.transport }

        val sessionKey = host.linkedConnectionId
            ?: host.takeIf { it.usesCustomEndpoint() }?.ephemeralProfileId()
            ?: run {
                Logger.w(TAG, "Host ${host.name} has no linked SSH connection — skipping")
                return null
            }
        var connection = app.sshSessionManager.getConnection(sessionKey)?.takeIf { it.isConnected() }
        if (connection == null && host.linkedConnectionId != null && !host.linksCloudInstance()) {
            val profile = app.database.connectionDao().getConnectionById(host.linkedConnectionId)
            if (profile != null) {
                connection = withTimeoutOrNull(CONNECT_TIMEOUT_MS) {
                    app.sshSessionManager.connectForMonitoring(profile)
                }
                if (connection != null) onOwnedConnection(profile.id)
            }
        }
        if (connection == null) {
            Logger.w(TAG, "No SSH session available for ${host.name} — its pending updates could not be confirmed this cycle")
            return null
        }
        val runner = SshExecRunner { connection.jschSession() }
        val detector = TransportCapabilityDetector(app.uiTextResolver, app.database.containerHostDao())
        return when (val detected = detector.detect(host, runner)) {
            is ContainerResult.Success -> detected.value.transport.also(onOwnedTransport)

            else -> {
                Logger.w(TAG, "Transport detection failed for ${host.name} — skipping")
                null
            }
        }
    }

    /**
     * Check every container on [host] whose resolved settings enable checks, then notify
     * and (where resolved auto-apply is on) update. Returns true when a pass ran (advances
     * the per-host clock); false when the host was skipped this cycle.
     */
    private suspend fun checkHost(
        app: TabSSHApplication,
        host: ContainerHost,
        hostPolicies: List<ContainerAutoUpdatePolicy>,
        global: HostUpdateScanner.GlobalSettings,
        checker: UpdateChecker,
        applier: UpdateApplier,
        outcome: CycleOutcome
    ): Boolean {
        var ownedConnectionId: String? = null
        var ownTransport: ContainerTransport? = null
        UpdateCheckStatus.activity(host.id, appContext.getString(R.string.container_updates_status_host_connecting, host.name))
        val transport = acquireTransport(
            app,
            host,
            { ownedConnectionId = it },
            { ownTransport = it }
        )
        if (transport == null) {
            // Unreachable: the host's pending updates cannot be confirmed, so they are removed and
            // the outcome says so, instead of leaving a stale list that looks current.
            val removed = HostUpdateScanner.discardAllUnconfirmed(
                app.database.containerAutoUpdatePolicyDao(),
                host.name,
                host.id
            )
            UpdateCheckStatus.record(
                host.id,
                UpdateCheckStatus.HostResult(
                    UpdateCheckStatus.Outcome.NO_CONNECTION,
                    System.currentTimeMillis(),
                    removedUpdates = removed
                )
            )
            return false
        }

        try {
            val failures = mutableListOf<String>()
            val found = HostUpdateScanner(
                app.uiTextResolver,
                app.database.containerAutoUpdatePolicyDao(),
                checker,
                StackPruner(app, app.database)
            )
                .scan(host, hostPolicies, global, transport, failures) { progress ->
                    UpdateCheckStatus.activity(
                        host.id,
                        when (progress) {
                            HostUpdateScanner.Progress.Listing ->
                                appContext.getString(R.string.container_updates_status_host_listing, host.name)

                            is HostUpdateScanner.Progress.Registry ->
                                appContext.getString(
                                    R.string.container_updates_status_host_checking,
                                    host.name,
                                    progress.done,
                                    progress.total
                                )
                        }
                    )
                }
            if (found == null) {
                val removed = HostUpdateScanner.discardAllUnconfirmed(
                    app.database.containerAutoUpdatePolicyDao(),
                    host.name,
                    host.id
                )
                UpdateCheckStatus.record(
                    host.id,
                    UpdateCheckStatus.HostResult(
                        UpdateCheckStatus.Outcome.LIST_FAILED,
                        System.currentTimeMillis(),
                        removedUpdates = removed
                    )
                )
                return false
            }
            UpdateCheckStatus.record(
                host.id,
                UpdateCheckStatus.HostResult(
                    UpdateCheckStatus.Outcome.CHECKED,
                    System.currentTimeMillis(),
                    failures.size,
                    failures.firstOrNull()
                )
            )
            collectAndApply(host, found, applier, transport, outcome)
        } finally {
            // Only close what this worker opened — never the UI's session.
            try {
                ownTransport?.close()
            } catch (e: Exception) {
                Logger.w(TAG, "transport close failed for ${host.name}: ${e.message}")
            }
            ownedConnectionId?.let { id ->
                val monitoringOnly = app.sshSessionManager.getConnection(id)?.isMonitoringOnly == true
                if (mayCloseOwnedConnection(monitoringOnly, app.containerSessionManager.usesProfile(id))) {
                    app.sshSessionManager.closeConnection(id)
                }
            }
        }
        return true
    }

    /**
     * Record new pending updates for the cycle's single alert, then apply: a standalone container
     * on its own, a compose project as one unit — and only when every updated container in it
     * resolves to auto-apply, since compose recreates the whole project.
     */
    private suspend fun collectAndApply(
        host: ContainerHost,
        found: List<HostUpdateScanner.FoundUpdate>,
        applier: UpdateApplier,
        transport: ContainerTransport,
        outcome: CycleOutcome
    ) {
        val units = found.groupBy { it.project ?: "container:${it.policy.containerNameOrStackName}" }
        for ((_, members) in units) {
            val first = members.first()
            val label = first.project ?: first.policy.containerNameOrStackName
            // Dedup: the stored pending digest is the one already alerted on.
            if (members.any { it.policy.pendingUpdateDigest != it.result.registryDigest }) {
                outcome.foundNew = true
            }
            if (members.all { it.autoApply }) {
                // An update is never cut off halfway: a cancelled check waits for the one in flight.
                withContext(NonCancellable) {
                    applyUnattended(host, first.policy, label, applier, transport, outcome)
                }
            }
        }
    }

    /** Run the unattended update for one unit and add its result to the cycle's tally. */
    private suspend fun applyUnattended(
        host: ContainerHost,
        policy: ContainerAutoUpdatePolicy,
        label: String,
        applier: UpdateApplier,
        transport: ContainerTransport,
        outcome: CycleOutcome
    ) {
        Logger.i(TAG, "Auto-updating $label on ${host.name}")
        var failure: UpdateApplier.ApplyEvent.Failed? = null
        var completed = false
        try {
            applier.apply(policy.id, transport).collect { event ->
                when (event) {
                    is UpdateApplier.ApplyEvent.Completed -> completed = true
                    is UpdateApplier.ApplyEvent.Failed -> failure = event
                    else -> Unit
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(TAG, "Unattended update threw for policy ${policy.id}", e)
        }
        if (completed) {
            outcome.updated.incrementAndGet()
        } else {
            outcome.failed.incrementAndGet()
            val f = failure
            val detail = f?.let {
                "$label on ${host.name}: ${it.message} (at ${it.step}${if (it.rolledBack) ", rolled back" else ""})"
            } ?: "$label on ${host.name}: update failed"
            outcome.firstFailure.compareAndSet(null, detail)
        }
    }
}
