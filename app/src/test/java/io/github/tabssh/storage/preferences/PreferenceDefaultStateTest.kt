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

    @Test
    fun `loading the wrapper removes keys outside the preference registry`() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val backing = AndroidPreferenceManager.getDefaultSharedPreferences(context)
        backing.edit().clear().putString("unregistered.preference", "stale").commit()

        PreferenceManager(context).getBoolean("ui.dynamic_colors")

        assertFalse(backing.contains("unregistered.preference"))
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

    @Test
    fun `custom keyboard defaults and overrides survive wrapper initialization`() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val backing = AndroidPreferenceManager.getDefaultSharedPreferences(context)
        backing.edit().clear().commit()
        val manager = PreferenceManager(context)

        assertTrue(manager.isKeyboardBarVisible())
        assertFalse(manager.isKeyboardBarShownWithHardware())

        manager.setKeyboardBarVisible(false)
        manager.setKeyboardBarShownWithHardware(true)

        val reloaded = PreferenceManager(context)
        assertFalse(reloaded.isKeyboardBarVisible())
        assertTrue(reloaded.isKeyboardBarShownWithHardware())
        assertTrue(reloaded.isUserOverride(PreferenceManager.KEY_KEYBOARD_BAR_VISIBLE))
        assertTrue(reloaded.isUserOverride(PreferenceManager.KEY_KEYBOARD_BAR_SHOW_WITH_HARDWARE))
    }
}
