package io.github.tabssh.ui.views

import android.content.Context
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import io.github.tabssh.R
import kotlin.math.max

/**
 * The sections of a form in one column, or in [columns] columns when the window is wide (AI.md PART 7: a settings
 * form is two columns from the expanded width). Children keep their order: the first column is filled until it
 * holds about its share of the total height, then the next. With one column it stacks its children like a vertical
 * [LinearLayout] (margins and a horizontal layout_gravity are honoured; weights are not).
 */
class ColumnsLayout @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = 0
) : ViewGroup(context, attrs, defStyleAttr) {

    private val columns: Int
    private val gap: Int

    /** The column each child was placed in by the last measure, and the height of every column. */
    private var columnOf = IntArray(0)
    private var columnTop = IntArray(0)

    init {
        val a = context.obtainStyledAttributes(attrs, R.styleable.ContentWidth)
        val res = a.getResourceId(R.styleable.ContentWidth_columnsRes, 0)
        columns = if (res != 0) context.resources.getInteger(res).coerceAtLeast(1) else 1
        gap = a.getDimensionPixelSize(R.styleable.ContentWidth_columnGap, resources.getDimensionPixelSize(R.dimen.space_md))
        a.recycle()
    }

    override fun generateLayoutParams(attrs: AttributeSet?): LayoutParams = LinearLayout.LayoutParams(context, attrs)

    override fun generateDefaultLayoutParams(): LayoutParams =
        LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)

    override fun generateLayoutParams(p: LayoutParams): LayoutParams = LinearLayout.LayoutParams(p)

    override fun checkLayoutParams(p: LayoutParams): Boolean = p is LinearLayout.LayoutParams

    /** How many columns the visible children are laid out in at the current window width. */
    val effectiveColumns: Int get() = if (visibleChildren().size < 2) 1 else columns.coerceAtMost(visibleChildren().size)

    private fun visibleChildren(): List<View> = (0 until childCount).map { getChildAt(it) }.filter { it.visibility != GONE }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val inner = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
        val kids = visibleChildren()
        val n = if (kids.size < 2) 1 else columns.coerceAtMost(kids.size)
        val columnWidth = (inner - gap * (n - 1)) / n
        var total = 0
        val heights = IntArray(kids.size)
        for ((i, child) in kids.withIndex()) {
            val lp = child.layoutParams as LinearLayout.LayoutParams
            val childWidth = MeasureSpec.makeMeasureSpec(
                (columnWidth - lp.leftMargin - lp.rightMargin).coerceAtLeast(0),
                if (lp.width == LayoutParams.MATCH_PARENT) MeasureSpec.EXACTLY else MeasureSpec.AT_MOST
            )
            val childHeight = getChildMeasureSpec(MeasureSpec.UNSPECIFIED, 0, lp.height)
            child.measure(childWidth, childHeight)
            heights[i] = child.measuredHeight + lp.topMargin + lp.bottomMargin
            total += heights[i]
        }
        columnOf = IntArray(childCount) { 0 }
        columnTop = IntArray(childCount) { 0 }
        val columnHeights = IntArray(n)
        var column = 0
        var filled = 0
        for ((i, child) in kids.withIndex()) {
            // Move on to the next column once this one holds its share of the height.
            if (column < n - 1 && filled > 0 && filled + heights[i] / 2 > total * (column + 1) / n) column++
            columnOf[indexOfChild(child)] = column
            columnTop[indexOfChild(child)] = columnHeights[column]
            columnHeights[column] += heights[i]
            filled += heights[i]
        }
        val height = (columnHeights.maxOrNull() ?: 0) + paddingTop + paddingBottom
        setMeasuredDimension(
            resolveSize(MeasureSpec.getSize(widthMeasureSpec), widthMeasureSpec),
            resolveSize(max(height, suggestedMinimumHeight), heightMeasureSpec)
        )
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val kids = visibleChildren()
        val n = if (kids.size < 2) 1 else columns.coerceAtMost(kids.size)
        val inner = (r - l) - paddingLeft - paddingRight
        val columnWidth = (inner - gap * (n - 1)) / n
        val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
        for (child in kids) {
            val lp = child.layoutParams as LinearLayout.LayoutParams
            val index = indexOfChild(child)
            val slot = if (rtl) n - 1 - columnOf[index] else columnOf[index]
            val columnLeft = paddingLeft + slot * (columnWidth + gap)
            val room = columnWidth - lp.leftMargin - lp.rightMargin - child.measuredWidth
            val gravity = Gravity.getAbsoluteGravity(lp.gravity, layoutDirection) and Gravity.HORIZONTAL_GRAVITY_MASK
            val offset = when (gravity) {
                Gravity.CENTER_HORIZONTAL -> room / 2
                Gravity.RIGHT -> room
                else -> 0
            }
            val left = columnLeft + lp.leftMargin + offset
            val top = paddingTop + columnTop[index] + lp.topMargin
            child.layout(left, top, left + child.measuredWidth, top + child.measuredHeight)
        }
    }
}
