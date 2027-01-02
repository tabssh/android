package io.github.tabssh.backup

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import io.github.tabssh.backup.export.BackupExporter
import io.github.tabssh.storage.preferences.PreferenceManager
import io.github.tabssh.utils.paste.PasteServices
import java.io.ByteArrayInputStream
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * End-to-end backup behaviour over the ZIP wire format.
 *
 * Covers both output modes, the no-credentials guarantee, and rejection paths:
 *  - password mode → ZIP with an encrypted secrets entry, round-trips with the
 *    password and will not restore without it;
 *  - passwordless mode → ZIP with NO secrets entry at all, restores freely;
 *  - prior single-JSON and ZIP versions, or junk bytes → refused;
 *  - current ZIP archives retain their data restore behavior.
 *
 * Everything runs inside one test method on purpose: [BackupManager] resolves
 * the Room database through its process-wide singleton, so spreading these
 * across methods would hand later methods a handle created under an earlier
 * Robolectric application instance.
 *
 * Keystore-backed secrets are not exercised here — the hardware AndroidKeyStore
 * provider does not exist in a local JVM, so the exporter's secrets section is
 * empty in this environment and is covered by the instrumented suite instead.
 * What this locks in is the container format, the encryption choice, the
 * secrets-only-with-password rule, and the format gate.
 */
@RunWith(RobolectricTestRunner::class)
class BackupRoundTripTest {

