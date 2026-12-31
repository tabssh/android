package io.github.tabssh.ssh.connection

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.github.tabssh.storage.database.entities.ConnectionProfile
import io.github.tabssh.storage.database.entities.ConnectionSettingDefaults
import io.github.tabssh.storage.database.entities.ConnectionSettingsResolver
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SSHSessionManagerSettingDefaultsTest {
    private var defaults = defaults(connectTimeout = 20)
    private val manager = SSHSessionManager(
        ApplicationProvider.getApplicationContext<Context>(),
        settingDefaultsProvider = { defaults }
    )

    @Test
    fun connectionCreationBoundaryUsesLatestGlobalDefaultForInheritedTimeout() {
        val profile = ConnectionProfile(
            name = "host",
            host = "example.test",
            username = "root",
            connectTimeout = 15,
            settingOverrides = emptyList()
        )

        assertEquals(20, manager.resolveProfileSettings(profile).connectTimeout)

        defaults = defaults(connectTimeout = 45)

        assertEquals(45, manager.resolveProfileSettings(profile).connectTimeout)
    }

    @Test
    fun connectionCreationBoundaryPreservesExplicitTimeoutOverride() {
        val profile = ConnectionProfile(
            name = "host",
            host = "example.test",
            username = "root",
            connectTimeout = 90,
            settingOverrides = listOf(ConnectionSettingsResolver.CONNECT_TIMEOUT)
        )

        defaults = defaults(connectTimeout = 45)

        assertEquals(90, manager.resolveProfileSettings(profile).connectTimeout)
    }

    private fun defaults(connectTimeout: Int) = ConnectionSettingDefaults(
        username = "root",
        port = 22,
        connectTimeout = connectTimeout,
        compression = true,
        theme = "dracula",
        x11Forwarding = false,
        agentForwarding = false
    )
}
