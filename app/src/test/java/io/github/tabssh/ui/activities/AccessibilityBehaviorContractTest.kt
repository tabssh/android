package io.github.tabssh.ui.activities

import io.github.tabssh.R
import io.github.tabssh.utils.sanitizeAccessibilityText
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Guards the app wiring for the accessibility behaviors defined in AI.md PART 7. */
@RunWith(RobolectricTestRunner::class)
class AccessibilityBehaviorContractTest {
    private fun projectFile(path: String): File = listOf(File(path), File("../$path")).firstOrNull { it.isFile }
        ?: error("$path not found from ${File(".").absoluteFile}")

    @Test
    fun activeSessionConnectionOutcomesAreAnnouncedToTalkBack() {
        val source = projectFile("app/src/main/java/io/github/tabssh/ui/activities/TabTerminalActivity.kt").readText()
        val stateListener = source.substringAfter("override fun onTabConnectionStateChanged")
            .substringBefore("tabManagerListener = listener")

        assertTrue(stateListener.contains("state == ConnectionState.CONNECTED"))
        assertTrue(stateListener.contains("state == ConnectionState.ERROR"))
        assertTrue(stateListener.contains("tab === tabManager.getActiveTab()"))
        assertTrue(stateListener.contains("showAccessibleSnackbar("))
        assertTrue(source.contains("Snackbar.make(content, message, Snackbar.LENGTH_LONG)"))
    }

    @Test
    fun highContrastPreferenceAppliesTheThemeOverlayToExistingThemeRoles() {
        val activitySource = projectFile("app/src/main/java/io/github/tabssh/ui/activities/TabSSHActivity.kt").readText()
        val preferenceXml = projectFile("app/src/main/res/xml/preferences_general.xml").readText()
        val themeXml = projectFile("app/src/main/res/values/themes.xml").readText()

        assertTrue(preferenceXml.contains("android:key=\"a11y.high_contrast\""))
        assertTrue(activitySource.contains("preferencesManager.isHighContrastMode()"))
        assertTrue(activitySource.contains("theme.applyStyle(R.style.ThemeOverlay_TabSSH_HighContrast, true)"))
        assertTrue(themeXml.contains("<style name=\"ThemeOverlay.TabSSH.HighContrast\""))
        assertTrue(themeXml.contains("<item name=\"colorOnSurfaceVariant\">?attr/colorOnSurface</item>"))
        assertTrue(themeXml.contains("<item name=\"colorOutlineVariant\">?attr/colorOnSurface</item>"))
        assertTrue(R.style.ThemeOverlay_TabSSH_HighContrast != 0)
    }

    @Test
    fun terminalHardwareShortcutsKeepTabNavigationAndPrimaryCommandsReachable() {
        val source = projectFile("app/src/main/java/io/github/tabssh/ui/activities/TabTerminalActivity.kt").readText()
        val keyHandler = source.substringAfter("override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean")
            .substringBefore("/**\n     * Get the currently active terminal view")

        assertTrue(keyHandler.contains("KeyEvent.KEYCODE_TAB"))
        assertTrue(keyHandler.contains("tabManager.switchToNextTab()"))
        assertTrue(keyHandler.contains("tabManager.switchToPreviousTab()"))
        assertTrue(keyHandler.contains("KeyEvent.KEYCODE_T"))
        assertTrue(keyHandler.contains("KeyEvent.KEYCODE_K"))
        assertTrue(keyHandler.contains("activeTerminal?.onKeyDown(keyCode, event) ?: super.onKeyDown(keyCode, event)"))
    }

    @Test
    fun accessibilityAnnouncementsStripMarkupAndDecodeEntities() {
        assertEquals("Transfer complete & ready", sanitizeAccessibilityText("<b>Transfer complete</b> &amp; ready"))
    }
}
