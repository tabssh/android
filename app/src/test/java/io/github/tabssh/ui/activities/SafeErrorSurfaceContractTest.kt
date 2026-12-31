package io.github.tabssh.ui.activities

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SafeErrorSurfaceContractTest {
    private val uiSources = listOf(
        "app/src/main/java/io/github/tabssh/ui/fragments/AuthKeysFragment.kt",
        "app/src/main/java/io/github/tabssh/ui/activities/VpsTrackerActivity.kt",
        "app/src/main/java/io/github/tabssh/ui/activities/DomainTrackerActivity.kt",
        "app/src/main/java/io/github/tabssh/ui/activities/VncHostEditActivity.kt",
        "app/src/main/java/io/github/tabssh/ui/activities/LinkHandlerActivity.kt",
        "app/src/main/java/io/github/tabssh/ui/activities/SyncSettingsActivity.kt",
        "app/src/main/java/io/github/tabssh/ui/activities/LogViewerActivity.kt",
        "app/src/main/java/io/github/tabssh/ui/activities/AuditLogViewerActivity.kt",
        "app/src/main/java/io/github/tabssh/ui/activities/SyncLogActivity.kt",
        "app/src/main/java/io/github/tabssh/ui/activities/ClusterCommandActivity.kt",
        "app/src/main/java/io/github/tabssh/ui/dialogs/ReportIssueDialog.kt"
    )

    @Test
    fun userFacingFailureMessagesDoNotInterpolateExceptionText() {
        val exceptionMessageInResource = Regex(
            "getString\\(R\\.string\\.[^)]*\\be\\.message[^)]*\\)",
            RegexOption.DOT_MATCHES_ALL
        )

        uiSources.forEach { path ->
            val source = projectFile(path).readText()
            assertFalse("$path exposes an exception message", exceptionMessageInResource.containsMatchIn(source))
        }
    }

    @Test
    fun asynchronousErrorsUseInlineOrSnackbarFeedback() {
        val trackerSources = listOf(
            "app/src/main/java/io/github/tabssh/ui/activities/LogViewerActivity.kt",
            "app/src/main/java/io/github/tabssh/ui/activities/AuditLogViewerActivity.kt",
            "app/src/main/java/io/github/tabssh/ui/activities/SyncLogActivity.kt"
        )
        trackerSources.forEach { path ->
            val source = projectFile(path).readText()
            assertTrue("$path needs an inline retryable load error", source.contains("R.string.load_state_error_generic"))
        }

        val extensionSource = projectFile("app/src/main/java/io/github/tabssh/utils/ActivityExtensions.kt").readText()
        assertTrue(extensionSource.contains("fun Activity.showAccessibleSnackbar("))
        assertTrue(extensionSource.contains("fun Activity.showErrorSnackbar("))
        assertTrue(extensionSource.contains("fun Fragment.showErrorSnackbar("))
    }

    @Test
    fun safeErrorCopyIsTranslatedForEveryShippedLocale() {
        val resourceNames = listOf("values", "values-de", "values-es", "values-fr")
        val keys = listOf(
            "error_mapper_generic",
            "load_state_error_generic",
            "virt_viewer_invalid_link",
            "jnlp_invalid_file",
            "jnlp_connect_failed"
        )

        resourceNames.forEach { directory ->
            val strings = projectFile("app/src/main/res/$directory/strings.xml").readText()
            keys.forEach { key ->
                assertTrue("$directory is missing $key", strings.contains("<string name=\"$key\""))
            }
        }
    }

    private fun projectFile(path: String): File = listOf(File(path), File("../$path")).firstOrNull { it.isFile }
        ?: error("$path not found from ${File(".").absoluteFile}")
}
