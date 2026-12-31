package io.github.tabssh.storage.preferences

import android.app.Application
import androidx.preference.PreferenceManager as AndroidPreferenceManager
import androidx.test.core.app.ApplicationProvider
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class PreferenceDefaultStateTest {

    private fun namedPreferences() = NamedPreferences.open(
        ApplicationProvider.getApplicationContext<Application>(),
        "default_state_migration_test"
    ).also { it.edit().clear().commit() }

    @Test
    fun `migration removes values equal to defaults and preserves custom values once`() {
        val prefs = namedPreferences()
        prefs.edit()
            .putInt("ssh.connect_timeout", 15)
            .putString("ssh.server_alive_interval", "60")
            .putString("ssh.default_username", "admin")
            .putBoolean("ssh.auto_reconnect", false)
            .commit()

        assertEquals(2, PreferenceDefaultMigration.run(prefs))
        assertFalse(prefs.contains("ssh.connect_timeout"))
        assertFalse(prefs.contains("ssh.server_alive_interval"))
        assertEquals("admin", prefs.getString("ssh.default_username", null))
        assertFalse(prefs.getBoolean("ssh.auto_reconnect", true))

        prefs.edit().putInt("ssh.connect_timeout", 30).commit()
        assertEquals(0, PreferenceDefaultMigration.run(prefs))
        assertEquals(30, prefs.getInt("ssh.connect_timeout", 0))
    }

    @Test
    fun `wrapper tracks writes even when equal to default and reset restores inheritance`() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val backing = AndroidPreferenceManager.getDefaultSharedPreferences(context)
        backing.edit().clear().commit()
        val manager = PreferenceManager(context)

        assertFalse(manager.isUserOverride("ssh.connect_timeout"))
        manager.setInt("ssh.connect_timeout", 15)
        assertTrue(manager.isUserOverride("ssh.connect_timeout"))
        assertEquals(15, manager.getInt("ssh.connect_timeout"))

        manager.resetToDefault("ssh.connect_timeout")
        assertFalse(manager.isUserOverride("ssh.connect_timeout"))
        assertEquals(15, manager.getInt("ssh.connect_timeout"))
    }
}
