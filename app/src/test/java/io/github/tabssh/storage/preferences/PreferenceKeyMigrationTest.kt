package io.github.tabssh.storage.preferences

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * AI.md PART 5: the one-time move of every shipped key to the `{section}.{key}` scheme copies each value with its
 * type, deletes the old key, keeps a value already set under the new name, and runs once.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class PreferenceKeyMigrationTest {

    private val scheme = Regex("^[a-z][a-z0-9_]*(\\.[a-z0-9_]+)+$")

    private fun prefs() = NamedPreferences.open(ApplicationProvider.getApplicationContext<Application>(), "migration_test")
        .also { it.edit().clear().commit() }

    @Test
    fun `every new key follows the scheme and no two old keys share one`() {
        val pairs = PreferenceKeys.LEGACY_TO_CURRENT
        for ((old, new) in pairs) assertTrue(scheme.matches(new), "$old -> $new is not {section}.{key}")
        assertEquals(pairs.size, pairs.values.toSet().size, "two old keys map to one new key")
        assertTrue(scheme.matches(PreferenceKeys.SCHEME_VERSION_KEY))
    }

    @Test
    fun `values keep their type and the old keys are deleted`() {
        val p = prefs()
        p.edit()
            .putBoolean("sync_enabled", true)
            .putString("terminal_font_size", "18")
            .putInt("tab_swipe_edge_dp", 24)
            .putLong("sync_last_time", 99L)
            .commit()
        val moved = PreferenceKeyMigration.run(p)
        assertTrue(moved >= 4)
        assertEquals(true, p.getBoolean("sync.enabled", false))
        assertEquals("18", p.getString("terminal.font_size", null))
        assertEquals(24, p.getInt("ui.swipe_edge_dp", 0))
        assertEquals(99L, p.getLong("sync.last_time", 0L))
        for (old in listOf("sync_enabled", "terminal_font_size", "tab_swipe_edge_dp", "sync_last_time")) {
            assertFalse(p.contains(old), "$old was not deleted")
        }
        assertEquals(PreferenceKeys.SCHEME_VERSION, p.getInt(PreferenceKeys.SCHEME_VERSION_KEY, 0))
    }

    @Test
    fun `every legacy key moves to its new name`() {
        val p = prefs()
        val edit = p.edit()
        for (old in PreferenceKeys.LEGACY_TO_CURRENT.keys) edit.putString(old, "v:$old")
        edit.commit()
        PreferenceKeyMigration.run(p)
        for ((old, new) in PreferenceKeys.LEGACY_TO_CURRENT) {
            assertEquals("v:$old", p.getString(new, null), "$old -> $new")
            assertFalse(p.contains(old), "$old still present")
        }
    }

    @Test
    fun `a value already set under the new name wins and the run happens once`() {
        val p = prefs()
        p.edit().putBoolean("sync_wifi_only", true).putBoolean("sync.wifi_only", false).commit()
        PreferenceKeyMigration.run(p)
        assertFalse(p.getBoolean("sync.wifi_only", true))
        p.edit().putBoolean("sync_wifi_only", true).commit()
        assertEquals(0, PreferenceKeyMigration.run(p))
        assertTrue(p.contains("sync_wifi_only"))
    }
}
