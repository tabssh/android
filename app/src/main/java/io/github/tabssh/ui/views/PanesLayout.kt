package io.github.tabssh.ui.views

import io.github.tabssh.R

/**
 * How a Panes group arranges its windows. Stored as a string on
 * [io.github.tabssh.storage.database.entities.PaneGroup.splitDirection] (the column keeps its old name so no
 * migration is needed). Groups saved before layouts could be chosen hold `horizontal` or `vertical`; those only ever
 * applied to exactly 2 windows and are read through [resolve].
 */
object PanesLayout {
    const val GRID = "grid"
    const val ROW = "row"
    const val COLUMN = "column"
    const val MAIN_LEFT = "main_left"
    const val MAIN_TOP = "main_top"

    /** Every layout the user can pick, in the order the pickers list them. */
    val ALL = listOf(GRID, ROW, COLUMN, MAIN_LEFT, MAIN_TOP)

    /** Layouts the user picked on purpose; they apply on a phone too, where the auto grid stacks. */
    private val EXPLICIT = setOf(ROW, COLUMN, MAIN_LEFT, MAIN_TOP)

    fun labelRes(layout: String): Int = when (layout) {
        ROW -> R.string.pane_layout_row
        COLUMN -> R.string.pane_layout_column
        MAIN_LEFT -> R.string.pane_layout_main_left
        MAIN_TOP -> R.string.pane_layout_main_top
        else -> R.string.pane_layout_grid
    }

    /** The layout in force for [count] windows, mapping the legacy `horizontal`/`vertical` values. */
    fun resolve(stored: String?, count: Int): String {
        if (stored != null && stored in ALL) return stored
        if (stored == "vertical" && count == 2) return COLUMN
        return if (count == 2) ROW else GRID
    }

    /** True when the user chose this layout, so a narrow screen must honour it instead of stacking. */
    fun isExplicit(stored: String?): Boolean = stored in EXPLICIT

    /** A tile's bounds in pixels inside the grid. */
    data class Cell(val left: Int, val top: Int, val right: Int, val bottom: Int)

    /** Where each of [count] tiles goes inside a [width] x [height] area, in tile order. */
    fun cells(layout: String, count: Int, width: Int, height: Int): List<Cell> {
        if (count <= 0 || width <= 0 || height <= 0) return emptyList()
        if (count == 1) return listOf(Cell(0, 0, width, height))
        return when (layout) {
            ROW -> rowCells(count, 0, 0, width, height)
            COLUMN -> columnCells(count, 0, 0, width, height)
            MAIN_LEFT -> {
                val split = width / 2
                listOf(Cell(0, 0, split, height)) + columnCells(count - 1, split, 0, width, height)
            }
            MAIN_TOP -> {
                val split = height / 2
                listOf(Cell(0, 0, width, split)) + rowCells(count - 1, 0, split, width, height)
            }
            else -> gridCells(count, width, height)
        }
    }

    /** [count] tiles side by side across the area from [left] to [right], between [top] and [bottom]. */
    private fun rowCells(count: Int, left: Int, top: Int, right: Int, bottom: Int): List<Cell> =
        (0 until count).map { i ->
            Cell(left + (right - left) * i / count, top, left + (right - left) * (i + 1) / count, bottom)
        }

    /** [count] tiles stacked down the area from [top] to [bottom], between [left] and [right]. */
    private fun columnCells(count: Int, left: Int, top: Int, right: Int, bottom: Int): List<Cell> =
        (0 until count).map { i ->
            Cell(left, top + (bottom - top) * i / count, right, top + (bottom - top) * (i + 1) / count)
        }

    /** Near-square grid: 2 windows side by side, 3 and 4 in two rows, 5 and 6 in two rows of up to three. */
    private fun gridCells(count: Int, width: Int, height: Int): List<Cell> {
        val (rows, cols) = when (count) {
            2 -> 1 to 2
            3, 4 -> 2 to 2
            else -> 2 to 3
        }
        val out = ArrayList<Cell>(count)
        var index = 0
        for (row in 0 until rows) {
            val inRow = if (row == rows - 1) count - index else cols
            val top = height * row / rows
            val bottom = height * (row + 1) / rows
            out += rowCells(inRow, 0, top, width, bottom)
            index += inRow
        }
        return out
    }
}