    @Test
    fun `backup modes round trip and non-current formats are refused`(): Unit = runBlocking {
        val context: Context = ApplicationProvider.getApplicationContext()
        val manager = BackupManager(context)
        val archive = File(context.cacheDir, "roundtrip.tabssh")
        val uri: Uri = Uri.fromFile(archive)

        // ── Password mode ────────────────────────────────────────────────────
        archive.delete()
        val password = "Correct-Horse-Battery-Staple-9"
        val encrypted = manager.createBackup(uri, password = password)
        assertTrue(encrypted.success, "password-mode create failed: ${encrypted.message}")
        assertEquals(
            BackupManager.BackupFileFormat.ZIP,
            BackupManager.sniffFormat(archive.readBytes().copyOfRange(0, 4)),
            "a password-mode archive must be a ZIP container"
        )
        val (manifest, entries) = BackupManager.readBackupZip(
            ByteArrayInputStream(archive.readBytes())
        )
        assertNotNull(manifest, "the archive must carry a manifest entry")
        val secretsEntry = entries[BackupExporter.FILE_SECRETS]
        assertNotNull(secretsEntry, "a password-mode archive must carry a secrets entry")
        assertTrue(
            BackupManager.isSyncEncrypted(secretsEntry),
            "the secrets entry must be SyncEncryptor-encrypted, never plaintext"
        )
        assertTrue(
            manager.restoreBackup(uri, password = password).success,
            "password-mode archive failed to restore with the correct password"
        )

        val noPassword = manager.restoreBackup(uri, password = null)
        assertFalse(noPassword.success, "password-mode archive restored with no password")
        assertTrue(
            noPassword.message.contains("encrypted"),
            "expected a 'needs password' message, got: ${noPassword.message}"
        )
        assertFalse(
            manager.restoreBackup(uri, password = "not-the-password").success,
            "password-mode archive restored with the wrong password"
        )

        // ── Blank password ───────────────────────────────────────────────────
        archive.delete()
        val blank = manager.createBackup(uri, password = "   ")
        assertFalse(blank.success, "a blank password was accepted")
        assertFalse(archive.exists(), "a refused export must not write any bytes")

        // ── Passwordless mode ────────────────────────────────────────────────
        val plain = manager.createBackup(uri, password = null)
        assertTrue(plain.success, "passwordless create failed: ${plain.message}")
        assertEquals(
            BackupManager.BackupFileFormat.ZIP,
            BackupManager.sniffFormat(archive.readBytes().copyOfRange(0, 4)),
            "a passwordless archive must be a ZIP container"
        )
        val (plainManifest, plainEntries) = BackupManager.readBackupZip(
            ByteArrayInputStream(archive.readBytes())
        )
        assertNotNull(plainManifest, "the archive must carry a manifest entry")
        assertNull(
            plainEntries[BackupExporter.FILE_SECRETS],
            "a passwordless archive must contain NO secrets entry in any form"
        )
        assertTrue(
            manager.validateBackup(uri).success,
            "manifest-only validation failed on a freshly written archive"
        )
        assertTrue(
            manager.restoreBackup(uri).success,
            "passwordless archive failed to restore"
        )

        // ── Preference default provenance round trips with its value ─────────
        val preferences = PreferenceManager(context)
        val connectionTimeoutKey = "ssh.connect_timeout"
        fun defaultFields(category: org.json.JSONObject): List<String> {
            val fields = category.optJSONArray("_defaultFields") ?: return emptyList()
            return (0 until fields.length()).map { fields.getString(it) }
        }
        fun exportedPreferences(): org.json.JSONObject {
            val (_, entries) = BackupManager.readBackupZip(
                ByteArrayInputStream(archive.readBytes())
            )
            return org.json.JSONObject(
                String(entries.getValue(BackupExporter.FILE_PREFERENCES), Charsets.UTF_8)
            )
        }

        preferences.resetToDefault(connectionTimeoutKey)
        assertTrue(manager.createBackup(uri).success, "default-provenance export failed")
        val inheritedBackup = exportedPreferences()
        assertTrue(
            "connectTimeout" in defaultFields(inheritedBackup.getJSONObject("connection")),
            "an inherited timeout must be marked Default in the backup"
        )
        preferences.setConnectTimeout(45)
        assertTrue(manager.restoreBackup(uri).success, "default-provenance restore failed")
        assertEquals(15, preferences.getConnectTimeout())
        assertFalse(preferences.isUserOverride(connectionTimeoutKey))

        preferences.setConnectTimeout(15)
        assertTrue(manager.createBackup(uri).success, "custom-provenance export failed")
        val customBackup = exportedPreferences()
        assertFalse(
            "connectTimeout" in defaultFields(customBackup.getJSONObject("connection")),
            "a user-set value equal to the default must be marked Custom"
        )
        preferences.resetToDefault(connectionTimeoutKey)
        assertTrue(manager.restoreBackup(uri).success, "custom-provenance restore failed")
        assertEquals(15, preferences.getConnectTimeout())
        assertTrue(preferences.isUserOverride(connectionTimeoutKey))

        preferences.setClusterMaxConcurrent(4)
        preferences.setClusterTimeoutMs(45000L)
        preferences.setPortKnockEnabledDefault(true)
        preferences.setMultiplexerPrefix("herdr", "C-a")
        preferences.setPasteFallbackUrl("https://backup-test.example")
        preferences.setAsciinemaServerUrl("https://recording-test.example")
        preferences.setAutoRecordSessions(true)
        preferences.setVideoRecordingIncludeCastByDefault(true)
        preferences.setVideoRecordingQuality("high")
        preferences.setRenewalRemindersEnabled(false)
        preferences.setMonitoringNotificationsEnabled(false)
        preferences.setContainerUpdateCheckEnabled(false)
        preferences.setContainerAutoApplyEnabled(true)
        preferences.setContainerUpdateIntervalHours(6)
        assertTrue(manager.createBackup(uri).success, "global-settings export failed")
        val settingsBackup = exportedPreferences()
        assertEquals(4, settingsBackup.getJSONObject("cluster").getInt("maxConcurrent"))
        assertEquals(45000L, settingsBackup.getJSONObject("cluster").getLong("timeoutMs"))
        assertEquals("C-a", settingsBackup.getJSONObject("multiplexer").getString("prefixHerdr"))
        assertEquals(
            "https://backup-test.example",
            settingsBackup.getJSONObject("paste").getString("fallbackUrl")
        )
        assertEquals(
            "https://recording-test.example",
            settingsBackup.getJSONObject("recording").getString("asciinemaServerUrl")
        )
        assertEquals(6, settingsBackup.getJSONObject("containers").getInt("updateIntervalHours"))

        preferences.setClusterMaxConcurrent(9)
        preferences.setClusterTimeoutMs(90000L)
        preferences.setPortKnockEnabledDefault(false)
        preferences.setMultiplexerPrefix("herdr", "C-b")
        preferences.setPasteFallbackUrl("https://changed-test.example")
        preferences.setAsciinemaServerUrl("https://changed-recording.example")
        preferences.setAutoRecordSessions(false)
        preferences.setVideoRecordingIncludeCastByDefault(false)
        preferences.setVideoRecordingQuality("low")
        preferences.setRenewalRemindersEnabled(true)
        preferences.setMonitoringNotificationsEnabled(true)
        preferences.setContainerUpdateCheckEnabled(true)
        preferences.setContainerAutoApplyEnabled(false)
        preferences.setContainerUpdateIntervalHours(12)
        assertTrue(manager.restoreBackup(uri).success, "global-settings restore failed")
        assertEquals(4, preferences.getClusterMaxConcurrent())
        assertEquals(45000L, preferences.getClusterTimeoutMs())
        assertTrue(preferences.isPortKnockEnabledDefault())
        assertEquals("C-a", preferences.getMultiplexerPrefix("herdr"))
        assertEquals("https://backup-test.example", preferences.getPasteFallbackUrl())
        assertEquals("https://recording-test.example", preferences.getAsciinemaServerUrl())
        assertTrue(preferences.isAutoRecordSessions())
        assertTrue(preferences.isVideoRecordingIncludeCastByDefault())
        assertEquals("high", preferences.getVideoRecordingQuality())
        assertFalse(preferences.isRenewalRemindersPreferenceEnabled())
        assertFalse(preferences.isMonitoringNotificationsEnabled())
        assertFalse(preferences.isContainerUpdateCheckEnabled())
        assertTrue(preferences.isContainerAutoApplyEnabled())
        assertEquals(6, preferences.getContainerUpdateIntervalHours())

        // ── Prior archive formats are rejected ──────────────────────────────
        for (version in listOf(3, 4)) {
            archive.writeText(
                """
                {"v":$version,"metadata":{"version":$version,"createdAt":0,"appVersion":"old",
                 "deviceModel":"old","androidVersion":33,"itemCounts":{}},
                 "data":{"connections.json":"{\"v\":$version,\"items\":[]}"}}
                """.trimIndent(),
                Charsets.UTF_8
            )
            assertFalse(manager.validateBackup(uri).success, "single-JSON v$version was accepted")
            assertFalse(manager.restoreBackup(uri).success, "single-JSON v$version restored")
        }

        for (version in listOf(3, 4)) {
            val oldManifest = BackupManager.buildManifest(
                BackupManager.BackupMetadata(
                    version = version,
                    createdAt = 0,
                    appVersion = "old",
                    deviceModel = "old",
                    androidVersion = 33,
                    itemCounts = emptyMap()
                ),
                contents = emptyList(),
                secretsIncluded = false
            )
            val out = java.io.ByteArrayOutputStream()
            BackupManager.writeBackupZip(out, oldManifest, emptyMap())
            archive.writeBytes(out.toByteArray())
            assertFalse(manager.validateBackup(uri).success, "ZIP v$version was accepted")
            assertFalse(manager.restoreBackup(uri).success, "ZIP v$version restored")
        }

        // ── Current version preferences retain their restore behavior ────────
        val currentManifest = BackupManager.buildManifest(
            BackupManager.BackupMetadata(
                version = BackupManager.BACKUP_VERSION,
                createdAt = 0,
                appVersion = "current",
                deviceModel = "current",
                androidVersion = 33,
                itemCounts = emptyMap()
            ),
            contents = listOf(BackupExporter.FILE_PREFERENCES),
            secretsIncluded = false
        )
        val currentArchive = java.io.ByteArrayOutputStream()
        BackupManager.writeBackupZip(
            currentArchive,
            currentManifest,
            mapOf(BackupExporter.FILE_PREFERENCES to "{\"paste\":{}}".toByteArray(Charsets.UTF_8))
        )
        archive.writeBytes(currentArchive.toByteArray())
        assertTrue(manager.restoreBackup(uri).success, "a current preferences-only archive must restore")
        assertEquals(
            PasteServices.defaultUrl(PasteServices.STIKKED),
            PreferenceManager(context).getPasteStikkedUrl(),
            "a backup without a Stikked URL must restore the Stikked default"
        )

        // ── Unsupported manifest version ─────────────────────────────────────
        val staleManifest = BackupManager.buildManifest(
            BackupManager.BackupMetadata(
                version = 1,
                createdAt = 0,
                appVersion = "old",
                deviceModel = "old",
                androidVersion = 21,
                itemCounts = emptyMap()
            ),
            contents = emptyList(),
            secretsIncluded = false
        )
        val staleBytes = java.io.ByteArrayOutputStream()
        BackupManager.writeBackupZip(staleBytes, staleManifest, emptyMap())
        archive.writeBytes(staleBytes.toByteArray())
        val stale = manager.restoreBackup(uri)
        assertFalse(stale.success, "an older-format archive was accepted")
        assertTrue(
            stale.message.contains("Unsupported backup format"),
            "expected an unsupported-format message, got: ${stale.message}"
        )

        // ── Not a backup at all ──────────────────────────────────────────────
        archive.writeText("this is not a backup", Charsets.UTF_8)
        assertFalse(manager.restoreBackup(uri).success, "a junk file was accepted")

        archive.delete()
    }
}
