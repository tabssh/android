package io.github.tabssh.ui.views

import android.content.Context
import android.util.AttributeSet
import android.view.View
import androidx.core.widget.NestedScrollView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import io.github.tabssh.R
import kotlin.math.max

/**
 * One content width per screen (AI.md PART 7, "Layouts by size class"): a screen's content never stretches past its
 * kind's width token and sits centered when the window is wider. The block keeps its own padding and takes the rest
 * of the window width as equal side padding, so every child, header and list row shares one width and one start edge.
 */
internal class CenteredContent(private val view: View, attrs: AttributeSet?) {

    /** Widest content in pixels, or [Int.MAX_VALUE] when the view sets no limit. */
    val maxWidthPx: Int
    private val basePaddingLeft = view.paddingLeft
    private val basePaddingRight = view.paddingRight

    init {
        val a = view.context.obtainStyledAttributes(attrs, R.styleable.ContentWidth)
        maxWidthPx = a.getDimensionPixelSize(R.styleable.ContentWidth_contentWidth, Int.MAX_VALUE)
        a.recycle()
    }

    /** Call from onMeasure with the width spec the view was given, before measuring the children. */
    fun beforeMeasure(widthMeasureSpec: Int) {
        val width = View.MeasureSpec.getSize(widthMeasureSpec)
        if (maxWidthPx == Int.MAX_VALUE || width <= 0) return
        val side = max(0, (width - basePaddingLeft - basePaddingRight - maxWidthPx) / 2)
        val left = basePaddingLeft + side
        val right = basePaddingRight + side
        if (view.paddingLeft != left || view.paddingRight != right) {
            view.setPadding(left, view.paddingTop, right, view.paddingBottom)
        }
    }
}

/** A [NestedScrollView] whose content is limited to `contentWidth` and centered. */
class ContentWidthNestedScrollView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : NestedScrollView(context, attrs, defStyleAttr) {
    private val centered = CenteredContent(this, attrs)

    init {
        clipToPadding = false
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        centered.beforeMeasure(widthMeasureSpec)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}

/** A plain [android.widget.ScrollView] whose content is limited to `contentWidth` and centered. */
class ContentWidthScrollView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : android.widget.ScrollView(context, attrs, defStyleAttr) {
    private val centered = CenteredContent(this, attrs)

    init {
        clipToPadding = false
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        centered.beforeMeasure(widthMeasureSpec)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}

/** A [android.widget.FrameLayout] (the host of a settings page, for one) limited to `contentWidth` and centered. */
class ContentWidthFrameLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : android.widget.FrameLayout(context, attrs, defStyleAttr) {
    private val centered = CenteredContent(this, attrs)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        centered.beforeMeasure(widthMeasureSpec)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}

/** A [android.widget.LinearLayout] (a whole screen laid out as one column, for one) limited to `contentWidth` and centered. */
class ContentWidthLinearLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : android.widget.LinearLayout(context, attrs, defStyleAttr) {
    private val centered = CenteredContent(this, attrs)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        centered.beforeMeasure(widthMeasureSpec)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}

/**
 * A [RecyclerView] limited to `contentWidth` and centered, and a grid when `columnsRes` names an integer above 1:
 * a vertical [LinearLayoutManager] set from code becomes a [GridLayoutManager] with that many columns, so a list of
 * cards is one column on a phone and more on a wider window without each screen choosing.
 */
class ContentWidthRecyclerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : RecyclerView(context, attrs, defStyleAttr) {
    private val centered = CenteredContent(this, attrs)
    private val columns: Int

    init {
        clipToPadding = false
        val a = context.obtainStyledAttributes(attrs, R.styleable.ContentWidth)
        val res = a.getResourceId(R.styleable.ContentWidth_columnsRes, 0)
        a.recycle()
        columns = if (res != 0) context.resources.getInteger(res).coerceAtLeast(1) else 1
    }

    override fun setLayoutManager(layout: LayoutManager?) {
        val plainList = layout != null && layout.javaClass == LinearLayoutManager::class.java &&
            (layout as LinearLayoutManager).orientation == VERTICAL && !layout.reverseLayout
        super.setLayoutManager(if (plainList && columns > 1) GridLayoutManager(context, columns) else layout)
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        centered.beforeMeasure(widthSpec)
        super.onMeasure(widthSpec, heightSpec)
    }
}
