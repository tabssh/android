package io.github.tabssh.containers.registry

import io.github.tabssh.R
import io.github.tabssh.containers.runconfig.RecreateContainer
import io.github.tabssh.containers.runconfig.RecreateContainer.RecreateStep
import io.github.tabssh.containers.runconfig.RunConfigException
import io.github.tabssh.containers.transport.ContainerAction
import io.github.tabssh.containers.transport.ContainerResult
import io.github.tabssh.containers.transport.ContainerTransport
import io.github.tabssh.containers.transport.PullProgressEvent
import io.github.tabssh.containers.transport.failureSummary
import io.github.tabssh.storage.database.dao.ContainerAutoUpdatePolicyDao
import io.github.tabssh.utils.UiTextResolver
import io.github.tabssh.utils.logging.Logger
import io.github.tabssh.utils.uiText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Execution half of the pull-and-recreate flow — walks
 * [RecreateContainer.PLAN] against a [ContainerTransport]:
 *
 * stop → pull → rename to `{name}_old` → create+start under the original
 * name (API tier: verbatim create body; CLI tier: `docker run` argv) →
 * health-verify → remove the old container. Any failure after the rename
 * rolls back: remove the new container, rename the old one back, restart it.
 *
 * Progress is a cold [Flow] of [ApplyEvent]s so callers (UI dialog, the
 * background worker) can render step + pull progress live. On success the
 * policy's `pendingUpdateDigest` is cleared through the DAO.
 */
