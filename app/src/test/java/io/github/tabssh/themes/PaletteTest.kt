package io.github.tabssh.themes

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import io.github.tabssh.R
import io.github.tabssh.themes.definitions.Theme
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The UI palette is the token table of AI.md PART 7 ("Color tokens → Material 3 ColorScheme"): every role has exactly
 * the spec's hex in the light and the dark theme, every text pair meets 4.5:1, and every control border and icon
 * meets 3:1. A palette change is made in the spec's table and in res/values(-night)/colors.xml in the same task.
 */
@RunWith(RobolectricTestRunner::class)
class PaletteTest {

    private class Palette(val name: String, val roles: Map<Int, Int>)

    private fun hex(value: String) = 0xFF000000.toInt() or value.removePrefix("#").toInt(16)

    // Role resource to the light hex and the dark hex written in the spec's table.
    private val spec: List<Triple<Int, String, String>> = listOf(
        Triple(R.color.surface, "#ffffff", "#282a36"),
        Triple(R.color.surface_variant, "#f6f8fa", "#21222c"),
        Triple(R.color.surface_container, "#ffffff", "#2b2d3a"),
        Triple(R.color.surface_container_high, "#eff2f5", "#343746"),
        Triple(R.color.surface_container_highest, "#e6eaef", "#44475a"),
        Triple(R.color.on_surface, "#1f2328", "#f8f8f2"),
        Triple(R.color.on_surface_variant, "#59636e", "#b8c0e0"),
        Triple(R.color.outline, "#59636e", "#abb3c8"),
        Triple(R.color.outline_variant, "#818b98", "#959bad"),
        Triple(R.color.primary, "#0969da", "#e0c7ff"),
        Triple(R.color.on_primary, "#ffffff", "#282a36"),
        Triple(R.color.primary_container, "#e1edfb", "#444254"),
        Triple(R.color.on_primary_container, "#0550ae", "#e0c7ff"),
        Triple(R.color.secondary, "#1a7f37", "#50fa7b"),
        Triple(R.color.on_secondary, "#ffffff", "#282a36"),
        Triple(R.color.tertiary, "#8250df", "#ffb3d9"),
        Triple(R.color.on_tertiary, "#ffffff", "#282a36"),
        Triple(R.color.error, "#d1242f", "#ffb3b3"),
        Triple(R.color.on_error, "#ffffff", "#282a36"),
        Triple(R.color.error_container, "#f9e5e6", "#483f49"),
        Triple(R.color.on_error_container, "#a40e26", "#ffb3b3"),
        Triple(R.color.scrim, "#000000", "#000000"),
        Triple(R.color.status_success, "#116329", "#50fa7b"),
        Triple(R.color.status_success_container, "#e4f0e7", "#2e4940"),
        Triple(R.color.status_success_border, "#1a7f37", "#50fa7b"),
        Triple(R.color.status_warning, "#7d4e00", "#ffb86c"),
        Triple(R.color.status_warning_container, "#f3ede0", "#483f3e"),
        Triple(R.color.status_warning_border, "#7d4e00", "#ffb86c"),
        Triple(R.color.status_info, "#0550ae", "#8be9fd"),
        Triple(R.color.status_info_container, "#e1edfb", "#374754"),
        Triple(R.color.status_info_border, "#0969da", "#8be9fd")
    )

    // Text on its background, 4.5:1.
    private val textPairs: List<Pair<Int, Int>> = listOf(
        R.color.on_surface to R.color.surface,
        R.color.on_surface to R.color.surface_variant,
        R.color.on_surface to R.color.surface_container,
        R.color.on_surface to R.color.surface_container_high,
        R.color.on_surface to R.color.surface_container_highest,
        R.color.on_surface_variant to R.color.surface,
        R.color.on_surface_variant to R.color.surface_variant,
        R.color.on_surface_variant to R.color.surface_container,
        R.color.on_surface_variant to R.color.surface_container_high,
        R.color.on_surface_variant to R.color.surface_container_highest,
        R.color.primary to R.color.surface,
        R.color.primary to R.color.surface_variant,
        R.color.primary to R.color.surface_container,
        R.color.on_primary to R.color.primary,
        R.color.on_primary_container to R.color.primary_container,
        R.color.on_secondary to R.color.secondary,
        R.color.secondary to R.color.surface,
        R.color.on_tertiary to R.color.tertiary,
        R.color.tertiary to R.color.surface,
        R.color.on_error to R.color.error,
        R.color.error to R.color.surface,
        R.color.on_error_container to R.color.error_container,
        R.color.status_success to R.color.status_success_container,
        R.color.status_warning to R.color.status_warning_container,
        R.color.status_info to R.color.status_info_container,
        R.color.status_error to R.color.status_error_container,
        R.color.status_overdue to R.color.status_overdue_container,
        R.color.status_neutral to R.color.status_neutral_container,
        R.color.status_success to R.color.surface,
        R.color.status_warning to R.color.surface,
        R.color.status_info to R.color.surface,
        R.color.status_error to R.color.surface,
        R.color.status_overdue to R.color.surface
    )

    // Control borders and icons on their background, 3:1.
    private val uiPairs: List<Pair<Int, Int>> = listOf(
        R.color.outline to R.color.surface,
        R.color.outline to R.color.surface_variant,
        R.color.outline to R.color.surface_container,
        R.color.outline to R.color.surface_container_high,
        R.color.outline to R.color.surface_container_highest,
        R.color.status_success_border to R.color.status_success_container,
        R.color.status_warning_border to R.color.status_warning_container,
        R.color.status_info_border to R.color.status_info_container,
        R.color.primary to R.color.surface
    )

    private fun color(resource: Int) =
        ApplicationProvider.getApplicationContext<Application>().getColor(resource)

    private fun name(resource: Int) =
        ApplicationProvider.getApplicationContext<Application>().resources.getResourceEntryName(resource)

    private fun contrast(foreground: Int, background: Int) = Theme.calculateContrastRatio(foreground, background)

    private fun assertPalette(dark: Boolean) {
        for ((resource, light, night) in spec) {
            assertEquals(hex(if (dark) night else light), color(resource), "role ${name(resource)}")
        }
        for ((fg, bg) in textPairs) {
            val ratio = contrast(color(fg), color(bg))
            assertTrue(ratio >= 4.5, "text pair ${name(fg)} on ${name(bg)} is $ratio")
        }
        for ((fg, bg) in uiPairs) {
            val ratio = contrast(color(fg), color(bg))
            assertTrue(ratio >= 3.0, "ui pair ${name(fg)} on ${name(bg)} is $ratio")
        }
    }

    @Test
    @Config(qualifiers = "notnight")
    fun `the light theme is the spec table and meets contrast`() = assertPalette(dark = false)

    @Test
    @Config(qualifiers = "night")
    fun `the dark theme is the spec table and meets contrast`() = assertPalette(dark = true)
}
