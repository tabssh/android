package io.github.tabssh.utils.logging

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CrashTraceSurfaceContractTest {
    @Test
    fun uncaughtTraceIsSanitizedBeforeIntentAndPreferenceStorage() {
        val source = projectFile("app/src/main/java/io/github/tabssh/TabSSHApplication.kt").readText()

        assertTrue(source.contains("val trace = Logger.sanitize(android.util.Log.getStackTraceString(throwable))"))
        assertTrue(source.contains("val threadName = Logger.sanitize(thread.name)"))
        assertTrue(source.contains(".putString(KEY_LAST_CRASH, trace)"))
        assertTrue(source.contains(".putString(KEY_CRASH_THREAD, threadName)"))
        assertTrue(source.contains("putExtra(EXTRA_CRASH_TRACE, trace)"))
        assertTrue(source.contains("putExtra(EXTRA_CRASH_THREAD, threadName)"))
        assertFalse(source.contains("putExtra(EXTRA_CRASH_TRACE, android.util.Log.getStackTraceString(throwable))"))
    }

    @Test
    fun crashActivitySanitizesBeforeDisplayAndClipboardCopy() {
        val source = projectFile("app/src/main/java/io/github/tabssh/ui/activities/CrashReportActivity.kt").readText()

        assertTrue(source.contains("val stackTrace = Logger.sanitize(rawStackTrace)"))
        assertTrue(source.contains("val crashThread = Logger.sanitize(rawCrashThread)"))
        assertTrue(source.contains("text_stacktrace).text = stackTrace"))
        assertTrue(source.contains("text = stackTrace, sensitive = false"))
    }

    private fun projectFile(path: String): File = listOf(File(path), File("../$path")).firstOrNull { it.isFile }
        ?: error("$path not found from ${File(".").absoluteFile}")
}
