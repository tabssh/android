package io.github.tabssh.ui.views

import android.app.Application
import android.util.Xml
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.test.core.app.ApplicationProvider
import io.github.tabssh.R
import java.io.StringReader
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * AI.md PART 7, "Layouts by size class": a screen's content has one width per screen kind and is centered in a wider
 * window, and a form is one column on a phone and two from the expanded width. One density unit equals one pixel here.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ContentWidthViewsTest {

    private val context get() = ApplicationProvider.getApplicationContext<Application>()

    private fun exactly(px: Int) = View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY)

    private fun layout(view: View, width: Int, height: Int = 2000) {
        view.measure(exactly(width), exactly(height))
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
    }

    /** Lays [view] out at [width] and as tall as its content wants, like a form inside a scroll view. */
    private fun layoutWrapping(view: View, width: Int) {
        view.measure(exactly(width), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
    }

    private fun box(width: Int, height: Int) = View(context).apply {
        layoutParams = LinearLayout.LayoutParams(width, height)
    }

    private fun attrs(vararg pairs: Pair<Int, String>): android.util.AttributeSet {
        val attributes = pairs.joinToString(" ") { (attr, value) ->
            val name = context.resources.getResourceEntryName(attr)
            val escapedValue = value.replace("&", "&amp;").replace("\"", "&quot;")
            "app:$name=\"$escapedValue\""
        }
        val parser = Xml.newPullParser().apply {
            setInput(StringReader("<view xmlns:app=\"http://schemas.android.com/apk/res-auto\" $attributes />"))
            nextTag()
        }
        return Xml.asAttributeSet(parser)
    }

    @Test
    fun `content is limited to its width and centered in a wider window`() {
        val scroll = ContentWidthFrameLayout(context, attrs(R.attr.contentWidth to "400dp"))
        val child = View(context).apply { layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 50) }
        scroll.addView(child)

        layout(scroll, 1000)

        assertEquals(400, child.width)
        assertEquals(300, child.left)
    }

    @Test
    fun `content in a narrow window uses all of it`() {
        val scroll = ContentWidthFrameLayout(context, attrs(R.attr.contentWidth to "400dp"))
        val child = View(context).apply { layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 50) }
        scroll.addView(child)

        layout(scroll, 360)

        assertEquals(360, child.width)
        assertEquals(0, child.left)
    }

    @Test
    fun `a view with no width limit is left alone`() {
        val scroll = ContentWidthFrameLayout(context, attrs())
        val child = View(context).apply { layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 50) }
        scroll.addView(child)

        layout(scroll, 2000)

        assertEquals(2000, child.width)
    }

    @Test
    fun `a vertical list becomes a grid with the columns of the window width`() {
        val columnsRes = R.integer.list_columns
        val expected = context.resources.getInteger(columnsRes)
        val list = ContentWidthRecyclerView(context, attrs(R.attr.columnsRes to "@integer/list_columns"))

        list.layoutManager = LinearLayoutManager(context)

        if (expected > 1) {
            assertTrue(list.layoutManager is GridLayoutManager)
            assertEquals(expected, (list.layoutManager as GridLayoutManager).spanCount)
        } else {
            assertTrue(list.layoutManager is LinearLayoutManager && list.layoutManager !is GridLayoutManager)
        }
    }

    @Test
    @Config(qualifiers = "w900dp")
    fun `a list is three columns at the expanded width`() {
        val list = ContentWidthRecyclerView(context, attrs(R.attr.columnsRes to "@integer/list_columns"))

        list.layoutManager = LinearLayoutManager(context)

        assertEquals(3, (list.layoutManager as GridLayoutManager).spanCount)
    }

    private fun form(columnsQualifierWidth: Int, children: Int = 4): ColumnsLayout {
        val form = ColumnsLayout(context, attrs(R.attr.columnsRes to "@integer/form_columns", R.attr.columnGap to "20dp"))
        repeat(children) { form.addView(box(ViewGroup.LayoutParams.MATCH_PARENT, 100)) }
        layoutWrapping(form, columnsQualifierWidth)
        return form
    }

    @Test
    fun `a form is one column on a phone`() {
        val form = form(360)

        assertEquals(List(4) { 0 }, (0 until 4).map { form.getChildAt(it).left })
        assertEquals(400, form.measuredHeight)
        assertTrue((0 until 4).all { form.getChildAt(it).width == 360 })
    }

    @Test
    @Config(qualifiers = "w900dp")
    fun `a form is two columns at the expanded width and its sections keep their order`() {
        val form = form(900)

        val lefts = (0 until 4).map { form.getChildAt(it).left }
        assertEquals(listOf(0, 0, 460, 460), lefts)
        assertTrue((0 until 4).all { form.getChildAt(it).width == 440 })
        assertEquals(200, form.measuredHeight)
        assertTrue(form.getChildAt(0).top < form.getChildAt(1).top)
        assertEquals(form.getChildAt(2).top, form.getChildAt(3).top - 100)
    }

    @Test
    @Config(qualifiers = "w900dp")
    fun `a single section never makes a second column`() {
        val form = form(900, children = 1)

        assertEquals(900, form.getChildAt(0).width)
    }
}
