package io.github.tabssh.ui.views

import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import org.junit.Test

/** The trackpad pointer meets the 3:1 contrast of a UI part on any terminal background, and never shrinks below 24dp. */
class TrackpadPointerStyleTest {

    private val backgrounds = listOf(
        0xFF000000.toInt(),
        0xFFFFFFFF.toInt(),
        0xFF282A36.toInt(),
        0xFF808080.toInt(),
        0xFF777777.toInt(),
        0xFF1E66F5.toInt(),
        0xFFFFD700.toInt(),
        0xFF2E7D32.toInt()
    )

    @Test
    fun `fill contrasts with the background at least 3 to 1 on every theme colour`() {
        for (bg in backgrounds) {
            val fill = TrackpadPointerStyle.fillColor(bg)
            assertTrue(TrackpadPointerStyle.contrast(fill, bg) >= 4.5, "fill on #${Integer.toHexString(bg)}")
        }
    }

    @Test
    fun `outline is the opposite of the fill`() {
        for (bg in backgrounds) {
            assertNotEquals(TrackpadPointerStyle.fillColor(bg), TrackpadPointerStyle.outlineColor(bg))
        }
    }

    @Test
    fun `dark backgrounds get a white pointer and light ones a black pointer`() {
        assertEquals(0xFFFFFFFF.toInt(), TrackpadPointerStyle.fillColor(0xFF000000.toInt()))
        assertEquals(0xFF000000.toInt(), TrackpadPointerStyle.fillColor(0xFFFFFFFF.toInt()))
    }

    @Test
    fun `size never drops below the minimum and grows when enhanced`() {
        val density = 2f
        assertEquals(TrackpadPointerStyle.MIN_SIZE_DP * density, TrackpadPointerStyle.sizePx(10f, density, false))
        val normal = TrackpadPointerStyle.sizePx(60f, density, false)
        assertEquals(normal * TrackpadPointerStyle.ENHANCED_SCALE, TrackpadPointerStyle.sizePx(60f, density, true))
        assertTrue(TrackpadPointerStyle.outlineWidthPx(density, true) > TrackpadPointerStyle.outlineWidthPx(density, false))
    }
}
