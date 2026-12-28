package io.github.tabssh.ui.activities

import java.io.File
import kotlin.test.assertTrue
import org.junit.Test

/** Guards DB-backed inventory rendering across every hypervisor manager. */
class HypervisorInventoryCacheContractTest {
    @Test
    fun managerRefreshesPersistThenRenderProfileScopedRows() {
        val expectations = listOf(
            Triple("ProxmoxManagerActivity.kt", "HypervisorInventorySnapshotMapper.toProxmox", "storedVms"),
            Triple("VMwareManagerActivity.kt", "HypervisorInventorySnapshotMapper.toVmware", "storedVms"),
            Triple("LibvirtManagerActivity.kt", "HypervisorInventorySnapshotMapper.toLibvirt", "storedDomains"),
            Triple("XCPngManagerActivity.kt", "HypervisorInventorySnapshotMapper.toXcpng", "storedVms"),
            Triple("OciManagerActivity.kt", "HypervisorInventorySnapshotMapper.toOci", "storedInstances")
        )

        expectations.forEach { (name, decode, storedRows) ->
            val source = projectFile("app/src/main/java/io/github/tabssh/ui/activities/$name").readText()
            assertTrue(
                source.contains("hypervisorInventorySnapshotDao()") && source.contains("replaceForProfile("),
                "$name must load and persist the profile cache"
            )
            assertTrue(source.contains(decode), "$name must render decoded DAO rows")
            assertTrue(source.contains("newItems = $storedRows"), "$name must submit persisted rows after refresh")
        }
    }

    private fun projectFile(path: String): File = listOf(File(path), File("../$path")).firstOrNull { it.isFile }
        ?: error("$path not found from ${File(".").absoluteFile}")
}
