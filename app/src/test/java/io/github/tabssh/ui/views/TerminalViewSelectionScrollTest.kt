package io.github.tabssh.ui.views

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.termux.terminal.TerminalEmulator
import com.termux.terminal.TerminalOutput
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals

/**
 * A selection can reach text that is not on the screen: holding a handle at the top or bottom edge scrolls the
 * scrollback under it, and the selection stays on the text it was placed on. Copying inside a pane rejoins a line the
 * program wrapped at the pane edge instead of cutting it in two.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class TerminalViewSelectionScrollTest {

    private val gridTop = 10f
    private val gridHeight = 400f
    private val cell = 20f

    private fun step(y: Float) = TerminalView.selectionScrollStep(y, gridTop, gridHeight, cell)

    @Test
    fun `a finger away from both edges does not scroll`() {
        assertEquals(0, step(gridTop + gridHeight / 2))
        assertEquals(0, step(gridTop + 31f))
        assertEquals(0, step(gridTop + gridHeight - 31f))
    }

    @Test
    fun `a finger in the top zone scrolls toward older content, faster the closer it gets`() {
        assertEquals(1, step(gridTop + 29f))
        assertEquals(2, step(gridTop + 12f))
        assertEquals(3, step(gridTop))
        assertEquals(3, step(gridTop - 200f))
    }

    @Test
    fun `a finger in the bottom zone scrolls toward newer content`() {
        assertEquals(-1, step(gridTop + gridHeight - 29f))
        assertEquals(-3, step(gridTop + gridHeight))
        assertEquals(-3, step(gridTop + gridHeight + 200f))
    }

    @Test
    fun `an unmeasured view never scrolls`() {
        assertEquals(0, TerminalView.selectionScrollStep(0f, 0f, 0f, 0f))
    }

    // ── the selection follows the content ────────────────────────────────────

    private fun silentOutput() = object : TerminalOutput() {
        override fun write(data: ByteArray?, offset: Int, count: Int) = Unit
        override fun titleChanged(oldTitle: String?, newTitle: String?) = Unit
        override fun onCopyTextToClipboard(text: String?) = Unit
        override fun onPasteTextFromClipboard() = Unit
        override fun onBell() = Unit
        override fun onColorsChanged() = Unit
    }

    private fun setField(view: TerminalView, name: String, value: Any?) {
        val field = TerminalView::class.java.getDeclaredField(name)
        field.isAccessible = true
        field.set(view, value)
    }

    private fun getField(view: TerminalView, name: String): Any? =
        TerminalView::class.java.getDeclaredField(name).apply { isAccessible = true }.get(view)

    private fun measuredView(rows: Int, cols: Int): TerminalView {
        val view = TerminalView(ApplicationProvider.getApplicationContext<Application>())
        view.initialize(rows, cols)
        setField(view, "cellHeight", cell)
        setField(view, "cellWidth", 10f)
        return view
    }

    private fun gridTopOf(view: TerminalView): Float =
        TerminalView::class.java.getDeclaredMethod("getGridTop").apply { isAccessible = true }.invoke(view) as Float

    @Test
    fun `holding the focus handle at the top edge scrolls and keeps both handles on their text`() {
        val view = measuredView(rows = 10, cols = 20)
        view.maxScrollPxOverride = 1000
        setField(view, "selectionActive", true)
        setField(view, "selectionDragHandle", 1)
        setField(view, "selectionAnchorRow", 6)
        setField(view, "selectionAnchorCol", 4)
        setField(view, "selectionFocusRow", 2)
        setField(view, "selectionFocusCol", 7)
        setField(view, "selectionTouchX", 15f)
        // The very top of the grid: three rows per step.
        setField(view, "selectionTouchY", gridTopOf(view))

        (getField(view, "selectionAutoScroll") as Runnable).run()

        // The content moved down three rows: the anchor text is now on row 9, and the focus handle sits at the
        // finger, on the top row, at the column under it.
        assertEquals(3 * cell, getField(view, "scrollYf") as Float)
        assertEquals(9, getField(view, "selectionAnchorRow"))
        assertEquals(4, getField(view, "selectionAnchorCol"))
        assertEquals(0, getField(view, "selectionFocusRow"))
        assertEquals(1, getField(view, "selectionFocusCol"))
    }

    @Test
    fun `the bottom edge scrolls toward newer content and stops at the newest line`() {
        val view = measuredView(rows = 10, cols = 20)
        view.maxScrollPxOverride = 1000
        setField(view, "scrollYf", 2 * cell)
        setField(view, "selectionActive", true)
        setField(view, "selectionDragHandle", 1)
        setField(view, "selectionAnchorRow", 3)
        setField(view, "selectionFocusRow", 8)
        setField(view, "selectionTouchX", 15f)
        setField(view, "selectionTouchY", gridTopOf(view) + 10 * cell)

        (getField(view, "selectionAutoScroll") as Runnable).run()

        // Only two rows of scrollback were left to reveal, so the content moved up by two.
        assertEquals(0f, getField(view, "scrollYf") as Float)
        assertEquals(1, getField(view, "selectionAnchorRow"))
    }

    @Test
    fun `with nothing to scroll the selection is left alone`() {
        val view = measuredView(rows = 10, cols = 20)
        view.maxScrollPxOverride = 0
        setField(view, "selectionActive", true)
        setField(view, "selectionDragHandle", 1)
        setField(view, "selectionAnchorRow", 3)
        setField(view, "selectionFocusRow", 5)
        setField(view, "selectionTouchY", gridTopOf(view))

        (getField(view, "selectionAutoScroll") as Runnable).run()

        assertEquals(3, getField(view, "selectionAnchorRow"))
        assertEquals(5, getField(view, "selectionFocusRow"))
    }

    // ── copying a line the program wrapped at the pane edge ──────────────────

    private val cols = 60
    private val rows = 12
    private val border = '│'

    private fun at(row: Int, col: Int) = "\u001b[${row + 1};${col + 1}H"

    /** A right border on every row at column 53 and the pane's text starting at column 15; [lines] go on rows 2, 3, 4... */
    private fun paneView(lines: List<String>): TerminalView {
        val view = TerminalView(ApplicationProvider.getApplicationContext<Application>())
        view.initialize(rows, cols)
        view.paneDetectionOverride = true
        val emulator = TerminalEmulator(silentOutput(), cols, rows, 200, null)
        val script = StringBuilder()
        for (r in 0 until rows) {
            script.append(at(r, 53)).append(border)
            if (r >= 6) script.append(at(r, 14)).append(border)
        }
        lines.forEachIndexed { i, line -> script.append(at(2 + i, 15)).append(line) }
        val bytes = script.toString().toByteArray(Charsets.UTF_8)
        emulator.append(bytes, bytes.size)
        setField(view, "termuxBuffer", emulator.screen)
        setField(view, "terminalBuffer", null)
        return view
    }

    private fun selectRows(view: TerminalView, startRow: Int, startCol: Int, endRow: Int, endCol: Int): String? {
        setField(view, "selectionAnchorRow", startRow)
        setField(view, "selectionAnchorCol", startCol)
        setField(view, "selectionFocusRow", endRow)
        setField(view, "selectionFocusCol", endCol)
        setField(view, "selectionActive", true)
        TerminalView::class.java.getDeclaredMethod("beginSelectionState").apply { isAccessible = true }.invoke(view)
        return view.getSelectedText()
    }

    @Test
    fun `a link wrapped at the pane edge is copied as one piece`() {
        val url = "https://example.com/" + "a".repeat(30)
        val view = paneView(listOf(url.take(38), url.drop(38)))

        assertEquals(url, selectRows(view, 2, 15, 3, 15 + url.length - 39))
    }

    @Test
    fun `a sentence wrapped between words is copied with the space the wrap dropped`() {
        val first = "ab ".repeat(12) + "ab"
        val view = paneView(listOf(first, "cd ef"))

        assertEquals("$first cd ef", selectRows(view, 2, 15, 3, 19))
    }

    @Test
    fun `separate lines stay on separate lines`() {
        val view = paneView(listOf("first", "second", "third"))

        assertEquals("first\nsecond\nthird", selectRows(view, 2, 15, 4, 19))
    }
}
