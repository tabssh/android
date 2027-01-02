package io.github.tabssh.containers.registry

import io.github.tabssh.R
import io.github.tabssh.containers.transport.ComposeInvocation
import io.github.tabssh.containers.transport.ComposeLsEntry
import io.github.tabssh.containers.transport.ContainerAction
import io.github.tabssh.containers.transport.ContainerDiskUsage
import io.github.tabssh.containers.transport.ContainerEngineInfo
import io.github.tabssh.containers.transport.ContainerEngineVersion
import io.github.tabssh.containers.transport.ContainerImageSummary
import io.github.tabssh.containers.transport.ContainerNetworkSummary
import io.github.tabssh.containers.transport.ContainerProfileSummary
import io.github.tabssh.containers.transport.ContainerProjectSummary
import io.github.tabssh.containers.transport.ContainerResult
import io.github.tabssh.containers.transport.ContainerSnapshotSummary
import io.github.tabssh.containers.transport.ContainerStats
import io.github.tabssh.containers.transport.ContainerSummary
import io.github.tabssh.containers.transport.ContainerTransport
import io.github.tabssh.containers.transport.ContainerVolumeSummary
import io.github.tabssh.containers.transport.PullProgressEvent
import io.github.tabssh.containers.transport.RemoteDirEntry
import io.github.tabssh.storage.database.dao.ContainerAutoUpdatePolicyDao
import io.github.tabssh.storage.database.dao.RegistryCredentialDao
import io.github.tabssh.storage.database.entities.ContainerAutoUpdatePolicy
import io.github.tabssh.storage.database.entities.RegistryCredential
import io.github.tabssh.utils.UiTextResolver
import io.github.tabssh.utils.createUiTextResolver
import io.github.tabssh.utils.uiText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Update-check decision logic: the pure [UpdateChecker.decide] table, inspect
 * normalization (API object vs CLI array), RepoDigests matching, and the full
 * [UpdateChecker.checkOne] pass over hand-rolled fakes.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
class UpdateCheckerTest {

    private val strings = RuntimeEnvironment.getApplication().createUiTextResolver()

    private companion object {
        const val OLD = "sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        const val NEW = "sha256:bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
    }

    // ── decide() ─────────────────────────────────────────────────────────────

    @Test
    fun `running digest differs — pending`() {
        assertTrue(UpdateChecker.decide(NEW, OLD, null, null))
    }

    @Test
    fun `running digest matches — up to date`() {
        assertFalse(UpdateChecker.decide(NEW, NEW, OLD, OLD))
    }

    @Test
    fun `no running digest but already pending — stays pending`() {
        assertTrue(UpdateChecker.decide(NEW, null, NEW, NEW))
    }

    @Test
    fun `no running digest — compared against last seen baseline`() {
        assertTrue(UpdateChecker.decide(NEW, null, OLD, null))
        assertFalse(UpdateChecker.decide(NEW, null, NEW, null))
    }

    @Test
    fun `first check with nothing to compare only baselines`() {
        assertFalse(UpdateChecker.decide(NEW, null, null, null))
    }

    // ── normalizeInspect() ───────────────────────────────────────────────────

    @Test
    fun `api inspect object passes through`() {
        val obj = UpdateChecker.normalizeInspect("""{"Id":"abc"}""")!!
        assertEquals("abc", obj.optString("Id"))
    }

    @Test
    fun `cli inspect array unwraps to its first element`() {
        val obj = UpdateChecker.normalizeInspect("""[{"Id":"abc"}]""")!!
        assertEquals("abc", obj.optString("Id"))
    }

    @Test
    fun `garbage inspect output is null`() {
        assertNull(UpdateChecker.normalizeInspect("not json"))
        assertNull(UpdateChecker.normalizeInspect("[]"))
    }

    // ── repoDigestFor() ──────────────────────────────────────────────────────

