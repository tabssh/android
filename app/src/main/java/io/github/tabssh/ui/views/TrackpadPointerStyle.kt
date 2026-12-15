package io.github.tabssh.ui.views

/**
 * How the trackpad pointer is drawn so it stays visible for everyone (AI.md PART 7, Accessibility): a UI part
 * needs 3:1 against what is behind it, and the pointer sits on arbitrary terminal themes and text.
 */
object TrackpadPointerStyle {

    private const val WHITE = 0xFFFFFFFF.toInt()
    private const val BLACK = 0xFF000000.toInt()

    /** Smallest pointer, in dp, however small the terminal font is. */
    const val MIN_SIZE_DP = 24f

    /** Growth of the pointer and its outline when high contrast or large touch targets is on. */
    const val ENHANCED_SCALE = 1.5f

    /** Fill of the pointer: black or white, whichever contrasts more with [background]; always above 4.5:1. */
    fun fillColor(background: Int): Int =
        if (contrast(WHITE, background) >= contrast(BLACK, background)) WHITE else BLACK

    /** WCAG 2.1 contrast ratio of two colours, 1.0 to 21.0. */
    fun contrast(a: Int, b: Int): Double {
        val la = luminance(a)
        val lb = luminance(b)
        return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
    }

    private fun luminance(color: Int): Double {
        fun channel(v: Int): Double {
            val c = v / 255.0
            return if (c <= 0.03928) c / 12.92 else Math.pow((c + 0.055) / 1.055, 2.4)
        }
        return 0.2126 * channel((color shr 16) and 0xFF) + 0.7152 * channel((color shr 8) and 0xFF) + 0.0722 * channel(color and 0xFF)
    }

    /** Outline of the pointer: the opposite of the fill, so the shape holds over text of either colour. */
    fun outlineColor(background: Int): Int = if (fillColor(background) == WHITE) BLACK else WHITE

    /** Edge of the pointer's bounding box in px. */
    fun sizePx(cellHeight: Float, density: Float, enhanced: Boolean): Float {
        val base = maxOf(cellHeight * 1.15f, MIN_SIZE_DP * density)
        return if (enhanced) base * ENHANCED_SCALE else base
    }

    /** Outline width in px. */
    fun outlineWidthPx(density: Float, enhanced: Boolean): Float = density * if (enhanced) 2.5f else 1.5f
}
