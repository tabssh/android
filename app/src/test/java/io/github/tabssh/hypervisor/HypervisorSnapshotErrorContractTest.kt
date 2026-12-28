package io.github.tabssh.hypervisor

import java.io.File
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Test

/** Guards that snapshot transport errors stay distinct from an empty snapshot list. */
class HypervisorSnapshotErrorContractTest {

    private fun projectFile(path: String): File = listOf(File(path), File("../$path")).firstOrNull { it.isFile }
        ?: error("$path not found from ${File(".").absoluteFile}")

    @Test
    fun proxmoxAndXenOrchestraSnapshotFailuresReachTheirDialogs() {
        val proxmox = projectFile("app/src/main/java/io/github/tabssh/hypervisor/proxmox/ProxmoxApiClient.kt")
            .readText()
            .substringAfter("suspend fun listSnapshots(")
            .substringBefore("suspend fun createSnapshot(")
        val xenOrchestra = projectFile("app/src/main/java/io/github/tabssh/hypervisor/xcpng/XenOrchestraApiClient.kt")
            .readText()
            .substringAfter("suspend fun listSnapshots(")
            .substringBefore("suspend fun createSnapshot(")

        assertTrue(proxmox.contains("throw e"))
        assertFalse(proxmox.contains("emptyList()"))
        assertTrue(xenOrchestra.contains("throw IOException"))
        assertTrue(xenOrchestra.contains("throw e"))
        assertFalse(xenOrchestra.contains("emptyList()"))
    }

    @Test
    fun proxmoxSnapshotMutationsWaitForTaskCompletionBeforeReturningSuccess() {
        val source = projectFile("app/src/main/java/io/github/tabssh/hypervisor/proxmox/ProxmoxApiClient.kt").readText()
        val methods = listOf(
            "createSnapshot(" to "rollbackSnapshot(",
            "rollbackSnapshot(" to "deleteSnapshot(",
            "deleteSnapshot(" to "Terminal proxy result"
        )
        for ((signature, nextSignature) in methods) {
            val method = source.substringAfter("suspend fun $signature")
                .substringBefore(nextSignature)
            assertTrue(method.contains("waitForSnapshotTask"), "$signature waits for its UPID")
            assertTrue(method.indexOf("waitForSnapshotTask") < method.indexOf("true"), "$signature reports success after task completion")
        }
        assertTrue(source.contains("SNAPSHOT_TASK_TIMEOUT_MS"))
    }

    @Test
    fun snapshotErrorStatesOfferRetryInEveryManager() {
        val managers = listOf(
            "ProxmoxManagerActivity.kt" to "showSnapshotDialog(vm, client)",
            "VMwareManagerActivity.kt" to "showSnapshotDialog(vm)",
            "XCPngManagerActivity.kt" to "showSnapshotDialog(vm)",
            "LibvirtManagerActivity.kt" to "showSnapshotDialog(vm, client)"
        )
        for ((name, retryCall) in managers) {
            val source = projectFile("app/src/main/java/io/github/tabssh/ui/activities/$name").readText()
            assertTrue(source.contains("hypervisor_error_loading_snapshots_retry"), "$name error copy")
            assertTrue(source.contains("setOnClickListener { $retryCall }"), "$name retry action")
        }
    }

    @Test
    fun xenOrchestraBackupAndInfrastructureErrorsDoNotBecomeSuccessfulEmptyLists() {
        val source = projectFile("app/src/main/java/io/github/tabssh/hypervisor/xcpng/XenOrchestraApiClient.kt").readText()
        val methods = listOf(
            "listBackupJobs()" to "getBackupJob(",
            "getBackupRuns(jobId: String)" to "listPools(",
            "listPools()" to "getPool(",
            "listHosts(poolId: String? = null)" to "getHost("
        )
        for ((signature, nextSignature) in methods) {
            val method = source.substringAfter("suspend fun $signature")
                .substringBefore("suspend fun $nextSignature")
            assertTrue(method.contains("throw IOException"), "$signature must propagate failed HTTP responses")
            assertTrue(method.contains("throw e"), "$signature must propagate parsing/network failures")
            assertFalse(method.contains("emptyList()"), "$signature must not turn errors into an empty list")
        }
    }

    @Test
    fun xcpngVmReferenceShapeErrorsDoNotBecomeAValidEmptyInventory() {
        val source = projectFile("app/src/main/java/io/github/tabssh/hypervisor/xcpng/XCPngApiClient.kt").readText()
        val listVms = source.substringAfter("suspend fun getAllVMs()")
            .substringBefore("suspend fun startVM(")
        val requiredParser = source.substringAfter("private fun parseRequiredArrayResponse(")
            .substringBefore("/**\n     * Get console URL")

        assertTrue(listVms.contains("parseRequiredArrayResponse(vmsXml)"))
        assertTrue(requiredParser.contains("throw IOException"))
        assertFalse(requiredParser.contains("emptyList()"))
    }
}