class UpdateApplier(
    private val strings: UiTextResolver,
    private val policyDao: ContainerAutoUpdatePolicyDao
) {

    /** One progress emission of an apply run. */
    sealed class ApplyEvent {
        /** A plan step began. */
        data class StepStarted(val step: RecreateStep) : ApplyEvent()

        /** A pull progress line/event during [RecreateStep.PULL_IMAGE]. */
        data class PullProgress(val event: PullProgressEvent) : ApplyEvent()

        /** One line of live command output (compose update), as it arrives. */
        data class Output(val line: String) : ApplyEvent()

        /** The whole plan succeeded; the old container is gone. */
        data class Completed(val containerName: String, val output: String = "") : ApplyEvent()

        /** The plan failed at [step]; [rolledBack] reports recovery success. */
        data class Failed(
            val step: RecreateStep,
            val message: String,
            val rolledBack: Boolean,
            val output: String = ""
        ) : ApplyEvent()
    }

    companion object {
        private const val TAG = "UpdateApplier"

        /** Label compose stamps on every container it creates. */
        const val COMPOSE_PROJECT_LABEL = "com.docker.compose.project"
        const val COMPOSE_WORKDIR_LABEL = "com.docker.compose.project.working_dir"
        private const val MINIMUM_UPDATE_FREE_BYTES = 1L shl 30

        /** True when the inspected container was created by compose (carries the project label). */
        fun isComposeManaged(inspect: JSONObject): Boolean = inspect.optJSONObject("Config")?.optJSONObject("Labels")
            ?.optString(COMPOSE_PROJECT_LABEL).orEmpty().isNotEmpty()

        /** The compose project directory of an inspected compose container, or null when absent. */
        fun composeWorkingDir(inspect: JSONObject): String? = inspect.optJSONObject("Config")?.optJSONObject("Labels")
            ?.optString(COMPOSE_WORKDIR_LABEL).orEmpty().takeIf { it.isNotEmpty() }

        /** Poll cadence while verifying the replacement container; each poll is one inspect. */
        private const val VERIFY_POLL_MS = 3_000L

        /**
         * Longest the replacement is watched. A container whose healthcheck is still "starting" when this
         * runs out has been up and not restarting for the whole time, which is accepted as up.
         */
        internal const val VERIFY_LIMIT_MS = 60_000L

        /** Healthcheck runs, output length, log lines and fetch time kept as evidence in a failure. */
        private const val HEALTH_LOG_ENTRIES = 3
        private const val HEALTH_OUTPUT_CHARS = 1_000
        private const val LOG_TAIL_LINES = 20
        private const val LOG_FETCH_TIMEOUT_MS = 5_000L

        /**
         * What one look at the replacement container says. A healthcheck decides as soon as it reaches a
         * terminal state; an image without one is judged by uptime alone. A container that is not running,
         * is restarting, or has restarted is a failure whatever its health says.
         */
        internal fun judge(inspect: JSONObject, elapsedMs: Long): Judgement {
            val state = inspect.optJSONObject("State")
            if (state == null || !state.optBoolean("Running", false)) return Judgement.FAIL_NOT_RUNNING
            if (state.optBoolean("Restarting", false) || inspect.optInt("RestartCount", 0) > 0) {
                return Judgement.FAIL_RESTARTING
            }
            val health = state.optJSONObject("Health")?.optString("Status").orEmpty()
            return when {
                health == "healthy" -> Judgement.PASS_HEALTHY

                health == "unhealthy" -> Judgement.FAIL_UNHEALTHY

                health.isNotEmpty() && health != "none" ->
                    if (elapsedMs >= VERIFY_LIMIT_MS) Judgement.PASS_HEALTH_PENDING else Judgement.WAIT

                elapsedMs >= RecreateContainer.VERIFY_WINDOW_MS -> Judgement.PASS_UPTIME

                else -> Judgement.WAIT
            }
        }
    }

    /** The verdict of one verify poll; see [judge]. */
    internal enum class Judgement {
        PASS_HEALTHY,
        PASS_UPTIME,
        PASS_HEALTH_PENDING,
        WAIT,
        FAIL_NOT_RUNNING,
        FAIL_UNHEALTHY,
        FAIL_RESTARTING
    }

    /**
     * Apply the pending update for [policyId]: recreate the container named
     * in the policy on the current registry image. Runs the plan when
     * collected; safe to collect exactly once.
     */
    fun apply(policyId: Long, transport: ContainerTransport): Flow<ApplyEvent> = flow {
        // Held for the whole apply so a check on the same host cannot read the old image mid-update
        // and re-flag the container afterwards.
        val hostId = policyDao.getById(policyId)?.containerHostId
        if (hostId == null) {
            emitAll(applyPlan(policyId, transport))
        } else {
            UpdateCoordinator.withHost(hostId) { emitAll(applyPlan(policyId, transport)) }
        }
    }.onEach { logEvent(policyId, it) }

    /** Logs which containers the host really has, so a name mismatch can be told from a removed container. */
    private suspend fun logContainersOnHost(policyId: Long, wanted: String, transport: ContainerTransport) {
        val listed = transport.listContainers(all = true)
        val names = (listed as? ContainerResult.Success)?.value
            ?.flatMap { c -> c.names.map { it.trimStart('/') } }?.sorted()
        if (names == null) {
            Logger.w(TAG, "policy $policyId: could not list containers to explain the missing $wanted")
            return
        }
        val similar = names.filter { it.contains(wanted, ignoreCase = true) || wanted.contains(it, ignoreCase = true) }
        Logger.w(
            TAG,
            "policy $policyId: $wanted not found; ${names.size} container(s) on the host; " +
                "similar names: ${similar.joinToString().ifEmpty { "none" }}; all: ${names.take(40).joinToString()}"
        )
    }

    /** Writes every step, pull error, failure and completion of an apply run to the log. */
    private fun logEvent(policyId: Long, event: ApplyEvent) {
        when (event) {
            is ApplyEvent.StepStarted -> Logger.i(TAG, "policy $policyId: step ${event.step}")

            is ApplyEvent.Output -> Logger.d(TAG, "policy $policyId: ${event.line.take(200)}")

            is ApplyEvent.PullProgress ->
                event.event.error?.let { Logger.w(TAG, "policy $policyId: pull error: $it") }

            is ApplyEvent.Completed -> Logger.event(TAG, "container update completed: ${event.containerName}")

            is ApplyEvent.Failed -> Logger.e(
                TAG,
                "policy $policyId: update failed at ${event.step} (rolledBack=${event.rolledBack}): " +
                    "${event.message}${event.output.takeIf { it.isNotBlank() }?.let { " | " + it.take(500) }.orEmpty()}"
            )
        }
    }

    private fun applyPlan(policyId: Long, transport: ContainerTransport): Flow<ApplyEvent> = flow {
        val freeBytes = when (val result = transport.hostFreeBytes(strings)) {
            is ContainerResult.Success -> result.value
            else -> return@flow emit(failNoRollback(strings.uiText(R.string.err_ct_upd_storage_unverified)))
        }
        if (freeBytes < MINIMUM_UPDATE_FREE_BYTES) {
            return@flow emit(failNoRollback(strings.uiText(R.string.err_ct_upd_storage_low)))
        }
        val policy = policyDao.getById(policyId)
        if (policy == null) {
            emit(ApplyEvent.Failed(RecreateStep.PULL_IMAGE, strings.uiText(R.string.err_ct_upd_policy_gone, policyId), false))
            return@flow
        }
        val name = policy.containerNameOrStackName
        val oldName = RecreateContainer.oldName(name)
        Logger.i(TAG, "applying pending update for policy ${policy.id} ($name)")

        // Snapshot the running container before touching anything.
        val inspect = when (val r = transport.inspectContainer(name)) {
            is ContainerResult.Success -> UpdateChecker.normalizeInspect(r.value)
                ?: return@flow emit(failNoRollback(strings.uiText(R.string.err_ct_inspect_bad)))

            is ContainerResult.NotFound -> {
                failureMessage(r)
                logContainersOnHost(policy.id, name, transport)
                policyDao.clearPendingForContainer(policy.containerHostId, name)
                return@flow emit(
                    failNoRollback(strings.uiText(R.string.err_ct_upd_gone_cleared, name))
                )
            }

            else -> return@flow emit(failNoRollback(failureMessage(r), failureDetail(r)))
        }
        // A container created by compose is only ever updated through compose, and a
        // standalone container only through the recreate flow below — never mixed.
        if (isComposeManaged(inspect)) {
            val composeDir = composeWorkingDir(inspect)
                ?: return@flow emit(
                    failNoRollback(
                        strings.uiText(R.string.err_ct_compose_no_dir, name)
                    )
                )
            applyCompose(policyId, name, composeDir, transport)
            return@flow
        }
        val image = inspect.optJSONObject("Config")?.optString("Image").orEmpty()
        if (image.isEmpty()) {
            return@flow emit(failNoRollback(strings.uiText(R.string.err_ct_upd_no_image_named, name)))
        }
        val createBody: JSONObject
        val runArgv: List<String>
        try {
            createBody = RecreateContainer.createBodyFromInspect(inspect, image, strings)
            runArgv = RecreateContainer.runArgvFromInspect(inspect, image, strings)
        } catch (e: RunConfigException) {
            return@flow emit(failNoRollback(e.message ?: strings.uiText(R.string.err_ct_upd_plan_failed)))
        }

        var currentStep = RecreateStep.STOP_OLD
        var stopAttempted = false
        var renameAttempted = false
        var createAttempted = false
        try {
            // STOP_OLD — recoverable by simply restarting the old container.
            emit(ApplyEvent.StepStarted(RecreateStep.STOP_OLD))
            stopAttempted = true
            when (val r = transport.containerAction(name, ContainerAction.STOP)) {
                is ContainerResult.Success -> Unit

                else -> {
                    stopAttempted = false
                    return@flow emit(
                        ApplyEvent.Failed(RecreateStep.STOP_OLD, failureMessage(r), false, failureDetail(r))
                    )
                }
            }

            // Pull only after stopping, so updates follow down, pull, up.
            currentStep = RecreateStep.PULL_IMAGE
            emit(ApplyEvent.StepStarted(currentStep))
            var pullError: String? = null
            transport.pullImage(image).collect { event ->
                emit(ApplyEvent.PullProgress(event))
                if (event.error != null && pullError == null) pullError = event.error
            }
            pullError?.let { message ->
                val restarted = transport.containerAction(name, ContainerAction.START)
                stopAttempted = false
                return@flow emit(
                    ApplyEvent.Failed(RecreateStep.PULL_IMAGE, message, restarted is ContainerResult.Success)
                )
            }

            // RENAME_OLD — from here on, failure means full rollback.
            currentStep = RecreateStep.RENAME_OLD
            emit(ApplyEvent.StepStarted(currentStep))
            renameAttempted = true
            when (val r = transport.renameContainer(name, oldName)) {
                is ContainerResult.Success -> Unit

                else -> {
                    renameAttempted = false
                    val restarted = transport.containerAction(name, ContainerAction.START)
                    stopAttempted = false
                    return@flow emit(
                        ApplyEvent.Failed(
                            RecreateStep.RENAME_OLD,
                            failureMessage(r),
                            restarted is ContainerResult.Success,
                            failureDetail(r)
                        )
                    )
                }
            }

            // CREATE_NEW — each tier consumes its half of the plan.
            currentStep = RecreateStep.CREATE_NEW
            emit(ApplyEvent.StepStarted(currentStep))
            createAttempted = true
            when (val r = transport.createAndStartContainer(name, createBody, runArgv)) {
                is ContainerResult.Success -> Unit

                else -> {
                    val event = rollback(
                        transport,
                        currentStep,
                        failureMessage(r),
                        name,
                        oldName,
                        removeNew = true,
                        output = failureDetail(r)
                    )
                    stopAttempted = false
                    renameAttempted = false
                    createAttempted = false
                    return@flow emit(event)
                }
            }

            // VERIFY_NEW — healthcheck status when the image defines one,
            // still-running-after-window otherwise.
            currentStep = RecreateStep.VERIFY_NEW
            emit(ApplyEvent.StepStarted(currentStep))
            val verifyError = verifyNew(transport, name)
            if (verifyError != null) {
                val event = rollback(
                    transport,
                    currentStep,
                    verifyError.message,
                    name,
                    oldName,
                    removeNew = true,
                    output = verifyError.output
                )
                stopAttempted = false
                renameAttempted = false
                createAttempted = false
                return@flow emit(event)
            }

            // REMOVE_OLD — success path; a failed remove is logged, not fatal.
            stopAttempted = false
            renameAttempted = false
            createAttempted = false
            currentStep = RecreateStep.REMOVE_OLD
            emit(ApplyEvent.StepStarted(currentStep))
            when (val r = transport.removeContainer(oldName, force = true)) {
                is ContainerResult.Success -> Unit
                else -> Logger.w(TAG, "could not remove $oldName: ${failureMessage(r)}")
            }
            stopAttempted = false
            renameAttempted = false
            createAttempted = false
        } catch (e: CancellationException) {
            if (stopAttempted) {
                withContext(NonCancellable) {
                    try {
                        if (renameAttempted) {
                            rollback(
                                transport,
                                currentStep,
                                strings.uiText(R.string.err_ct_upd_cancelled),
                                name,
                                oldName,
                                removeNew = createAttempted
                            )
                        } else {
                            transport.containerAction(name, ContainerAction.START)
                        }
                    } catch (cleanupError: Exception) {
                        Logger.e(TAG, "Failed to recover after update cancellation", cleanupError)
                    }
                }
            }
            throw e
        } catch (e: Exception) {
            Logger.e(TAG, "policy $policyId: update threw at $currentStep", e)
            val rolledBack = if (stopAttempted) {
                withContext(NonCancellable) {
                    try {
                        if (renameAttempted) {
                            rollback(
                                transport,
                                currentStep,
                                e.message ?: strings.uiText(R.string.err_ct_upd_failed),
                                name,
                                oldName,
                                removeNew = createAttempted
                            ).rolledBack
                        } else {
                            transport.containerAction(name, ContainerAction.START) is ContainerResult.Success
                        }
                    } catch (cleanupError: Exception) {
                        Logger.e(TAG, "Failed to recover after update failure", cleanupError)
                        false
                    }
                }
            } else {
                false
            }
            emit(ApplyEvent.Failed(currentStep, e.message ?: strings.uiText(R.string.err_ct_upd_failed), rolledBack))
            return@flow
        }

        policyDao.clearPendingForContainer(policy.containerHostId, name)
        emit(ApplyEvent.Completed(name))
    }

    /**
     * Compose-created containers: update the whole project in its working directory
     * (composemgr when installed, otherwise compose down/pull/up). Pending flags are cleared
     * for every container of the project, since compose recreates all of them.
     */
    private suspend fun FlowCollector<ApplyEvent>.applyCompose(
        policyId: Long,
        name: String,
        dir: String,
        transport: ContainerTransport
    ) {
        Logger.i(TAG, "updating compose project in $dir for $name")
        emit(ApplyEvent.StepStarted(RecreateStep.PULL_IMAGE))
        // The command's output reaches the dialog line by line while it runs: a channel carries it from
        // the callback to this flow, which is the only place allowed to emit.
        val result = kotlinx.coroutines.coroutineScope {
            val lines = kotlinx.coroutines.channels.Channel<String>(kotlinx.coroutines.channels.Channel.UNLIMITED)
            val running = async {
                try {
                    transport.composeUpdate(dir) { lines.trySend(it) }
                } finally {
                    lines.close()
                }
            }
            for (line in lines) emit(ApplyEvent.Output(line))
            running.await()
        }
        when (val r = result) {
            is ContainerResult.Success -> {
                clearProjectPending(policyId, dir, transport)
                emit(ApplyEvent.Completed(name, r.value + "\n[exit 0]"))
            }

            else -> emit(
                ApplyEvent.Failed(RecreateStep.PULL_IMAGE, failureMessage(r), false, r.detailOrNull().orEmpty())
            )
        }
    }

    /** Clear the pending digest on [policyId] and on every sibling container sharing [dir]. */
    private suspend fun clearProjectPending(policyId: Long, dir: String, transport: ContainerTransport) {
        val policy = policyDao.getById(policyId) ?: return
        policyDao.clearPendingForContainer(policy.containerHostId, policy.containerNameOrStackName)
        val siblings = (transport.listContainers(all = true) as? ContainerResult.Success)?.value ?: return
        val project = siblings.firstOrNull { it.names.any { n -> n.trimStart('/') == policy.containerNameOrStackName } }
            ?.labels?.get(COMPOSE_PROJECT_LABEL) ?: return
        val names = siblings.filter { it.labels[COMPOSE_PROJECT_LABEL] == project }
            .flatMap { it.names.map { n -> n.trimStart('/') } }.toSet()
        names.forEach { policyDao.clearPendingForContainer(policy.containerHostId, it) }
    }

    /** Why the replacement was rejected: a one-line [message] and the evidence behind it in [output]. */
    private data class VerifyFailure(val message: String, val output: String = "")

    /**
     * Watch the replacement container until it proves healthy or fails.
     * Returns null on success, the failure with its evidence otherwise.
     */
    private suspend fun verifyNew(transport: ContainerTransport, name: String): VerifyFailure? {
        val start = System.nanoTime()
        while (true) {
            delay(VERIFY_POLL_MS)
            val inspect = when (val r = transport.inspectContainer(name)) {
                is ContainerResult.Success -> UpdateChecker.normalizeInspect(r.value)
                    ?: return VerifyFailure(strings.uiText(R.string.err_ct_inspect_bad_verify))

                else -> return VerifyFailure(
                    strings.uiText(R.string.err_ct_upd_replacement_gone, failureMessage(r)),
                    failureDetail(r)
                )
            }
            val state = inspect.optJSONObject("State")
            val elapsedMs = (System.nanoTime() - start) / 1_000_000L
            val judgement = judge(inspect, elapsedMs)
            Logger.d(
                TAG,
                "verify $name: ${elapsedMs / 1000}s status=${state?.optString("Status")} " +
                    "health=${state?.optJSONObject("Health")?.optString("Status") ?: "none"} " +
                    "restarts=${inspect.optInt("RestartCount", 0)} -> $judgement"
            )
            when (judgement) {
                Judgement.WAIT -> Unit

                Judgement.PASS_HEALTHY -> return null

                Judgement.PASS_UPTIME -> return null

                Judgement.PASS_HEALTH_PENDING -> {
                    Logger.i(TAG, "verify $name: up and stable for ${VERIFY_LIMIT_MS / 1000}s, healthcheck still starting; accepted")
                    return null
                }

                Judgement.FAIL_NOT_RUNNING -> return VerifyFailure(
                    strings.uiText(R.string.err_ct_upd_replacement_stopped),
                    stateEvidence(state) + recentLogs(transport, name)
                )

                Judgement.FAIL_RESTARTING -> return VerifyFailure(
                    strings.uiText(R.string.err_ct_upd_replacement_restarting),
                    stateEvidence(state) + recentLogs(transport, name)
                )

                Judgement.FAIL_UNHEALTHY -> return VerifyFailure(
                    strings.uiText(R.string.err_ct_upd_replacement_unhealthy),
                    state?.let { healthEvidence(it) }.orEmpty() + recentLogs(transport, name)
                )
            }
        }
    }

    /** Exit code, engine error and OOM flag of a container that is not running, as readable lines. */
    private fun stateEvidence(state: JSONObject?): String {
        if (state == null) return ""
        return buildString {
            val status = state.optString("Status").ifEmpty { strings.uiText(R.string.err_ct_state_unknown) }
            append(strings.uiText(R.string.err_ct_state_status, status, state.optInt("ExitCode", -1))).append('\n')
            state.optString("Error").takeIf { it.isNotBlank() }?.let { append(strings.uiText(R.string.err_ct_state_error, it.trim())).append('\n') }
            if (state.optBoolean("OOMKilled", false)) append(strings.uiText(R.string.err_ct_state_oom)).append('\n')
        }
    }

    /** The most recent healthcheck runs (exit code and what the check printed), newest last. */
    private fun healthEvidence(state: JSONObject): String {
        val log = state.optJSONObject("Health")?.optJSONArray("Log") ?: return ""
        return buildString {
            for (i in maxOf(0, log.length() - HEALTH_LOG_ENTRIES) until log.length()) {
                val entry = log.optJSONObject(i) ?: continue
                val output = entry.optString("Output").trim().take(HEALTH_OUTPUT_CHARS)
                append(strings.uiText(R.string.err_ct_health_exit, entry.optInt("ExitCode", -1), output)).append('\n')
            }
        }
    }

    /** The last lines the container logged, which usually name why it stopped; empty when unreadable. */
    private suspend fun recentLogs(transport: ContainerTransport, name: String): String {
        val lines = ArrayList<String>()
        try {
            kotlinx.coroutines.withTimeoutOrNull(LOG_FETCH_TIMEOUT_MS) {
                transport.streamLogs(name, LOG_TAIL_LINES).collect { lines += it }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "could not read logs of $name: ${e.message}")
        }
        if (lines.isEmpty()) return ""
        return strings.uiText(R.string.err_ct_last_log_lines) + "\n" + lines.takeLast(LOG_TAIL_LINES).joinToString("\n")
    }

    /**
     * Recovery for failures after RENAME_OLD: remove the (possibly created)
     * new container, rename `{name}_old` back, restart it.
     */
    private suspend fun rollback(
        transport: ContainerTransport,
        step: RecreateStep,
        message: String,
        name: String,
        oldName: String,
        removeNew: Boolean,
        output: String = ""
    ): ApplyEvent.Failed = withContext(NonCancellable) {
        Logger.w(TAG, "recreate of $name failed at $step ($message) — rolling back")
        var ok = true
        if (removeNew) {
            try {
                val removed = transport.removeContainer(name, force = true)
                // NotFound is fine — create may never have happened.
                if (removed !is ContainerResult.Success && removed !is ContainerResult.NotFound) ok = false
            } catch (e: Exception) {
                ok = false
                Logger.e(TAG, "Could not remove replacement container $name", e)
            }
        }
        try {
            if (transport.renameContainer(oldName, name) !is ContainerResult.Success) ok = false
        } catch (e: Exception) {
            ok = false
            Logger.e(TAG, "Could not restore container name $name", e)
        }
        try {
            if (transport.containerAction(name, ContainerAction.START) !is ContainerResult.Success) ok = false
        } catch (e: Exception) {
            ok = false
            Logger.e(TAG, "Could not restart restored container $name", e)
        }
        ApplyEvent.Failed(step, message, ok, output)
    }

    /** Pre-plan failure — nothing was touched, so nothing to roll back. */
    private fun failNoRollback(message: String, output: String = ""): ApplyEvent.Failed = ApplyEvent.Failed(RecreateStep.PULL_IMAGE, message, false, output)

    /** The engine's own error text for a failed [result] (stderr or stdout), shown to the user in full. */
    private fun failureDetail(result: ContainerResult<*>): String = result.detailOrNull().orEmpty().trim()

    /** Human-readable message for any ContainerResult failure; the full summary goes to the log. */
    private fun failureMessage(result: ContainerResult<*>): String {
        Logger.w(TAG, "container operation failed: ${result.failureSummary()}")
        return failureText(result)
    }

    private fun failureText(result: ContainerResult<*>): String = when (result) {
        is ContainerResult.Success -> "unexpected success"
        is ContainerResult.PermissionDenied -> result.message
        is ContainerResult.NotFound -> result.message
        is ContainerResult.EngineNotInstalled -> result.message
        is ContainerResult.TransportUnavailable -> result.message
        is ContainerResult.Error -> result.message
    }
}