    @Test
    fun `matches the canonical repository entry`() {
        val ref = ImageRef.parse("nginx:1.27")!!
        val digest = UpdateChecker.repoDigestFor(
            listOf("ghcr.io/other/app@$NEW", "nginx@$OLD"),
            ref
        )
        assertEquals(OLD, digest)
    }

    @Test
    fun `falls back to a sole entry for retagged images`() {
        val ref = ImageRef.parse("myregistry.local/team/app")!!
        assertEquals(OLD, UpdateChecker.repoDigestFor(listOf("ghcr.io/upstream/app@$OLD"), ref))
    }

    @Test
    fun `ambiguous non-matching entries yield null`() {
        val ref = ImageRef.parse("myregistry.local/team/app")!!
        assertNull(
            UpdateChecker.repoDigestFor(
                listOf("ghcr.io/a/x@$OLD", "ghcr.io/b/y@$NEW"),
                ref
            )
        )
        assertNull(UpdateChecker.repoDigestFor(emptyList(), ref))
    }

    // ── checkOne() over fakes ────────────────────────────────────────────────

    @Test
    fun `newer registry digest flags a pending update`() = runTest {
        val dao = FakePolicyDao(policy())
        val checker = checker(dao, registryDigest = NEW)
        val result = checker.checkOne(policy(), transport(runningDigest = OLD))
        assertEquals(UpdateChecker.Status.UPDATE_AVAILABLE, result.status)
        assertEquals(NEW, result.registryDigest)
        assertEquals(NEW, dao.pendingWrites.single())
        assertEquals(NEW, dao.checkResultDigests.single())
    }

    @Test
    fun `matching digests clear any stale pending flag`() = runTest {
        val dao = FakePolicyDao(policy())
        val checker = checker(dao, registryDigest = OLD)
        val result = checker.checkOne(policy(pending = NEW), transport(runningDigest = OLD))
        assertEquals(UpdateChecker.Status.UP_TO_DATE, result.status)
        assertNull(dao.pendingWrites.single())
    }

    @Test
    fun `locally built image without repo digests baselines on first check`() = runTest {
        val dao = FakePolicyDao(policy())
        val checker = checker(dao, registryDigest = NEW)
        val result = checker.checkOne(policy(), transport(runningDigest = null))
        assertEquals(UpdateChecker.Status.BASELINED, result.status)
        assertNull(dao.pendingWrites.single())
        assertEquals(NEW, dao.checkResultDigests.single())
    }

    @Test
    fun `baselined policy flags when the registry moves`() = runTest {
        val dao = FakePolicyDao(policy())
        val checker = checker(dao, registryDigest = NEW)
        val result = checker.checkOne(
            policy(lastSeen = OLD),
            transport(runningDigest = null)
        )
        assertEquals(UpdateChecker.Status.UPDATE_AVAILABLE, result.status)
        assertEquals(NEW, dao.pendingWrites.single())
    }

    @Test
    fun `missing container is an error and persists nothing`() = runTest {
        val dao = FakePolicyDao(policy())
        val checker = checker(dao, registryDigest = NEW)
        val gone = object : FakeTransport() {
            override suspend fun inspectContainer(id: String): ContainerResult<String> = ContainerResult.NotFound("Container web not found")
        }
        val result = checker.checkOne(policy(), gone)
        assertEquals(UpdateChecker.Status.ERROR, result.status)
        assertTrue(dao.pendingWrites.isEmpty())
        assertTrue(dao.checkResultDigests.isEmpty())
    }

