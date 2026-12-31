package io.github.tabssh.hypervisor.xcpng

import java.io.File
import kotlin.test.assertTrue
import org.junit.Test

class XenOrchestraResponseLifecycleTest {

    private fun projectFile(path: String): File = listOf(File(path), File("../$path")).firstOrNull { it.isFile }
        ?: error("$path not found from ${File(".").absoluteFile}")

    @Test
    fun `status-only API operations close their response bodies`() {
        val source = projectFile("app/src/main/java/io/github/tabssh/hypervisor/xcpng/XenOrchestraApiClient.kt").readText()
        val actions = listOf(
            "startVM(" to "stopVM(",
            "stopVM(" to "rebootVM(",
            "rebootVM(" to "resetVM(",
            "resetVM(" to "suspendVM(",
            "suspendVM(" to "resumeVM(",
            "resumeVM(" to "getVMIPAddress(",
            "createSnapshot(" to "deleteSnapshot(",
            "deleteSnapshot(" to "revertSnapshot(",
            "revertSnapshot(" to "listBackupJobs(",
            "triggerBackup(" to "getBackupRuns("
        )
        for ((signature, nextSignature) in actions) {
            val action = source.substringAfter("suspend fun $signature")
                .substringBefore("suspend fun $nextSignature")
            assertTrue(action.contains("responseSucceeded(response)"), "$signature must close its status response")
        }
    }
}
