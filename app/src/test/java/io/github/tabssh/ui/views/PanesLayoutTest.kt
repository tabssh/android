package io.github.tabssh.ui.views

import io.github.tabssh.storage.database.entities.PaneGroup
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PanesLayoutTest {

    private fun area(cells: List<PanesLayout.Cell>) = cells.sumOf { (it.right - it.left) * (it.bottom - it.top) }

    @Test
    fun `every layout fills the whole area for every pane count`() {
        for (layout in PanesLayout.ALL) {
            for (count in 1..6) {
                val cells = PanesLayout.cells(layout, count, 1200, 1000)
                assertEquals(count, cells.size, "$layout x $count")
                assertEquals(1200 * 1000, area(cells), "$layout x $count leaves a gap or overlaps")
            }
        }
    }

    @Test
    fun `closing a pane leaves the rest filling the area`() {
        val three = PanesLayout.cells(PanesLayout.GRID, 3, 1000, 1000)
        val two = PanesLayout.cells(PanesLayout.GRID, 2, 1000, 1000)
        assertEquals(1000 * 1000, area(three))
        assertEquals(1000 * 1000, area(two))
    }

    @Test
    fun `row puts panes side by side and column stacks them`() {
        val row = PanesLayout.cells(PanesLayout.ROW, 3, 900, 600)
        assertTrue(row.all { it.top == 0 && it.bottom == 600 })
        val column = PanesLayout.cells(PanesLayout.COLUMN, 3, 900, 600)
        assertTrue(column.all { it.left == 0 && it.right == 900 })
    }

    @Test
    fun `main layouts give the first pane half the area`() {
        val left = PanesLayout.cells(PanesLayout.MAIN_LEFT, 4, 1000, 800)
        assertEquals(PanesLayout.Cell(0, 0, 500, 800), left.first())
        val top = PanesLayout.cells(PanesLayout.MAIN_TOP, 4, 1000, 800)
        assertEquals(PanesLayout.Cell(0, 0, 1000, 400), top.first())
    }

    @Test
    fun `layouts saved before the choice existed keep their meaning`() {
        assertEquals(PanesLayout.ROW, PanesLayout.resolve("horizontal", 2))
        assertEquals(PanesLayout.COLUMN, PanesLayout.resolve("vertical", 2))
        assertEquals(PanesLayout.GRID, PanesLayout.resolve("horizontal", 3))
        assertEquals(PanesLayout.GRID, PanesLayout.resolve("vertical", 5))
        assertEquals(PanesLayout.MAIN_LEFT, PanesLayout.resolve("main_left", 3))
    }

    @Test
    fun `the chosen layout survives the sync and backup encoding`() {
        val json = Json { ignoreUnknownKeys = true }
        val group = PaneGroup(id = "g1", name = "dns", splitDirection = PanesLayout.MAIN_TOP)
        val back = json.decodeFromString<PaneGroup>(json.encodeToString(group))
        assertEquals(PanesLayout.MAIN_TOP, back.splitDirection)
    }
}