    @Test
    fun `registry failure is an error and persists nothing`() = runTest {
        val dao = FakePolicyDao(policy())
        val failing = object : RegistryClient(strings) {
            override suspend fun fetchManifestDigest(
                ref: ImageRef,
                credential: RegistryCredential?,
                secret: String?
            ): ContainerResult<String> = ContainerResult.Error("Registry unreachable")
        }
        val checker = UpdateChecker(strings, dao, FakeCredentialDao(), failing) { null }
        val result = checker.checkOne(policy(), transport(runningDigest = OLD))
        assertEquals(UpdateChecker.Status.ERROR, result.status)
        assertTrue(dao.pendingWrites.isEmpty())
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun `cancelling replacement verification restores the old container`() = runTest {
        val dao = FakePolicyDao(policy(pending = NEW))
        val operations = mutableListOf<String>()
        val transport = object : FakeTransport() {
            override suspend fun inspectContainer(id: String): ContainerResult<String> = ContainerResult.Success(
                """{"Id":"c1","Config":{"Image":"nginx:1.27"},"HostConfig":{}}"""
            )

            override fun pullImage(ref: String): Flow<PullProgressEvent> = flowOf(PullProgressEvent("complete"))

            override suspend fun containerAction(id: String, action: ContainerAction): ContainerResult<Unit> {
                operations += "${action.name}:$id"
                return ContainerResult.Success(Unit)
            }

            override suspend fun renameContainer(id: String, newName: String): ContainerResult<Unit> {
                operations += "rename:$id:$newName"
                return ContainerResult.Success(Unit)
            }

            override suspend fun createAndStartContainer(
                name: String,
                createBody: JSONObject,
                runArgv: List<String>
            ): ContainerResult<Unit> {
                operations += "create:$name"
                return ContainerResult.Success(Unit)
            }

            override suspend fun removeContainer(id: String, force: Boolean): ContainerResult<Unit> {
                operations += "remove:$id"
                return ContainerResult.Success(Unit)
            }
        }

        val job = backgroundScope.launch {
            UpdateApplier(strings, dao).apply(1, transport).collect { }
        }
        runCurrent()
        job.cancelAndJoin()

        assertTrue(operations.contains("rename:web:web_old"))
        assertTrue(operations.contains("remove:web"))
        assertTrue(operations.contains("rename:web_old:web"))
        assertTrue(operations.contains("START:web"))
    }

    // ── checkMany() ──────────────────────────────────────────────────────────

    /** web and api run nginx, cache runs redis; every inspect and registry call is counted. */
    private inner class CountingHost {
        var containerBatches = 0
        var imageBatches = 0
        var singleInspects = 0
        var lookups = 0

        val transport = object : FakeTransport() {
            override suspend fun inspectContainers(ids: List<String>): ContainerResult<Map<String, String>> {
                containerBatches++
                return ContainerResult.Success(
                    ids.filter { it != "gone" }.associateWith { name ->
                        val redis = name == "cache"
                        """{"Id":"c-$name","Name":"/$name","Image":"sha256:${if (redis) "redis" else "nginx"}","Config":{"Image":"${if (redis) "redis:7" else "nginx:1.27"}"}}"""
                    }
                )
            }

            override suspend fun inspectImages(refs: List<String>): ContainerResult<Map<String, String>> {
                imageBatches++
                return ContainerResult.Success(
                    refs.associateWith { id ->
                        val repo = id.removePrefix("sha256:")
                        """{"Id":"$id","RepoDigests":["$repo@$OLD"]}"""
                    }
                )
            }

            override suspend fun inspectContainer(id: String): ContainerResult<String> {
                singleInspects++
                return ContainerResult.NotFound("single")
            }
        }

        val registry = object : RegistryClient(strings) {
            override suspend fun fetchManifestDigest(
                ref: ImageRef,
                credential: RegistryCredential?,
                secret: String?
            ): ContainerResult<String> {
                lookups++
                return ContainerResult.Success(NEW)
            }
        }
    }

    private fun policies(vararg names: String) = names.mapIndexed { i, name -> policy(name = name, id = i + 1L) }

    @Test
    fun `many containers cost one container inspect, one image inspect and one lookup per distinct image`() = runTest {
        val host = CountingHost()
        val checker = UpdateChecker(strings, FakePolicyDao(policy()), FakeCredentialDao(), host.registry) { null }

        val results = checker.checkMany(policies("web", "api", "cache"), host.transport)

        assertEquals(List(3) { UpdateChecker.Status.UPDATE_AVAILABLE }, results.map { it.status })
        assertEquals(listOf("web", "api", "cache"), results.map { it.policy.containerNameOrStackName })
        assertEquals(1, host.containerBatches)
        assertEquals(1, host.imageBatches)
        assertEquals(0, host.singleInspects)
        assertEquals(2, host.lookups)
    }

    @Test
    fun `a container missing from the batch fails alone`() = runTest {
        val host = CountingHost()
        val checker = UpdateChecker(strings, FakePolicyDao(policy()), FakeCredentialDao(), host.registry) { null }

        val results = checker.checkMany(policies("web", "gone"), host.transport)

        assertEquals(UpdateChecker.Status.UPDATE_AVAILABLE, results[0].status)
        assertEquals(UpdateChecker.Status.ERROR, results[1].status)
        assertEquals(strings.uiText(R.string.err_ct_container_missing, "gone"), results[1].message)
    }

    @Test
    fun `an answered lookup is shared with later checks of the same image`() = runTest {
        val host = CountingHost()
        val checker = UpdateChecker(strings, FakePolicyDao(policy()), FakeCredentialDao(), host.registry) { null }

        checker.checkMany(policies("web"), host.transport)
        checker.checkMany(policies("api"), host.transport)

        assertEquals(1, host.lookups)
    }

    @Test
    fun `progress reports each distinct lookup`() = runTest {
        val host = CountingHost()
        val checker = UpdateChecker(strings, FakePolicyDao(policy()), FakeCredentialDao(), host.registry) { null }
        val seen = mutableListOf<Pair<Int, Int>>()

        checker.checkMany(policies("web", "api", "cache"), host.transport) { done, total -> seen += done to total }

        assertEquals(0 to 2, seen.first())
        assertEquals(2 to 2, seen.last())
    }

    @Test
    fun `an unusable batch falls back to inspecting one container at a time`() = runTest {
        var singles = 0
        val transport = object : FakeTransport() {
            override suspend fun inspectContainers(ids: List<String>): ContainerResult<Map<String, String>> = ContainerResult.Error("format not supported")

            override suspend fun inspectContainer(id: String): ContainerResult<String> {
                singles++
                return ContainerResult.Success("""{"Id":"c","Image":"sha256:i","Config":{"Image":"nginx:1.27"}}""")
            }

            override suspend fun inspectImage(ref: String): ContainerResult<String> = ContainerResult.Success("""{"Id":"sha256:i","RepoDigests":["nginx@$OLD"]}""")
        }
        val checker = checker(FakePolicyDao(policy()), registryDigest = NEW)

        val results = checker.checkMany(policies("web", "api"), transport)

        assertEquals(2, singles)
        assertEquals(List(2) { UpdateChecker.Status.UPDATE_AVAILABLE }, results.map { it.status })
    }

    @Test
    fun `a transport that is down fails every container without retrying each one`() = runTest {
        var singles = 0
        val transport = object : FakeTransport() {
            override suspend fun inspectContainers(ids: List<String>): ContainerResult<Map<String, String>> = ContainerResult.TransportUnavailable("ssh session closed")

            override suspend fun inspectContainer(id: String): ContainerResult<String> {
                singles++
                return ContainerResult.TransportUnavailable("ssh session closed")
            }
        }
        val checker = checker(FakePolicyDao(policy()), registryDigest = NEW)

        val results = checker.checkMany(policies("web", "api"), transport)

        assertEquals(0, singles)
        assertTrue(results.all { it.status == UpdateChecker.Status.ERROR && it.message == "ssh session closed" })
    }

    @Test
    fun `an image inspect the transport cannot run is an error and never up to date`() = runTest {
        val transport = object : FakeTransport() {
            override suspend fun inspectContainer(id: String): ContainerResult<String> = ContainerResult.Success("""{"Id":"c1","Image":"sha256:imageid","Config":{"Image":"nginx:1.27"}}""")

            override suspend fun inspectImage(ref: String): ContainerResult<String> = ContainerResult.TransportUnavailable("socket closed")
        }
        val checker = checker(FakePolicyDao(policy()), registryDigest = NEW)

        val results = checker.checkMany(policies("web"), transport)

        assertEquals(listOf(UpdateChecker.Status.ERROR), results.map { it.status })
    }

    @Test
    fun `a registry failure is reported for every container sharing the image`() = runTest {
        val host = CountingHost()
        val failing = object : RegistryClient(strings) {
            override suspend fun fetchManifestDigest(
                ref: ImageRef,
                credential: RegistryCredential?,
                secret: String?
            ): ContainerResult<String> {
                host.lookups++
                return ContainerResult.Error("Registry unreachable")
            }
        }
        val checker = UpdateChecker(strings, FakePolicyDao(policy()), FakeCredentialDao(), failing) { null }

        val results = checker.checkMany(policies("web", "api"), host.transport)

        assertEquals(1, host.lookups)
        assertTrue(results.all { it.status == UpdateChecker.Status.ERROR })
    }

    // ── fixtures ─────────────────────────────────────────────────────────────

    private fun policy(
        lastSeen: String? = null,
        pending: String? = null,
        name: String = "web",
        id: Long = 1L
    ) = ContainerAutoUpdatePolicy(
        id = id,
        containerHostId = 10L,
        containerNameOrStackName = name,
        scope = "container",
        enabledOverride = true,
        lastDigestSeen = lastSeen,
        pendingUpdateDigest = pending
    )

    private fun checker(dao: FakePolicyDao, registryDigest: String): UpdateChecker {
        val canned = object : RegistryClient(strings) {
            override suspend fun fetchManifestDigest(
                ref: ImageRef,
                credential: RegistryCredential?,
                secret: String?
            ): ContainerResult<String> = ContainerResult.Success(registryDigest)
        }
        return UpdateChecker(strings, dao, FakeCredentialDao(), canned) { null }
    }

    /** Transport whose container runs nginx:1.27 pulled at [runningDigest]. */
    private fun transport(runningDigest: String?): ContainerTransport = object : FakeTransport() {
        override suspend fun inspectContainer(id: String): ContainerResult<String> = ContainerResult.Success(
            """{"Id":"c1","Image":"sha256:imageid","Config":{"Image":"nginx:1.27"}}"""
        )

        override suspend fun inspectImage(ref: String): ContainerResult<String> {
            val digests = if (runningDigest == null) "[]" else """["nginx@$runningDigest"]"""
            // CLI shape (array) on purpose — exercises normalizeInspect.
            return ContainerResult.Success("""[{"Id":"sha256:imageid","RepoDigests":$digests}]""")
        }
    }
}

/** In-memory policy DAO recording the writes checkOne performs. */
private class FakePolicyDao(
    private var stored: ContainerAutoUpdatePolicy
) : ContainerAutoUpdatePolicyDao {
    val pendingWrites = mutableListOf<String?>()
    val checkResultDigests = mutableListOf<String?>()

    override fun getPoliciesForHost(hostId: Long): Flow<List<ContainerAutoUpdatePolicy>> = flowOf(listOf(stored))

    override suspend fun getEnabledList(): List<ContainerAutoUpdatePolicy> = listOf(stored).filter { it.enabledOverride != false }

    override suspend fun getAllList(): List<ContainerAutoUpdatePolicy> = listOf(stored)

    override fun observePending(): Flow<List<ContainerAutoUpdatePolicy>> = flowOf(listOf(stored).filter { it.pendingUpdateDigest != null })

    override suspend fun getPendingList(): List<ContainerAutoUpdatePolicy> = listOf(stored).filter { it.pendingUpdateDigest != null }

    override suspend fun getById(id: Long): ContainerAutoUpdatePolicy? = stored.takeIf { it.id == id }

    override suspend fun insert(policy: ContainerAutoUpdatePolicy): Long = policy.id

    override suspend fun update(policy: ContainerAutoUpdatePolicy) {
        stored = policy
    }

    override suspend fun delete(policy: ContainerAutoUpdatePolicy) {}

    override suspend fun deleteById(id: Long) {}

    override suspend fun deleteForHost(hostId: Long) {}

    override suspend fun updateCheckResult(id: Long, timestamp: Long, digest: String?) {
        checkResultDigests.add(digest)
        stored = stored.copy(lastCheckedAt = timestamp, lastDigestSeen = digest)
    }

    override suspend fun updatePendingUpdateDigest(id: Long, digest: String?) {
        pendingWrites.add(digest)
        stored = stored.copy(pendingUpdateDigest = digest)
    }

    override suspend fun clearPendingForHost(hostId: Long): Int {
        val had = if (stored.pendingUpdateDigest != null) 1 else 0
        stored = stored.copy(pendingUpdateDigest = null)
        return had
    }

    override suspend fun clearPendingForContainer(hostId: Long, name: String) {
        pendingWrites.add(null)
        stored = stored.copy(pendingUpdateDigest = null)
    }

    override suspend fun updateComposeProject(id: Long, project: String?) {
        stored = stored.copy(composeProject = project)
    }

    override suspend fun clearRegistryCredentialId(credentialId: Long) {}
}

/** Credential DAO with no stored credentials (anonymous checks). */
private class FakeCredentialDao : RegistryCredentialDao {
    override fun getAllCredentials(): Flow<List<RegistryCredential>> = flowOf(emptyList())
    override suspend fun getAllList(): List<RegistryCredential> = emptyList()
    override suspend fun getById(id: Long): RegistryCredential? = null
    override suspend fun getByRegistryHost(registryHost: String): List<RegistryCredential> = emptyList()
    override suspend fun insert(credential: RegistryCredential): Long = 0
    override suspend fun update(credential: RegistryCredential) {}
    override suspend fun delete(credential: RegistryCredential) {}
    override suspend fun deleteById(id: Long) {}
}

/**
 * ContainerTransport base for tests — every operation fails with a plain Error
 * so a test only overrides what its scenario touches.
 */
private open class FakeTransport : ContainerTransport {
    private fun <T> unsupported(): ContainerResult<T> = ContainerResult.Error("not faked")

