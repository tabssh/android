package io.github.tabssh.ui.activities

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RemainingErrorSurfaceContractTest {
    private val uiSources = listOf(
        "app/src/main/java/io/github/tabssh/ui/activities/SFTPActivity.kt",
        "app/src/main/java/io/github/tabssh/ui/activities/RemoteFileEditorActivity.kt",
        "app/src/main/java/io/github/tabssh/ui/activities/StackDetailActivity.kt",
        "app/src/main/java/io/github/tabssh/ui/activities/ContainerDetailActivity.kt",
        "app/src/main/java/io/github/tabssh/ui/activities/SingleContainerConfigEditorActivity.kt",
        "app/src/main/java/io/github/tabssh/ui/activities/SettingsActivity.kt",
        "app/src/main/java/io/github/tabssh/ui/activities/MainActivity.kt",
        "app/src/main/java/io/github/tabssh/ui/activities/XCPngManagerActivity.kt",
        "app/src/main/java/io/github/tabssh/ui/activities/ConnectionHistoryActivity.kt",
        "app/src/main/java/io/github/tabssh/ui/activities/TabTerminalActivity.kt",
        "app/src/main/java/io/github/tabssh/ui/fragments/SshHostsFragment.kt",
        "app/src/main/java/io/github/tabssh/ui/fragments/ContainerHostsFragment.kt",
        "app/src/main/java/io/github/tabssh/ui/fragments/containers/ContainerListFragment.kt",
        "app/src/main/java/io/github/tabssh/utils/RecordingActions.kt"
    )

    @Test
    fun userFacingErrorTemplatesDoNotInterpolateRawExceptionOrResultMessages() {
        val rawErrorInterpolation = Regex(
            "(?:getString|showError|showErrorSnackbar|Toast\\.makeText)\\(\\s*[^)]*\\b(?:e|result)\\.message",
            RegexOption.DOT_MATCHES_ALL
        )

        uiSources.forEach { path ->
            val source = projectFile(path).readText()
            assertFalse("$path exposes raw error text", rawErrorInterpolation.containsMatchIn(source))
        }
    }

    @Test
    fun userFacingErrorsUseSnackbarsInsteadOfToasts() {
        val paths = listOf(
            "app/src/main/java/io/github/tabssh/automation/LocaleEditActivity.kt",
            "app/src/main/java/io/github/tabssh/ui/utils/AppUpdatePrompt.kt",
            "app/src/main/java/io/github/tabssh/utils/RecordingActions.kt"
        )
        paths.forEach { path ->
            val source = projectFile(path).readText()
            assertFalse("$path uses Toast for an actionable state", source.contains("Toast.makeText"))
            assertTrue("$path does not expose Snackbar feedback", source.contains("showErrorSnackbar") || source.contains("Snackbar.make"))
        }
    }

    private fun projectFile(path: String): File = listOf(File(path), File("../$path")).firstOrNull { it.isFile }
        ?: error("$path not found from ${File(".").absoluteFile}")
}
