package io.github.tabssh.containers.registry

import io.github.tabssh.R
import io.github.tabssh.containers.transport.ContainerResult
import io.github.tabssh.containers.transport.ContainerTransport
import io.github.tabssh.containers.transport.failureSummary
import io.github.tabssh.storage.database.dao.ContainerAutoUpdatePolicyDao
import io.github.tabssh.storage.database.dao.RegistryCredentialDao
import io.github.tabssh.storage.database.entities.ContainerAutoUpdatePolicy
import io.github.tabssh.storage.database.entities.RegistryCredential
import io.github.tabssh.utils.UiTextResolver
import io.github.tabssh.utils.logging.Logger
import io.github.tabssh.utils.uiText
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

/**
 * Per-policy registry update check.
 *
 * For each enabled [ContainerAutoUpdatePolicy] on a host: resolve the digest
 * the running container was pulled from (inspect `RepoDigests`, preferred) or
 * fall back to last-seen bookkeeping, fetch the current registry digest via
 * [RegistryClient], compare, and persist `lastCheckedAt` / `lastDigestSeen` /
 * `pendingUpdateDigest` through the DAO.
 *
 * Secrets are injected through [secretProvider] (backed by the Keystore-based
 * RegistryCredentialStore in production, a plain lambda in tests) so this
 * class never touches Android APIs and never logs a secret.
 */
