package io.github.tabssh.ui.views

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.util.AttributeSet
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.widget.TextViewCompat
import com.google.android.material.button.MaterialButton
import io.github.tabssh.R
import io.github.tabssh.utils.logging.Logger

/**
 * Tiled grid ViewGroup for a Panes tab (up to 6 [TerminalView]s in one
 * tab-strip slot). Computes a row/column layout from the pane count,
 * auto-stacks to a single scrollable column below `screenWidthDp < 600`
 * (matching the plan's narrow-screen requirement), and highlights the
 * focused tile's border on tap.
 *
 * The arrangement is chosen per group (see [PanesLayout]): auto grid, side by
 * side, stacked, one large pane on the left, or one large pane on top. The
 * choice can be changed while the tab is open.
 *
 * Reordering/resizing beyond these layouts is intentionally out of scope
 * for this cut — windows are laid out in [PaneWindow.gridPosition] order; see
 * TODO.AI.md for drag-to-resize/reorder as a follow-up.
 */
class PanesGridView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    companion object {
        private const val UNFOCUSED_BORDER_COLOR = Color.TRANSPARENT
        private const val NARROW_WIDTH_DP = 600
        private const val TAG = "PanesGridView"
    }

    /**
     * One tile: the border frame wrapping a caller-supplied content view, a
     * per-window close button, and the dead-session overlay shown when this
     * window's shell exits (see [setDisconnected]).
     */
    private class Tile(
        context: Context,
        val content: View,
        onClose: () -> Unit,
        onReconnect: () -> Unit
    ) : FrameLayout(context) {

        /** True when [candidate] is this tile's content view. */
        fun hosts(candidate: View): Boolean = content === candidate
        // Day/night-aware focus border — resolved once per tile, not per focus change
        private val focusBorderColor = ContextCompat.getColor(context, R.color.pane_focus_border)

        /**
         * Covers just this tile when its session ends, leaving every sibling
         * pane running. Clickable in its own right so taps land on Reconnect
         * / Close window instead of falling through to the dead terminal
         * underneath, and translucent so the shell's parting output (the
         * `reboot` message, the last command's error) stays readable behind
         * it.
         */
        private val disconnectedOverlay: LinearLayout

        init {
            addView(
                content,
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
            )
            // 48dp minimum touch target — a smaller close button over a live
            // terminal is too easy to miss and taps fall through to focus
            val closeSizePx = resources.getDimensionPixelSize(R.dimen.min_touch_target)
            val closeButton = TextView(context).apply {
                text = context.getString(R.string.pane_window_close_glyph)
                setTextColor(ContextCompat.getColor(context, R.color.white))
                gravity = Gravity.CENTER
                setBackgroundColor(ContextCompat.getColor(context, R.color.pane_close_scrim))
                contentDescription = context.getString(R.string.pane_window_close_content_description)
                setOnClickListener { onClose() }
            }
            addView(
                closeButton,
                LayoutParams(closeSizePx, closeSizePx, Gravity.TOP or Gravity.END)
            )
            disconnectedOverlay = buildDisconnectedOverlay(onClose, onReconnect)
            addView(
                disconnectedOverlay,
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
            )
            val borderPx = resources.getDimensionPixelSize(R.dimen.border_width)
            setPadding(borderPx, borderPx, borderPx, borderPx)
            setBackgroundColor(UNFOCUSED_BORDER_COLOR)
        }

        private fun buildDisconnectedOverlay(
            onClose: () -> Unit,
            onReconnect: () -> Unit
        ): LinearLayout {
            val spacing = resources.getDimensionPixelSize(R.dimen.space_md)
            val message = TextView(context).apply {
                text = context.getString(R.string.pane_window_disconnected_message)
                gravity = Gravity.CENTER
                // Set the appearance first — it carries its own text color,
                // which would otherwise overwrite the white set below.
                TextViewCompat.setTextAppearance(
                    this,
                    com.google.android.material.R.style.TextAppearance_Material3_BodyMedium
                )
                setTextColor(ContextCompat.getColor(context, R.color.white))
            }
            val reconnect = overlayButton(R.string.terminal_reconnect, onReconnect)
            val close = overlayButton(R.string.pane_window_close_button, onClose)
            return LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(spacing, spacing, spacing, spacing)
                setBackgroundColor(ContextCompat.getColor(context, R.color.pane_disconnected_scrim))
                // Swallow taps aimed at the dead terminal behind the overlay
                isClickable = true
                isFocusable = true
                visibility = GONE
                addView(
                    message,
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    )
                )
                addView(reconnect, buttonLayoutParams(spacing))
                addView(close, buttonLayoutParams(spacing))
            }
        }

        private fun overlayButton(textRes: Int, onClick: () -> Unit): MaterialButton =
            MaterialButton(
                context,
                null,
                com.google.android.material.R.attr.materialButtonOutlinedStyle
            ).apply {
                text = context.getString(textRes)
                minHeight = resources.getDimensionPixelSize(R.dimen.min_touch_target)
                setTextColor(ContextCompat.getColor(context, R.color.white))
                strokeColor = ColorStateList.valueOf(
                    ContextCompat.getColor(context, R.color.white)
                )
                setOnClickListener { onClick() }
            }

        private fun buttonLayoutParams(spacing: Int): LinearLayout.LayoutParams =
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = spacing }

        fun setFocused(focused: Boolean) {
            setBackgroundColor(if (focused) focusBorderColor else UNFOCUSED_BORDER_COLOR)
        }

        /** Show or hide this tile's dead-session overlay. */
        fun setDisconnected(disconnected: Boolean) {
            disconnectedOverlay.visibility = if (disconnected) VISIBLE else GONE
        }
    }

    private val stackScroll = ScrollView(context)
    private val stackContainer = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val gridContainer = FrameLayout(context)

    private var tiles: List<Tile> = emptyList()
    private var onTileClicked: ((Int) -> Unit)? = null
    private var layoutMode: String = PanesLayout.GRID

    init {
        addView(gridContainer, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        stackScroll.addView(
            stackContainer,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        )
    }

    /**
     * Set the pane content views (in grid order), the focus-tap callback,
     * the per-window close and reconnect callbacks, and the [PanesLayout] to use.
     */
    fun setContents(
        contents: List<View>,
        layout: String = PanesLayout.GRID,
        onTileClicked: (Int) -> Unit,
        onTileClosed: (Int) -> Unit,
        onTileReconnect: (Int) -> Unit
    ) {
        this.onTileClicked = onTileClicked
        this.layoutMode = layout

        // Re-entrant call carrying the same views (the holder's `entries`
        // collector re-runs this on every emission, including the redundant
        // StateFlow replay at bind time) would otherwise tear every tile down
        // and rebuild it. Detaching a TerminalView nulls its InputConnection,
        // so that rebuild silently unbound the IME from the pane the user was
        // typing into and typing died until they tapped again. Keep the
        // existing tiles when the content set is unchanged; layout is
        // re-applied either way, so a changed split direction or
        // narrow-screen state is still honoured.
        if (tiles.size == contents.size && tiles.indices.all { tiles[it].hosts(contents[it]) }) {
            layoutTiles()
            return
        }

        Logger.d(TAG, "Rebuilding ${contents.size} tile(s)")
        gridContainer.removeAllViews()
        stackContainer.removeAllViews()
        removeView(stackScroll)

        tiles = contents.mapIndexed { index, content ->
            (content.parent as? ViewGroup)?.removeView(content)
            Tile(
                context,
                content,
                onClose = { onTileClosed(index) },
                onReconnect = { onTileReconnect(index) }
            ).also { tile ->
                tile.setOnClickListener {
                    // MotionEvent-based hit testing isn't needed — the whole
                    // tile is the tap target, matching the plan's "click to
                    // focus" requirement.
                    onTileClicked(index)
                }
            }
        }

        layoutTiles()
    }

    /**
     * (Re)place the current [tiles] into the narrow-screen stack or the grid
     * container. Split out of [setContents] so the reuse path above reaches
     * it too.
     *
     * Detaches every tile and [stackScroll] from whatever currently holds them
     * before re-adding. The reuse path in [setContents] deliberately skips the
     * `removeAllViews()` teardown so the tiles — and the TerminalView's input
     * connection — survive untouched, which means they are still parented here
     * when this runs. Re-adding a view still attached to a parent throws
     * IllegalStateException from ViewGroup.addView, so the detach here is what
     * makes a re-layout safe, not just a no-op.
     */
    private fun layoutTiles() {
        tiles.forEach { tile -> (tile.parent as? ViewGroup)?.removeView(tile) }
        stackContainer.removeAllViews()
        gridContainer.removeAllViews()
        removeView(stackScroll)

        if (useStack()) {
            val tileHeight = stackedTileHeight()
            tiles.forEach { tile ->
                stackContainer.addView(
                    tile,
                    LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, tileHeight)
                )
            }
            addView(stackScroll, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        } else {
            layoutGrid()
        }
    }

    /**
     * Update which tile shows the focus border, by grid index. With
     * [highlightAll] (sync input on) every tile gets the border, since typed
     * input then reaches every window, not just the focused one.
     */
    fun setFocusedIndex(index: Int, highlightAll: Boolean = false) {
        Logger.d(TAG, "Focus index $index (${tiles.size} tile(s), highlightAll=$highlightAll)")
        tiles.forEachIndexed { i, tile -> tile.setFocused(highlightAll || i == index) }
    }

    /**
     * Show the dead-session overlay on the tiles whose grid index is in
     * [disconnectedIndices] and hide it everywhere else. Per-tile, never
     * per-tab: one window's shell exiting leaves its siblings running.
     */
    fun setDisconnectedIndices(disconnectedIndices: Set<Int>) {
        if (disconnectedIndices.isNotEmpty()) {
            Logger.d(TAG, "Disconnected tiles: $disconnectedIndices")
        }
        tiles.forEachIndexed { i, tile -> tile.setDisconnected(i in disconnectedIndices) }
    }

    /**
     * Height of each stacked tile on a narrow screen: the available height shared by the tiles, so
     * the panes always fill the space (closing one makes the rest grow), but never below the
     * minimum tile height, in which case the stack scrolls.
     */
    private fun stackedTileHeight(): Int {
        val minHeight = resources.getDimensionPixelSize(R.dimen.pane_stacked_tile_height)
        if (tiles.isEmpty() || height <= 0) return minHeight
        return maxOf(minHeight, height / tiles.size)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (h == oldh || tiles.isEmpty() || !useStack()) return
        val tileHeight = stackedTileHeight()
        for (i in 0 until stackContainer.childCount) {
            val child = stackContainer.getChildAt(i)
            val params = child.layoutParams
            if (params != null && params.height != tileHeight) {
                params.height = tileHeight
                child.layoutParams = params
            }
        }
    }

    /** A phone stacks the tiles in a scrolling column, unless the user picked a layout on purpose. */
    private fun useStack(): Boolean = isNarrowScreen() && !PanesLayout.isExplicit(layoutMode)

    private fun isNarrowScreen(): Boolean {
        val widthDp = resources.displayMetrics.widthPixels / resources.displayMetrics.density
        return widthDp < NARROW_WIDTH_DP
    }

    private fun layoutGrid() {
        tiles.forEach { tile -> gridContainer.addView(tile, LayoutParams(0, 0)) }
        // Deferred to onLayout via requestLayout — actual pixel placement
        // happens in onLayout below since the cells depend on the size.
        requestLayout()
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        if (tiles.isEmpty() || useStack()) return
        val layout = PanesLayout.resolve(layoutMode, tiles.size)
        val cells = PanesLayout.cells(layout, tiles.size, right - left, bottom - top)
        cells.forEachIndexed { index, cell ->
            val tile = tiles.getOrNull(index) ?: return@forEachIndexed
            // Children added to gridContainer via LayoutParams(0, 0) (an exact-zero measure
            // request) are never re-measured before this manual layout() call — layout() sets
            // final bounds but does not re-trigger measurement, so every tile's content would
            // stay measured at 0x0 and never render. Re-measure each tile to its final size
            // immediately before positioning it.
            tile.measure(
                MeasureSpec.makeMeasureSpec(cell.right - cell.left, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(cell.bottom - cell.top, MeasureSpec.EXACTLY)
            )
            tile.layout(cell.left, cell.top, cell.right, cell.bottom)
        }
    }

    override fun onInterceptTouchEvent(ev: MotionEvent?): Boolean = false
}
