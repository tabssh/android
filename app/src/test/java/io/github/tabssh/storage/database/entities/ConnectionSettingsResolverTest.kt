package io.github.tabssh.storage.database.entities

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectionSettingsResolverTest {
    private val defaults = ConnectionSettingDefaults(
        username = "ops",
        port = 2222,
        connectTimeout = 45,
        compression = false,
        theme = "nord",
        x11Forwarding = true,
        agentForwarding = true
    )

    @Test
    fun inheritedFieldsFollowChangedGlobalValues() {
        val profile = ConnectionProfile(
            name = "host",
            host = "example.test",
            username = "root",
            settingOverrides = emptyList()
        )

        val resolved = ConnectionSettingsResolver.resolve(profile, defaults)

        assertEquals("ops", resolved.username)
        assertEquals(2222, resolved.port)
        assertEquals(45, resolved.connectTimeout)
        assertFalse(resolved.compression)
        assertEquals("nord", resolved.theme)
        assertTrue(resolved.x11Forwarding)
        assertTrue(resolved.agentForwarding)
    }

    @Test
    fun explicitValuesIncludingFalseWinOverGlobalDefaults() {
        val profile = ConnectionProfile(
            name = "host",
            host = "example.test",
            username = "custom",
            port = 2022,
            connectTimeout = 90,
            compression = true,
            theme = "dracula",
            x11Forwarding = false,
            agentForwarding = false,
            settingOverrides = listOf(
                ConnectionSettingsResolver.USERNAME,
                ConnectionSettingsResolver.PORT,
                ConnectionSettingsResolver.CONNECT_TIMEOUT,
                ConnectionSettingsResolver.COMPRESSION,
                ConnectionSettingsResolver.THEME,
                ConnectionSettingsResolver.X11_FORWARDING,
                ConnectionSettingsResolver.AGENT_FORWARDING
            )
        )

        val resolved = ConnectionSettingsResolver.resolve(profile, defaults)

        assertEquals("custom", resolved.username)
        assertEquals(2022, resolved.port)
        assertEquals(90, resolved.connectTimeout)
        assertTrue(resolved.compression)
        assertEquals("dracula", resolved.theme)
        assertFalse(resolved.x11Forwarding)
        assertFalse(resolved.agentForwarding)
    }

    @Test
    fun newProfileValuesCopiedFromCurrentDefaultsRemainInherited() {
        val profile = ConnectionProfile(
            name = "host",
            host = "example.test",
            username = defaults.username,
            port = defaults.port,
            connectTimeout = defaults.connectTimeout,
            compression = defaults.compression,
            theme = defaults.theme,
            x11Forwarding = defaults.x11Forwarding,
            agentForwarding = defaults.agentForwarding
        )

        assertEquals(emptyList<String>(), ConnectionSettingsResolver.overridesForSave(profile, defaults, previous = null))
    }

    @Test
    fun legacyHistoricalDefaultsAreInheritedAndDifferingValuesRemainCustom() {
        val legacy = ConnectionProfile(
            name = "host",
            host = "example.test",
            username = "root",
            port = 2200,
            connectTimeout = 15,
            compression = true,
            settingOverrides = null
        )

        assertEquals(setOf(ConnectionSettingsResolver.PORT), ConnectionSettingsResolver.explicitOverrides(legacy))
        val resolved = ConnectionSettingsResolver.resolve(legacy, defaults)
        assertEquals("ops", resolved.username)
        assertEquals(2200, resolved.port)
        assertEquals(45, resolved.connectTimeout)
        assertFalse(resolved.compression)
    }

    @Test
    fun editorSaveKeepsUnchangedCustomValuesAndClearsAChangedValueWhenItMatchesGlobal() {
        val existing = ConnectionProfile(
            name = "host",
            host = "example.test",
            username = "custom",
            port = 2022,
            connectTimeout = defaults.connectTimeout,
            compression = defaults.compression,
            theme = defaults.theme,
            x11Forwarding = defaults.x11Forwarding,
            agentForwarding = defaults.agentForwarding,
            settingOverrides = listOf(ConnectionSettingsResolver.USERNAME, ConnectionSettingsResolver.PORT)
        )
        val entered = existing.copy(port = defaults.port)

        val overrides = ConnectionSettingsResolver.overridesForSave(entered, defaults, existing)

        assertEquals(listOf(ConnectionSettingsResolver.USERNAME), overrides)
    }

    @Test
    fun nullableBooleanInheritanceSurvivesUnrelatedEditsAndStoresExplicitFalse() {
        assertEquals(
            null,
            ConnectionSettingsResolver.nullableBooleanAfterEdit(
                previous = null,
                changed = false,
                entered = true
            )
        )
        assertEquals(
            false,
            ConnectionSettingsResolver.nullableBooleanAfterEdit(
                previous = null,
                changed = true,
                entered = false
            )
        )
    }
}
