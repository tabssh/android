package io.github.tabssh.ui.utils

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HostContextActionsErrorContractTest {

    @Test
    fun `host action errors use localized retry snackbar without raw exception text`() {
        val path = "app/src/main/java/io/github/tabssh/ui/utils/HostContextActions.kt"
        val root = listOf(File(path), File("../$path")).firstOrNull { it.isFile }
            ?: error("$path not found from ${File(".").absoluteFile}")
        val source = root.readText()

        assertTrue(source.contains("Snackbar.make(fragment.requireView(), R.string.host_action_failed_retry"))
        assertTrue(source.contains(".setAction(R.string.retry)"))
        assertFalse(source.contains("virt_viewer_connect_failed, e.message"))
        assertFalse(source.contains("domain_delete_failed_fmt, e.message"))
    }
}
