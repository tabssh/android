package io.github.tabssh.sync.data

import io.github.tabssh.storage.preferences.PreferenceManager
import io.github.tabssh.storage.preferences.PreferenceRegistry
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Test
import org.mockito.Mockito

class SyncPreferenceDefaultMetadataTest {

    @Test
    fun `every sync field maps to a registered preference and excludes keystore secret`() {
        val mappings = SyncDataCollector.SYNC_PREFERENCE_KEYS
        assertTrue(mappings.isNotEmpty())
        mappings.values.flatMap { it.values }.forEach { key ->
            assertTrue(PreferenceRegistry.contains(key), "Unregistered sync preference key: $key")
        }
        assertFalse(mappings.values.any { "pastebinApiKey" in it })
    }

    @Test
    fun `all configurable default families are included in preference sync`() {
        val mappings = SyncDataCollector.SYNC_PREFERENCE_KEYS.values.flatMap { it.keys }.toSet()

        assertTrue(setOf("portKnockDefault", "prefixHerdr", "fallbackUrl").all { it in mappings })
        assertTrue(setOf("asciinemaServerUrl", "autoTranscript", "includeCast", "videoQuality").all { it in mappings })
        assertTrue(setOf("remindersEnabled", "updateAutoApply", "updateIntervalHours").all { it in mappings })
        assertTrue(setOf("maxConcurrent", "timeoutMs").all { it in mappings })
    }

    @Test
    fun `collector marks default notification and monitoring values for reset`() {
        val manager = Mockito.mock(PreferenceManager::class.java)
        val notificationDefaults = SyncDataCollector.defaultFields("notifications", manager).toSet()
        val monitoringDefaults = SyncDataCollector.defaultFields("monitoring", manager).toSet()

        assertEquals(SyncDataCollector.SYNC_PREFERENCE_KEYS.getValue("notifications").keys, notificationDefaults)
        assertEquals(SyncDataCollector.SYNC_PREFERENCE_KEYS.getValue("monitoring").keys, monitoringDefaults)
    }

    @Test
    fun `category metadata is stripped and only explicitly mapped defaults are returned`() {
        val wire = Json.parseToJsonElement(
            """{"notifications_enabled":true,"show_error_notifications":false,"_defaultFields":["notifications_enabled","unknown"]}"""
        )
        val payload = SyncDataApplier.decodePreferenceCategory("notifications", wire)!!

        assertEquals(mapOf("notifications_enabled" to true, "show_error_notifications" to false), payload.values)
        assertEquals(setOf("notif.enabled"), payload.defaultKeys)
        assertTrue((wire as JsonObject).containsKey("_defaultFields"))
    }

    @Test
    fun `monitoring default metadata includes all default-valued settings`() {
        val wire = Json.parseToJsonElement(
            """{"monitoring_enabled":true,"monitoring_notifications_enabled":true,"monitoring_default_cpu_threshold":85,"_defaultFields":["monitoring_enabled","monitoring_notifications_enabled","monitoring_default_cpu_threshold"]}"""
        )
        val payload = SyncDataApplier.decodePreferenceCategory("monitoring", wire)!!

        assertEquals(
            setOf("mon.enabled", "mon.notifications_enabled", "mon.default_cpu_threshold"),
            payload.defaultKeys
        )
        assertFalse(payload.values.containsKey("_defaultFields"))
    }

    @Test
    fun `category without default metadata is applied as custom`() {
        val wire = Json.parseToJsonElement("""{"connectTimeout":45}""")
        val payload = SyncDataApplier.decodePreferenceCategory("connection", wire)!!

        assertEquals(mapOf("connectTimeout" to 45), payload.values)
        assertTrue(payload.defaultKeys.isEmpty())
    }
}
