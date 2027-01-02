package io.github.tabssh

import android.app.Application
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.nio.file.Files
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class HardResetCoordinatorTest {
    private val context: Application
        get() = ApplicationProvider.getApplicationContext()

    private fun activeCutoff(): String {
        val nowUtc = java.text.SimpleDateFormat("yyyyMMddHHmm", java.util.Locale.ROOT).apply {
            timeZone = java.util.TimeZone.getTimeZone("UTC")
        }.format(java.util.Date())
        return if (BuildConfig.APP_RESET_CUTOFF <= nowUtc) BuildConfig.APP_RESET_CUTOFF else BuildConfig.AI_RESET_CUTOFF
    }

    @Before
    fun clearPriorTestData() {
        PreferenceManager.getDefaultSharedPreferences(context).edit().clear().commit()
        File(context.applicationInfo.dataDir, "shared_prefs/${context.packageName}_preferences.xml").delete()
        context.databaseList().forEach(context::deleteDatabase)
        listOf(context.filesDir, context.noBackupFilesDir, context.cacheDir, context.codeCacheDir).forEach { root ->
            root.listFiles()?.forEach { child ->
                if (child.isDirectory) child.deleteRecursively() else child.delete()
            }
        }
        listOf("hard-reset-in-progress", "hard-reset-notice-pending").forEach {
            File(context.noBackupFilesDir, it).delete()
        }
    }

    @Test
    fun `fresh install with no stored data is recorded`() {
        HardResetCoordinator.run(context)

        val record = PreferenceManager.getDefaultSharedPreferences(context).getString("app.spec_version", null)
        assertEquals(maxOf(BuildConfig.TABSSH_SPEC_VERSION, activeCutoff()), record)
        assertFalse(HardResetCoordinator.hasPendingNotice(context))
    }

    @Test
    fun `missing version record with saved files and preferences is not treated as fresh`() {
        val preferences = PreferenceManager.getDefaultSharedPreferences(context)
        preferences.edit().putString("ui.theme", "light").commit()
        val file = File(context.filesDir, "saved-user-file").apply { writeText("old") }

        HardResetCoordinator.run(context)

        if (BuildConfig.APP_RESET) {
            assertFalse(file.exists())
            assertEquals(setOf("app.spec_version"), preferences.all.keys)
            assertTrue(HardResetCoordinator.hasPendingNotice(context))
        } else {
            assertTrue(file.isFile)
            assertEquals("light", preferences.getString("ui.theme", null))
            assertFalse(HardResetCoordinator.hasPendingNotice(context))
        }
    }

    @Test
    fun `stale install resets app data and keeps the documented directories`() {
        val preferences = PreferenceManager.getDefaultSharedPreferences(context)
        preferences.edit().putString("app.spec_version", "200001010000").putString("ui.theme", "light").commit()
        val file = File(context.filesDir, "reset-test-file").apply { writeText("old") }
        val sslFile = File(context.filesDir, "ssl/ca.pem").apply {
            parentFile?.mkdirs()
            writeText("keep")
        }
        val torFile = File(context.filesDir, "tor/state").apply {
            parentFile?.mkdirs()
            writeText("keep")
        }
        val i2pFile = File(context.filesDir, "i2p/state").apply {
            parentFile?.mkdirs()
            writeText("keep")
        }
        context.openOrCreateDatabase("reset_test_database", 0, null).close()

        HardResetCoordinator.run(context)

        if (!BuildConfig.APP_RESET) {
            assertTrue(file.isFile)
            assertTrue(context.databaseList().contains("reset_test_database"))
            assertEquals("200001010000", preferences.getString("app.spec_version", null))
            assertFalse(HardResetCoordinator.hasPendingNotice(context))
            return
        }

        assertFalse(file.exists())
        assertFalse(context.databaseList().contains("reset_test_database"))
        assertTrue(sslFile.isFile)
        assertTrue(torFile.isFile)
        assertTrue(i2pFile.isFile)
        assertEquals(setOf("app.spec_version"), preferences.all.keys)
        assertEquals(
            maxOf(activeCutoff(), BuildConfig.TABSSH_SPEC_VERSION),
            preferences.getString("app.spec_version", null)
        )
        assertTrue(HardResetCoordinator.hasPendingNotice(context))
    }

    @Test
    fun `an interrupted stale reset is repeated even when no database remains`() {
        val preferences = PreferenceManager.getDefaultSharedPreferences(context)
        preferences.edit().putString("app.spec_version", "200001010000").commit()
        val file = File(context.filesDir, "interrupted-reset-file").apply { writeText("old") }
        File(context.noBackupFilesDir, "hard-reset-in-progress").apply {
            parentFile?.mkdirs()
            writeText("pending")
        }

        HardResetCoordinator.run(context)

        if (BuildConfig.APP_RESET) {
            assertFalse(file.exists())
            assertFalse(File(context.noBackupFilesDir, "hard-reset-in-progress").exists())
        } else {
            assertTrue(file.isFile)
            assertTrue(File(context.noBackupFilesDir, "hard-reset-in-progress").isFile)
        }
    }

    @Test
    fun `completed reset is not repeated and notice can be acknowledged`() {
        val preferences = PreferenceManager.getDefaultSharedPreferences(context)
        preferences.edit().putString("app.spec_version", "200001010000").commit()
        HardResetCoordinator.run(context)
        val file = File(context.filesDir, "created-after-reset").apply { writeText("keep") }

        HardResetCoordinator.run(context)

        assertTrue(file.isFile)
        assertEquals("keep", file.readText())
        if (!BuildConfig.APP_RESET) {
            assertFalse(HardResetCoordinator.hasPendingNotice(context))
            return
        }
        HardResetCoordinator.acknowledgeNotice(context)
        assertFalse(HardResetCoordinator.hasPendingNotice(context))
    }

    @Test
    fun `reset removes symlink without deleting its target`() {
        PreferenceManager.getDefaultSharedPreferences(context).edit()
            .putString("app.spec_version", "200001010000")
            .commit()
        val target = File(context.filesDir, "ssl/ca.pem").apply {
            parentFile?.mkdirs()
            writeText("preserved")
        }
        val link = File(context.filesDir, "linked-ca.pem")
        Files.createSymbolicLink(link.toPath(), target.toPath())

        HardResetCoordinator.run(context)

        if (BuildConfig.APP_RESET) {
            assertFalse(Files.isSymbolicLink(link.toPath()))
            assertTrue(target.isFile)
            assertEquals("preserved", target.readText())
        } else {
            assertTrue(Files.isSymbolicLink(link.toPath()))
            assertTrue(target.isFile)
        }
    }
}
