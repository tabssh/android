package io.github.tabssh.backup

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.github.tabssh.backup.export.BackupExporter
import io.github.tabssh.backup.import.BackupImporter
import io.github.tabssh.storage.database.TabSSHDatabase
import io.github.tabssh.storage.preferences.PreferenceManager
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** A secret that cannot be written is reported, never counted as restored. */
@RunWith(RobolectricTestRunner::class)
class BackupSecretRestoreTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    // No password manager and no key storage: nothing can be written
    private val importer = BackupImporter(context, TabSSHDatabase.getDatabase(context), PreferenceManager(context))

    private fun errorsFor(secrets: String) = runBlocking {
        importer.restoreBackupData(mapOf(BackupExporter.FILE_SECRETS to secrets), overwriteExisting = false).errors
    }

    @Test
    fun lostPasswordsAndKeysAreReported() {
        val errors = errorsFor("""{"passwords":{"conn_pw_a":"one","telnet_pw_b":"two"},"ssh_keys":{"k":"AAAA"}}""")

        assertEquals(listOf("Failed to restore 2 saved password(s)", "Failed to restore 1 SSH key(s)"), errors)
    }

    @Test
    fun anUnreadableSecretsFileIsReported() {
        assertEquals(listOf("Failed to read the saved passwords and keys"), errorsFor("not json"))
    }

    @Test
    fun emptySecretsAreNotAnError() {
        assertEquals(emptyList<String>(), errorsFor("""{"passwords":{},"ssh_keys":{}}"""))
    }
}
