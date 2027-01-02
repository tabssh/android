package io.github.tabssh.ui.activities

import android.view.View
import android.widget.TextView
import com.google.android.material.materialswitch.MaterialSwitch
import io.github.tabssh.R
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SyncSettingsReadinessUiTest {

    @Test
    fun missingLocationAndPasswordShowsRequirementsAndDisablesSync() {
        val activity = Robolectric.buildActivity(SyncSettingsActivity::class.java).setup().get()

        activity.renderReadinessState(hasLocation = false, hasPassword = false, isEnabled = false)

        val enableSync = activity.findViewById<MaterialSwitch>(R.id.switch_sync_enabled)
        val hint = activity.findViewById<TextView>(R.id.text_toggle_hint)
        val status = activity.findViewById<TextView>(R.id.text_status_subtitle)
        assertFalse(enableSync.isEnabled)
        assertEquals(activity.getString(R.string.sync_settings_toggle_hint_location_and_password), hint.text)
        assertTrue(status.text.contains(activity.getString(R.string.sync_settings_status_bullet_choose_location)))
        assertTrue(status.text.contains(activity.getString(R.string.sync_settings_status_bullet_set_password)))
    }

    @Test
    fun configuredSyncShowsReadyAndEnablesSyncControl() {
        val activity = Robolectric.buildActivity(SyncSettingsActivity::class.java).setup().get()

        activity.renderReadinessState(hasLocation = true, hasPassword = true, isEnabled = false)

        val enableSync = activity.findViewById<MaterialSwitch>(R.id.switch_sync_enabled)
        val hint = activity.findViewById<TextView>(R.id.text_toggle_hint)
        val statusTitle = activity.findViewById<TextView>(R.id.text_status_title)
        val status = activity.findViewById<TextView>(R.id.text_status_subtitle)
        val options = activity.findViewById<View>(R.id.section_options)
        assertTrue(enableSync.isEnabled)
        assertEquals(activity.getString(R.string.sync_settings_toggle_hint_ready), hint.text)
        assertEquals(activity.getString(R.string.sync_settings_status_ready), statusTitle.text)
        assertEquals(activity.getString(R.string.sync_settings_status_ready_subtitle), status.text)
        assertEquals(View.GONE, options.visibility)
    }

    @Test
    fun syncLocationProviderLookupRunsOffMainThread() {
        val sourcePath = "app/src/main/java/io/github/tabssh/ui/activities/SyncSettingsActivity.kt"
        val source = projectFile(sourcePath).readText()
        val refresh = source.substringAfter("private fun refresh() {")
            .substringBefore("internal fun renderReadinessState(")
        val lookup = source.substringAfter("private fun updateLocationName(")
            .substringBefore("internal fun renderReadinessState(")

        assertFalse("refresh must not synchronously query the SAF provider", refresh.contains("getSyncLocationName"))
        assertTrue("SAF provider lookup must run on Dispatchers.IO", lookup.contains("withContext(Dispatchers.IO)"))
    }

    private fun projectFile(path: String): File = listOf(File(path), File("../$path")).firstOrNull { it.isFile }
        ?: error("$path not found from ${File(".").absoluteFile}")
}
