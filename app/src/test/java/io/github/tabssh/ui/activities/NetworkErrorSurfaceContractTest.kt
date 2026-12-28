package io.github.tabssh.ui.activities

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkErrorSurfaceContractTest {

    @Test
    fun `performance connection errors expose retry and avoid raw exception text`() {
        val source = projectFile("app/src/main/java/io/github/tabssh/ui/fragments/PerformanceFragment.kt")
        assertTrue(source.readText().contains("Snackbar.make(requireView(), message, Snackbar.LENGTH_LONG)"))
        assertTrue(
            source.readText().contains("showError(getString(R.string.host_action_failed_retry)) { onConnectionSelected() }")
        )
    }

    @Test
    fun `virt viewer connection retry reuses the saved VNC host`() {
        val source = projectFile("app/src/main/java/io/github/tabssh/ui/activities/LinkHandlerActivity.kt")
        assertTrue(source.readText().contains("launchVncTab(connection, password, saveAsVncHost, host)"))
        assertTrue(source.readText().contains("if (saveAsVncHost && hostToReuse == null)"))
        assertTrue(source.readText().contains(".setMessage(R.string.host_action_failed_retry)"))
    }

    private fun projectFile(path: String): File = listOf(File(path), File("../$path")).firstOrNull { it.isFile }
        ?: error("$path not found from ${File(".").absoluteFile}")
}
