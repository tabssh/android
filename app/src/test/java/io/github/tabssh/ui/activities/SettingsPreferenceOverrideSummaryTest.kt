package io.github.tabssh.ui.activities

import androidx.preference.Preference
import androidx.test.core.app.ApplicationProvider
import io.github.tabssh.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SettingsPreferenceOverrideSummaryTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()

    @Test
    fun retainsExistingSummaryAndShowsCurrentOverrideState() {
        val preference = Preference(context).apply {
            summary = "Existing summary"
        }
        var isCustom = false

        installOverrideStatusSummary(preference, { isCustom }, context)
        val provider = requireNotNull(preference.summaryProvider)

        assertEquals(
            "Existing summary\n${context.getString(R.string.settings_preference_state_default)}",
            provider.provideSummary(preference)
        )

        isCustom = true
        preference.summary = "Updated summary"
        assertEquals(
            "Updated summary\n${context.getString(R.string.settings_preference_state_custom)}",
            provider.provideSummary(preference)
        )
    }

    @Test
    fun resetActionIsShownAndRunsOnlyForCustomSettings() {
        val preference = Preference(context)
        var isCustom = false
        var resetCount = 0

        installOverrideResetAction(preference, { isCustom }) { resetCount++ }

        assertFalse(preference.isVisible)
        preference.performClick()
        assertEquals(0, resetCount)

        isCustom = true
        installOverrideResetAction(preference, { isCustom }) { resetCount++ }

        assertTrue(preference.isVisible)
        preference.performClick()
        assertEquals(1, resetCount)
    }

    @Test
    fun resetActionVisibilityTracksOverrideChangesWhileThePageRemainsOpen() {
        val resetAction = Preference(context)
        val isCustom = mutableMapOf("ssh.connect_timeout" to false)
        val resetActions = mapOf("ssh.connect_timeout" to resetAction)

        updateOverrideResetActions(resetActions, null) { isCustom.getValue(it) }
        assertFalse(resetAction.isVisible)

        isCustom["ssh.connect_timeout"] = true
        updateOverrideResetActions(resetActions, "ssh.connect_timeout") { isCustom.getValue(it) }

        assertTrue(resetAction.isVisible)
    }
}