class UpdateChecker(
    private val strings: UiTextResolver,
    private val policyDao: ContainerAutoUpdatePolicyDao,
    private val credentialDao: RegistryCredentialDao,
    private val registry: RegistryClient,
    private val secretProvider: suspend (Long) -> String?
) {

    /** Outcome class of one policy check. */
    enum class Status {
        /** Registry digest differs from the running/known digest. */
        UPDATE_AVAILABLE,

        /** Registry digest matches — nothing to do. */
        UP_TO_DATE,

        /** First-ever check with no local digest to compare — baselined. */
        BASELINED,

        /** The policy could not be checked (container gone, registry error…). */
        ERROR
    }

    /** Result of one policy check, already persisted when [Status] != ERROR. */
    data class CheckResult(
        val policy: ContainerAutoUpdatePolicy,
        val status: Status,
        /** The digest the registry currently serves (null on ERROR). */
        val registryDigest: String? = null,
        /** The image reference that was checked (null when unresolvable). */
        val imageRef: String? = null,
        val message: String? = null
    )

    companion object {
        private const val TAG = "UpdateChecker"

        /** Registry lookups in flight at once across everything this checker serves. */
        private const val MAX_PARALLEL_LOOKUPS = 8

        /** Longest one registry lookup may take before it is recorded as failed. */
        private const val LOOKUP_LIMIT_MS = 60_000L

        /**
         * Pure pending-update decision, unit-testable without I/O:
         *  1. A resolved [runningDigest] is authoritative — pending iff the
         *     registry moved past it.
         *  2. No running digest but an [existingPending] flag — an update was
         *     already known; it stays pending (digest refreshed).
         *  3. No running digest but a [lastDigestSeen] baseline — pending iff
         *     the registry moved past the baseline.
         *  4. Nothing to compare — first check only baselines, never flags.
         */
        fun decide(
            registryDigest: String,
            runningDigest: String?,
            lastDigestSeen: String?,
            existingPending: String?
        ): Boolean = when {
            runningDigest != null -> registryDigest != runningDigest
            existingPending != null -> true
            lastDigestSeen != null -> registryDigest != lastDigestSeen
            else -> false
        }

        /**
         * Normalize inspect output to a single JSONObject: the Engine API
         * returns an object, `docker inspect` returns a one-element ARRAY.
         * Null when [raw] is neither.
         */
        fun normalizeInspect(raw: String): JSONObject? {
            val trimmed = raw.trim()
            return try {
                when {
                    trimmed.startsWith("{") -> JSONObject(trimmed)
                    trimmed.startsWith("[") -> JSONArray(trimmed).optJSONObject(0)
                    else -> null
                }
            } catch (e: Exception) {
                Logger.w("UpdateChecker", "normalizeInspect failed: ${e.javaClass.simpleName}: ${e.message}")
                null
            }
        }

        /**
         * Pick the RepoDigests entry ("repo@sha256:…") matching [ref] and
         * return its digest part. Repositories are compared canonically via
         * [ImageRef.parse] so "nginx" matches "docker.io/library/nginx@…".
         * Falls back to the sole entry when only one exists.
         */
        fun repoDigestFor(repoDigests: List<String>, ref: ImageRef): String? {
            val matches = repoDigests.mapNotNull { entry ->
                val at = entry.lastIndexOf('@')
                if (at <= 0) return@mapNotNull null
                val repo = ImageRef.parse(entry.substring(0, at)) ?: return@mapNotNull null
                val digest = entry.substring(at + 1)
                if (digest.startsWith("sha256:")) repo to digest else null
            }
            matches.firstOrNull { it.first.canonicalRepository == ref.canonicalRepository }
                ?.let { return it.second }
            // Locally retagged images keep the digest under the original repo
            // name — with exactly one entry, that digest is still the pull.
            return matches.singleOrNull()?.second
        }
    }

    /** Check every enabled policy belonging to [hostId] over [transport]. */
    suspend fun checkAll(hostId: Long, transport: ContainerTransport): List<CheckResult> = checkMany(policyDao.getEnabledList().filter { it.containerHostId == hostId }, transport)

    /** Check one [policy]; see [checkMany]. */
    suspend fun checkOne(
        policy: ContainerAutoUpdatePolicy,
        transport: ContainerTransport
    ): CheckResult = checkMany(listOf(policy), transport).single()

    /**
     * Check [policies] (all on one host, reached through [transport]) with as few round trips as the
     * data allows, returning one result per policy in the same order:
     *
     *  1. one batched inspect for every container,
     *  2. one batched inspect for the distinct images those containers run (their `RepoDigests`),
     *  3. one registry lookup per distinct image reference and credential, run in parallel and
     *     shared with every other host this checker serves, so an image used by many containers
     *     (or many hosts) is asked about once,
     *  4. the pending-update decision, persisted per policy.
     *
     * [onProgress] receives (lookups finished, lookups in all) as the registry answers.
     */
    suspend fun checkMany(
        policies: List<ContainerAutoUpdatePolicy>,
        transport: ContainerTransport,
        onProgress: ((done: Int, total: Int) -> Unit)? = null
    ): List<CheckResult> {
        if (policies.isEmpty()) return emptyList()
        val located = locateContainers(policies.map { it.containerNameOrStackName }.distinct(), transport)
        val running = runningDigests(
            located.values.mapNotNull { (it as? Located.Found)?.inspect?.optString("Image")?.takeIf(String::isNotEmpty) }.distinct(),
            transport
        )

        val credentials = HashMap<Long, Credential>()
        val outcomes = policies.map { policy ->
            val found = when (val l = located.getValue(policy.containerNameOrStackName)) {
                is Located.Missing -> return@map Prepared.Failed(error(policy, null, l.message))
                is Located.Found -> l.inspect
            }
            // Without the running digest nothing can be compared, so this is a failed check and never "up to date"
            val digestsByImageId = when (running) {
                is ContainerResult.Success -> running.value
                else -> return@map Prepared.Failed(error(policy, null, failureMessage(running)))
            }
            prepare(policy, found, digestsByImageId, credentials)
        }

        val wanted = LinkedHashMap<RegistryKey, Prepared.Ready>()
        outcomes.filterIsInstance<Prepared.Ready>().forEach { wanted.putIfAbsent(it.key, it) }
        val digests = lookUpAll(wanted, onProgress)

        return outcomes.map { outcome ->
            when (outcome) {
                is Prepared.Failed -> outcome.result

                is Prepared.Ready -> when (val r = digests.getValue(outcome.key)) {
                    is ContainerResult.Success -> finish(outcome, r.value)
                    else -> error(outcome.policy, outcome.imageRefRaw, failureMessage(r))
                }
            }
        }
    }

    /** What the container inspect said about one policy's container. */
    private sealed interface Located {
        data class Found(val inspect: JSONObject) : Located
        data class Missing(val message: String) : Located
    }

    /** A policy past the local steps, waiting only for the registry's digest. */
    private sealed interface Prepared {
        data class Failed(val result: CheckResult) : Prepared
        data class Ready(
            val policy: ContainerAutoUpdatePolicy,
            val imageRefRaw: String,
            val ref: ImageRef,
            val runningDigest: String?,
            val credential: RegistryCredential?,
            val secret: String?
        ) : Prepared {
            val key = RegistryKey(ref.apiHost, ref.repository, ref.manifestReference, credential?.id)
        }
    }

    /** Everything that decides which registry answer applies; policies with an equal key share one lookup. */
    private data class RegistryKey(
        val apiHost: String,
        val repository: String,
        val reference: String,
        val credentialId: Long?
    )

    /** A stored credential and its secret, read once per check pass. */
    private class Credential(val entity: RegistryCredential?, val secret: String?)

    private val lookups = ConcurrentHashMap<RegistryKey, CompletableDeferred<ContainerResult<String>>>()

    private val lookupSlots = Semaphore(MAX_PARALLEL_LOOKUPS)

    /**
     * The inspect object of each of [names] in one batched call. When the batch cannot be used the
     * containers are inspected one at a time so each failure carries its own precise message, except
     * when the transport itself is down, which every container would only repeat.
     */
    private suspend fun locateContainers(
        names: List<String>,
        transport: ContainerTransport
    ): Map<String, Located> {
        when (val batch = transport.inspectContainers(names)) {
            is ContainerResult.Success -> return names.associateWith { name ->
                batch.value[name]?.let { normalizeInspect(it) }?.let { Located.Found(it) }
                    ?: Located.Missing(strings.uiText(R.string.err_ct_container_missing, name))
            }

            is ContainerResult.TransportUnavailable -> {
                val message = failureMessage(batch)
                return names.associateWith { Located.Missing(message) }
            }

            else -> Logger.w(TAG, "batched container inspect unusable; inspecting one by one: ${batch.failureSummary()}")
        }
        return names.associateWith { name ->
            when (val r = transport.inspectContainer(name)) {
                is ContainerResult.Success -> normalizeInspect(r.value)?.let { Located.Found(it) }
                    ?: Located.Missing(strings.uiText(R.string.err_ct_inspect_bad))

                is ContainerResult.NotFound -> Located.Missing(strings.uiText(R.string.err_ct_container_missing, name))

                else -> Located.Missing(failureMessage(r))
            }
        }
    }

    /** `RepoDigests` of each image id in [imageIds], from one batched inspect (one by one if that cannot be used). */
    private suspend fun runningDigests(
        imageIds: List<String>,
        transport: ContainerTransport
    ): ContainerResult<Map<String, List<String>>> {
        if (imageIds.isEmpty()) return ContainerResult.Success(emptyMap())
        val inspected: Map<String, String> = when (val batch = transport.inspectImages(imageIds)) {
            is ContainerResult.Success -> batch.value

            is ContainerResult.TransportUnavailable -> return batch

            else -> {
                Logger.w(TAG, "batched image inspect unusable; inspecting one by one: ${batch.failureSummary()}")
                val single = LinkedHashMap<String, String>()
                for (id in imageIds) {
                    when (val one = transport.inspectImage(id)) {
                        is ContainerResult.Success -> single[id] = one.value
                        is ContainerResult.TransportUnavailable -> return one
                        else -> Unit
                    }
                }
                single
            }
        }
        val out = HashMap<String, List<String>>()
        for ((id, raw) in inspected) {
            val array = normalizeInspect(raw)?.optJSONArray("RepoDigests") ?: continue
            out[id] = (0 until array.length()).mapNotNull { array.optString(it).takeIf(String::isNotEmpty) }
        }
        return ContainerResult.Success(out)
    }

    /** The local half of one check: the image reference, the digest it is running, and the credential to use. */
    private suspend fun prepare(
        policy: ContainerAutoUpdatePolicy,
        inspect: JSONObject,
        digestsByImageId: Map<String, List<String>>,
        credentials: MutableMap<Long, Credential>
    ): Prepared {
        val imageRefRaw = inspect.optJSONObject("Config")?.optString("Image").orEmpty()
        if (imageRefRaw.isEmpty()) return Prepared.Failed(error(policy, null, strings.uiText(R.string.err_ct_no_image)))
        val ref = ImageRef.parse(imageRefRaw)
            ?: return Prepared.Failed(error(policy, imageRefRaw, strings.uiText(R.string.err_ct_bad_image_ref)))

        // RepoDigests record the digest the image was pulled from; a locally built image has none and
        // falls back to decide()'s lastDigestSeen baseline.
        val runningDigest = digestsByImageId[inspect.optString("Image")]?.let { repoDigestFor(it, ref) }

        // The image reference comes from the remote host's inspect output, so it decides which registry
        // is contacted. A credential is therefore only usable when it was stored for that same registry —
        // otherwise a compromised or misconfigured host could redirect one registry's credential to
        // another by rewriting Config.Image.
        val stored = policy.registryCredentialId?.let { id ->
            credentials.getOrPut(id) {
                val entity = credentialDao.getById(id)
                Credential(entity, entity?.takeIf { it.authType != "anonymous" }?.let { secretProvider(it.id) })
            }
        }
        val credential = stored?.entity?.takeIf {
            ImageRef.normalizeRegistryHost(it.registryHost) == ref.registryHost
        }
        if (stored?.entity != null && credential == null) {
            Logger.w(
                TAG,
                "policy ${policy.id}: credential for ${stored.entity.registryHost} not used for " +
                    "${ref.registryHost}; checking anonymously"
            )
        }
        return Prepared.Ready(policy, imageRefRaw, ref, runningDigest, credential, stored?.secret.takeIf { credential != null })
    }

    /** One registry lookup per distinct key, in parallel, reporting progress as each answers. */
    private suspend fun lookUpAll(
        wanted: Map<RegistryKey, Prepared.Ready>,
        onProgress: ((done: Int, total: Int) -> Unit)?
    ): Map<RegistryKey, ContainerResult<String>> {
        if (wanted.isEmpty()) return emptyMap()
        val finished = AtomicInteger()
        onProgress?.invoke(0, wanted.size)
        return coroutineScope {
            wanted.map { (key, prepared) ->
                key to async {
                    lookUp(key, prepared).also { onProgress?.invoke(finished.incrementAndGet(), wanted.size) }
                }
            }.associate { (key, deferred) -> key to deferred.await() }
        }
    }

    /**
     * The registry's digest for [key]. The first caller asks the registry; any other caller for the same
     * key (another container, another host) waits for that answer instead of asking again.
     */
    private suspend fun lookUp(key: RegistryKey, prepared: Prepared.Ready): ContainerResult<String> {
        while (true) {
            val mine = CompletableDeferred<ContainerResult<String>>()
            val existing = lookups.putIfAbsent(key, mine)
            if (existing != null) {
                try {
                    return existing.await()
                } catch (e: CancellationException) {
                    // The asking caller was cancelled, not this one: ask again.
                    currentCoroutineContext().ensureActive()
                    continue
                }
            }
            try {
                val result = lookupSlots.withPermit {
                    withTimeoutOrNull(LOOKUP_LIMIT_MS) {
                        registry.fetchManifestDigest(prepared.ref, prepared.credential, prepared.secret)
                    } ?: ContainerResult.Error(strings.uiText(R.string.err_ct_reg_timeout, prepared.ref.apiHost, LOOKUP_LIMIT_MS / 1000))
                }
                mine.complete(result)
                return result
            } catch (e: CancellationException) {
                lookups.remove(key, mine)
                mine.cancel()
                throw e
            }
        }
    }

    /** Decide and persist one policy once the registry's [registryDigest] is known. */
    private suspend fun finish(prepared: Prepared.Ready, registryDigest: String): CheckResult {
        val policy = prepared.policy
        Logger.d(
            TAG,
            "policy ${policy.id} (${policy.containerNameOrStackName}): ref=${prepared.imageRefRaw} " +
                "running=${prepared.runningDigest?.take(19) ?: "unknown"} registry=${registryDigest.take(19)} " +
                "credential=${prepared.credential?.authType ?: "none"}"
        )
        val pending = decide(registryDigest, prepared.runningDigest, policy.lastDigestSeen, policy.pendingUpdateDigest)
        if (pending) {
            policyDao.updatePendingUpdateDigest(policy.id, registryDigest)
        } else {
            // Not just this row: a duplicate row for the same container would otherwise stay flagged.
            policyDao.clearPendingForContainer(policy.containerHostId, policy.containerNameOrStackName)
        }
        policyDao.updateCheckResult(policy.id, System.currentTimeMillis(), registryDigest)

        val status = when {
            pending -> Status.UPDATE_AVAILABLE
            prepared.runningDigest == null && policy.lastDigestSeen == null -> Status.BASELINED
            else -> Status.UP_TO_DATE
        }
        Logger.d(TAG, "check for policy ${policy.id} (${policy.containerNameOrStackName}): $status")
        return CheckResult(policy, status, registryDigest, prepared.imageRefRaw)
    }

    /** Build (and log) an ERROR result without touching persisted state. */
    private fun error(
        policy: ContainerAutoUpdatePolicy,
        imageRef: String?,
        message: String
    ): CheckResult {
        Logger.w(TAG, "check failed for policy ${policy.id} (${policy.containerNameOrStackName}): $message")
        return CheckResult(policy, Status.ERROR, imageRef = imageRef, message = message)
    }

    /** Human-readable message for any ContainerResult failure; the full summary goes to the log. */
    private fun failureMessage(result: ContainerResult<*>): String {
        Logger.w(TAG, "container or registry request failed: ${result.failureSummary()}")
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
