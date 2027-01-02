package io.github.tabssh.ui.activities

import android.app.Application
import androidx.preference.PreferenceManager as AndroidPreferenceManager
import androidx.test.core.app.ApplicationProvider
import io.github.tabssh.storage.preferences.PreferenceManager
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class SyncSettingsPreferenceResetTest {

    @Test
    fun `reset sync enabled shows the registered default without keeping a custom value`() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        AndroidPreferenceManager.getDefaultSharedPreferences(context).edit().clear().commit()
        val preferences = PreferenceManager(context)
        preferences.setSyncEnabled(true)
        assertTrue(preferences.isUserOverride(PreferenceManager.KEY_SYNC_ENABLED))

        var displayedValue: Boolean? = null
        val enabled = resetSyncEnabledToDefault(preferences) { displayedValue = it }

        assertFalse(enabled)
        assertEquals(false, displayedValue)
        assertFalse(preferences.isSyncEnabled())
        assertFalse(preferences.isUserOverride(PreferenceManager.KEY_SYNC_ENABLED))
    }
}
