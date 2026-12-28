package io.github.tabssh.ui.activities

import java.io.File
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Test

/** Keeps hypervisor manager actions on the shared, visible feedback surface. */
class HypervisorFeedbackContractTest {

    @Test
    fun hypervisorManagersUseSnackbarFeedbackInsteadOfToast() {
        val managers = listOf(
            "ProxmoxManagerActivity.kt",
            "VMwareManagerActivity.kt",
            "LibvirtManagerActivity.kt",
            "OciManagerActivity.kt"
        )

        for (name in managers) {
            val source = projectFile("app/src/main/java/io/github/tabssh/ui/activities/$name").readText()
            assertFalse(source.contains("Toast.makeText"), "$name must not use Toast")
            assertFalse(source.contains("import android.widget.Toast"), "$name must not import Toast")
            assertTrue(source.contains("Snackbar.make"), "$name must expose Snackbar feedback")
        }
    }

    private fun projectFile(path: String): File = listOf(File(path), File("../$path")).firstOrNull { it.isFile }
        ?: error("$path not found from ${File(".").absoluteFile}")
}
