package io.github.tabssh.compat

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import io.github.tabssh.backup.BackupManager
import io.github.tabssh.pairing.PairingDecryptor
import io.github.tabssh.pairing.PairingResult
import io.github.tabssh.storage.database.TabSSHDatabase
import io.github.tabssh.sync.encryption.SyncEncryptor
import io.github.tabssh.sync.models.SyncDataPackage
import io.github.tabssh.utils.createUiTextResolver
import java.io.File
import java.util.zip.GZIPInputStream
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The files desktop and web prove their compatibility against (`fixtures/README.md`). They are never
 * regenerated to make a change pass: a failure here means older files stopped reading.
 */
@RunWith(RobolectricTestRunner::class)
class SharedFixturesTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val password = "Fixture-Password-1!"
    private val json = Json { ignoreUnknownKeys = true }

    private fun fixture(name: String): ByteArray {
        val stream = javaClass.classLoader?.getResourceAsStream("fixtures/$name")
        return requireNotNull(stream, { name }).use { it.readBytes() }
    }

    @Test
    fun syncFileDecodes() {
        val plain = SyncEncryptor(context.createUiTextResolver()).decrypt(fixture("sync-v3.tabssh"), password)
        val text = GZIPInputStream(plain.inputStream()).use { it.readBytes() }.toString(Charsets.UTF_8)
        val payload = json.decodeFromString(SyncDataPackage.serializer(), text)
        val connection = payload.connections.single()
        assertEquals("Web server ü", connection.name)
        assertEquals(2222, connection.port)
        assertEquals("group-1", connection.groupId)
        assertEquals("Production", payload.groups.single().name)
        assertEquals("deploy", payload.identities.single().username)
        assertEquals("web.example.com:2222", payload.hostKeys.single().id)
        assertEquals("uptime", payload.snippets.single().command)
        assertEquals("connection-deleted", payload.tombstones.single().entityKey)
        assertEquals("s3cret", payload.secrets["conn_pw_connection-1"])
    }

    @Test
    fun backupArchiveRestores(): Unit = runBlocking {
        val archive = File(context.cacheDir, "fixture.tabssh").apply { writeBytes(fixture("backup-v4.tabssh")) }
        val result = BackupManager(context).restoreBackup(Uri.fromFile(archive), password = password)
        assertTrue(result.success, result.message)
        val db = TabSSHDatabase.getDatabase(context)
        assertEquals("Web server ü", db.connectionDao().getConnectionById("connection-1")?.name)
    }

    @Test
    fun pairingPayloadDecodes() {
        val text = fixture("pairing-v1.qr").toString(Charsets.UTF_8).trim()
        val result = assertIs<PairingResult.Success>(PairingDecryptor.decryptAndDecode(text, "123456"))
        assertEquals("web.example.com", result.payload.connections.single().host)
        assertEquals("Production", result.payload.groups.single().name)
        assertEquals("deploy", result.payload.identities.single().name)
    }
}