    override suspend fun listContainers(all: Boolean): ContainerResult<List<ContainerSummary>> = unsupported()
    override suspend fun inspectContainer(id: String): ContainerResult<String> = unsupported()
    override suspend fun containerAction(id: String, action: ContainerAction): ContainerResult<Unit> = unsupported()
    override suspend fun renameContainer(id: String, newName: String): ContainerResult<Unit> = unsupported()
    override suspend fun removeContainer(id: String, force: Boolean): ContainerResult<Unit> = unsupported()
    override suspend fun createAndStartContainer(
        name: String,
        createBody: JSONObject,
        runArgv: List<String>
    ): ContainerResult<Unit> = unsupported()
    override fun streamLogs(id: String, tail: Int?): Flow<String> = emptyFlow()
    override fun streamStats(id: String): Flow<ContainerStats> = emptyFlow()
    override suspend fun listImages(): ContainerResult<List<ContainerImageSummary>> = unsupported()
    override suspend fun inspectImage(ref: String): ContainerResult<String> = unsupported()
    override fun pullImage(ref: String): Flow<PullProgressEvent> = emptyFlow()
    override suspend fun removeImage(ref: String, force: Boolean): ContainerResult<Unit> = unsupported()
    override suspend fun pruneImages(): ContainerResult<Unit> = unsupported()
    override suspend fun listVolumes(): ContainerResult<List<ContainerVolumeSummary>> = unsupported()
    override suspend fun inspectVolume(name: String): ContainerResult<String> = unsupported()
    override suspend fun createVolume(name: String, driver: String?): ContainerResult<Unit> = unsupported()
    override suspend fun removeVolume(name: String, force: Boolean): ContainerResult<Unit> = unsupported()
    override suspend fun pruneVolumes(): ContainerResult<Unit> = unsupported()
    override suspend fun listNetworks(): ContainerResult<List<ContainerNetworkSummary>> = unsupported()
    override suspend fun inspectNetwork(id: String): ContainerResult<String> = unsupported()
    override suspend fun createNetwork(name: String, driver: String?): ContainerResult<Unit> = unsupported()
    override suspend fun removeNetwork(id: String): ContainerResult<Unit> = unsupported()
    override suspend fun pruneNetworks(): ContainerResult<Unit> = unsupported()
    override suspend fun engineInfo(): ContainerResult<ContainerEngineInfo> = unsupported()
    override suspend fun hostFreeBytes(strings: UiTextResolver): ContainerResult<Long> = ContainerResult.Success(Long.MAX_VALUE)
    override suspend fun engineVersion(): ContainerResult<ContainerEngineVersion> = unsupported()
    override suspend fun diskUsage(): ContainerResult<ContainerDiskUsage> = unsupported()
    override suspend fun composeUp(stackDir: String): ContainerResult<String> = unsupported()
    override suspend fun composeDown(stackDir: String): ContainerResult<String> = unsupported()
    override suspend fun composeDelete(stackDir: String, runDown: Boolean): ContainerResult<String> = unsupported()
    override suspend fun composePull(stackDir: String): ContainerResult<String> = unsupported()
    override suspend fun composeRestart(stackDir: String): ContainerResult<String> = unsupported()
    override suspend fun composeUpdate(stackDir: String, onOutput: ((String) -> Unit)?): ContainerResult<String> = unsupported()
    override suspend fun composePs(stackDir: String): ContainerResult<String> = unsupported()
    override fun composeLogs(stackDir: String, service: String?, tail: Int): Flow<String> = emptyFlow()
    override suspend fun composeLs(): ContainerResult<List<ComposeLsEntry>> = unsupported()
    override suspend fun composeUpByProject(name: String, configFile: String): ContainerResult<String> = unsupported()
    override suspend fun composeDownByProject(name: String, configFile: String): ContainerResult<String> = unsupported()
    override suspend fun composePullByProject(name: String, configFile: String): ContainerResult<String> = unsupported()
    override suspend fun composeRestartByProject(name: String, configFile: String): ContainerResult<String> = unsupported()
    override suspend fun composePsByProject(name: String, configFile: String): ContainerResult<String> = unsupported()
    override fun composeLogsByProject(
        name: String,
        configFile: String,
        service: String?,
        tail: Int
    ): Flow<String> = emptyFlow()
    override suspend fun detectComposeInvocation(): ContainerResult<ComposeInvocation> = unsupported()
    override suspend fun readRemoteFile(path: String): ContainerResult<String> = unsupported()
    override suspend fun writeRemoteFile(path: String, content: String): ContainerResult<Unit> = unsupported()
    override suspend fun listRemoteDir(path: String): ContainerResult<List<RemoteDirEntry>> = unsupported()
    override suspend fun expandRemotePath(path: String): ContainerResult<String> = unsupported()
    override suspend fun listSnapshots(instance: String): ContainerResult<List<ContainerSnapshotSummary>> = unsupported()
    override suspend fun createSnapshot(instance: String, name: String, stateful: Boolean): ContainerResult<Unit> = unsupported()
    override suspend fun restoreSnapshot(instance: String, name: String): ContainerResult<Unit> = unsupported()
    override suspend fun removeSnapshot(instance: String, name: String): ContainerResult<Unit> = unsupported()
    override suspend fun listProfiles(): ContainerResult<List<ContainerProfileSummary>> = unsupported()
    override suspend fun inspectProfile(name: String): ContainerResult<String> = unsupported()
    override suspend fun listProjects(): ContainerResult<List<ContainerProjectSummary>> = unsupported()
    override suspend fun inspectProject(name: String): ContainerResult<String> = unsupported()
    override suspend fun selectProject(name: String): ContainerResult<Unit> = unsupported()
    override val activeProject: String? = null
    override suspend fun close() {}
}
