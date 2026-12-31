package io.github.tabssh.ui.views

import androidx.preference.Preference
import androidx.preference.PreferenceGroup
import androidx.preference.SwitchPreferenceCompat
import androidx.test.core.app.ApplicationProvider
import io.github.tabssh.R
import io.github.tabssh.storage.preferences.PreferenceRegistry
import kotlin.test.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Real preference-screen rows covered by AI.md PART 7's Views switch-row rule. */
@RunWith(RobolectricTestRunner::class)
class UiSpecMatrixTest {

    private val context get() = ApplicationProvider.getApplicationContext<android.content.Context>()

    @Test
    fun `every boolean setting in a settings screen is inflated as a switch row`() {
        val manager = androidx.preference.PreferenceManager(context)
        val screens = R.xml::class.java.fields
            .filter { it.name.startsWith("preferences_") }
            .map { field ->
                field.name to manager.inflateFromResource(context, field.getInt(null), null)
            }
        val problems = mutableListOf<String>()
        var booleanRows = 0

        fun check(screen: String, preference: Preference) {
            val key = preference.key
            val isBooleanSetting = key != null && PreferenceRegistry.defaults[key] is Boolean
            if (isBooleanSetting) {
                booleanRows++
                if (preference !is SwitchPreferenceCompat) {
                    problems += "$screen/$key is ${preference.javaClass.simpleName}, not a switch row"
                }
            }
            if (preference is SwitchPreferenceCompat && !isBooleanSetting) {
                problems += "$screen/$key is a switch without a registered boolean setting"
            }
            if (preference is PreferenceGroup) {
                for (index in 0 until preference.preferenceCount) {
                    check(screen, preference.getPreference(index))
                }
            }
        }

        screens.forEach { (name, screen) -> check(name, screen) }

        assertTrue(booleanRows > 0, "No registered boolean settings were found in settings screens")
        assertTrue(problems.isEmpty(), problems.joinToString("\n"))
    }
}
