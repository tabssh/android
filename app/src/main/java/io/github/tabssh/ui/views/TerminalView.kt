package io.github.tabssh.ui.views

import android.content.Context
import android.graphics.*
import android.os.Build
import android.os.Bundle
import android.text.TextPaint
import android.util.AttributeSet
import android.view.*
import android.view.inputmethod.*
import android.widget.OverScroller
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import io.github.tabssh.R
import io.github.tabssh.terminal.TermuxBridge
import io.github.tabssh.terminal.TermuxBridgeListener
import io.github.tabssh.terminal.emulator.TerminalBuffer
import io.github.tabssh.terminal.emulator.TerminalEmulator
import io.github.tabssh.terminal.emulator.TerminalListener
import io.github.tabssh.terminal.renderer.TerminalRenderer
import io.github.tabssh.themes.definitions.Theme
import io.github.tabssh.ui.dialogs.PastePreviewDialog
import io.github.tabssh.utils.logging.Logger

/**
 * Seam wrapping [android.widget.Magnifier] (API 28+) around the
 * selection-handle drag loupe, so tests can substitute a fake instead of the
 * real platform widget. The project's minSdk is 24, so every construction
 * site is guarded by `Build.VERSION.SDK_INT >= Build.VERSION_CODES.P` — see
 * [TerminalView.getOrCreateSelectionMagnifier].
 */
internal interface SelectionMagnifier {
    fun show(x: Float, y: Float)
    fun dismiss()
}

/** Default [SelectionMagnifier], wrapping the real platform widget. */
@RequiresApi(Build.VERSION_CODES.P)
internal class PlatformSelectionMagnifier(hostView: View) : SelectionMagnifier {
    private val magnifier = android.widget.Magnifier(hostView)

    override fun show(x: Float, y: Float) {
        // (x, y) is the SOURCE center — the content the loupe copies. The
        // platform widget already renders the loupe above the source by its
        // own default source-to-magnifier offset, so no manual "above the
        // finger" shift belongs here: subtracting from y moved the COPIED
        // region up ~2 text rows, magnifying lines above the selection.
        magnifier.show(x, y)
    }

    override fun dismiss() {
        magnifier.dismiss()
    }
}

/**
 * Custom terminal view implementing VT100/ANSI terminal emulation
 * Core component for SSH terminal display and interaction
 */
class TerminalView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr),
    View.OnTouchListener {

    // Terminal configuration
    private var terminalRows = 24
    private var terminalCols = 80
    private var cellWidth = 0f
    private var cellHeight = 0f

    // Terminal components
    private var terminalEmulator: TerminalEmulator? = null
    private var terminalBuffer: TerminalBuffer? = null
    private var terminalRenderer: TerminalRenderer? = null
    private var terminalListener: TerminalListener? = null

    // Termux bridge for proper VT100/ANSI emulation
    private var termuxBridge: TermuxBridge? = null
    private var termuxBuffer: com.termux.terminal.TerminalBuffer? = null

    // Rendering components
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val backgroundPaint = Paint()
    private val cursorPaint = Paint()

    // URL underline paint — drawn as a thin rect below hyperlink text spans.
    // Color defaults to a link-blue that reads well on both dark and light
    // backgrounds; applyTheme() updates it to the theme's primary color when
    // one is set.
    private val urlUnderlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.terminal_link)
        style = Paint.Style.FILL
    }

    // Cursor blink state — toggled every 500 ms when blink is enabled.
    // Starts true so the cursor is visible immediately (even before the
    // emulator attaches and DECTCEM has been negotiated).
    private var cursorBlinkPhase = true
    private val cursorBlinkHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val cursorBlinkRunnable: Runnable = object : Runnable {
        override fun run() {
            cursorBlinkPhase = !cursorBlinkPhase
            invalidate()
            cursorBlinkHandler.postDelayed(this, CURSOR_BLINK_INTERVAL_MS)
        }
    }

    // Resize debounce — keyboard animation fires two onSizeChanged events
    // ~30 ms apart (intermediate size then final size). Sending both to the
    // SSH server causes a double SIGWINCH and confuses some TUIs. We hold
    // the resize 80 ms; only the last event in a burst is forwarded.
    private val resizeHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var pendingResize: Runnable? = null

    // Shared main-looper handler for one-off UI callbacks. consumePendingPrefix()
    // used to allocate a Handler per keystroke.
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())

    // Touch and input handling
    private val gestureDetector: GestureDetector

    // GestureDetector schedules a long-press timer on every ACTION_DOWN,
    // including the second tap of a double-tap. If that second tap is held
    // past the long-press timeout before lifting, onLongPress fires for the
    // SAME touch-down as the just-recognized onDoubleTap — opening the
    // terminal context menu right after a double-tap word-select. Track the
    // down-event time of the double-tap's SECOND tap (captured in
    // onDoubleTapEvent, since onDoubleTap itself carries the first tap's
    // event) so onLongPress can recognize and suppress that spurious firing.
    private var lastDoubleTapDownTime = -1L
    private val scroller: OverScroller

    // Float scroll position for sub-row precision. Using a float here lets
    // the canvas translate by the fractional row offset so rows glide smoothly
    // instead of snapping one full row at a time.
    private var scrollYf = 0f

    // Integer scroll position used by callers that need whole-pixel values
    // (row coordinate conversions, Termux renderer, search highlights).
    // Named scrollYInt to avoid shadowing View.getScrollY().
    private val scrollYInt: Int get() = scrollYf.toInt()

    /**
     * Scroll direction convention.
     *
     * false (default) = standard mobile convention: swipe UP → see older
     *   scrollback. Matches JuiceSSH, Termux, ConnectBot.
     * true = reversed: swipe DOWN → see older scrollback. The old behaviour
     *   before this preference was added.
     *
     * Set by the host activity from the `terminal_reverse_scroll` preference.
     */
    var reverseScrollDirection: Boolean = false

    /** Accumulated scroll pixels for mouse-wheel forwarding (sub-cell precision). */
    private var mouseScrollAccum = 0f

    /**
     * Accumulated scroll pixels for arrow-key forwarding (sub-cell precision).
     * Used when the alternate screen buffer is active without mouse tracking —
     * see TerminalGestureListener.onScroll() for why this path exists.
     */
    private var keyScrollAccum = 0f

    // Reusable buffer for drawText — avoids one String allocation per glyph per frame.
    private val charBuf = CharArray(2)

    // Reused across rows and frames: these were allocated once per row, i.e.
    // tens of allocations per frame in the hot draw path.
    private val runBuf = StringBuilder(256)
    private val wideCharBuf = CharArray(2)

    // Per-row snapshot taken under the bridge's emulator lock, then drawn from
    // outside it. Grown on demand and reused across rows and frames so the
    // added copy costs no allocations in steady state.
    private var rowChars = CharArray(256)
    private var rowStyles = LongArray(256)

    // Terminal colors and theme
    private var currentTheme: Theme? = null
    private val defaultColors = IntArray(16) {
        when (it) {
            0 -> Color.BLACK

            1 -> Color.RED

            2 -> Color.GREEN

            3 -> Color.YELLOW

            4 -> Color.BLUE

            5 -> Color.MAGENTA

            6 -> Color.CYAN

            7 -> Color.WHITE

            // Bright Black
            8 -> Color.GRAY

            // Bright Red
            9 -> Color.RED

            // Bright Green
            10 -> Color.GREEN

            // Bright Yellow
            11 -> Color.YELLOW

            // Bright Blue
            12 -> Color.BLUE

            // Bright Magenta
            13 -> Color.MAGENTA

            // Bright Cyan
            14 -> Color.CYAN

            // Bright White
            15 -> Color.WHITE

            else -> Color.WHITE
        }
    }

    // Input method handling
    private val inputMethodManager = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager

    // URL detection
    //
    // Covers: http/https/ftp/ftps/ssh/git/svn/file schemes, www. bare prefix,
    // IPv4 host:port, and percent-encoded paths.
    //
    // Trailing-punctuation strip: URLs in prose are often followed by '.', ',',
    // ')', ']', '"', or ''' that are not part of the URL. The path segment
    // [^\s<>"')\]]* refuses to consume those characters so they are not
    // included in the match.
    // Cached wrap-aware URL underline ranges, keyed on screen geometry and
    // scroll offset and invalidated whenever the terminal content changes.
    private val urlUnderlineCache = HashMap<Int, MutableList<IntRange>>()
    private var urlUnderlineKey = -1L
    private var urlUnderlineDirty = true

    private val urlPattern = Regex(
        "(?:" +
            // Scheme-based: http/https/ftp/ftps/ssh/git/svn/file + authority + optional path
            "(?:https?|ftps?|ssh|git|svn|file)://[^\\s<>\"')\\]\\[\\\\]+" +
            "|" +
            // www. bare prefix (scheme is prepended by the caller)
            "www\\.[a-zA-Z0-9](?:[a-zA-Z0-9-]*[a-zA-Z0-9])?(?:\\.[a-zA-Z]{2,})+(?:/[^\\s<>\"')\\]\\[\\\\]*)?" +
            ")",
        RegexOption.IGNORE_CASE
    )

    // Trailing characters that should be stripped from a matched URL when they
    // appear at the very end (e.g. "see https://example.com." in a sentence).
    var onUrlDetected: ((String) -> Unit)? = null

    // Performance optimization: dirty region tracking
    // dirtyRows is kept for future on-canvas clip-rect optimisation; today
    // invalidateDirtyRows() always falls through to a full View.invalidate()
    // because invalidate(left,top,right,bottom) is deprecated and ignored
    // on modern Android (composer always invalidates the whole view).
    private var dirtyRows = java.util.BitSet(256)

    // Force full redraw on first draw or after resize
    private var fullRedrawNeeded = true

    // Context menu callback for long press on text
    var onContextMenuRequested: ((x: Float, y: Float) -> Unit)? = null

    // Issue #168 — edge-swipe callback. Fires when a single-finger fling
    // starts within edgeSwipeDp of the left or right edge AND the
    // dominant axis is horizontal AND the swipe heads back into the
    // viewport. We react to a fling (not a static drag), so the system
    // back gesture wins on slow pulls and ours wins on quick flicks.
    // Direction:
    //   -1 = previous tab (swipe right from left edge),
    //   +1 = next tab     (swipe left  from right edge).
    var onEdgeSwipe: ((direction: Int) -> Unit)? = null

    // Edge-strip width in dp for the fling above. Set by the host from the
    // tab_swipe_edge_dp preference (single-TerminalView mode); 0 = fling
    // from anywhere on the terminal, direction taken from the fling sign.
    // Default 24 matches the old hardcoded system back-gesture inset.
    var edgeSwipeDp = 24

    // ─────────────────────────────────────────────────────────────────
    // Persistent right-edge scrollbar (konsole/xfce4-terminal style).
    //
    // Always visible: a full-height track with a thumb mapping the
    // LOCAL scrollback position. When there is nothing to scroll back
    // through (empty scrollback, alt-screen app, mosh) the thumb fills
    // the track — visible but inert, exactly like a desktop terminal.
    // The bar only ever scrolls the terminal's own scrollback; swipe
    // scrolling (wheel/arrow forwarding to the app) is untouched.
    // Geometry lives in ScrollbarThumbGeometry (pure, unit-tested);
    // this block only holds view state and paint.
    //
    // Right-edge conflict with the Issue #168 tab-swipe strip is
    // resolved by direction: a touch on the thumb becomes a drag only
    // once its movement is predominantly VERTICAL; a predominantly
    // horizontal move falls through untouched to the gestureDetector
    // so the edge-swipe tab fling still fires.
    // ─────────────────────────────────────────────────────────────────
    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    // Track paint — same color family as the thumb, much fainter.
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    // Pointer went down on the thumb but direction is still undecided.
    private var thumbDragCandidate = false

    // The thumb owns the pointer — scrubbing scrollYf until ACTION_UP/CANCEL.
    private var thumbDragging = false
    private var thumbDownX = 0f
    private var thumbDownY = 0f
    private var thumbLastDragY = 0f

    /** Minimum thumb length — 48dp keeps it grabbable on deep scrollback. */
    private val thumbMinLenPx by lazy { 48f * resources.displayMetrics.density }

    /** Idle thumb width (4dp); widens while dragging for grab feedback. */
    private val thumbWidthPx by lazy { 4f * resources.displayMetrics.density }

    /** Thumb width while dragging (8dp). */
    private val thumbDragWidthPx by lazy { 8f * resources.displayMetrics.density }

    /** Gap between the thumb and the right view edge (4dp). */
    private val thumbEdgeMarginPx by lazy { 4f * resources.displayMetrics.density }

    /**
     * Edge grab strip width (24dp) — generous horizontal slop. Shared by the
     * right-edge scrollbar thumb and the left-edge wheel zone so both edges
     * present the same-size touch target.
     */
    private val thumbTouchStripPx by lazy { 24f * resources.displayMetrics.density }

    /**
     * Horizontal gutter reserved for the scrollbar when sizing the grid:
     * track width (4dp) + its edge margin (4dp) + the same 4dp again as a
     * gap between the last text column and the track. Without this reserve
     * the grid uses the full view width and the always-visible track is
     * drawn ON TOP of the rightmost column, hiding the last character of
     * every full-width line (the "text hidden at the right edge" bug).
     */
    private val scrollbarReservePx by lazy {
        (thumbWidthPx + thumbEdgeMarginPx * 2).toInt()
    }

    /** Extra vertical grab slop above/below the thumb (12dp). */
    private val thumbTouchPadPx by lazy { 12f * resources.displayMetrics.density }

    /** Movement threshold for the vertical-vs-horizontal drag decision. */
    private val thumbClaimSlopPx by lazy {
        android.view.ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    }

    // ─────────────────────────────────────────────────────────────────
    // Left-edge wheel zone — a mouse-wheel-notch equivalent, distinct from
    // both the right-edge scrollbar (drag-to-scrub, xfce4-terminal-style)
    // and the main-area touchpad drag (1:1 proportional). A quick flick
    // fires exactly one notch of [wheelLinesPerNotch] lines; a sustained
    // drag fires one notch per [thumbTouchStripPx]-independent cellHeight
    // of travel, repeating for as long as the finger keeps moving — same
    // "single scroll vs many scrolls" distinction as a physical wheel's
    // single click vs spinning it. Reuses the scrollbar's touch-strip
    // width and vertical/horizontal claim slop so the zone matches the
    // scrollbar's footprint on the opposite edge.
    // ─────────────────────────────────────────────────────────────────
    private var wheelZoneDragCandidate = false
    private var wheelZoneDragging = false
    private var wheelZoneDownX = 0f
    private var wheelZoneDownY = 0f
    private var wheelZoneLastDragY = 0f
    private var wheelZoneAccum = 0f

    // True once at least one notch fired during the drag — the swipe
    // fallback on ACTION_UP only fires when the drag never reached a full
    // notch of travel on its own (a quick short flick), so a sustained
    // drag that already produced notches doesn't get a bonus extra one.
    private var wheelZoneNotchFired = false

    /** Lines scrolled per notch — wired from PreferenceManager.getWheelLinesPerNotch(). */
    var wheelLinesPerNotch: Int = 3

    // ─────────────────────────────────────────────────────────────────
    // Drag-to-select range copy (issue #73)
    //
    // Long-press → context menu → "Select text…" calls
    // `enterSelectionMode(x, y)`, which sets both anchor and focus to
    // the touched cell and notifies the host to start a floating
    // ActionMode with a Copy item. While `selectionActive` is true,
    // single-finger drags update the focus endpoint and the
    // gestureDetector's tap/double-tap/URL paths are bypassed. Tapping
    // outside the highlight calls `exitSelectionMode`, which the host
    // is also expected to call from `ActionMode.onDestroyActionMode`.
    //
    // Coordinates are screen-cell coords (col ∈ [0, terminalCols),
    // row ∈ [0, terminalRows)) of the viewport. A selection can reach past the
    // screen: holding a handle at the top or bottom edge scrolls the scrollback
    // under it (see [selectionAutoScroll]), and the rows of both handles move
    // with the content so they stay on the text they were placed on.
    // ─────────────────────────────────────────────────────────────────
    private var selectionActive = false

    /**
     * Rectangular selection, chosen with the selection bar's Block button: the columns between the two handles on
     * every row between them. Off by default; a normal selection reads like running text, limited to its pane.
     */
    private var blockSelection = false

    /**
     * Columns that are a pane border (a vertical-line glyph on at least half the screen rows), read when the
     * selection starts. A normal selection stays inside the border-to-border pane it starts in, so a selection
     * in vim, neovim, tmux or herdr never takes in the pane beside it. Empty on a plain terminal.
     */
    private var paneSeparators: List<Int> = emptyList()

    /** Where the finger that is dragging a selection handle last was, for [selectionAutoScroll]. */
    private var selectionTouchX = 0f
    private var selectionTouchY = 0f

    /**
     * Scrolls the scrollback while a selection handle is held at the top or bottom edge, so a selection can
     * reach text that is not on the screen. It runs only while a handle is being dragged and the finger is in
     * an edge zone; each tick moves the content and keeps both handles on the text they were placed on.
     */
    private val selectionAutoScroll = object : Runnable {
        override fun run() {
            if (!selectionActive || selectionDragHandle < 0 || cellHeight <= 0f) return
            val step = selectionScrollStep(selectionTouchY, gridTop, terminalRows * cellHeight, cellHeight)
            if (step == 0) return
            val before = currentScrollRows()
            scroller.forceFinished(true)
            scrollYf = (scrollYf + step * cellHeight).coerceIn(0f, maxScrollYPx().toFloat())
            val moved = currentScrollRows() - before
            if (moved == 0) return
            // Rows are viewport rows: scrolling by [moved] rows puts the same text [moved] rows further down.
            selectionAnchorRow += moved
            selectionFocusRow += moved
            val (col, row) = pixelToCell(selectionTouchX, selectionTouchY)
            if (selectionDragHandle == 0) {
                selectionAnchorCol = col
                selectionAnchorRow = row
            } else {
                selectionFocusCol = col
                selectionFocusRow = row
            }
            invalidate()
            onSelectionBoundsChanged?.invoke()
            postDelayed(this, SELECTION_SCROLL_TICK_MS)
        }
    }

    private fun currentScrollRows(): Int = if (cellHeight > 0f) (scrollYInt / cellHeight).toInt() else 0

    /** Starts [selectionAutoScroll] when the finger is in an edge zone; it stops itself when it leaves. */
    private fun updateSelectionAutoScroll() {
        removeCallbacks(selectionAutoScroll)
        if (selectionScrollStep(selectionTouchY, gridTop, terminalRows * cellHeight, cellHeight) != 0) {
            postDelayed(selectionAutoScroll, SELECTION_SCROLL_TICK_MS)
        }
    }

    private var selectionAnchorCol = 0
    private var selectionAnchorRow = 0
    private var selectionFocusCol = 0
    private var selectionFocusRow = 0

    /** -1 = none, 0 = anchor handle being dragged, 1 = focus handle. */
    private var selectionDragHandle = -1

    /**
     * Factory for the selection-handle drag loupe, overridable by tests to
     * substitute a fake [SelectionMagnifier]. Returns null below API 28 —
     * [android.widget.Magnifier] does not exist on the project's minSdk 24.
     */
    internal var magnifierFactory: (View) -> SelectionMagnifier? = { view ->
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) PlatformSelectionMagnifier(view) else null
    }
    private var selectionMagnifier: SelectionMagnifier? = null

    /** Lazily build (once) and return the drag loupe, or null below API 28. */
    private fun getOrCreateSelectionMagnifier(): SelectionMagnifier? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return null
        return selectionMagnifier ?: magnifierFactory(this).also { selectionMagnifier = it }
    }
    private val selectionPaint = Paint().apply {
        // translucent light-blue
        color = 0x55_4FC3F7.toInt()
        style = Paint.Style.FILL
        isAntiAlias = false
    }
    private val selectionHandlePaint = Paint().apply {
        // solid light-blue
        color = 0xFF_4FC3F7.toInt()
        style = Paint.Style.FILL
        isAntiAlias = true
    }

    /** Hit radius for handle drag detection, in pixels. ~40dp — large enough for comfortable drag. */
    private val handleHitRadiusPx by lazy { 40f * resources.displayMetrics.density }

    /** Visual radius for the handle bubble, in pixels. ~14dp — clearly visible without obscuring text. */
    private val handleDrawRadiusPx by lazy { 14f * resources.displayMetrics.density }

    // ── Find-in-scrollback search highlights ────────────────────────────────
    private var searchMatches: List<SearchMatch> = emptyList()
    private var searchCurrentMatchIndex: Int = -1

    /** Translucent amber for non-active matches. */
    private val searchHighlightPaint = Paint().apply {
        color = 0x66_FFD740.toInt()
        style = Paint.Style.FILL
        isAntiAlias = false
    }

    /** Opaque orange for the active match (scrolled-to hit). */
    private val searchCurrentMatchPaint = Paint().apply {
        color = 0xCC_FF6D00.toInt()
        style = Paint.Style.FILL
        isAntiAlias = false
    }

    /**
     * A single search hit in external-row space.
     *
     * [externalRow]: Termux external row — negative for scrollback (−1 = most
     *                recent scrollback line), non-negative for visible screen rows.
     * [colStart] / [colEnd]: inclusive/exclusive column bounds of the matched text.
     */
    data class SearchMatch(val externalRow: Int, val colStart: Int, val colEnd: Int)

    /** Replace the search highlight set and repaint. */
    fun setSearchHighlights(matches: List<SearchMatch>, currentIndex: Int) {
        searchMatches = matches
        searchCurrentMatchIndex = currentIndex
        invalidate()
    }

    /** Remove all search highlights. */
    fun clearSearchHighlights() {
        if (searchMatches.isEmpty() && searchCurrentMatchIndex == -1) return
        searchMatches = emptyList()
        searchCurrentMatchIndex = -1
        invalidate()
    }

    /**
     * Scroll the terminal scrollback by one page in the given direction.
     *
     * @param direction  +1 = scroll toward older content (page up),
     *                   -1 = scroll toward newest content (page down).
     *
     * One page = the number of rows that fit in the current view height,
     * matching the convention of ConnectBot / Termux volume-key paging.
     * The scroll is animated via the OverScroller so the user gets the same
     * deceleration feel as a finger fling.
     */
    fun scrollByPage(direction: Int) {
        if (cellHeight <= 0f || terminalRows <= 0) return
        val pagePx = (terminalRows * cellHeight).toInt()
        val from = scrollYInt
        val to = (from + direction * pagePx).coerceIn(0, maxScrollYPx())
        scroller.startScroll(0, from, 0, to - from, 200)
        postInvalidateOnAnimation()
    }

    /**
     * Scroll the view so that the match at [index] is vertically centred,
     * then update the current-match pointer and repaint.
     */
    fun scrollToSearchMatch(index: Int) {
        if (index !in searchMatches.indices) return
        searchCurrentMatchIndex = index
        val extRow = searchMatches[index].externalRow
        val rows = termuxBridge?.getRows() ?: return
        // Place the match at the vertical centre of the visible area.
        val targetScrollRows = (rows / 2 - extRow).coerceAtLeast(0)
        scrollYf = (targetScrollRows * cellHeight).coerceIn(0f, maxScrollYPx().toFloat())
        invalidate()
    }

    /**
     * When true, the next ACTION_DOWN on the terminal starts selection
     * mode at the touch point (instead of scrolling / toggling the
     * keyboard). Armed via "Select Text…" in the clipboard menu and
     * consumed on the first touch — single-shot, so an accidental arm
     * doesn't leave the view stuck in a non-scroll state.
     */
    private var selectionArmed = false

    // Pending runnable that defers entering selection mode until we confirm
    // the touch is single-finger (not the first finger of a multi-finger gesture).
    private var selectionArmRunnable: Runnable? = null

    /** Called by the host activity when "Select Text…" is chosen from the clipboard menu. */
    fun armSelectionForNextDrag() {
        selectionArmed = true
        // Tiny visual hint that something will happen on next touch —
        // background tint shift is too disruptive, so we just bump the
        // drag-handle highlight colour briefly. The host activity also
        // shows a toast; this is a belt-and-suspenders affordance.
        invalidate()
    }

    /**
     * Host activities subscribe to know when to start the floating
     * ActionMode. Fires once each time the user enters selection mode.
     */
    var onSelectionStarted: (() -> Unit)? = null

    /**
     * Host activities subscribe to know when selection has been cleared
     * from a path OTHER than the ActionMode's own Cancel button — e.g.
     * tapping outside the highlight in handleSelectionTouch(). Without
     * this, exitSelectionMode() only cleared local drawing state and the
     * floating ActionMode (and the swipe-suspend flag it drives) was
     * orphaned in the "active" state until the user found the Cancel
     * button or the Activity was recreated.
     */
    var onSelectionEnded: (() -> Unit)? = null

    /** Fired when a drag, tap or select-all moves the selection, so the floating action bar can follow it. */
    var onSelectionBoundsChanged: (() -> Unit)? = null

    /**
     * Bounding box of the highlighted selection in this view's coordinates, clipped to the
     * view. Returns false when nothing is selected or the grid is not measured yet.
     */
    fun getSelectionBounds(out: Rect): Boolean {
        if (!selectionActive || cellWidth <= 0f || cellHeight <= 0f) return false
        val (startRow, startCol, endRow, endCol) = normalisedSelection()
        val range = SelectionRange(startRow, startCol, endRow, endCol)
        val spans = (maxOf(startRow, 0)..minOf(endRow, terminalRows - 1)).mapNotNull { selectionColumns(it, range) }
        val left = paddingLeft + (spans.minOfOrNull { it.first } ?: startCol) * cellWidth
        val right = paddingLeft + ((spans.maxOfOrNull { it.last } ?: endCol) + 1) * cellWidth
        val top = gridTop + startRow * cellHeight
        val bottom = gridTop + (endRow + 1) * cellHeight
        out.set(
            left.toInt().coerceAtLeast(0),
            top.toInt().coerceAtLeast(0),
            right.toInt().coerceAtMost(width),
            bottom.toInt().coerceAtMost(height)
        )
        return true
    }

    init {
        // Enable focus and touch
        isFocusable = true
        isFocusableInTouchMode = true
        // The default focus highlight would wash out the whole remote screen once a key is pressed
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) defaultFocusHighlightEnabled = false
        setOnTouchListener(this)

        // Configure scroller and gesture detectors
        scroller = OverScroller(context)
        gestureDetector = GestureDetector(context, TerminalGestureListener())

        // Setup default text paint. Init with the bundled Hack Nerd Font
        // (the app default — matches the user-facing terminal_font default;
        // better hinting than the system mono on most OEM ROMs).
        // The host activity calls `setFont(prefValue)` shortly after — this
        // is just so a TerminalView shown before that read still draws with
        // a decent typeface instead of the previous Typeface.MONOSPACE.
        textPaint.typeface = io.github.tabssh.utils.FontManager.getTypeface(
            context,
            "hack_nerd"
        )
        textPaint.textSize = 14f * resources.displayMetrics.density
        textPaint.color = Color.WHITE

        // Setup background paint
        backgroundPaint.color = Color.BLACK
        backgroundPaint.style = Paint.Style.FILL

        // Setup cursor paint
        cursorPaint.color = Color.WHITE
        cursorPaint.alpha = 128

        // Calculate cell dimensions
        calculateCellDimensions()

        // Initialize accessibility
        setupAccessibility()

        Logger.d("TerminalView", "Terminal view initialized")
    }

    /**
     * Initialize terminal emulator and buffer
     */
    fun initialize(rows: Int = 24, cols: Int = 80) {
        terminalRows = rows
        terminalCols = cols

        // Clear any existing listener/emulator before reinitializing
        terminalListener?.let { listener ->
            terminalEmulator?.removeListener(listener)
        }
        terminalListener = null

        val buffer = TerminalBuffer(terminalRows, terminalCols)
        terminalBuffer = buffer
        terminalEmulator = TerminalEmulator(buffer)
        terminalRenderer = TerminalRenderer(textPaint, backgroundPaint, cursorPaint)

        // Set up listener to redraw when terminal receives data
        setupTerminalListener()

        calculateCellDimensions()
        requestLayout()

        Logger.d("TerminalView", "Terminal initialized: ${rows}x$cols")
    }

    /**
     * Attach an existing terminal emulator (for displaying tab content)
     */
    fun attachTerminalEmulator(emulator: TerminalEmulator) {
        // Remove existing listener from current emulator (if any) before switching
        terminalListener?.let { listener ->
            terminalEmulator?.removeListener(listener)
        }
        terminalListener = null
        resetPerTabTransientState()

        terminalEmulator = emulator
        terminalBuffer = emulator.getBuffer()
        terminalRows = emulator.getRows()
        terminalCols = emulator.getCols()

        // Set up listener to redraw when terminal receives data
        setupTerminalListener()

        calculateCellDimensions()
        invalidate()

        Logger.d("TerminalView", "Attached terminal emulator: ${terminalRows}x$terminalCols")
    }

    // Store current bridge listener for removal
    private var currentBridgeListener: TermuxBridgeListener? = null

    /**
     * Attach Termux bridge for proper VT100/ANSI terminal emulation
     * This is the preferred method for SSH connections
     */
    fun attachTerminalEmulator(bridge: TermuxBridge) {
        Logger.i("TerminalView", "attachTerminalEmulator called for bridge: ${bridge.hashCode()}")

        // Clear old emulator references
        terminalListener?.let { listener ->
            terminalEmulator?.removeListener(listener)
        }
        terminalListener = null
        terminalEmulator = null
        terminalBuffer = null

        // Always detach the previously registered listener, including when the
        // bridge instance is unchanged — that is the normal case on every
        // ViewPager2 rebind, and skipping it appended another listener to the
        // bridge's list on each rebind (unbounded growth, one extra invalidate
        // per listener for every byte of output).
        currentBridgeListener?.let { listener ->
            termuxBridge?.removeListener(listener)
            Logger.d("TerminalView", "Removed previously registered bridge listener")
        }
        currentBridgeListener = null
        resetPerTabTransientState()

        // Set up Termux bridge
        termuxBridge = bridge
        termuxBuffer = bridge.getBuffer()
        terminalRows = bridge.getRows()
        terminalCols = bridge.getCols()

        Logger.d("TerminalView", "Bridge state: buffer=${termuxBuffer != null}, rows=$terminalRows, cols=$terminalCols, emulator=${bridge.getEmulator() != null}")

        // Create and set up listener for screen changes
        val listener = object : TermuxBridgeListener {
            override fun onConnected() {
                Logger.i("TerminalView", "Termux bridge CONNECTED - terminal should start receiving data")
                post { invalidate() }
            }

            override fun onDisconnected() {
                Logger.i("TerminalView", "Termux bridge disconnected")
            }

            override fun onScreenChanged() {
                // Update buffer reference and redraw
                termuxBuffer = bridge.getBuffer()
                // Fires on every emulator screen update — can be many times
                // per second during bulk output. Throttled so an active
                // session doesn't flood the Logger write queue.
                Logger.dThrottled("TerminalView", "onScreenChanged", 500) {
                    "onScreenChanged - scheduling redraw (rows=$terminalRows cols=$terminalCols scrollYf=$scrollYf)"
                }
                post {
                    // RIS (`reset`) can clear the emulator transcript while
                    // this view is scrolled into it. Keep the viewport inside
                    // the remaining transcript so drawing resumes at the live
                    // screen instead of indexing rows that no longer exist.
                    val maxScroll = maxScrollYPx().toFloat()
                    if (scrollYf > maxScroll) {
                        scrollYf = maxScroll
                        scroller.forceFinished(true)
                    }
                    // Screen content changed, so the cached URL underline map
                    // no longer matches what is on screen.
                    urlUnderlineDirty = true
                    invalidate()
                }
            }

            override fun onTitleChanged(title: String) {
                // The title is remote-controlled: log its size, never its
                // text. OSC title updates can arrive in rapid bursts, so
                // throttle to avoid flooding the Logger write queue.
                Logger.dThrottled("TerminalView", "onTitleChanged", 1000) {
                    "Terminal title changed (${title.length} chars)"
                }
            }

            override fun onBell() {
                Logger.d("TerminalView", "Terminal bell")
                // `terminal_bell_visual` (default true, gated on
                // `terminal_bell` parent) → 120ms invert flash. Posted to
                // the UI thread because onBell can fire from the emulator
                // background thread.
                val prefs = io.github.tabssh.storage.preferences.PreferenceManager.of(context)
                if (prefs.isBellNotificationEnabled() && prefs.isBellVisual()) {
                    post { triggerVisualBell() }
                }
                // `terminal_bell_vibrate` (default true, gated on `terminal_bell`) was saved and
                // synced but never read, so the switch did nothing.
                if (prefs.isBellNotificationEnabled() &&
                    prefs.isBellVibrate()
                ) {
                    try {
                        @Suppress("DEPRECATION")
                        val vibrator = context.getSystemService(android.content.Context.VIBRATOR_SERVICE)
                            as? android.os.Vibrator
                        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                            vibrator?.vibrate(
                                android.os.VibrationEffect.createOneShot(40, android.os.VibrationEffect.DEFAULT_AMPLITUDE)
                            )
                        } else {
                            vibrator?.vibrate(40)
                        }
                    } catch (e: Exception) {
                        Logger.d("TerminalView", "Bell vibration failed: ${e.message}")
                    }
                }
            }

            override fun onColorsChanged() {
                post { invalidate() }
            }

            override fun onTouchMouseModeChanged() {
                post { invalidate() }
            }

            override fun onCursorStateChanged(visible: Boolean) {
                post {
                    val blink = io.github.tabssh.storage.preferences.PreferenceManager.of(context).isCursorBlinkEnabled()
                    // Control the blink timer based on DECTCEM state, but never let a
                    // DECTCEM hide (\033[?25l) set cursorBlinkPhase to false. On mobile
                    // the cursor disappearing at the prompt (e.g. Claude Code sends
                    // ?25l during tool execution and doesn't restore it after a tab
                    // switch) is a hard UX failure. stopCursorBlink() already leaves
                    // cursorBlinkPhase=true, so just don't override it with visible=false.
                    if (visible) {
                        if (blink) startCursorBlink() else stopCursorBlink()
                    } else {
                        if (blink) stopCursorBlink()
                        // cursorBlinkPhase intentionally left as-is (stays true).
                    }
                    invalidate()
                }
            }

            override fun onCopyToClipboard(text: String) {
                // An OSC 52 payload is attacker-supplied and may hold secrets.
                Logger.d("TerminalView", "Copy to clipboard requested: xxxxx (${text.length} chars)")
            }

            override fun onPasteFromClipboard() {
                Logger.d("TerminalView", "Paste from clipboard requested")
            }

            override fun onError(e: Exception) {
                Logger.e("TerminalView", "Termux bridge error", e)
            }
        }

        currentBridgeListener = listener
        bridge.addListener(listener)

        calculateCellDimensions()

        // The bridge's rows/cols set above reflect that TAB's last-known
        // size — stale (or still the initialize() default) if it was
        // created or last resized while a different tab was on screen. This
        // view's own pixel size hasn't changed on a tab switch (ViewPager2
        // reuses the same TerminalView), so onSizeChanged never re-fires to
        // correct it. Re-push the CURRENT view size into the newly attached
        // bridge/PTY now, otherwise the terminal renders at the wrong row
        // count until the next unrelated resize (rotation, keyboard toggle,
        // font change).
        if (cellWidth > 0f && cellHeight > 0f && width > 0 && height > 0) {
            updateGridSize()
        }

        // Force refresh the buffer reference in case bridge is already connected
        termuxBuffer = bridge.getBuffer()

        // If bridge is already connected, ensure we redraw with current content
        if (bridge.isConnected.value) {
            Logger.i("TerminalView", "Bridge already connected - forcing immediate redraw")
            // Post multiple redraws to ensure content is visible
            post {
                termuxBuffer = bridge.getBuffer()
                invalidate()
            }
            postDelayed({
                termuxBuffer = bridge.getBuffer()
                invalidate()
            }, 100)
            postDelayed({
                termuxBuffer = bridge.getBuffer()
                invalidate()
            }, 500)
        }

        // Start cursor blink if the preference is enabled
        if (io.github.tabssh.storage.preferences.PreferenceManager.of(context).isCursorBlinkEnabled()) {
            startCursorBlink()
        }

        invalidate()

        Logger.i("TerminalView", "Attached Termux bridge: ${terminalRows}x$terminalCols, listener added, connected=${bridge.isConnected.value}")
    }

    /**
     * Set up terminal listener to handle data updates
     */
    private fun setupTerminalListener() {
        val emulator = terminalEmulator ?: return

        // Remove any existing listener before adding a new one to avoid duplicates
        terminalListener?.let { emulator.removeListener(it) }

        val listener = object : TerminalListener {
            override fun onDataReceived(data: ByteArray) {
                // Performance: Mark current cursor row dirty (most data updates cursor line)
                Logger.dThrottled("TerminalView", "dataReceived", 500) {
                    "Terminal data received: ${data.size} bytes"
                }
                post {
                    // Mark cursor row and a few surrounding rows dirty (new lines, scrolling)
                    val bridge = termuxBridge
                    if (bridge != null) {
                        val cursorRow = bridge.getCursorRow()
                        markRowsDirty(maxOf(0, cursorRow - 2), minOf(terminalRows - 1, cursorRow + 2))
                    } else {
                        markAllRowsDirty()
                    }
                    urlUnderlineDirty = true
                    invalidateDirtyRows()
                }
            }

            override fun onDataSent(data: ByteArray) {
                // Could show sent data indicator if needed
            }

            override fun onTitleChanged(title: String) {
                // Terminal title changed (e.g., from OSC sequences). Remote
                // controlled, so only the length is logged. Throttled — OSC
                // title updates can arrive in rapid bursts.
                Logger.dThrottled("TerminalView", "onTitleChanged", 1000) {
                    "Terminal title changed (${title.length} chars)"
                }
            }

            override fun onTerminalError(error: Exception) {
                Logger.e("TerminalView", "Terminal error", error)
            }

            override fun onTerminalConnected() {
                Logger.i("TerminalView", "Terminal connected")
                post {
                    markAllRowsDirty()
                    invalidate()
                }
            }

            override fun onTerminalDisconnected() {
                Logger.i("TerminalView", "Terminal disconnected")
                post {
                    markAllRowsDirty()
                    invalidate()
                }
            }
        }

        terminalListener = listener
        emulator.addListener(listener)
    }

    /**
     * Performance optimization: Mark specific rows as dirty for partial redraw
     */
    private fun markRowsDirty(startRow: Int, endRow: Int) {
        for (row in startRow..minOf(endRow, terminalRows - 1)) {
            dirtyRows.set(row)
        }
    }

    /**
     * Performance optimization: Mark all rows dirty (full redraw)
     */
    private fun markAllRowsDirty() {
        fullRedrawNeeded = true
        urlUnderlineDirty = true
        dirtyRows.set(0, terminalRows)
    }

    /**
     * Performance optimization: Invalidate only dirty regions
     * Uses partial invalidation when possible to reduce GPU work
     */
    private fun invalidateDirtyRows() {
        if (fullRedrawNeeded || dirtyRows.cardinality() > terminalRows / 2) {
            // More than half dirty - just do full redraw
            invalidate()
        } else {
            // Partial invalidation - find bounding rect of dirty rows
            val firstDirty = dirtyRows.nextSetBit(0)
            if (firstDirty >= 0) {
                // The four-arg `invalidate(left, top, right, bottom)` is
                // deprecated — modern Android composer ignores the rect
                // and always invalidates the whole view. The dirty-row
                // tracking above stays useful for any future on-canvas
                // optimisation; the call itself is now full-invalidate.
                invalidate()
            }
        }
    }

    /**
     * Send data to terminal for processing
     */
    fun sendData(data: ByteArray) {
        terminalEmulator?.processInput(data)
        post { invalidate() }
    }

    /**
     * Send text input to remote terminal
     */
    fun sendText(text: String) {
        // Any user input resets cursor blink to the visible phase. This ensures
        // the cursor is never stuck invisible (e.g. after a DECTCEM ?25l that
        // was never followed by ?25h due to a tab switch or network lag).
        if (!cursorBlinkPhase) {
            cursorBlinkPhase = true
            invalidate()
        }

        // Try Termux bridge first (preferred for SSH connections)
        termuxBridge?.let { bridge ->
            bridge.sendText(text)
            return
        }

        // Fall back to local terminal emulator (in-memory, no remote send).
        // Real SSH/VNC paths always have a TermuxBridge attached.
        terminalEmulator?.sendText(text)
            ?: Logger.w("TerminalView", "Unable to send text - no bridge attached")
    }

    /**
     * Send clipboard text to the remote, respecting bracketed paste mode. Always use this for paste —
     * never sendText() — so that programs like vim that enable ?2004 receive properly wrapped paste
     * data, and so that a paste whose lines would run is confirmed first.
     */
    fun pasteText(text: String) {
        val bridge = termuxBridge
        if (bridge != null && bridge.pasteRunsLines(text)) {
            PastePreviewDialog.show(context, text) { sendPaste(it) }
            return
        }
        sendPaste(text)
    }

    private fun sendPaste(text: String) {
        if (!cursorBlinkPhase) {
            cursorBlinkPhase = true
            invalidate()
        }
        termuxBridge?.let { bridge ->
            bridge.pasteText(text)
            return
        }
        terminalEmulator?.pasteText(text)
            ?: Logger.w("TerminalView", "Unable to paste - no bridge attached")
    }

    /**
     * Send special key sequence
     */
    fun sendKeySequence(sequence: String) {
        sendText(sequence)
    }

    // Tracks the most recently handed-out InputConnection. The system calls
    // onCreateInputConnection() again on every focus/config change (soft
    // keyboard reattach, IME switch, orientation change); handing back a
    // brand-new TerminalInputConnection each time used to silently drop any
    // in-flight composing text (CJK/pinyin, glide typing) the previous
    // instance was holding. onCreateInputConnection() now transfers that
    // pending text onto the replacement before dropping the old instance.
    // flushPendingComposing() covers the remaining race where an escape
    // sequence (PGUP/PGDN, bar keys) is written directly to the terminal
    // without going through the InputConnection at all.
    private var activeInputConnection: TerminalInputConnection? = null

    /**
     * Flush any composing (not-yet-committed) IME text to the terminal
     * before an escape sequence bypasses the InputConnection. Without this,
     * hardware/bar-key writes can race ahead of a pending composition and
     * the composing text is lost entirely (Issue: PGUP/PGDN removing a
     * space, corrupting the in-flight command).
     */
    fun flushPendingComposing() {
        activeInputConnection?.flushComposing()
    }

    // --- Sticky modifier state from custom keyboard bar -------------------
    //
    // The custom bar's CTL/ALT buttons toggle a one-shot modifier that the
    // bar itself applies to its own taps. IME keystrokes do not flow through
    // the bar, so without this hook a CTL+letter chord typed letter-via-IME
    // would arrive as a literal letter. We therefore lift the modifier
    // state into TerminalView so onKeyDown() and the InputConnection paths
    // can both consume it.
    private var pendingCtrl = false
    private var pendingAlt = false
    private var pendingShift = false

    // PREFIX visual latch — PRE is a shortcut for physically pressing the
    // multiplexer bind (e.g. Ctrl-B), so TabTerminalActivity sends the
    // prefix bytes to the terminal the instant PRE is tapped, not deferred.
    // This flag no longer carries bytes to prepend — it only tracks whether
    // the NEXT user keystroke (hardware key, IME text, or custom-bar key)
    // should disarm the PRE key's armed visual, since tmux/screen is now
    // server-side waiting for that keystroke regardless of app-side state.
    private var pendingPrefixArmed = false

    /** Notified after a pending modifier is consumed so the bar can clear UI. */
    var onModifierConsumed: (() -> Unit)? = null

    /**
     * Notified after [consumePendingPrefix] fires so the bar can clear
     * the armed-PREFIX visual state. Posted to the main looper — safe to
     * call from any thread (including the InputConnection thread).
     */
    var onPrefixConsumed: (() -> Unit)? = null

    /** Arm/clear the PREFIX visual-disarm latch (bytes already sent by the caller). */
    fun setPendingPrefix(bytes: ByteArray?) {
        pendingPrefixArmed = bytes != null
    }

    /**
     * Clear every per-tab transient latch (PREFIX armed state + its consumed
     * callback, and the bar's one-shot CTL/ALT/SFT modifiers) before this
     * view is (re)bound to a terminal session.
     *
     * [TerminalView] instances are recycled by ViewPager2's RecyclerView —
     * both [attachTerminalEmulator] overloads rebind the SAME instance to a
     * different tab's session as the user swipes past the offscreen page
     * limit. Without this reset, a PREFIX latch armed on tab A (never
     * consumed because the user swiped away before pressing another key)
     * stayed on this instance's [pendingPrefixArmed]/[onPrefixConsumed], so
     * the very next keystroke on whichever unrelated tab this view got
     * rebound to fired the stale tab-A [onPrefixConsumed] closure — and the
     * Activity's own `prefixArmed` disarm in `syncActiveTabUi()` only
     * touches `getActiveTerminalView()`'s CURRENT resolution, not the
     * specific instance that was actually armed, so it does not reliably
     * reach the recycled view either. The same leak applied to the bar's
     * sticky CTL/ALT/SFT modifiers.
     */
    private fun resetPerTabTransientState() {
        pendingPrefixArmed = false
        onPrefixConsumed = null
        pendingCtrl = false
        pendingAlt = false
        pendingShift = false
        onModifierConsumed = null
    }

    /**
     * If the PREFIX visual latch is armed, clear it and notify
     * [onPrefixConsumed] so the host can drop the PRE key's armed visual.
     * The prefix bytes were already sent to the terminal at arm time —
     * this only fires on the NEXT keystroke after that, purely for UI
     * state, and no longer sends anything itself.
     */
    internal fun consumePendingPrefix() {
        if (!pendingPrefixArmed) return
        pendingPrefixArmed = false
        mainHandler.post { onPrefixConsumed?.invoke() }
    }

    /** Set/clear the pending one-shot modifier (CTL, ALT, or SFT from the bar). */
    fun setPendingModifier(modifier: String?) {
        pendingCtrl = modifier == "CTL"
        pendingAlt = modifier == "ALT"
        pendingShift = modifier == "SFT"
    }

    fun isPendingCtrl(): Boolean = pendingCtrl
    fun isPendingAlt(): Boolean = pendingAlt
    fun isPendingShift(): Boolean = pendingShift

    private fun consumePendingModifier() {
        if (pendingCtrl || pendingAlt || pendingShift) {
            pendingCtrl = false
            pendingAlt = false
            pendingShift = false
            onModifierConsumed?.invoke()
        }
    }

    /**
     * Send a single character with the pending bar modifier applied. Used by
     * the InputConnection commitText path where we don't have a full KeyEvent.
     * Returns true if a modifier was applied (and therefore consumed).
     */
    fun sendCharWithPendingModifier(c: Char): Boolean = when {
        pendingCtrl -> {
            val upper = c.uppercaseChar()
            val ctrlChar: Char = when {
                upper in 'A'..'Z' -> (upper.code - 'A'.code + 1).toChar()
                c == ' ' || c == '@' -> '\u0000'
                c == '[' -> '\u001B'
                c == '\\' -> '\u001C'
                c == ']' -> '\u001D'
                c == '^' -> '\u001E'
                c == '_' -> '\u001F'
                c == '?' -> '\u007F'
                else -> c
            }
            sendText(ctrlChar.toString())
            consumePendingModifier()
            true
        }

        pendingAlt -> {
            sendKeySequence("\u001b$c")
            consumePendingModifier()
            true
        }

        pendingShift -> {
            // For printable chars from the bar (symbols, digits) shift just
            // uppercases; IME handles capitalisation for letter keys directly.
            sendText(c.uppercaseChar().toString())
            consumePendingModifier()
            true
        }

        else -> false
    }

    /**
     * Apply terminal theme
     */
    fun applyTheme(theme: Theme) {
        currentTheme = theme

        // Update colors
        backgroundPaint.color = theme.background
        textPaint.color = theme.foreground

        // URL underline: use theme primary when available, otherwise the default link-blue.
        urlUnderlinePaint.color = theme.primary ?: ContextCompat.getColor(context, R.color.terminal_link)

        // Update terminal buffer colors
        terminalBuffer?.let { buffer ->
            buffer.setColors(theme.ansiColors)
        }

        invalidate()
    }

    /**
     * Set font size and recalculate terminal layout
     * @param sizeInSp Font size in SP units (8-32)
     */
    fun setFontSize(sizeInSp: Int) {
        val clampedSize = sizeInSp.coerceIn(8, 32)
        textPaint.textSize = clampedSize * resources.displayMetrics.density
        calculateCellDimensions()
        updateGridSize()

        invalidate()
        Logger.d("TerminalView", "Font size changed to ${clampedSize}sp (${terminalCols}x$terminalRows)")
    }

    /**
     * Get current font size in SP units
     */
    fun getFontSize(): Int = (textPaint.textSize / resources.displayMetrics.density).toInt()

    /**
     * Set terminal font typeface
     * @param fontValue Font value from preferences (e.g., "jetbrains_mono_nerd")
     */
    fun setFont(fontValue: String) {
        val typeface = io.github.tabssh.utils.FontManager.getTypeface(context, fontValue)
        textPaint.typeface = typeface
        calculateCellDimensions()
        updateGridSize()

        fullRedrawNeeded = true
        invalidate()
        Logger.d("TerminalView", "Font changed to: $fontValue")
    }

    /**
     * Set terminal font by typeface directly
     */
    fun setTypeface(typeface: android.graphics.Typeface) {
        textPaint.typeface = typeface
        calculateCellDimensions()
        updateGridSize()
        fullRedrawNeeded = true
        invalidate()
    }

    /**
     * Get terminal size
     */
    fun getTerminalSize(): Pair<Int, Int> = Pair(terminalCols, terminalRows)

    /**
     * Clear terminal screen
     */
    fun clearScreen() {
        terminalBuffer?.clear()
        invalidate()
    }

    /**
     * Take keyboard input over from whichever sibling view had it, and make
     * sure the IME is actually up for it.
     *
     * Moving Android focus alone is not enough inside a Panes grid: every
     * tile is a TerminalView with its own [onCreateInputConnection], and an
     * IME that is already up keeps typing into the connection it was handed
     * when it came up. That is why switching panes appeared to do nothing
     * until the keyboard was toggled — [toggleKeyboard]'s `showSoftInput`
     * was what re-bound the connection. `restartInput` does exactly that
     * re-bind on its own.
     *
     * `show` (not toggle) is deliberate: a tap that MOVES pane focus is the
     * user saying "I want to type here", and if no IME is up the restart
     * rebinds a connection nobody is typing into. Showing only when one is
     * already visible keeps an in-progress keyboard from flickering on every
     * pane switch, while still raising it on the first tap into a fresh
     * pane — previously that tap did nothing visible and the pane read as
     * simply refusing to accept input.
     */
    fun focusForPaneInput() {
        if (!isFocused) requestFocus()
        inputMethodManager.restartInput(this)
        if (!hasWindowFocus()) {
            Logger.d("TerminalView", "Pane input focus taken (no window focus; IME not shown)")
            return
        }
        val imeVisible = ViewCompat.getRootWindowInsets(this)
            ?.isVisible(WindowInsetsCompat.Type.ime()) == true
        if (imeVisible) {
            Logger.d("TerminalView", "Pane input focus taken; IME already visible, left up")
            return
        }
        if (hasHardwareKeyboard()) {
            Logger.d("TerminalView", "Pane input focus taken; hardware keyboard active, IME not shown")
            return
        }
        // SHOW_FORCED, for the same reason toggleKeyboard uses it: a prior
        // explicit hide in this process poisons every later implicit show
        // for the rest of the session (see toggleKeyboard).
        inputMethodManager.showSoftInput(this, InputMethodManager.SHOW_FORCED)
        Logger.d("TerminalView", "Pane input focus taken; showing keyboard")
    }

    /**
     * Toggle soft keyboard (mobile-first UX).
     *
     * `inputMethodManager.isActive(this)` checks "is the IME bound to
     * this view" — NOT "is the IME visible". After the user explicitly
     * hides the keyboard (e.g. via back-press or a second tap), the IME
     * stays bound to TerminalView but is no longer drawn. Using
     * `isActive` then routed every subsequent toggle into the hide
     * branch, which is a no-op when already hidden, so the keyboard
     * never reappeared. Symptom: works once, then dead until the
     * activity is recreated.
     *
     * Real IME visibility lives in WindowInsets — query it via
     * `WindowInsetsCompat.Type.ime()`.
     */
    fun toggleKeyboard() {
        if (!hasWindowFocus()) return
        // Issue #12 (follow-up) — copy mode locks the IME. Every tap inside
        // selection mode used to fall through to `onSingleTapConfirmed`
        // which called `toggleKeyboard()`, and the IME show/hide resized
        // the viewport under the user's finger — the "screen jumps while
        // selecting" symptom. Gate the toggle on any selection-related
        // state so a tap-to-place-anchor, tap-to-move-focus, or
        // tap-inside-highlight cannot flip the keyboard visibility.
        if (selectionActive || selectionArmed || selectionArmRunnable != null) {
            Logger.d("TerminalView", "Keyboard toggle suppressed — in selection mode")
            return
        }
        val visible = ViewCompat.getRootWindowInsets(this)
            ?.isVisible(WindowInsetsCompat.Type.ime()) == true
        if (visible) {
            inputMethodManager.hideSoftInputFromWindow(windowToken, 0)
            Logger.d("TerminalView", "Hiding keyboard")
        } else {
            // When a hardware keyboard is connected and open, the soft IME is
            // redundant — a single tap on the terminal should not raise it.
            // Explicit user actions (toolbar button / palette) still route
            // through the activity-level toggleKeyboard, which honours the
            // user's intent.
            if (hasHardwareKeyboard()) {
                Logger.d("TerminalView", "Keyboard show suppressed — hardware keyboard active")
                return
            }
            requestFocus()
            // SHOW_IMPLICIT is a no-op once the IME has been explicitly
            // hidden anywhere in this process — InputMethodManager's
            // "explicitly hidden" bookkeeping isn't scoped per-window, and
            // hideSoftInputFromWindow() a few lines above (or the same call
            // from forceHideKeyboard()/BACK) sets it on every hide. That
            // poisons every later implicit show for the rest of the app
            // session: the log line below still runs (showSoftInput() was
            // called), but the system silently drops the request, so the
            // keyboard never reappears. SHOW_FORCED bypasses that history.
            inputMethodManager.showSoftInput(this, InputMethodManager.SHOW_FORCED)
            Logger.d("TerminalView", "Showing keyboard")
        }
    }

    /**
     * True when a hardware keyboard is connected and currently exposed
     * (physical keyboard attached, not folded away). When true, both the
     * soft IME and the custom on-screen key bar are redundant.
     */
    private fun hasHardwareKeyboard(): Boolean {
        val cfg = resources.configuration
        return cfg.keyboard != android.content.res.Configuration.KEYBOARD_NOKEYS &&
            cfg.hardKeyboardHidden == android.content.res.Configuration.HARDKEYBOARDHIDDEN_NO
    }

    /**
     * Force-hide the IME regardless of current selection state. Used at
     * selection-mode entry so the viewport does not resize under the
     * user's finger while they are placing the anchor.
     */
    private fun forceHideKeyboard() {
        if (!hasWindowFocus()) return
        val visible = ViewCompat.getRootWindowInsets(this)
            ?.isVisible(WindowInsetsCompat.Type.ime()) == true
        if (visible) {
            inputMethodManager.hideSoftInputFromWindow(windowToken, 0)
            Logger.d("TerminalView", "Force-hiding keyboard for selection mode")
        }
    }

    /** Multiplier from `terminal_line_spacing` pref (100–200%, stored as Int). */
    private var lineSpacingMultiplier: Float = 1.2f

    /** Visual bell — briefly invert the terminal's foreground/background
     *  colors as a non-audible BEL indicator. Implemented via a transient
     *  overlay flag the draw path checks; auto-clears after 120ms. */
    @Volatile private var visualBellActive = false
    private fun triggerVisualBell() {
        visualBellActive = true
        invalidate()
        postDelayed({
            visualBellActive = false
            invalidate()
        }, 120)
    }

    fun setLineSpacingPercent(percent: Int) {
        lineSpacingMultiplier = (percent.coerceIn(100, 200)) / 100f
        calculateCellDimensions()
        updateGridSize()
        requestLayout()
        invalidate()
    }

    private fun calculateCellDimensions() {
        val fontMetrics = textPaint.fontMetrics
        cellHeight = (fontMetrics.bottom - fontMetrics.top) * lineSpacingMultiplier
        // Use 'M' as reference for monospace
        cellWidth = textPaint.measureText("M")
    }

    /**
     * Row count used only for [gridTop]'s visual slack computation — updated
     * immediately in [onSizeChanged], unlike [terminalRows] which stays at
     * its old value until the debounced [updateGridSize] (PTY SIGWINCH)
     * fires. Without this split, a keyboard toggle briefly left [gridTop]
     * computing slack against the stale row count, which could push up to a
     * full cell height of padding above the grid until the debounce caught
     * up — the visible "padding jump" on keyboard show/hide.
     */
    private var visualRows: Int = terminalRows

    /**
     * Y origin of the character grid. The view height rarely divides evenly into
     * whole cell rows; the leftover slack (< one cell) is split between the top
     * of the grid and the bottom (below the last row) instead of stacking the
     * whole remainder above — halving the maximum visual jump a keyboard
     * toggle can cause. Slack is capped at one cell upward, but deliberately
     * NOT floored at zero: if the grid transiently overflows the view (rows
     * lag during the resize debounce), the negative offset shifts the grid up
     * so the BOTTOM row — prompt / status line, the part the user is looking
     * at — stays visible and the overflow clips at the top instead.
     */
    private val gridTop: Float
        get() {
            if (cellHeight <= 0f) return paddingTop.toFloat()
            val slack = (height - paddingTop - paddingBottom) - visualRows * cellHeight
            return paddingTop + (slack / 2f).coerceAtMost(cellHeight)
        }

    /**
     * Recompute cols/rows from the current view size and cell dimensions, then
     * push the new grid to the PTY and buffers. Called whenever EITHER input
     * changes: the view size (onSizeChanged, debounced) or the cell metrics
     * (font size / typeface / line-spacing setters, immediate). The setters
     * previously updated cellHeight without recomputing rows — leaving
     * rows*cellHeight larger than the view and clipping the bottom row — and
     * the font-size path never resized the Termux PTY at all.
     */
    private fun updateGridSize() {
        if (cellWidth <= 0f || cellHeight <= 0f) return
        // The scrollbar gutter comes out of the usable width so the last
        // column never renders under the always-visible track.
        val availableWidth = width - paddingLeft - paddingRight - scrollbarReservePx
        val availableHeight = height - paddingTop - paddingBottom
        if (availableWidth <= 0 || availableHeight <= 0) return
        val newCols = (availableWidth / cellWidth).toInt().coerceAtLeast(40)
        val newRows = (availableHeight / cellHeight).toInt().coerceAtLeast(10)
        visualRows = newRows
        if (newCols == terminalCols && newRows == terminalRows) return
        terminalCols = newCols
        terminalRows = newRows
        termuxBridge?.resize(terminalCols, terminalRows)
        terminalBuffer?.resize(terminalRows, terminalCols)
        terminalEmulator?.resize(terminalRows, terminalCols)
        // The buffer/emulator now hold a different grid than what's on
        // screen, and a full-screen app like vim/neovim may not emit any
        // new PTY bytes right after a resize (it just repaints in place at
        // the new dimensions) — without this, the stale pre-resize pixels
        // stay on screen, showing as corrupted/frozen output until the
        // next unrelated redraw.
        invalidate()
        Logger.d(
            "TerminalView",
            "Terminal resized: ${terminalRows}x$terminalCols " +
                "(visualRows=$visualRows scrollYf=$scrollYf gridTop=$gridTop)"
        )
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val desiredWidth = (terminalCols * cellWidth + paddingLeft + paddingRight + scrollbarReservePx).toInt()
        val desiredHeight = (terminalRows * cellHeight + paddingTop + paddingBottom).toInt()

        val measuredWidth = resolveSize(desiredWidth, widthMeasureSpec)
        val measuredHeight = resolveSize(desiredHeight, heightMeasureSpec)

        setMeasuredDimension(measuredWidth, measuredHeight)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)

        updateSystemGestureExclusion(w, h)

        if (cellWidth <= 0 || cellHeight <= 0) return

        // Cheap, immediate recompute of the visual row count so gridTop's
        // slack tracks the new size right away — only updateGridSize()
        // (PTY resize + SIGWINCH) stays debounced below, to avoid spamming
        // the remote with resize events during a keyboard show/hide
        // animation's rapid-fire onSizeChanged calls.
        val availableHeight = h - paddingTop - paddingBottom
        if (availableHeight > 0) {
            visualRows = (availableHeight / cellHeight).toInt().coerceAtLeast(10)
            invalidate()
        }

        // Cancel any resize that hasn't fired yet; the final settled size wins.
        pendingResize?.let { resizeHandler.removeCallbacks(it) }

        val r = Runnable {
            pendingResize = null
            updateGridSize()
        }
        pendingResize = r
        resizeHandler.postDelayed(r, RESIZE_DEBOUNCE_MS)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        // Draw background
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), backgroundPaint)

        // Prefer Termux buffer rendering if available
        termuxBuffer?.let { buffer ->
            renderTermuxBuffer(canvas, buffer)
            // Visual bell overlay — XOR-ish full-screen flash via translucent
            // accent. Cheap; auto-clears in 120ms via postDelayed.
            if (visualBellActive) {
                canvas.drawColor(ContextCompat.getColor(context, R.color.terminal_bell_flash))
            }
            // Scrollback thumb overlay — last so it sits above all content.
            drawScrollThumb(canvas)
            drawTrackpadPointer(canvas)
            return
        }

        // Fall back to old emulator rendering
        terminalRenderer?.let { renderer ->
            terminalBuffer?.let { buffer ->
                renderer.render(
                    canvas,
                    buffer,
                    paddingLeft.toFloat(),
                    gridTop,
                    cellWidth,
                    cellHeight,
                    scrollYInt
                )
                // URL underline pass — drawn after text so underlines are on top of glyphs.
                val rows = buffer.getRows()
                val cols = buffer.getCols()
                val urlUnderlineH = maxOf(2f, cellHeight * 0.06f)
                // Glyphs are vertically centered in the cell (see
                // TerminalRenderer.render); anchor underlines to the glyph
                // box bottom, not the cell bottom, so they hug the text.
                val fbFm = textPaint.fontMetrics
                val fbGlyphBottom = (cellHeight - (fbFm.bottom - fbFm.top)) / 2f - fbFm.top + fbFm.bottom
                for (row in 0 until rows) {
                    val rowBottom = gridTop + (row + 1) * cellHeight - scrollYInt
                    if (rowBottom < 0 || rowBottom - cellHeight > height) continue
                    val fbUnderlineBottom = rowBottom - cellHeight + fbGlyphBottom
                    val fbUnderlineTop = fbUnderlineBottom - urlUnderlineH
                    val line = buffer.getLine(row)
                    // Regex URL underlines
                    val rowText = line?.map { it.char }?.joinToString("") ?: continue
                    for (urlRange in findUrlRanges(rowText, urlPattern)) {
                        val ux = paddingLeft + urlRange.first * cellWidth
                        val uw = (urlRange.last - urlRange.first + 1) * cellWidth
                        canvas.drawRect(ux, fbUnderlineTop, ux + uw, fbUnderlineBottom, urlUnderlinePaint)
                    }
                    // OSC 8 cell-attribute underlines — run-length encoded to avoid
                    // drawing one rect per cell.
                    var linkRunStart = -1
                    for (col in 0..cols) {
                        val hasLink = col < cols && line[col].url != null
                        if (hasLink && linkRunStart < 0) {
                            linkRunStart = col
                        } else if (!hasLink && linkRunStart >= 0) {
                            val ux = paddingLeft + linkRunStart * cellWidth
                            val uw = (col - linkRunStart) * cellWidth
                            canvas.drawRect(ux, fbUnderlineTop, ux + uw, fbUnderlineBottom, urlUnderlinePaint)
                            linkRunStart = -1
                        }
                    }
                }
            } ?: run {
                Logger.wThrottled("TerminalView", "bufferNullOnDraw", 5000) {
                    "Terminal buffer is null in onDraw"
                }
            }
        } ?: run {
            Logger.wThrottled("TerminalView", "rendererNullOnDraw", 5000) {
                "Terminal renderer is null in onDraw"
            }
        }

        // Scrollback thumb overlay for the fallback renderer path.
        drawScrollThumb(canvas)
    }

    /**
     * Render terminal content from Termux buffer
     * Uses direct TerminalRow access for proper character rendering
     */
    private fun renderTermuxBuffer(canvas: Canvas, buffer: com.termux.terminal.TerminalBuffer) {
        val bridge = termuxBridge ?: run {
            Logger.w("TerminalView", "renderTermuxBuffer: bridge is null")
            return
        }
        val emulator = bridge.getEmulator() ?: run {
            Logger.w("TerminalView", "renderTermuxBuffer: emulator is null")
            return
        }
        val rows = bridge.getRows()
        val cols = bridge.getCols()
        val cursorRow = bridge.getCursorRow()
        val cursorCol = bridge.getCursorCol()
        val cursorVisible = bridge.isCursorVisible()

        val startX = paddingLeft.toFloat()
        val startY = gridTop

        // Convert pixel scroll offset to row offset (negative = into scrollback).
        val scrollRows = if (cellHeight > 0f) (scrollYInt / cellHeight).toInt() else 0

        // Sub-row smooth scrolling: apply fractional pixel offset as a canvas
        // translate so rows glide continuously rather than snapping one full row
        // at a time. The translate shifts content UP by the sub-row fraction;
        // one extra row (row `rows`) is drawn at the bottom to fill the resulting
        // gap. The canvas is saved/restored so overlays drawn after the loop are
        // not affected by the translate.
        // NOTE: must use (scrollYf % cellHeight), NOT (scrollYf - scrollY).
        // View.getScrollY() is always 0 because we never call View.scrollTo();
        // using it made fracOffset equal the full scrollYf, shifting all content
        // off-screen the moment the user scrolled.
        val fracOffset = if (cellHeight > 0f) scrollYf % cellHeight else 0f
        if (fracOffset > 0f) canvas.save()
        if (fracOffset > 0f) canvas.translate(0f, -fracOffset)

        // Draw all rows (plus one extra at the bottom when scrolling is fractional
        // so the translate gap is filled).
        val extraRow = if (fracOffset > 0f) 1 else 0

        // Precompute wrap-aware URL underline ranges for the live-screen rows.
        // Pass 3 draws underlines from this map, so a URL that spans a soft-wrap
        // boundary gets underlined on every continuation row, not just the row
        // where the scheme prefix happens to sit.
        //
        // Iterates 0..rows-1, coalesces soft-wrap segments via isRowSoftWrapped(),
        // runs the URL regex once against the combined segment text, and maps each
        // match offset back to (row, colRange). Scrollback rows are not populated
        // here — they still use the per-row fallback below (Pass 3 also runs the
        // legacy row-local scan for any externalRow the map does not cover).
        val urlKey = (scrollRows.toLong() shl 32) or (rows.toLong() shl 16) or cols.toLong()
        if (urlUnderlineDirty || urlKey != urlUnderlineKey) {
            urlUnderlineKey = urlKey
            urlUnderlineDirty = false
            rebuildUrlUnderlines(rows)
        }
        val urlUnderlineByRow = urlUnderlineCache

        // Baseline offset that vertically CENTERS the font box in the cell.
        // cellHeight includes the line-spacing multiplier, so the cell is
        // taller than the font box; pinning glyphs to the cell bottom
        // (the old `rowBottom - descent()`) stacked ALL of that leading
        // above the glyph, so the full-cell cursor floated visibly above
        // the text (worse the higher the spacing pref). Splitting the
        // leading evenly keeps glyphs aligned with the cursor, selection,
        // and search overlays at any line-spacing setting.
        val fm = textPaint.fontMetrics
        val baselineInCell = (cellHeight - (fm.bottom - fm.top)) / 2f - fm.top

        for (row in 0 until rows + extraRow) {
            val rowTop = startY + row * cellHeight
            val rowBottom = startY + (row + 1) * cellHeight
            val y = rowTop + baselineInCell

            // Clear row background
            canvas.drawRect(startX, rowTop, width.toFloat(), rowBottom, backgroundPaint)

            // Negative externalRow values index into the scrollback transcript.
            val externalRow = row - scrollRows
            val internalRow = try {
                buffer.externalToInternalRow(externalRow)
            } catch (e: Exception) {
                continue
            }

            // allocateFullLineIfNecessary() is a WRITE — rows are null until
            // something is drawn into them, so rendering a blank screen region
            // mutates the buffer from the UI thread while the SSH read loop
            // appends on Dispatchers.IO. The Termux library locks nothing, so
            // take the bridge's emulator lock for the allocate plus a copy of
            // the row's text and styles, then draw from the snapshot with the
            // lock released — canvas work must never run inside it.
            var charsUsed = 0
            val rowSnapshotted = bridge.withEmulatorLock {
                val terminalRow = try {
                    buffer.allocateFullLineIfNecessary(internalRow)
                } catch (e: Exception) {
                    Logger.w("TerminalView", "Error getting row $row: ${e.message}")
                    return@withEmulatorLock false
                }
                charsUsed = minOf(terminalRow.spaceUsed, terminalRow.mText.size)
                if (rowChars.size < charsUsed) rowChars = CharArray(charsUsed)
                System.arraycopy(terminalRow.mText, 0, rowChars, 0, charsUsed)
                if (rowStyles.size < cols) rowStyles = LongArray(cols)
                for (styleCol in 0 until cols) {
                    rowStyles[styleCol] = try {
                        terminalRow.getStyle(styleCol)
                    } catch (_: Exception) {
                        0L
                    }
                }
                true
            }
            if (!rowSnapshotted) continue

            val lineChars = rowChars

            // ── Pass 1: non-default cell backgrounds ────────────────────────
            // Backgrounds are per-cell; text is batched below. Separating the
            // two passes avoids switching paint state between rect and text ops.
            var bgCharIdx = 0
            var bgCol = 0
            while (bgCol < cols && bgCharIdx < charsUsed) {
                val style = rowStyles[bgCol]
                // INVERSE (SGR 7) swaps fg/bg: the cell's background becomes
                // the foreground colour, and it must be drawn even when the
                // cell uses the default colours.
                val inverse = (
                    com.termux.terminal.TextStyle.decodeEffect(style) and
                        com.termux.terminal.TextStyle.CHARACTER_ATTRIBUTE_INVERSE
                    ) != 0
                val bg = if (inverse) {
                    com.termux.terminal.TextStyle.decodeForeColor(style)
                } else {
                    com.termux.terminal.TextStyle.decodeBackColor(style)
                }
                if (inverse || bg != com.termux.terminal.TextStyle.COLOR_INDEX_BACKGROUND) {
                    val bx = startX + bgCol * cellWidth
                    backgroundPaint.color = termuxColorToAndroid(bg)
                    canvas.drawRect(bx, rowTop, bx + cellWidth, rowBottom, backgroundPaint)
                }
                // Bounds are charsUsed, not lineChars.size: the snapshot array is
                // reused across rows and anything past charsUsed is stale text
                // from a previous, longer row.
                val ch = if (bgCharIdx < charsUsed) lineChars[bgCharIdx] else ' '
                val cp = if (Character.isHighSurrogate(ch) && bgCharIdx + 1 < charsUsed) {
                    Character.toCodePoint(ch, lineChars[bgCharIdx + 1])
                } else {
                    ch.code
                }
                val cw = com.termux.terminal.WcWidth.width(cp)
                // Zero-width chars (combining marks, VS16, ZWJ) share their
                // base glyph's cell — advancing the column for them shifted
                // every following cell one to the right.
                bgCol += if (cw > 0) cw else 0
                bgCharIdx += if (cp > 0xFFFF) 2 else 1
            }
            backgroundPaint.color = currentTheme?.background ?: Color.BLACK

            // ── Pass 2: text in style runs ──────────────────────────────────
            // Batching runs reduces canvas.drawText calls from ~cols (1 per char)
            // to ~runs (1 per style change). For typical ASCII output this is
            // a 10–30× reduction in JNI draw calls, eliminating the scroll jank.
            //
            // Run invariants:
            //   - All chars share the same fg colour + effects (bold/italic/underline)
            //   - All chars are single-cell-width (double-width chars flush & draw solo)
            // Spaces and NUL cells break the run but are not drawn themselves.
            runBuf.setLength(0)
            var runStartCol = 0
            var runStyle = 0L

            fun flushRun() {
                if (runBuf.isEmpty()) return
                if (configureGlyphPaint(runStyle)) {
                    canvas.drawText(runBuf, 0, runBuf.length, startX + runStartCol * cellWidth, y, textPaint)
                }
                resetGlyphPaint()
                runBuf.clear()
            }

            var charIndex = 0
            var col = 0
            // Column of the most recent solo-drawn double-width glyph; a
            // zero-width mark arriving while no run is open composes there.
            var lastWideCol = -1
            while (col < cols && charIndex < charsUsed) {
                val char = if (charIndex < charsUsed) lineChars[charIndex] else ' '
                val codePoint: Int
                val charsConsumed: Int
                if (Character.isHighSurrogate(char) && charIndex + 1 < charsUsed) {
                    codePoint = Character.toCodePoint(char, lineChars[charIndex + 1])
                    charsConsumed = 2
                } else {
                    codePoint = char.code
                    charsConsumed = 1
                }

                val style = rowStyles[col]
                val charWidth = com.termux.terminal.WcWidth.width(codePoint)
                val isVisible = codePoint != 0 && codePoint != ' '.code

                if (isVisible && charWidth == 0) {
                    // Zero-width char (combining mark, variation selector,
                    // ZWJ): belongs to the PRECEDING glyph's cell — it must
                    // never advance the column or break the run (staying in
                    // the same drawText call is what makes it compose onto
                    // its base glyph).
                    if (runBuf.isNotEmpty()) {
                        val count = Character.toChars(codePoint, charBuf, 0)
                        runBuf.append(charBuf, 0, count)
                    } else if (lastWideCol >= 0) {
                        // Base glyph was double-width and already drawn solo —
                        // draw the mark at that glyph's origin so it overlays.
                        if (configureGlyphPaint(style)) {
                            val count = Character.toChars(codePoint, wideCharBuf, 0)
                            canvas.drawText(wideCharBuf, 0, count, startX + lastWideCol * cellWidth, y, textPaint)
                        }
                        resetGlyphPaint()
                    }
                    // No base glyph at all (row starts with a lone mark):
                    // nothing sensible to compose onto — drop it.
                } else if (isVisible) {
                    // Style differs or double-width char → flush current run first.
                    // Full style equality: with INVERSE the glyph colour comes
                    // from the BACKGROUND field, so fg+effect equality alone
                    // would merge inverse runs of different backgrounds.
                    val sameStyle = runBuf.isNotEmpty() && style == runStyle
                    val isWide = charWidth > 1
                    if (!sameStyle || isWide) flushRun()

                    if (isWide) {
                        lastWideCol = col
                        // Double-width glyph: draw solo using wideCharBuf so it
                        // does not alias the charBuf used for run accumulation.
                        if (configureGlyphPaint(style)) {
                            val wideCount = Character.toChars(codePoint, wideCharBuf, 0)
                            canvas.drawText(wideCharBuf, 0, wideCount, startX + col * cellWidth, y, textPaint)
                        }
                        resetGlyphPaint()
                        // A wide glyph always ends any pending run. runStyle must
                        // be reset here so the NEXT character's sameStyle check
                        // compares against its own style, not the pre-flush style.
                        runStyle = 0L
                    } else {
                        // Normal single-cell char: append to run.
                        if (runBuf.isEmpty()) {
                            runStartCol = col
                            runStyle = style
                        }
                        val count = Character.toChars(codePoint, charBuf, 0)
                        runBuf.append(charBuf, 0, count)
                    }
                } else {
                    // Space / NUL breaks any active run — and any pending
                    // compose target (a mark never composes across a gap).
                    flushRun()
                    lastWideCol = -1
                }

                // Zero-width chars share their base glyph's cell — never
                // advance the column for them.
                col += if (charWidth > 0) charWidth else 0
                charIndex += charsConsumed
            }
            flushRun()

            // ── Pass 3: URL underlines ──────────────────────────────────────
            // Draw a thin colored rect below every URL on this row (both
            // OSC 8 spans and regex-detected URLs). Only the live-screen rows
            // are checked for OSC 8; scrollback rows fall back to regex only.
            val urlUnderlineH = maxOf(2f, cellHeight * 0.06f)
            // Anchor underlines to the glyph box bottom (baseline + descent),
            // not the cell bottom — glyphs are vertically centered in the
            // cell, so a cell-bottom underline would detach below the text.
            val urlUnderlineBottom = y + fm.bottom
            val urlUnderlineTop = urlUnderlineBottom - urlUnderlineH
            // OSC 8 spans — emitted by the read loop's appendWithOsc8Tracking.
            // `bridge` is already non-null here (it's the outer function parameter).
            if (externalRow in 0 until rows) {
                for ((startCol, endCol, _) in bridge.getOsc8RangesForRow(externalRow)) {
                    val ux = startX + startCol * cellWidth
                    val uw = (endCol - startCol) * cellWidth
                    canvas.drawRect(ux, urlUnderlineTop, ux + uw, urlUnderlineBottom, urlUnderlinePaint)
                }
            }
            // Regex-detected URLs.
            //
            // For live-screen rows we use the wrap-aware urlUnderlineByRow map
            // built above so a URL that spans a soft-wrap boundary is underlined
            // on every continuation row. Scrollback rows (externalRow < 0) fall
            // back to the per-row scan — they are not precomputed because
            // isRowSoftWrapped/getRowText only cover the live screen.
            val precomputed = urlUnderlineByRow[externalRow]
            if (precomputed != null) {
                for (range in precomputed) {
                    val ux = startX + range.first * cellWidth
                    val uw = (range.last - range.first + 1) * cellWidth
                    canvas.drawRect(ux, urlUnderlineTop, ux + uw, urlUnderlineBottom, urlUnderlinePaint)
                }
            } else {
                val rowText = try {
                    buffer.getSelectedText(0, externalRow, cols, externalRow) ?: ""
                } catch (_: Exception) {
                    ""
                }
                for (urlRange in findUrlRanges(rowText, urlPattern)) {
                    val ux = startX + urlRange.first * cellWidth
                    val uw = (urlRange.last - urlRange.first + 1) * cellWidth
                    canvas.drawRect(ux, urlUnderlineTop, ux + uw, urlUnderlineBottom, urlUnderlinePaint)
                }
            }
        }

        // Restore canvas after the translated row drawing so that selection
        // handles, search highlights, and the cursor are drawn at true screen
        // coordinates (not offset by the sub-row fraction).
        if (fracOffset > 0f) canvas.restore()

        // Selection overlay sits between glyphs and cursor — text below
        // remains readable through the translucent fill, and the cursor
        // still draws on top.
        drawSelectionOverlay(canvas)

        // Search highlights — drawn above selection so they're always visible.
        drawSearchHighlights(canvas, scrollRows)

        // Draw cursor based on style (0=block, 1=underline, 2=bar/I-beam).
        // Hide only when scrolled into scrollback (cursor belongs to the live screen)
        // or out of bounds. DECTCEM (\033[?25l) is intentionally ignored here — on
        // mobile, losing the cursor at the prompt (e.g. Claude Code hide/show race
        // after a tab switch) is a hard UX failure. The blink timer is still paused
        // on DECTCEM hide to avoid visual noise during batch ncurses redraws.
        if (cursorBlinkPhase && scrollRows == 0 && cursorRow in 0 until rows && cursorCol in 0 until cols) {
            val cursorX = startX + cursorCol * cellWidth
            val cursorY = startY + cursorRow * cellHeight
            cursorPaint.color = currentTheme?.cursor ?: Color.WHITE
            cursorPaint.alpha = 200

            when (bridge.getCursorStyle()) {
                // Block cursor - filled rectangle
                0 -> {
                    cursorPaint.alpha = 128
                    canvas.drawRect(cursorX, cursorY, cursorX + cellWidth, cursorY + cellHeight, cursorPaint)
                }

                // Underline cursor - thin line at bottom
                1 -> {
                    val underlineHeight = maxOf(2f, cellHeight * 0.15f)
                    canvas.drawRect(cursorX, cursorY + cellHeight - underlineHeight, cursorX + cellWidth, cursorY + cellHeight, cursorPaint)
                }

                // Bar/I-beam cursor - thin vertical line
                2 -> {
                    val barWidth = maxOf(2f, cellWidth * 0.15f)
                    canvas.drawRect(cursorX, cursorY, cursorX + barWidth, cursorY + cellHeight, cursorPaint)
                }

                // Default to bar
                else -> {
                    val barWidth = maxOf(2f, cellWidth * 0.15f)
                    canvas.drawRect(cursorX, cursorY, cursorX + barWidth, cursorY + cellHeight, cursorPaint)
                }
            }
        }
    }

    /**
     * Convert Termux color index to Android Color.
     *
     * Wave 4.a — Termux's TextStyle.decodeForeColor returns either:
     *   - 0..511 for indexed values (incl. 256/257/258 special FG/BG/CURSOR)
     *   - 0xFFRRGGBB (i.e. negative signed Int with alpha 0xFF) for 24-bit
     *     true-color from `SGR 38;2;R;G;B` / `SGR 48;2;R;G;B`.
     *
     * We MUST detect the true-color form before the `colorIndex < 16` check —
     * otherwise a negative signed value passes that test and we index
     * `defaultColors[negative]` → ArrayIndexOutOfBoundsException. Android's
     * Color int is ARGB, so the encoded value is a valid Color as-is.
     */

    /**
     * Configure [textPaint] colour + effects for a cell/run style and report
     * whether the glyphs should be drawn at all.
     *
     * Honors BOLD, ITALIC, UNDERLINE, STRIKETHROUGH (SGR 9), DIM (SGR 2,
     * channel brightness dropped to 2/3), INVERSE (SGR 7, glyph drawn in the
     * cell's background colour — the background pass paints the foreground
     * colour behind it), and INVISIBLE (SGR 8 → returns false, skip drawing).
     * BLINK is deliberately not implemented (a static render has no frame
     * clock; blinking text is also an accessibility hazard).
     *
     * Callers must call [resetGlyphPaint] after drawing so run-local effects
     * never leak into the next draw call.
     */
    private fun configureGlyphPaint(style: Long): Boolean {
        val eff = com.termux.terminal.TextStyle.decodeEffect(style)
        if ((eff and com.termux.terminal.TextStyle.CHARACTER_ATTRIBUTE_INVISIBLE) != 0) return false
        val inverse = (eff and com.termux.terminal.TextStyle.CHARACTER_ATTRIBUTE_INVERSE) != 0
        val colorIdx = if (inverse) {
            com.termux.terminal.TextStyle.decodeBackColor(style)
        } else {
            com.termux.terminal.TextStyle.decodeForeColor(style)
        }
        var color = termuxColorToAndroid(colorIdx)
        if ((eff and com.termux.terminal.TextStyle.CHARACTER_ATTRIBUTE_DIM) != 0) {
            color = Color.rgb(
                Color.red(color) * 2 / 3,
                Color.green(color) * 2 / 3,
                Color.blue(color) * 2 / 3
            )
        }
        textPaint.color = color
        textPaint.isFakeBoldText = (eff and com.termux.terminal.TextStyle.CHARACTER_ATTRIBUTE_BOLD) != 0
        textPaint.textSkewX = if ((eff and com.termux.terminal.TextStyle.CHARACTER_ATTRIBUTE_ITALIC) != 0) -0.25f else 0f
        textPaint.isUnderlineText = (eff and com.termux.terminal.TextStyle.CHARACTER_ATTRIBUTE_UNDERLINE) != 0
        textPaint.isStrikeThruText = (eff and com.termux.terminal.TextStyle.CHARACTER_ATTRIBUTE_STRIKETHROUGH) != 0
        return true
    }

    /** Undo the per-run effects set by [configureGlyphPaint]. */
    private fun resetGlyphPaint() {
        textPaint.isFakeBoldText = false
        textPaint.textSkewX = 0f
        textPaint.isUnderlineText = false
        textPaint.isStrikeThruText = false
    }

    private fun termuxColorToAndroid(colorIndex: Int): Int = when {
        // Theme-driven defaults. `currentTheme` is set by `applyTheme()`;
        // when null (no theme loaded yet) fall back to white-on-black so
        // the first frame renders sanely. Previously these were hardcoded
        // Color.WHITE / Color.BLACK / Color.WHITE which made the 23 built-in
        // themes look identical for COLOR_INDEX_FOREGROUND/BACKGROUND/CURSOR
        // cells (i.e. nearly every cell in a typical session).
        colorIndex == com.termux.terminal.TextStyle.COLOR_INDEX_FOREGROUND ->
            currentTheme?.foreground ?: Color.WHITE

        colorIndex == com.termux.terminal.TextStyle.COLOR_INDEX_BACKGROUND ->
            currentTheme?.background ?: Color.BLACK

        colorIndex == com.termux.terminal.TextStyle.COLOR_INDEX_CURSOR ->
            currentTheme?.cursor ?: Color.WHITE

        // True-color (alpha byte set to 0xFF). Cover both signed and the
        // unsigned interpretation defensively.
        (colorIndex and 0xFF000000.toInt()) == 0xFF000000.toInt() -> colorIndex

        colorIndex < 16 ->
            // ANSI 0-15. Theme.ansiColors is the per-theme palette; fall
            // back to the hardcoded defaults if the theme's palette has
            // fewer entries than expected (defensive against custom theme
            // JSON with a short array).
            currentTheme?.ansiColors?.getOrNull(colorIndex) ?: defaultColors[colorIndex]

        colorIndex < 256 -> {
            // 256-color palette
            if (colorIndex < 232) {
                // Color cube (6x6x6): indices 16-231. xterm's channel
                // levels are 0,95,135,175,215,255 (0 → 0, else v*40+55) —
                // NOT evenly spaced v*51, which rendered every cube colour
                // darker and off-hue vs. every other terminal emulator.
                val idx = colorIndex - 16
                val rl = idx / 36
                val gl = (idx / 6) % 6
                val bl = idx % 6
                val r = if (rl == 0) 0 else rl * 40 + 55
                val g = if (gl == 0) 0 else gl * 40 + 55
                val b = if (bl == 0) 0 else bl * 40 + 55
                Color.rgb(r, g, b)
            } else {
                // Grayscale: indices 232-255
                val gray = (colorIndex - 232) * 10 + 8
                Color.rgb(gray, gray, gray)
            }
        }

        else -> Color.WHITE
    }

    /**
     * Get text content at screen coordinates
     * @param x Touch X coordinate
     * @param y Touch Y coordinate
     * @return Line of text at the coordinates, or null if out of bounds
     */
    private fun getTextAtPosition(x: Float, y: Float): Pair<Int, String>? {
        // Compute the visual row and scrollback offset in two integer steps.
        // A single mixed-pixel division ((y - paddingTop + scrollYInt) / cellHeight)
        // truncates differently and does not match the render path.
        val scrollRows = if (cellHeight > 0f) (scrollYInt / cellHeight).toInt() else 0
        val screenRow = if (cellHeight > 0f) ((y - gridTop) / cellHeight).toInt() else 0
        // Text lives at the EXTERNAL row (screenRow - scrollRows), matching
        // renderTermuxBuffer's `externalRow = row - scrollRows`; negative rows
        // index the scrollback transcript. The RETURNED row stays VISUAL —
        // callers store it as selection anchor/focus rows, which
        // drawSelectionOverlay and getSelectedText treat as viewport rows.
        val extRow = screenRow - scrollRows
        val col = ((x - paddingLeft) / cellWidth).toInt()

        if (screenRow < 0 || col < 0 || screenRow >= terminalRows || col >= terminalCols) {
            return null
        }

        // Try Termux buffer first - use getSelectedText for row text.
        // The try/catch guards rows scrolled past the transcript bounds.
        termuxBuffer?.let { buffer ->
            val lineText = try {
                buffer.getSelectedText(0, extRow, terminalCols, extRow) ?: ""
            } catch (e: Exception) {
                ""
            }
            return Pair(screenRow, lineText)
        }

        // The local buffer's getLine() only covers the live screen.
        if (extRow < 0 || extRow >= terminalRows) return null

        // Fall back to old buffer
        terminalBuffer?.let { buffer ->
            val lineChars = buffer.getLine(extRow)
            val lineText = lineChars?.map { it.char }?.joinToString("") ?: ""
            return Pair(screenRow, lineText)
        }

        return null
    }

    /**
     * Rebuild [urlUnderlineCache] for the current live-screen rows. Only called
     * when the screen content, geometry or scroll offset actually changed —
     * running the URL regex over the whole screen on every frame made every
     * cursor-blink tick as expensive as a full repaint.
     */
    private fun rebuildUrlUnderlines(rows: Int) {
        val urlUnderlineByRow = urlUnderlineCache
        urlUnderlineByRow.clear()
        val separators = if (paneDetectionActive()) paneSeparatorColumns((0 until rows).map { getRowText(it) }) else emptyList()
        val panes = paneRanges(separators, terminalCols)
        // A program that splits the screen wraps a long link at its own pane edge, so each pane is joined on its own.
        for (pane in panes) {
            val subPane = separators.isNotEmpty()
            var r = 0
            while (r < rows) {
                var segEnd = r
                while (segEnd < rows - 1 && isRowSoftWrapped(segEnd, pane, subPane)) segEnd++
                val combined = buildWrappedWindowText(r, segEnd, pane, subPane) ?: ""
                if (combined.isNotEmpty()) {
                    // Per-row char lengths inside `combined`, computed with the same
                    // joinRowText() that built it — the sum must equal combined.length
                    // (plus one per hard '\n') or the underline offsets drift. Wide
                    // glyphs make a full row's char count differ from `cols`, so the
                    // row text length is measured, never assumed.
                    val nRows = segEnd - r + 1
                    val perRowLen = IntArray(nRows)
                    for (i in 0 until nRows) {
                        val rr = r + i
                        perRowLen[i] = joinRowText(rr, rr == segEnd, pane, subPane).length
                    }
                    for (urlRange in findUrlRanges(combined, urlPattern)) {
                        val mStart = urlRange.first
                        val mEnd = urlRange.last
                        var acc = 0
                        for (i in 0 until nRows) {
                            val rowStart = acc
                            val rowEnd = acc + perRowLen[i] - 1
                            if (perRowLen[i] > 0 && mEnd >= rowStart && mStart <= rowEnd) {
                                val colStart = maxOf(mStart, rowStart) - rowStart + pane.first
                                val colEnd = minOf(mEnd, rowEnd) - rowStart + pane.first
                                urlUnderlineByRow.getOrPut(r + i) { mutableListOf() }
                                    .add(colStart..colEnd)
                            }
                            acc += perRowLen[i]
                        }
                    }
                }
                r = segEnd + 1
            }
        }
    }

    /**
     * Return the text content of a row by index, without requiring a touch coordinate.
     * Used by detectUrlAtPosition to read adjacent rows for word-wrap URL joining.
     */
    private fun getRowText(row: Int): String {
        if (row >= terminalRows) return ""
        // Termux external rows may be negative (scrollback transcript); the
        // try/catch guards rows outside the transcript. The local buffer's
        // getLine() only covers the live screen, so negatives stop here.
        termuxBuffer?.let { buffer ->
            return try {
                buffer.getSelectedText(0, row, terminalCols, row) ?: ""
            } catch (e: Exception) {
                ""
            }
        }
        if (row < 0) return ""
        terminalBuffer?.let { buffer ->
            val lineChars = buffer.getLine(row)
            return lineChars?.map { it.char }?.joinToString("") ?: ""
        }
        return ""
    }

    /**
     * Returns true when row [r] continues into row r+1 for URL-reassembly purposes.
     *
     * Two independent signals, either of which is sufficient:
     *
     * 1. The emulator's own soft-wrap flag — `TerminalBuffer.isRowWrapped()` locally,
     *    `com.termux.terminal.TerminalBuffer.getLineWrap()` on the SSH path. This is
     *    authoritative whenever the terminal itself performed the wrap (DECAWM).
     * 2. The row fills the full terminal width. Full-screen remote programs wrap
     *    their own output and emit a hard CR/LF at the width boundary (Ink, ncurses,
     *    and anything that renders its own layout — Claude Code's OAuth URL is the
     *    case that exposed this). No wrap flag is set for those rows, so flag-only
     *    logic cut every such URL at the first row boundary and handed the dialog a
     *    one-row-wide fragment.
     *
     * The width heuristic can join two genuinely separate full-width lines, but the
     * only consumer is the URL regex and a URL never contains a space — the worst
     * case is a longer candidate string, not a wrong link.
     */
    private fun isRowSoftWrapped(r: Int, pane: IntRange = 0 until terminalCols, subPane: Boolean = false): Boolean {
        terminalBuffer?.let { if (it.isRowWrapped(r)) return true }
        termuxBuffer?.let { buf ->
            val flagged = try {
                buf.getLineWrap(r)
            } catch (_: Exception) {
                false
            }
            if (flagged) return true
        }
        if (!subPane) return getRowText(r).trimEnd().length >= terminalCols
        // A program that splits the screen wraps at its pane edge: this row's text reaches the pane's right edge and
        // the next row picks up at the pane's left edge. (The URL regex is the only consumer, so a false join is harmless.)
        val reachesRight = getRowText(r).getOrNull(pane.last)?.isWhitespace() == false
        val resumesLeft = getRowText(r + 1).getOrNull(pane.first)?.isWhitespace() == false
        return reachesRight && resumesLeft
    }

    /**
     * The exact text row [r] contributes to a wrapped-window join.
     *
     * Continuation rows keep their trailing spaces so offsets inside the joined
     * string stay aligned with screen columns; the last row of a segment is
     * trimmed because its padding is not content. Every consumer of the joined
     * string (tap-offset math in detectUrlAtPosition, per-row lengths in
     * rebuildUrlUnderlines) must use this function or the offsets drift.
     */
    private fun joinRowText(r: Int, isLastRow: Boolean, pane: IntRange = 0 until terminalCols, subPane: Boolean = false): String {
        val full = getRowText(r)
        val text = if (subPane) full.substring(minOf(pane.first, full.length), minOf(pane.last + 1, full.length)) else full
        return if (!isLastRow && isRowSoftWrapped(r, pane, subPane)) text else text.trimEnd()
    }

    /**
     * Build a wrap-aware combined string for rows startRow to endRow (inclusive),
     * inserting '\n' only where [isRowSoftWrapped] says the line actually ended.
     *
     * The join happens here rather than in Termux's getSelectedText() because that
     * method decides the newline purely from the emulator's wrap flag: a row the
     * remote program hard-broke at the width boundary gets a '\n', which terminates
     * the URL regex mid-link and desynchronises the per-row offset math that assumes
     * no separator between joined rows.
     */
    private fun buildWrappedWindowText(startRow: Int, endRow: Int, pane: IntRange = 0 until terminalCols, subPane: Boolean = false): String? {
        if (termuxBuffer == null && terminalBuffer == null) return null
        val sb = StringBuilder()
        for (r in startRow..endRow) {
            sb.append(joinRowText(r, r == endRow, pane, subPane))
            if (r < endRow && !isRowSoftWrapped(r, pane, subPane)) sb.append('\n')
        }
        return sb.toString()
    }

    /**
     * Detect URL at the given position.
     *
     * Handles URLs that span soft-wrap boundaries by walking backward to the start
     * of the wrap segment and forward to its end, then building a single combined
     * string. When the tap is on the second or later continuation row of a wrapped
     * URL, the URL is still found and returned in full.
     *
     * Termux's getSelectedText joins soft-wrapped rows without '\n' so the URL
     * regex naturally reassembles them.  The local TerminalBuffer uses isRowWrapped()
     * for the same effect.  When multiple URLs appear in the window the one whose
     * range covers the computed tap offset is returned; the first URL is the fallback.
     */
    private fun detectUrlAtPosition(x: Float, y: Float): String? {
        val scrollRows = if (cellHeight > 0f) (scrollYInt / cellHeight).toInt() else 0
        val screenRow = if (cellHeight > 0f) ((y - gridTop) / cellHeight).toInt() else 0
        // Visual→external mapping is (screenRow - scrollRows), matching
        // renderTermuxBuffer's `externalRow = row - scrollRows`. Negative rows
        // index the Termux scrollback transcript, bounded by its size.
        val minRow = if (termuxBuffer != null) {
            -(termuxBuffer?.activeTranscriptRows ?: 0)
        } else {
            0
        }
        val row = (screenRow - scrollRows).coerceIn(minRow, terminalRows - 1)
        val col = ((x - paddingLeft) / cellWidth).toInt().coerceIn(0, terminalCols - 1)

        // OSC 8 hyperlinks take priority: they carry the exact URL the program intended.
        termuxBridge?.getOsc8UrlAt(row, col)?.let { return it }
        // The local buffer's getUrlAt only covers the live screen (row >= 0).
        if (row >= 0) terminalBuffer?.getUrlAt(row, col)?.let { return it }

        // Fast path: URL starts and ends on the tapped row. Skipped when the
        // match runs to the end of a soft-wrapped row — the URL path segment
        // class has no length limit, so a match against a single truncated
        // row happily "succeeds" on just the visible prefix of a longer URL
        // that continues onto the next row (e.g. a login link's "https://"
        // scheme is what's naturally tapped, and it sits on the first wrap
        // row). Falling through lets the wrap-aware reconstruction below
        // return the full URL instead of a cut-off fragment.
        // In a program that splits the screen, read only the pane the tap is in (see isRowSoftWrapped).
        val separators = screenPaneSeparators(scrollRows)
        val pane = paneRanges(separators, terminalCols).firstOrNull { col in it } ?: (0 until terminalCols)
        val subPane = separators.isNotEmpty() && pane != (0 until terminalCols)
        val paneCol = if (subPane) col - pane.first else col
        if (Logger.isDebugMode()) {
            Logger.d(
                "TerminalView",
                "url tap: row $row col $col, pane detection ${if (paneDetectionActive()) "on" else "off"}, borders $separators, " +
                    "pane $pane, row wraps on=${isRowSoftWrapped(row, pane, subPane)}"
            )
        }
        val rowText = joinRowText(row, true, pane, subPane)
        val rowTrimmedLen = rowText.trimEnd().length
        findUrlRanges(rowText, urlPattern).firstOrNull { paneCol in it }?.let { urlRange ->
            val touchesWrapBoundary = urlRange.last >= rowTrimmedLen - 1 && isRowSoftWrapped(row, pane, subPane)
            if (!touchesWrapBoundary) return normaliseUrl(rowText.substring(urlRange))
        }

        // Walk backward to find the first row of the soft-wrap segment containing `row`.
        // A row r is part of this segment when row r-1 soft-wraps into r.
        var segStart = row
        while (segStart > minRow && isRowSoftWrapped(segStart - 1, pane, subPane)) {
            segStart--
        }

        // Walk forward to find the last row of the segment.
        var segEnd = row
        while (segEnd < terminalRows - 1 && isRowSoftWrapped(segEnd, pane, subPane)) {
            segEnd++
        }

        // Use the full wrap segment. segStart/segEnd are already bounded by the
        // first non-wrapped row on each side (and hard-bounded by minRow/terminalRows-1,
        // i.e. at most one screen height), so no further clamping is needed here.
        // A previous ±4-row clamp around the tap point cut off the window before
        // it reached the URL's scheme prefix whenever a tap landed more than 4 rows
        // from the start of a long wrapped URL, which made the regex fail to match
        // at all (mid/end-of-URL taps) or match only a truncated fragment (taps
        // near the start) — this is why only long, multi-row-wrapped URLs failed
        // to be detected while short single-row URLs worked fine.
        val winStart = segStart
        val winEnd = segEnd
        if (winStart == row && winEnd == row) return null

        val combined = buildWrappedWindowText(winStart, winEnd, pane, subPane) ?: return null

        // Compute the character offset of the tap position inside `combined`.
        // Each row before `row` contributes its trimmed text length.  Hard-newline rows
        // add 1 extra for the '\n' separator that appears in the combined string.
        var tapOffset = paneCol
        for (r in winStart until row) {
            tapOffset += joinRowText(r, false, pane, subPane).length
            if (!isRowSoftWrapped(r, pane, subPane)) tapOffset++
        }
        tapOffset = tapOffset.coerceIn(0, combined.length)

        // Only a URL that actually covers the tapped character counts. Returning any other
        // URL in the window made a long press anywhere on a link-bearing screen open a link.
        return urlCoveringOffset(combined, tapOffset, urlPattern)?.let { normaliseUrl(it) }
    }

    /**
     * Prepend "http://" to bare www. URLs and strip trailing punctuation that
     * is not part of the URL itself (e.g. a period at the end of a sentence).
     */
    private fun normaliseUrl(raw: String): String {
        var url = trimUrlTail(raw)
        if (url.startsWith("www.", ignoreCase = true) && !url.startsWith("http", ignoreCase = true)) {
            url = "http://$url"
        }
        return url
    }

    override fun onTouch(v: View, event: MotionEvent): Boolean {
        // SEL key armed → defer entering selection mode by one frame so we can
        // cancel if a second finger arrives (a two-finger gesture, not a
        // selection drag). ACTION_DOWN always has pointerCount==1 even for
        // multi-finger gestures — the second finger fires ACTION_POINTER_DOWN afterward.
        if (selectionArmed && event.actionMasked == MotionEvent.ACTION_DOWN) {
            selectionArmed = false
            val ex = event.x
            val ey = event.y
            val r = Runnable {
                selectionArmRunnable = null
                enterSelectionMode(ex, ey)
                // pre-grab focus handle
                selectionDragHandle = 1
            }
            selectionArmRunnable = r
            postDelayed(r, android.view.ViewConfiguration.getDoubleTapTimeout().toLong() / 4)
            return true
        }
        // Second finger arrived — cancel the pending selection entry so the
        // multi-finger gesture gets a clean slate.
        if (event.actionMasked == MotionEvent.ACTION_POINTER_DOWN) {
            selectionArmRunnable?.let {
                removeCallbacks(it)
                selectionArmRunnable = null
            }
        }

        // While the SEL-arm runnable is still pending, we're in a
        // limbo window between ACTION_DOWN (swallowed above) and the
        // deferred `enterSelectionMode` call ~75ms later. ACTION_MOVE
        // events that fire in this window must be swallowed too —
        // otherwise they fall through to gestureDetector.onTouchEvent
        // which never saw the ACTION_DOWN and interprets the MOVE as
        // a scroll with a garbage delta, making the screen jerk right
        // as the user is trying to place their selection anchor.
        // ACTION_UP/CANCEL in this window means the user lifted before
        // the runnable fired — cancel the pending selection so we
        // don't enter selection mode after the finger is already gone.
        if (selectionArmRunnable != null) {
            when (event.actionMasked) {
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    selectionArmRunnable?.let {
                        removeCallbacks(it)
                        selectionArmRunnable = null
                    }
                }
            }
            return true
        }

        // Selection mode swallows single-finger taps + drags so the
        // gesture detector doesn't fire keyboard-toggle / double-tap-
        // word-select / URL-detect while the user is shaping a range.
        if (handleSelectionTouch(event)) return true

        // Scrollbar thumb drag — claims the pointer only when scrollback
        // exists, the touch landed on the thumb, and the movement is
        // predominantly vertical; every other case returns false and
        // changes nothing.
        if (handleThumbTouch(event)) return true

        // Left-edge wheel zone — same vertical/horizontal claim discipline
        // as the scrollbar thumb, mirrored on the opposite edge.
        if (handleWheelZoneTouch(event)) return true

        // Trackpad-style touch mouse (menu: Enable Mouse Support). While on, the
        // terminal body behaves like a laptop touchpad and never toggles the keyboard.
        if (handleTrackpadTouch(event)) return true

        // Scroll, tap and long press
        gestureDetector.onTouchEvent(event)

        return true
    }

    // Trackpad-style touch mouse. The pointer is a persistent virtual cursor moved
    // by relative one-finger drags (not placed under the finger), drawn as an overlay.
    // Gestures: tap = left click, two-finger tap = right click, two-finger drag =
    // wheel, tap then drag = held-button drag, long-press = terminal menu.
    private var tpActive = false
    private var tpPointerX = -1f
    private var tpPointerY = -1f
    private var tpLastX = 0f
    private var tpLastY = 0f
    private var tpDownX = 0f
    private var tpDownY = 0f
    private var tpMoved = false
    private var tpDragging = false
    private var tpTapDragArmed = false
    private var tpLastTapUpTime = 0L
    private var tpLastTapUpX = 0f
    private var tpLastTapUpY = 0f
    private var tpLongPressFired = false
    private var tpMultiTouch = false
    private var tpMultiScrolled = false
    private var tpMultiStartTime = 0L
    private var tpMultiStartY = 0f
    private var tpScrollLastY = 0f
    private var tpScrollAccum = 0f
    private var tpMultiStartDist = 0f
    private var tpMultiMode = TP_MULTI_UNDECIDED
    private var tpDragCol = 0
    private var tpDragRow = 0
    private var tpLongPressRunnable: Runnable? = null
    private val tpPointerPath = Path()
    private val tpFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val tpStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    private fun mouseCol(x: Float): Int = mouseCell(x, paddingLeft.toFloat(), cellWidth, terminalCols)

    private fun mouseRow(y: Float): Int = mouseCell(y, gridTop, cellHeight, terminalRows)

    private fun ensureTrackpadPointer() {
        if (tpPointerX < 0f || tpPointerY < 0f) {
            tpPointerX = width / 2f
            tpPointerY = height / 2f
        }
        clampTrackpadPointer()
    }

    private fun clampTrackpadPointer() {
        val left = paddingLeft.toFloat()
        val right = (width - paddingRight - scrollbarReservePx).toFloat().coerceAtLeast(left + 1f)
        val top = gridTop.coerceAtLeast(0f)
        val bottom = minOf(height.toFloat(), gridTop + terminalRows * cellHeight).coerceAtLeast(top + 1f)
        tpPointerX = tpPointerX.coerceIn(left, right - 1f)
        tpPointerY = tpPointerY.coerceIn(top, bottom - 1f)
    }

    private fun sendTrackpadButton(button: Int, pressed: Boolean) {
        sendTrackpadEvent(button, mouseCol(tpPointerX), mouseRow(tpPointerY), pressed)
    }

    // Delivers a mouse event. With remote tracking on the emulator picks the encoding;
    // with it off (mosh drops the request) we force SGR, but only on the alternate screen where
    // full-screen apps (tmux, vim, herdr) live; at a shell prompt the bytes would print as junk.
    private fun sendTrackpadEvent(button: Int, col: Int, row: Int, pressed: Boolean) {
        val bridge = termuxBridge ?: return
        val emulator = bridge.getEmulator() ?: return
        Logger.d("TerminalView.Mouse", "button=$button pressed=$pressed at $col,$row tracking=${emulator.isMouseTrackingActive()}")
        if (emulator.isMouseTrackingActive()) {
            emulator.sendMouseEvent(button, col, row, pressed)
        } else if (emulator.isAlternateBufferActive()) {
            bridge.writeString("\u001b[<$button;$col;$row${if (pressed) 'M' else 'm'}")
        } else {
            Logger.d("TerminalView.Mouse", "dropped: no mouse tracking and main screen (shell prompt)")
        }
    }

    private fun trackpadClick(button: Int) {
        sendTrackpadButton(button, true)
        sendTrackpadButton(button, false)
    }

    private fun cancelTrackpadLongPress() {
        tpLongPressRunnable?.let { removeCallbacks(it) }
        tpLongPressRunnable = null
    }

    private fun endTrackpadDrag() {
        if (!tpDragging) return
        sendTrackpadButton(com.termux.terminal.TerminalEmulator.MOUSE_LEFT_BUTTON, false)
        tpDragging = false
    }

    private fun twoFingerDistance(event: MotionEvent): Float = Math.hypot((event.getX(0) - event.getX(1)).toDouble(), (event.getY(0) - event.getY(1)).toDouble()).toFloat()

    private fun abortTrackpadGesture() {
        cancelTrackpadLongPress()
        endTrackpadDrag()
        tpActive = false
        tpMultiTouch = false
    }

    private fun moveTrackpadPointer(dx: Float, dy: Float) {
        tpPointerX += dx * TRACKPAD_GAIN
        tpPointerY += dy * TRACKPAD_GAIN
        clampTrackpadPointer()
        if (tpDragging) {
            val col = mouseCol(tpPointerX)
            val row = mouseRow(tpPointerY)
            if (col != tpDragCol || row != tpDragRow) {
                tpDragCol = col
                tpDragRow = row
                sendTrackpadEvent(
                    com.termux.terminal.TerminalEmulator.MOUSE_LEFT_BUTTON_MOVED,
                    col,
                    row,
                    true
                )
            }
        }
        invalidate()
    }

    private fun drawTrackpadPointer(canvas: Canvas) {
        if (termuxBridge?.touchMouseMode != true || cellHeight <= 0f) return
        ensureTrackpadPointer()
        val density = resources.displayMetrics.density
        val prefs = (context.applicationContext as? io.github.tabssh.TabSSHApplication)?.preferencesManager
        val enhanced = prefs?.let { it.isHighContrastMode() || it.isLargeTouchTargets() } == true
        val s = TrackpadPointerStyle.sizePx(cellHeight, density, enhanced)
        val x = tpPointerX
        val y = tpPointerY
        tpPointerPath.reset()
        tpPointerPath.moveTo(x, y)
        tpPointerPath.lineTo(x, y + 0.85f * s)
        tpPointerPath.lineTo(x + 0.22f * s, y + 0.66f * s)
        tpPointerPath.lineTo(x + 0.38f * s, y + 1.0f * s)
        tpPointerPath.lineTo(x + 0.52f * s, y + 0.94f * s)
        tpPointerPath.lineTo(x + 0.36f * s, y + 0.6f * s)
        tpPointerPath.lineTo(x + 0.64f * s, y + 0.6f * s)
        tpPointerPath.close()
        tpFillPaint.color = TrackpadPointerStyle.fillColor(backgroundPaint.color)
        tpStrokePaint.color = TrackpadPointerStyle.outlineColor(backgroundPaint.color)
        tpStrokePaint.strokeWidth = TrackpadPointerStyle.outlineWidthPx(density, enhanced)
        canvas.drawPath(tpPointerPath, tpStrokePaint)
        canvas.drawPath(tpPointerPath, tpFillPaint)
    }

    /**
     * Drive the trackpad. Runs after the edge zones (wheel, scrollbar), so those
     * keep working. While mouse mode is on every gesture that starts
     * in the terminal body is owned here, which is what keeps taps from toggling
     * the keyboard.
     */
    private fun handleTrackpadTouch(event: MotionEvent): Boolean {
        if (termuxBridge?.touchMouseMode != true) {
            if (tpActive) abortTrackpadGesture()
            return false
        }
        val slop = android.view.ViewConfiguration.get(context).scaledTouchSlop
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                abortTrackpadGesture()
                ensureTrackpadPointer()
                tpActive = true
                tpMoved = false
                tpDragging = false
                tpLongPressFired = false
                tpMultiTouch = false
                tpDownX = event.x
                tpDownY = event.y
                tpLastX = event.x
                tpLastY = event.y
                tpTapDragArmed = tpLastTapUpTime != 0L &&
                    event.eventTime - tpLastTapUpTime <= TAP_DRAG_WINDOW_MS
                requestFocus()
                val fire = Runnable {
                    tpLongPressRunnable = null
                    // Holding the second tap of a double tap is not a long press (same guard as the non-mouse path).
                    if (tpActive && !tpMoved && !tpMultiTouch && !tpTapDragArmed) {
                        tpLongPressFired = true
                        performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                        // Same as the non-mouse path: a link under the finger opens the URL dialog, anything else the terminal menu.
                        val url = detectUrlAtPosition(tpDownX, tpDownY)
                        if (url != null) {
                            Logger.d("TerminalView.Mouse", "long press on URL: xxxxx (${url.length} chars)")
                            onUrlDetected?.invoke(url)
                        } else {
                            Logger.d("TerminalView.Mouse", "long press -> terminal menu")
                            onContextMenuRequested?.invoke(tpDownX, tpDownY)
                        }
                    }
                }
                tpLongPressRunnable = fire
                postDelayed(fire, android.view.ViewConfiguration.getLongPressTimeout().toLong())
                return true
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                if (!tpActive) return false
                cancelTrackpadLongPress()
                if (tpMultiTouch && event.pointerCount > 2) {
                    tpMultiScrolled = true
                } else if (!tpMultiTouch && !tpDragging && event.pointerCount == 2) {
                    tpMultiTouch = true
                    tpMultiScrolled = false
                    tpMultiMode = TP_MULTI_UNDECIDED
                    tpMultiStartDist = twoFingerDistance(event)
                    tpMultiStartTime = event.eventTime
                    tpMultiStartY = (event.getY(0) + event.getY(1)) / 2f
                    tpScrollLastY = tpMultiStartY
                    tpScrollAccum = 0f
                }
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (!tpActive) return false
                if (tpLongPressFired) return true
                if (tpMultiTouch) {
                    if (event.pointerCount >= 2) {
                        val avgY = (event.getY(0) + event.getY(1)) / 2f
                        if (tpMultiMode == TP_MULTI_UNDECIDED) {
                            val spread = Math.abs(twoFingerDistance(event) - tpMultiStartDist)
                            val pan = Math.abs(avgY - tpMultiStartY)
                            if (spread > slop || pan > slop) {
                                tpMultiScrolled = true
                                tpMultiMode = TP_MULTI_SCROLL
                                tpScrollLastY = avgY
                                tpScrollAccum = 0f
                            }
                            return true
                        }
                        tpScrollAccum += tpScrollLastY - avgY
                        tpScrollLastY = avgY
                        val cellH = if (cellHeight > 0f) cellHeight else 20f
                        val ticks = (tpScrollAccum / cellH).toInt()
                        if (ticks != 0) {
                            tpScrollAccum -= ticks * cellH
                            val button = if (ticks > 0) {
                                com.termux.terminal.TerminalEmulator.MOUSE_WHEELUP_BUTTON
                            } else {
                                com.termux.terminal.TerminalEmulator.MOUSE_WHEELDOWN_BUTTON
                            }
                            repeat(Math.abs(ticks)) { sendTrackpadButton(button, true) }
                        }
                    }
                    return true
                }
                if (!tpMoved) {
                    val dx0 = event.x - tpDownX
                    val dy0 = event.y - tpDownY
                    if (dx0 * dx0 + dy0 * dy0 < slop * slop) return true
                    tpMoved = true
                    cancelTrackpadLongPress()
                    if (tpTapDragArmed) {
                        tpDragging = true
                        tpDragCol = mouseCol(tpPointerX)
                        tpDragRow = mouseRow(tpPointerY)
                        sendTrackpadButton(com.termux.terminal.TerminalEmulator.MOUSE_LEFT_BUTTON, true)
                    }
                }
                val dx = event.x - tpLastX
                val dy = event.y - tpLastY
                tpLastX = event.x
                tpLastY = event.y
                moveTrackpadPointer(dx, dy)
                return true
            }

            MotionEvent.ACTION_POINTER_UP -> {
                if (!tpActive) return false
                if (tpMultiTouch && event.pointerCount == 2 && !tpMultiScrolled &&
                    event.eventTime - tpMultiStartTime <= android.view.ViewConfiguration.getLongPressTimeout()
                ) {
                    tpMultiScrolled = true
                    trackpadClick(TRACKPAD_RIGHT_BUTTON)
                }
                return true
            }

            MotionEvent.ACTION_UP -> {
                if (!tpActive) return false
                cancelTrackpadLongPress()
                if (tpDragging) {
                    endTrackpadDrag()
                    tpLastTapUpTime = 0L
                } else if (!tpMoved && !tpLongPressFired && !tpMultiTouch) {
                    val doubleTapSlop = android.view.ViewConfiguration.get(context).scaledDoubleTapSlop
                    val dx = event.x - tpLastTapUpX
                    val dy = event.y - tpLastTapUpY
                    if (tpTapDragArmed && dx * dx + dy * dy <= doubleTapSlop * doubleTapSlop) {
                        // Second tap of a double tap at the same spot: select the word under the finger
                        // (same as with the mouse off) instead of sending another click.
                        selectWordAtPosition(event.x, event.y)
                        tpLastTapUpTime = 0L
                    } else {
                        trackpadClick(com.termux.terminal.TerminalEmulator.MOUSE_LEFT_BUTTON)
                        tpLastTapUpTime = event.eventTime
                        tpLastTapUpX = event.x
                        tpLastTapUpY = event.y
                    }
                } else {
                    tpLastTapUpTime = 0L
                }
                tpActive = false
                tpMultiTouch = false
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                if (!tpActive) return false
                abortTrackpadGesture()
                tpLastTapUpTime = 0L
                return true
            }
        }
        return tpActive
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                requestFocus()
                return true
            }

            MotionEvent.ACTION_UP -> {
                // Route taps through performClick so accessibility services
                // can announce the click. Real input handling happens via
                // the gestureDetector wired up in onTouch(); this is just
                // the a11y contract.
                performClick()
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        // Any key handled here is written straight to the terminal without
        // going through the InputConnection, so an in-flight composition has
        // to be emitted first or it would land after this keystroke.
        flushPendingComposing()
        // Fire any armed PREFIX latch before this keystroke reaches the terminal.
        // Mirrors the one-shot modifier behaviour of pendingCtrl/pendingAlt.
        consumePendingPrefix()
        // OR in any sticky modifier set by the custom keyboard bar so a CTL
        // tap on the bar followed by an IME letter still produces a control
        // code, not a literal character (Issue #37).
        val isCtrl = event.isCtrlPressed || pendingCtrl
        // Wave 3.8 — distinguish AltGr (right-Alt only) from real Alt. EU
        // keyboards use AltGr to type # @ € € via the layout. We must NOT
        // treat AltGr like an Esc-prefix Alt — let the layout's unicodeChar
        // through unmodified.
        val isLeftAlt = (event.metaState and KeyEvent.META_ALT_LEFT_ON) != 0
        val isRightAlt = (event.metaState and KeyEvent.META_ALT_RIGHT_ON) != 0
        val isAltGr = isRightAlt && !isLeftAlt
        val isAlt = (event.isAltPressed || pendingAlt) && !isAltGr
        val isShift = event.isShiftPressed
        // The bar modifier is one-shot and belongs to this keystroke whichever
        // branch below handles it. Only the ctrl-code, alt-char and unicode
        // paths used to clear it, so every early-returning branch (arrows,
        // Home/End, F-keys, Enter, Tab, Esc, Del) left the latch armed and it
        // silently applied to the next key. Modifier keys themselves are
        // skipped so holding a physical modifier does not eat the latch.
        if (!KeyEvent.isModifierKey(keyCode)) {
            consumePendingModifier()
        }

        // Handle Ctrl+letter combinations (send control codes).
        // IMPORTANT: skip when Shift is also pressed — Ctrl+Shift+letter
        // is reserved for app-level commands (new tab / close tab /
        // palette / etc.). If we mapped it to a control code here we'd
        // both send a wrong byte to the shell AND prevent the activity
        // from seeing the shortcut, since this method already returns
        // true once it sends the byte. Falling through means the
        // activity's onKeyDown gets a fair shot.
        if (isCtrl && !isAlt && !isShift) {
            val ctrlCode = getCtrlCode(keyCode)
            if (ctrlCode != null) {
                sendText(ctrlCode)
                return true
            }
        }

        // Handle Alt+char combinations (send ESC + char). xterm's
        // metaSendsEscape prefixes ESC before ANY printable character, not just
        // letters/digits — readline binds M-. (Alt+period, insert-last-arg),
        // M-/ (complete), M-- and others, and tmux/emacs use Alt+punctuation
        // freely. We ESC-prefix any single printable char and let non-printing
        // keys (Alt+arrow, Alt+F-key: unicodeChar 0) fall through to their own
        // modifier-aware handlers below.
        if (isAlt && !isCtrl) {
            val char = event.unicodeChar.toChar()
            if (char.code != 0 && !Character.isISOControl(char)) {
                sendKeySequence("\u001b$char")
                return true
            }
        }

        when (keyCode) {
            // Basic keys
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                // Numpad Enter on hardware keyboards (BT/USB/OTG) produces a
                // distinct keycode with no unicodeChar; without this it fell
                // through to super and did nothing. Both submit the line.
                sendText("\r")
                return true
            }

            KeyEvent.KEYCODE_DEL -> {
                sendText("\u007F")
                return true
            }

            KeyEvent.KEYCODE_FORWARD_DEL -> {
                sendKeySequence("\u001b[3~")
                return true
            }

            KeyEvent.KEYCODE_TAB -> {
                sendText("\t")
                return true
            }

            KeyEvent.KEYCODE_ESCAPE -> {
                sendText("\u001b")
                return true
            }

            // Arrow keys — Issue #171, xterm-style modifier propagation.
            // Plain: \e[A. Shift+Up: \e[1;2A. Ctrl+Up: \e[1;5A. Alt+Up:
            // \e[1;3A. Combinations are 1 + (1=Shift, 2=Alt, 4=Ctrl).
            // tmux, vim, less and most modern TUIs read these to switch
            // panes / jump words / extend selection.
            //
            // When the remote sets DECCKM (\033[?1h — application cursor mode,
            // e.g. vim normal mode), plain arrows must use SS3 (\033OA) not CSI
            // (\033[A). Modifier-qualified chords always use parameterised CSI.
            KeyEvent.KEYCODE_DPAD_UP -> {
                val appMode = isApplicationCursorKeysMode()
                Logger.d(
                    "TerminalView.Scroll",
                    "onKeyDown: BRANCH=dpadUp appMode=$appMode source=${event.source} " +
                        "deviceId=${event.deviceId} isPointerSource=${event.isFromSource(android.view.InputDevice.SOURCE_CLASS_POINTER)}"
                )
                sendKeySequence(if (appMode) ss3ArrowSeq('A', isShift, isAlt, isCtrl) else arrowSeq('A', isShift, isAlt, isCtrl))
                return true
            }

            KeyEvent.KEYCODE_DPAD_DOWN -> {
                val appMode = isApplicationCursorKeysMode()
                Logger.d(
                    "TerminalView.Scroll",
                    "onKeyDown: BRANCH=dpadDown appMode=$appMode source=${event.source} " +
                        "deviceId=${event.deviceId} isPointerSource=${event.isFromSource(android.view.InputDevice.SOURCE_CLASS_POINTER)}"
                )
                sendKeySequence(if (appMode) ss3ArrowSeq('B', isShift, isAlt, isCtrl) else arrowSeq('B', isShift, isAlt, isCtrl))
                return true
            }

            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                val appMode = isApplicationCursorKeysMode()
                sendKeySequence(if (appMode) ss3ArrowSeq('C', isShift, isAlt, isCtrl) else arrowSeq('C', isShift, isAlt, isCtrl))
                return true
            }

            KeyEvent.KEYCODE_DPAD_LEFT -> {
                val appMode = isApplicationCursorKeysMode()
                sendKeySequence(if (appMode) ss3ArrowSeq('D', isShift, isAlt, isCtrl) else arrowSeq('D', isShift, isAlt, isCtrl))
                return true
            }

            // Navigation keys — same modifier wrapping for HOME/END;
            // PAGE_UP/PAGE_DOWN/INS use the `\e[N~` family which has its
            // own modifier form `\e[N;<mod>~`.
            //
            // HOME/END must honour DECCKM exactly like the arrow keys: the
            // xterm-256color terminfo defines khome=\EOH and kend=\EOF (SS3),
            // and vim/less enable application cursor keys (\033[?1h). Plain
            // normal-mode Home/End use the VT220 tilde form (\e[1~ / \e[4~)
            // instead of xterm's CSI-letter form (\e[H / \e[F): readline only
            // hardcodes the tilde form via distro inputrc, and TERM=screen*/
            // tmux* terminfo defines khome=\E[1~ — hosts without an \e[H
            // binding swallowed the CSI prefix and inserted a literal H/F.
            // With any modifier the parameterised CSI form \e[1;<mod>H/F is
            // used (xterm convention; SS3 has no modifier extension).
            KeyEvent.KEYCODE_MOVE_HOME -> {
                sendKeySequence(homeEndSeq('H', 1, isShift, isAlt, isCtrl))
                return true
            }

            KeyEvent.KEYCODE_MOVE_END -> {
                sendKeySequence(homeEndSeq('F', 4, isShift, isAlt, isCtrl))
                return true
            }

            KeyEvent.KEYCODE_PAGE_UP -> {
                sendKeySequence(tildeSeq(5, isShift, isAlt, isCtrl))
                return true
            }

            KeyEvent.KEYCODE_PAGE_DOWN -> {
                sendKeySequence(tildeSeq(6, isShift, isAlt, isCtrl))
                return true
            }

            KeyEvent.KEYCODE_INSERT -> {
                sendKeySequence(tildeSeq(2, isShift, isAlt, isCtrl))
                return true
            }

            // Function keys F1-F12 - xterm modifier propagation, matching the
            // custom keyboard bar. Plain F1-F4 use SS3 (\eOP..\eOS); with any
            // modifier they switch to the parameterised CSI form \e[1;<mod>P.
            // F5-F12 use the \e[N~ family whose modifier form is \e[N;<mod>~
            // (exactly tildeSeq). mod = 1 + (1=Shift, 2=Alt, 4=Ctrl). This lets
            // tmux/vim read Shift+F-key, Ctrl+F-key etc. from hardware keyboards.
            KeyEvent.KEYCODE_F1 -> {
                sendKeySequence(ss3FkeySeq('P', isShift, isAlt, isCtrl))
                return true
            }

            KeyEvent.KEYCODE_F2 -> {
                sendKeySequence(ss3FkeySeq('Q', isShift, isAlt, isCtrl))
                return true
            }

            KeyEvent.KEYCODE_F3 -> {
                sendKeySequence(ss3FkeySeq('R', isShift, isAlt, isCtrl))
                return true
            }

            KeyEvent.KEYCODE_F4 -> {
                sendKeySequence(ss3FkeySeq('S', isShift, isAlt, isCtrl))
                return true
            }

            KeyEvent.KEYCODE_F5 -> {
                sendKeySequence(tildeSeq(15, isShift, isAlt, isCtrl))
                return true
            }

            KeyEvent.KEYCODE_F6 -> {
                sendKeySequence(tildeSeq(17, isShift, isAlt, isCtrl))
                return true
            }

            KeyEvent.KEYCODE_F7 -> {
                sendKeySequence(tildeSeq(18, isShift, isAlt, isCtrl))
                return true
            }

            KeyEvent.KEYCODE_F8 -> {
                sendKeySequence(tildeSeq(19, isShift, isAlt, isCtrl))
                return true
            }

            KeyEvent.KEYCODE_F9 -> {
                sendKeySequence(tildeSeq(20, isShift, isAlt, isCtrl))
                return true
            }

            KeyEvent.KEYCODE_F10 -> {
                sendKeySequence(tildeSeq(21, isShift, isAlt, isCtrl))
                return true
            }

            KeyEvent.KEYCODE_F11 -> {
                sendKeySequence(tildeSeq(23, isShift, isAlt, isCtrl))
                return true
            }

            KeyEvent.KEYCODE_F12 -> {
                sendKeySequence(tildeSeq(24, isShift, isAlt, isCtrl))
                return true
            }
        }

        // Handle text input
        val unicodeChar = event.unicodeChar
        if (unicodeChar != 0) {
            // If a bar modifier is pending and the produced char is a single
            // codepoint, route through the helper so CTL/ALT applies.
            val chars = Character.toChars(unicodeChar)
            if ((pendingCtrl || pendingAlt) && chars.size == 1 &&
                sendCharWithPendingModifier(chars[0])
            ) {
                return true
            }
            sendText(String(chars))
            return true
        }

        return super.onKeyDown(keyCode, event)
    }

    /**
     * Get control code for Ctrl+letter combination
     * Issue #171 — xterm modifier-encoding helpers. Modifier param is
     * 1 + (1=Shift, 2=Alt, 4=Ctrl). With no modifier we emit the legacy
     * short form (\e[A) for compatibility with the smallest set of
     * receivers; with any modifier we use the parameterised form
     * (\e[1;<mod>A or \e[N;<mod>~).
     */
    private fun modifierCode(shift: Boolean, alt: Boolean, ctrl: Boolean): Int = 1 + (if (shift) 1 else 0) + (if (alt) 2 else 0) + (if (ctrl) 4 else 0)

    private fun arrowSeq(letter: Char, shift: Boolean, alt: Boolean, ctrl: Boolean): String {
        val mod = modifierCode(shift, alt, ctrl)
        return if (mod == 1) "\u001b[$letter" else "\u001b[1;$mod$letter"
    }

    /**
     * SS3 form of an arrow key for application cursor key mode (DECCKM active).
     * When vim or another TUI sets \033[?1h, arrow keys must use SS3 (\033OA)
     * instead of CSI (\033[A). With any modifier pressed the parameterised CSI
     * form is still used since SS3 has no modifier extension in xterm protocol.
     */
    private fun ss3ArrowSeq(letter: Char, shift: Boolean, alt: Boolean, ctrl: Boolean): String {
        val mod = modifierCode(shift, alt, ctrl)
        return if (mod == 1) "\u001bO$letter" else "\u001b[1;$mod$letter"
    }

    /**
     * Returns true when the Termux emulator reports application cursor key mode
     * (DECCKM, \033[?1h) is active — i.e. the remote app has asked the terminal
     * to send SS3 sequences for arrow keys. False when no bridge or no emulator.
     */
    fun isApplicationCursorKeysMode(): Boolean = termuxBridge?.getEmulator()?.isCursorKeysApplicationMode() == true

    /**
     * Home/End sequence. Plain normal mode uses the VT220 tilde form
     * (\e[1~ / \e[4~) — bound by every distro's default inputrc and by
     * screen/tmux terminfo, unlike xterm's \e[H / \e[F which unbound
     * hosts echo as a literal H/F. DECCKM plain uses SS3 (\eOH / \eOF,
     * xterm-256color khome/kend). Any modifier uses the parameterised
     * CSI form \e[1;<mod>H/F (xterm convention).
     */
    private fun homeEndSeq(letter: Char, tildeNum: Int, shift: Boolean, alt: Boolean, ctrl: Boolean): String {
        val mod = modifierCode(shift, alt, ctrl)
        if (mod != 1) return "\u001b[1;$mod$letter"
        return if (isApplicationCursorKeysMode()) "\u001bO$letter" else "\u001b[$tildeNum~"
    }

    private fun tildeSeq(num: Int, shift: Boolean, alt: Boolean, ctrl: Boolean): String {
        val mod = modifierCode(shift, alt, ctrl)
        return if (mod == 1) "\u001b[$num~" else "\u001b[$num;$mod~"
    }

    /**
     * F1-F4 sequence. Plain form is SS3 (\eOP..\eOS), which xterm-256color
     * terminfo defines as kf1..kf4. With any modifier there is no SS3 form, so
     * xterm switches to the parameterised CSI form \e[1;<mod>P..S — matching the
     * arrow-key modifier convention. finalChar is P/Q/R/S for F1/F2/F3/F4.
     */
    private fun ss3FkeySeq(finalChar: Char, shift: Boolean, alt: Boolean, ctrl: Boolean): String {
        val mod = modifierCode(shift, alt, ctrl)
        return if (mod == 1) "\u001bO$finalChar" else "\u001b[1;$mod$finalChar"
    }

    /**
     * Ctrl+A = 0x01, Ctrl+B = 0x02, ..., Ctrl+Z = 0x1A
     */
    private fun getCtrlCode(keyCode: Int): String? = when (keyCode) {
        KeyEvent.KEYCODE_A -> "\u0001"

        KeyEvent.KEYCODE_B -> "\u0002"

        KeyEvent.KEYCODE_C -> "\u0003"

        KeyEvent.KEYCODE_D -> "\u0004"

        KeyEvent.KEYCODE_E -> "\u0005"

        KeyEvent.KEYCODE_F -> "\u0006"

        KeyEvent.KEYCODE_G -> "\u0007"

        KeyEvent.KEYCODE_H -> "\u0008"

        KeyEvent.KEYCODE_I -> "\u0009"

        KeyEvent.KEYCODE_J -> "\u000A"

        KeyEvent.KEYCODE_K -> "\u000B"

        KeyEvent.KEYCODE_L -> "\u000C"

        KeyEvent.KEYCODE_M -> "\u000D"

        KeyEvent.KEYCODE_N -> "\u000E"

        KeyEvent.KEYCODE_O -> "\u000F"

        KeyEvent.KEYCODE_P -> "\u0010"

        KeyEvent.KEYCODE_Q -> "\u0011"

        KeyEvent.KEYCODE_R -> "\u0012"

        KeyEvent.KEYCODE_S -> "\u0013"

        KeyEvent.KEYCODE_T -> "\u0014"

        KeyEvent.KEYCODE_U -> "\u0015"

        KeyEvent.KEYCODE_V -> "\u0016"

        KeyEvent.KEYCODE_W -> "\u0017"

        KeyEvent.KEYCODE_X -> "\u0018"

        KeyEvent.KEYCODE_Y -> "\u0019"

        KeyEvent.KEYCODE_Z -> "\u001A"

        // Ctrl+Space = NUL
        KeyEvent.KEYCODE_SPACE -> "\u0000"

        // Ctrl+[ = ESC
        KeyEvent.KEYCODE_LEFT_BRACKET -> "\u001B"

        // Ctrl+\
        KeyEvent.KEYCODE_BACKSLASH -> "\u001C"

        // Ctrl+]
        KeyEvent.KEYCODE_RIGHT_BRACKET -> "\u001D"

        else -> null
    }

    override fun onCreateInputConnection(editorInfo: EditorInfo): InputConnection {
        editorInfo.inputType = EditorInfo.TYPE_NULL
        // IME_ACTION_DONE makes the soft keyboard show a recognizable
        // ENTER glyph (down-left arrow) AND routes its press through
        // performEditorAction(IME_ACTION_DONE) which our InputConnection
        // handles. Without an explicit action, IMEs would emit
        // performEditorAction(IME_ACTION_UNSPECIFIED) which our switch
        // ignored — that's Issue #49 (Android IME ENTER does nothing
        // while custom-bar ENT works).
        editorInfo.imeOptions = EditorInfo.IME_ACTION_DONE or
            EditorInfo.IME_FLAG_NO_FULLSCREEN or
            EditorInfo.IME_FLAG_NO_EXTRACT_UI

        // Reuse the existing InputConnection when possible so an in-flight
        // composition survives a focus/config-triggered recreate; only build
        // a fresh one on first call, transferring any pending composing text
        // it happened to be holding (see activeInputConnection).
        val previous = activeInputConnection
        val connection = TerminalInputConnection(this)
        previous?.transferComposingTo(connection)
        activeInputConnection = connection
        return connection
    }

    override fun onCheckIsTextEditor(): Boolean = true

    private fun setupAccessibility() {
        ViewCompat.setAccessibilityDelegate(
            this,
            object : androidx.core.view.AccessibilityDelegateCompat() {
                override fun onInitializeAccessibilityNodeInfo(
                    host: View,
                    info: AccessibilityNodeInfoCompat
                ) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.className = "Terminal"
                    info.contentDescription = context.getString(R.string.accessibility_terminal)

                    // Prefer the live Termux screen when a remote session is
                    // attached — `terminalBuffer` only holds content on the
                    // legacy in-memory emulator path and is null for SSH tabs,
                    // which would otherwise leave TalkBack with an empty node.
                    val text = termuxBridge?.getScreenContent()?.takeIf { it.isNotEmpty() }
                        ?: terminalBuffer?.getVisibleText()
                    if (!text.isNullOrEmpty()) {
                        info.text = text
                    }
                }
            }
        )
    }

    /**
     * Gesture listener for terminal interactions
     */
    private inner class TerminalGestureListener : GestureDetector.SimpleOnGestureListener() {

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
            // A primarily-horizontal drag is a tab-switch swipe, not a scroll
            // gesture — GestureDetector still calls onScroll for it (it fires
            // on any drag, not just vertical ones). Forwarding its incidental
            // vertical component as mouse-wheel clicks or arrow keys would
            // leak real input into the remote session mid-swipe (reported:
            // swiping tabs sent literal Down-arrow bytes to the shell).
            // Bail out before touching any accumulator or forwarding path —
            // ViewPager2's own touch handling owns horizontal drags.
            if (Math.abs(distanceX) > Math.abs(distanceY)) {
                mouseScrollAccum = 0f
                keyScrollAccum = 0f
                return false
            }
            val termuxEmulator = termuxBridge?.getEmulator()
            Logger.d(
                "TerminalView.Scroll",
                "onScroll: pointerCount=${e2.pointerCount} distanceY=$distanceY " +
                    "mouseTracking=${termuxEmulator?.isMouseTrackingActive()} " +
                    "altScreen=${termuxEmulator?.isAlternateBufferActive()} " +
                    "appCursorKeys=${termuxEmulator?.isCursorKeysApplicationMode()}"
            )
            if (termuxEmulator != null && termuxEmulator.isMouseTrackingActive()) {
                // Remote app (e.g. tmux with mouse on) owns scroll — forward as
                // mouse wheel events so it can scroll its own scrollback.
                // Accumulate sub-cell distances and fire one tick per cell height
                // to produce a smooth, natural feel without event flooding.
                mouseScrollAccum += distanceY
                val cellH = if (cellHeight > 0f) cellHeight else 20f
                val ticks = (mouseScrollAccum / cellH).toInt()
                if (ticks != 0) {
                    mouseScrollAccum -= ticks * cellH
                    val col = ((e2.x / (if (cellWidth > 0f) cellWidth else cellH)) + 1).toInt().coerceIn(1, terminalCols)
                    val row = ((e2.y / cellH) + 1).toInt().coerceIn(1, terminalRows)
                    val button = if (ticks > 0) {
                        com.termux.terminal.TerminalEmulator.MOUSE_WHEELUP_BUTTON
                    } else {
                        com.termux.terminal.TerminalEmulator.MOUSE_WHEELDOWN_BUTTON
                    }
                    // Trackpad feel: one wheel-click per line of finger travel,
                    // no extra gearing — the remote's scrollback advances at
                    // the same rate your finger moves, not amplified like
                    // spinning a physical mouse wheel.
                    repeat(Math.abs(ticks)) {
                        termuxEmulator.sendMouseEvent(button, col, row, true)
                    }
                    Logger.d("TerminalView.Scroll", "onScroll: BRANCH=mouseWheel ticks=$ticks")
                }
                keyScrollAccum = 0f
                return true
            }
            // Alternate screen buffer active (vim, less, man, htop — and this is
            // also what tmux/screen/zellij/Herdr panes switch to whenever the program
            // running inside them uses it) without mouse tracking. The alt screen
            // has no client-side scrollback (activeTranscriptRows is always 0
            // there, by design — see maxScrollYPx()), so falling through to the
            // local-scrollback path below would silently do nothing: that was the
            // "swipe stops scrolling" symptom. Forward the swipe as Up/Down key
            // presses instead — the standard fallback full-screen terminal apps
            // already know how to interpret as navigation.
            //
            // NOTE: this only reaches programs that consume arrow keys directly
            // (vim, less, man, htop...). It does NOT reach multiplexer-owned
            // OWN scrollback view (their copy-mode) when the user is sitting at a
            // plain shell prompt with no alt-screen program running — that only
            // has a client-detectable trigger via mouse-tracking mode. TabSSH
            // therefore enables mouse mode itself on the tmux sessions it
            // launches (SSHTab.buildMultiplexerCommand appends a session-scoped
            // `set -q mouse on`), which lights up the mouse-tracking path above
            // and makes swipes scroll tmux's server-side scrollback like a
            // scrollbar. zellij defaults to mouse mode on already; GNU screen
            // has no equivalent mouse-scroll support at all, with or without
            // config; a tmux the user starts manually needs `set -g mouse on`
            // in their own .tmux.conf.
            if (termuxEmulator != null && termuxEmulator.isAlternateBufferActive()) {
                // GATE: arrows are sent only while cursor keys are in
                // APPLICATION mode (DECCKM/smkx) — every terminfo/ncurses
                // full-screen app that wants arrow navigation switches it on
                // at startup. A prompt never enables application cursor
                // mode, so a stray alt-screen swipe at a shell prompt is
                // swallowed instead of stepping shell history.
                // Mosh sessions always take this branch: mosh-client pins
                // BOTH alt-screen and DECCKM on for its whole lifetime
                // (Display::open() sends smcup + \e[?1h and new_frame()
                // never updates either), and mosh never feeds the local
                // transcript anyway (mosh issue #122 — it repaints by
                // cursor-addressed overwrite), so arrow-key emulation is
                // the only scroll signal available over mosh. This matches
                // xfce4-terminal/VTE "alternate screen scrolling": pagers,
                // vim, and TUIs scroll via arrows; at a plain mosh prompt a
                // swipe steps shell history, exactly as on the desktop.
                // Apps that enable mouse reporting take the mouse-tracking
                // branch above instead — mosh syncs the remote
                // mouse-reporting mode to the client per frame.
                // Ceiling: an alt-screen app that enables neither application
                // cursor mode nor mouse tracking gets no swipe scrolling —
                // rare, and blindly injecting keys into a shell is worse.
                if (!termuxEmulator.isCursorKeysApplicationMode()) {
                    keyScrollAccum = 0f
                    mouseScrollAccum = 0f
                    Logger.d("TerminalView.Scroll", "onScroll: BRANCH=altScreenSwallowed")
                    return true
                }
                val scrollDeltaKey = if (reverseScrollDirection) -distanceY else distanceY
                keyScrollAccum += scrollDeltaKey
                val cellH = if (cellHeight > 0f) cellHeight else 20f
                val ticks = (keyScrollAccum / cellH).toInt()
                if (ticks != 0) {
                    keyScrollAccum -= ticks * cellH
                    // Application cursor mode is guaranteed on here (gate
                    // above), so the SS3 variants are always correct.
                    val up = "\u001bOA".toByteArray()
                    val down = "\u001bOB".toByteArray()
                    // ticks > 0 == swipe toward older content == Up arrow.
                    // Trackpad feel: one arrow-key press per line of finger
                    // travel, no extra gearing.
                    val key = if (ticks > 0) up else down
                    repeat(Math.abs(ticks)) { termuxBridge?.write(key) }
                    Logger.d("TerminalView.Scroll", "onScroll: BRANCH=altScreenArrowKeys ticks=$ticks")
                }
                mouseScrollAccum = 0f
                return true
            }
            keyScrollAccum = 0f
            // No remote mouse mode, no alt screen — scroll the local scrollback buffer.
            // distanceY > 0 when the finger moved UP (Android GestureDetector
            // convention: prevY - currY). Standard mobile convention matches
            // JuiceSSH/Termux: swipe UP → see older content (distanceY > 0
            // → scrollYf increases). reverseScrollDirection = true inverts this
            // to match the old TabSSH behaviour where swipe DOWN showed older content.
            val scrollDelta = if (reverseScrollDirection) -distanceY else distanceY
            // True 1:1 pixel tracking, no gearing — this is the local
            // scrollback path (no remote protocol involved), so the content
            // moves exactly as far as the finger does, the same way a
            // laptop trackpad's 2-finger scroll moves any other scrollable
            // view (xfce4-terminal included). The two forwarding branches
            // above (mouse-wheel clicks / arrow keys) are tick-based instead
            // — a remote wire protocol can only express discrete events, but
            // they now fire one tick per line of travel too, matching this
            // path's proportional feel as closely as that protocol allows.
            scrollYf = (scrollYf + scrollDelta)
                .coerceIn(0f, maxScrollYPx().toFloat())
            mouseScrollAccum = 0f
            Logger.d(
                "TerminalView.Scroll",
                "onScroll: BRANCH=localScrollback scrollDelta=$scrollDelta scrollYf=$scrollYf"
            )
            // invalidate() requests the redraw immediately rather than waiting
            // for the next vsync post — this is what gives 1:1 finger tracking.
            // The framework still coalesces invalidations within the same frame
            // so we don't pay for multiple redraws if onScroll fires twice before
            // the next Choreographer beat.
            invalidate()
            return true
        }

        override fun onFling(e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float): Boolean {
            // Issue #168 — edge swipes for tab switching. Detect BEFORE
            // the vertical-fling scrollback handler so a horizontal edge
            // swipe doesn't bounce the scrollback.
            // Skip while text selection is active — a fast selection drag must
            // never turn into a tab switch (mirrors the pager-mode
            // swipeSuspendedForSelection suspend).
            val down = e1
            val edgeCb = onEdgeSwipe
            if (down != null && edgeCb != null && !selectionActive &&
                Math.abs(velocityX) > Math.abs(velocityY) * 1.5
            ) {
                if (edgeSwipeDp <= 0) {
                    // tab_swipe_edge_dp = 0 — fling from anywhere; direction
                    // follows the fling: rightward = previous, leftward = next.
                    edgeCb(if (velocityX > 0) -1 else +1)
                    return true
                }
                val edgePx = edgeSwipeDp * resources.displayMetrics.density
                val w = width
                val onLeftEdge = down.x < edgePx
                val onRightEdge = down.x > w - edgePx
                if (onLeftEdge && velocityX > 0) {
                    edgeCb(-1)
                    return true
                }
                if (onRightEdge && velocityX < 0) {
                    edgeCb(+1)
                    return true
                }
            }
            // When remote mouse tracking is active, fling has no meaning
            // (mouse protocol has no velocity) — consume and clear accumulator.
            val termuxEmulator = termuxBridge?.getEmulator()
            if (termuxEmulator != null && termuxEmulator.isMouseTrackingActive()) {
                mouseScrollAccum = 0f
                return true
            }
            // Same for the alt-screen key-forwarding path — a keystroke has no
            // velocity either. Consume so it doesn't fall through to the
            // local-scrollback fling below, which would fling against a
            // zero-height buffer (see onScroll's isAlternateBufferActive branch).
            if (termuxEmulator != null && termuxEmulator.isAlternateBufferActive()) {
                keyScrollAccum = 0f
                return true
            }
            // velocityY < 0 = finger was moving UP. Standard convention: swipe UP →
            // older content → scrollYf increases. So pass -velocityY (negate so an
            // upward fling produces positive scroll movement toward the past).
            // reverseScrollDirection: leave as +velocityY (old behaviour).
            // No extra gearing — matches onScroll's local-scrollback path
            // above, so a fling continues at the exact speed the 1:1 drag
            // established instead of jumping 3x faster the instant the finger
            // lifts.
            val flingVelocity =
                if (reverseScrollDirection) velocityY.toInt() else -velocityY.toInt()
            scroller.fling(0, scrollYInt, 0, flingVelocity, 0, 0, 0, maxScrollYPx())
            postInvalidateOnAnimation()
            return true
        }

        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            // Inside a Panes tile the tap first selects this pane. Selecting
            // runs focusForPaneInput(), which rebinds the InputConnection and
            // raises the IME if it wasn't up — so there is nothing left for
            // toggleKeyboard() to do here, and running it would flicker the
            // keyboard on every pane switch (a switch while the IME is already
            // visible: focusForPaneInput leaves it up, then toggleKeyboard
            // would hide it). Return before the toggle for panes only; a
            // standalone tab has no onPaneTapped and still toggles as before.
            val paneCallback = onPaneTapped
            if (paneCallback != null) {
                paneCallback()
                Logger.d("TerminalView", "Single tap — pane focus selected")
                return true
            }
            // A tap whose touch just moved focus between the two quick-split panes only selects the pane:
            // toggling here would hide a keyboard the user is typing with, or raise one they put away.
            if (android.os.SystemClock.uptimeMillis() - focusSwitchTouchAt < FOCUS_SWITCH_TAP_WINDOW_MS) {
                focusSwitchTouchAt = 0L
                inputMethodManager.restartInput(this@TerminalView)
                Logger.d("TerminalView", "Single tap — pane focus moved, keyboard left as it was")
                return true
            }
            // Single tap = toggle keyboard.
            toggleKeyboard()
            Logger.d("TerminalView", "Single tap — toggling keyboard")
            return true
        }

        override fun onDoubleTap(e: MotionEvent): Boolean {
            // Double tap = select word at position
            selectWordAtPosition(e.x, e.y)
            return true
        }

        override fun onDoubleTapEvent(e: MotionEvent): Boolean {
            // Remember the SECOND tap's touch-down so a long-press timeout
            // firing for that same down event (see onLongPress below) can be
            // suppressed. This must be captured here and NOT in onDoubleTap:
            // GestureDetector invokes onDoubleTap with the FIRST tap's down
            // event (mCurrentDownEvent is replaced only after that callback),
            // while the long-press timer fires with the second tap's down
            // event — comparing against the first tap's downTime never
            // matches, which is why the previous guard failed.
            if (e.actionMasked == MotionEvent.ACTION_DOWN) {
                lastDoubleTapDownTime = e.downTime
            }
            return false
        }

        override fun onLongPress(e: MotionEvent) {
            // If this long-press's down event is the very one that just
            // produced onDoubleTap above (the user held the second tap past
            // the long-press timeout before lifting), it is not a separate
            // gesture — ignore it so double-tap never also opens the
            // terminal context menu.
            if (e.downTime == lastDoubleTapDownTime) {
                Logger.d("TerminalView", "Long press ignored — part of a just-fired double tap")
                return
            }
            // Long press on a URL → URL open/copy dialog.
            // Long press on anything else → terminal action menu.
            // Copy/paste lives on the dedicated clipboard key in the keyboard
            // bar — text selection is NOT triggered from long press.
            performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            val url = detectUrlAtPosition(e.x, e.y)
            if (url != null) {
                onUrlDetected?.invoke(url)
                Logger.d("TerminalView", "Long press on URL: xxxxx (${url.length} chars)")
            } else {
                onContextMenuRequested?.invoke(e.x, e.y)
                Logger.d("TerminalView", "Long press — showing terminal menu")
            }
        }
    }

    /**
     * Set only when this TerminalView is one tile of a Panes grid
     * (`TerminalPagerAdapter.PanesViewHolder`). When non-null, a single tap
     * routes to pane-focus selection instead of unconditionally running the
     * standalone-tab toggle-keyboard gesture below — a raw touch on a
     * `PanesGridView` tile never reaches `Tile`'s own `OnClickListener`
     * because this View's `dispatchTouchEvent`/`onTouchEvent` unconditionally
     * consumes every touch event (needed for terminal scrolling/selection), so the pane grid's click-to-focus wiring was previously dead
     * code — the only visible effects of a tap were this View's own
     * `requestFocus()` (ACTION_DOWN, below) and `toggleKeyboard()`
     * (single-tap, below), neither of which updates `PanesTab.
     * focusedPaneIndex` or the tile's highlighted border.
     *
     * Invoked with the tile's grid index already captured by the holder; the
     * implementation is expected to route to
     * `PanesTab.setFocusedPane`, whose `focusedPaneIndex` collector calls
     * [focusForPaneInput] on the newly focused view. That method both rebinds
     * the InputConnection and raises the IME if it was not already up, so
     * [onSingleTapConfirmed] has no further keyboard work to do for a tile.
     *
     * Standalone (non-Panes) tabs never set this, so their tap-to-toggle-
     * keyboard behaviour is unchanged.
     */
    var onPaneTapped: (() -> Unit)? = null

    /**
     * Uptime of the touch that moved focus to this view between the two quick-split panes, set by the
     * host activity; the tap that touch turns into only selects the pane and does not toggle the keyboard.
     */
    @Volatile
    var focusSwitchTouchAt: Long = 0L

    // ─────────────────────────────────────────────────────────────────
    // Drag-to-select range copy — public API
    // ─────────────────────────────────────────────────────────────────

    /**
     * Convert a touch pixel position to a (col, row) cell, clamped to
     * the visible viewport. Used by both selection entry and drag.
     */
    private fun pixelToCell(x: Float, y: Float): Pair<Int, Int> {
        val col = ((x - paddingLeft) / cellWidth).toInt()
            .coerceIn(0, (terminalCols - 1).coerceAtLeast(0))
        val row = ((y - gridTop) / cellHeight).toInt()
            .coerceIn(0, (terminalRows - 1).coerceAtLeast(0))
        return col to row
    }

    /**
     * Enter selection mode anchored at the cell under the given pixel
     * coordinates. Initial focus = anchor (single-cell selection).
     * Triggers `onSelectionStarted` so the host activity can start its
     * floating ActionMode.
     */
    fun enterSelectionMode(x: Float, y: Float) {
        beginSelectionState()
        val (col, row) = pixelToCell(x, y)
        selectionAnchorCol = col
        selectionAnchorRow = row
        selectionFocusCol = col
        selectionFocusRow = row
        selectionActive = true
        selectionDragHandle = -1
        // Reclaim focus so IME input keeps coming to the terminal. The SEL
        // key button steals focus when tapped; without this the keyboard is
        // visible but keystrokes go nowhere.
        requestFocus()
        // Issue #12 (follow-up) — hide the IME on entry so the visible
        // viewport is stable while the user is placing / dragging the
        // selection. Otherwise the first tap that follows fires the
        // gesture detector's `onSingleTapConfirmed` → toggleKeyboard,
        // the IME animates in, the terminal rows below the anchor
        // shift up, and the anchor lands nowhere near the intended cell.
        forceHideKeyboard()
        invalidate()
        onSelectionStarted?.invoke()
    }

    /**
     * Long-press entry point: select the word under the touch and pre-grab the
     * focus handle so the user can immediately drag to extend the selection
     * without a second touch. Called by the host activity from
     * `onContextMenuRequested` (fired by `onLongPress`).
     *
     * The long-press gesture leaves the touch stream active. Pre-setting
     * `selectionDragHandle = 1` means subsequent ACTION_MOVE events in
     * `handleSelectionTouch` are attributed to the focus handle, not
     * incorrectly forwarded to the GestureDetector where they would scroll.
     *
     * If no word is found at the position (whitespace/empty), falls back to a
     * single-cell anchor so the user can still drag to select.
     */
    fun beginWordSelectionAtTouch(x: Float, y: Float) {
        beginSelectionState()
        val result = getTextAtPosition(x, y)
        if (result != null) {
            val (row, text) = result
            val col = ((x - paddingLeft) / cellWidth).toInt()
                .coerceIn(0, (terminalCols - 1).coerceAtLeast(0))
            if (text.isNotEmpty() && col < text.length && !text[col].isWhitespace()) {
                var wordStart = col
                var wordEnd = col
                while (wordStart > 0 && !text[wordStart - 1].isWhitespace()) wordStart--
                while (wordEnd < text.length - 1 && !text[wordEnd + 1].isWhitespace()) wordEnd++
                selectionAnchorRow = row
                selectionAnchorCol = wordStart
                selectionFocusRow = row
                selectionFocusCol = wordEnd
                selectionActive = true
                selectionDragHandle = 1
                requestFocus()
                invalidate()
                onSelectionStarted?.invoke()
                return
            }
        }
        val (col, row) = pixelToCell(x, y)
        selectionAnchorCol = col
        selectionAnchorRow = row
        selectionFocusCol = col
        selectionFocusRow = row
        selectionActive = true
        selectionDragHandle = 1
        requestFocus()
        invalidate()
        onSelectionStarted?.invoke()
    }

    /** Whether the selection is rectangular (see [blockSelection]). */
    fun isBlockSelection(): Boolean = blockSelection

    /** Switch between rectangular and run-of-text selection, keeping the two handles where they are. */
    fun setBlockSelection(block: Boolean) {
        if (blockSelection == block) return
        blockSelection = block
        invalidate()
        onSelectionBoundsChanged?.invoke()
    }

    // Every selection starts as running text limited to the pane it begins in; Block is only ever chosen on purpose.
    private fun beginSelectionState() {
        blockSelection = false
        val scrollRows = if (cellHeight > 0f) (scrollYInt / cellHeight).toInt() else 0
        paneSeparators = screenPaneSeparators(scrollRows)
        logPaneDetection("selection", scrollRows)
    }

    /**
     * Records what pane detection saw, so a screen where a pane edge was missed can be diagnosed from the debug log:
     * whether detection ran, the borders it found, and for each column holding a repeated non-text glyph how many
     * rows carry it and which glyph it is (a border drawn with a glyph the detector does not know shows up here).
     */
    private fun logPaneDetection(context: String, scrollRows: Int) {
        if (!Logger.isDebugMode()) return
        val active = paneDetectionActive()
        val texts = (0 until terminalRows).map { getRowText(it - scrollRows) }
        val candidates = HashMap<Int, MutableMap<Char, Int>>()
        for (text in texts) {
            text.forEachIndexed { col, ch ->
                if (!ch.isLetterOrDigit() && !ch.isWhitespace()) candidates.getOrPut(col) { HashMap() }.merge(ch, 1, Int::plus)
            }
        }
        val repeated = candidates.mapNotNull { (col, glyphs) ->
            glyphs.maxByOrNull { it.value }?.takeIf { it.value >= maxOf(3, terminalRows / 6) }
                ?.let { "col $col ${"U+%04X".format(it.key.code)} x${it.value}" }
        }.sorted().take(12)
        Logger.d(
            "TerminalView",
            "$context: pane detection ${if (active) "on" else "off"}, screen ${terminalCols}x$terminalRows, " +
                "borders $paneSeparators, repeated glyph columns $repeated"
        )
    }

    /** Test seam: forces pane detection on or off instead of asking the emulator whether a full-screen program is running. */
    internal var paneDetectionOverride: Boolean? = null

    // Panes only exist in a full-screen program (alternate screen: vim, neovim, tmux, herdr); a table in a plain shell is not one.
    private fun paneDetectionActive(): Boolean = paneDetectionOverride ?: (termuxBridge?.getEmulator()?.isAlternateBufferActive() == true)

    /** Pane border columns of the screen as drawn now, or none outside a full-screen program. [scrollRows] maps visual to buffer rows. */
    private fun screenPaneSeparators(scrollRows: Int): List<Int> = if (!paneDetectionActive()) {
        emptyList()
    } else {
        paneSeparatorColumns((0 until terminalRows).map { getRowText(it - scrollRows) })
    }

    /** The columns [row] contributes to the selection, or null when it contributes none. */
    private fun selectionColumns(row: Int, range: SelectionRange): IntRange? {
        if (blockSelection) {
            val (left, right) = blockColumns(selectionAnchorCol, selectionFocusCol)
            return left..right
        }
        return selectionSpan(row, range.startRow, range.startCol, range.endRow, range.endCol, terminalCols, paneSeparators)
    }

    /**
     * Clear the selection state and redraw. Called by the host activity
     * from `ActionMode.onDestroyActionMode`, and from
     * `onTouch` when the user taps outside the highlight.
     */
    fun exitSelectionMode() {
        if (!selectionActive) return
        selectionActive = false
        selectionDragHandle = -1
        removeCallbacks(selectionAutoScroll)
        selectionMagnifier?.dismiss()
        // Restore focus so typing works immediately after dismissing the
        // selection (e.g. tap-outside-to-cancel, ActionMode dismissed).
        requestFocus()
        invalidate()
        // Tell the host to finish its floating ActionMode too. Harmless
        // when we were called FROM onDestroyActionMode (the Activity nulls
        // its reference before calling us, so this is a no-op in that
        // case) — but essential when we were called from a tap-outside,
        // which otherwise leaves the ActionMode (and swipe-suspend) stuck.
        onSelectionEnded?.invoke()
    }

    /**
     * Select the entire visible terminal screen. Sets anchor to (0,0) and
     * focus to the last cell on the last visible row, then fires
     * onSelectionStarted so the host activity raises the ActionMode bar.
     */
    fun selectAll() {
        // The whole screen, whatever panes it holds.
        paneSeparators = emptyList()
        selectionAnchorRow = 0
        selectionAnchorCol = 0
        selectionFocusRow = (terminalRows - 1).coerceAtLeast(0)
        selectionFocusCol = (terminalCols - 1).coerceAtLeast(0)
        selectionActive = true
        selectionDragHandle = -1
        requestFocus()
        invalidate()
        onSelectionBoundsChanged?.invoke()
    }

    /**
     * Read the currently-selected text from the Termux buffer. Returns
     * null if no buffer or selection is empty. The range is normalised
     * (anchor and focus may be in any order) and converted to the
     * line-by-line rectangle the user sees on screen.
     */
    fun getSelectedText(): String? {
        if (!selectionActive) return null
        val buffer = termuxBridge?.getScreen() ?: termuxBuffer ?: return null
        val (startRow, startCol, endRow, endCol) = normalisedSelection()
        // selectionAnchorRow / selectionFocusRow are stored as VISUAL (viewport)
        // rows — pixelToCell() sets them from the touch Y with no scroll offset,
        // and drawSelectionOverlay() draws the highlight at the same visual rows.
        // Termux's getSelectedText() indexes EXTERNAL buffer rows, where the
        // renderer maps visual→external as (row - scrollRows) (see renderTermuxBuffer:
        // `externalRow = row - scrollRows`). Without this shift, a selection made
        // while scrolled back into the transcript copies rows scrollRows too far
        // down (newer) than the highlighted region.
        val scrollRows = if (cellHeight > 0f) (scrollYInt / cellHeight).toInt() else 0
        val extStartRow = startRow - scrollRows
        val extEndRow = endRow - scrollRows
        // Mosh repaints the screen with absolute cursor positioning instead of
        // relying on the terminal's autowrap, so the emulator's per-row wrap
        // flag (mLineWrap) is never set for mosh-rendered content. Without it,
        // getSelectedText inserts a '\n' at every full row and a copied
        // soft-wrapped line comes out broken across several lines. Passing
        // joinFullLines=true makes a completely full row count as soft-wrapped
        // (joined, no '\n') — the standard way to recover wrapping when the
        // flag is unavailable. Enable it only under mosh; on the SSH path the
        // real mLineWrap flag is accurate, so joinFullLines stays false there
        // to avoid falsely joining a hard line that happens to fill the width.
        val joinFullLines = termuxBridge?.isMoshSessionAlive() == true
        val range = SelectionRange(startRow, startCol, endRow, endCol)
        if (blockSelection || paneSeparators.isNotEmpty()) {
            // Block, or running text inside a pane: each row is cut to the columns it contributes. A block keeps
            // every row as its own line; text inside a pane is rejoined where the program wrapped it at the pane edge.
            return try {
                val pane = paneRanges(paneSeparators, terminalCols).firstOrNull { startCol in it } ?: (0 until terminalCols)
                val out = StringBuilder()
                for (row in startRow..endRow) {
                    val cols = selectionColumns(row, range)
                    val line = if (cols == null) {
                        ""
                    } else {
                        (buffer.getSelectedText(cols.first, row - scrollRows, cols.last, row - scrollRows, true, false) ?: "").trimEnd()
                    }
                    out.append(line)
                    if (row < endRow) out.append(if (blockSelection) "\n" else paneRowSeparator(buffer, row - scrollRows, line, pane))
                }
                out.toString()
            } catch (e: Exception) {
                Logger.w("TerminalView", "getSelectedText failed: ${e.message}")
                null
            }?.trim('\n')?.takeIf { it.isNotEmpty() }
        }
        return try {
            getWrapAwareSelectionText(buffer, startCol, extStartRow, endCol, extEndRow, joinFullLines)
        } catch (e: Exception) {
            Logger.w("TerminalView", "getSelectedText failed: ${e.message}")
            null
        }?.takeIf { it.isNotEmpty() }
    }

    /**
     * What goes between row [extRow] (whose selected text is [line]) and the next one when copying text inside [pane]:
     * a newline unless the program wrapped the line at the pane edge. A wrap the terminal itself made, or one that
     * split a long unbroken token (a link, a path, a hash), is joined with nothing so the token stays whole; a wrap
     * between words is joined with the space the layout left out.
     */
    private fun paneRowSeparator(
        buffer: com.termux.terminal.TerminalBuffer,
        extRow: Int,
        line: String,
        pane: IntRange
    ): String {
        val genuine = try {
            buffer.getLineWrap(extRow)
        } catch (e: Exception) {
            false
        }
        if (genuine) return ""
        if (!isRowSoftWrapped(extRow, pane, subPane = true)) return "\n"
        return if (line.substringAfterLast(' ').length >= HARD_SPLIT_TOKEN_MIN) "" else " "
    }

    /**
     * Reconstruct the selected text row-by-row instead of delegating the whole
     * rectangle to Termux's own multi-row getSelectedText() in one call.
     *
     * Termux's own join only ever calls a row "wrapped" via the real mLineWrap
     * flag. Under mosh (and any absolute-cursor-positioning full-screen program —
     * see isRowSoftWrapped()'s "Ink, ncurses" note) that flag is never set, so
     * joinFullLines is used as a fallback signal instead. But a genuine
     * word-wrapping layout engine that decides where to break a line NEVER
     * writes the separating space to either row — it treats whitespace as the
     * break point and omits it, the same way any text-reflow algorithm treats
     * a wrap as replacing a space, not keeping one. That space is not merely
     * trimmed by Termux's join, it was never in the screen buffer to begin
     * with, so there is nothing to recover: the fix has to supply the space
     * itself when this heuristic is the reason two rows are being joined.
     *
     * A real DECAWM auto-wrap (genuine mLineWrap) is different in kind: only
     * the terminal's column limit forces those breaks, so it is the only wrap
     * source that ever splits an unbroken run of non-space characters
     * mid-token — and in that case the real boundary character (found on
     * whichever row the terminal actually wrote it to) is already present
     * verbatim in both rows' extracted text, so no extra separator is added.
     */
    private fun getWrapAwareSelectionText(
        buffer: com.termux.terminal.TerminalBuffer,
        startCol: Int,
        startRow: Int,
        endCol: Int,
        endRow: Int,
        joinFullLines: Boolean
    ): String {
        val cols = terminalCols
        val sb = StringBuilder()
        for (row in startRow..endRow) {
            val isLastRow = row == endRow
            val x1 = if (row == startRow) startCol else 0
            val x2 = if (isLastRow) endCol else cols
            // Single-row (selY1 == selY2 == row) calls into Termux never append
            // their own '\n' — the join between rows is decided below instead.
            sb.append(
                try {
                    buffer.getSelectedText(x1, row, x2, row, true, false) ?: ""
                } catch (e: Exception) {
                    ""
                }
            )
            if (isLastRow) continue
            val genuineWrap = try {
                buffer.getLineWrap(row)
            } catch (e: Exception) {
                false
            }
            when {
                genuineWrap -> Unit
                tokenCutAtEdge(buffer, row, cols) -> Unit
                joinFullLines && rowFillsWidth(buffer, row, cols) -> sb.append(' ')
                else -> sb.append('\n')
            }
        }
        return sb.toString()
    }

    /**
     * True when a long unbroken token (a link, a path, a hash) runs into the right edge of row [row] and
     * carries on at the left of the next: a program that lays out its own screen cut it there, and copying
     * it with a line break would break it when pasted. A ruler of one repeated character is not a token.
     */
    private fun tokenCutAtEdge(buffer: com.termux.terminal.TerminalBuffer, row: Int, cols: Int): Boolean {
        val full = wholeRowText(buffer, row, cols)
        if (full.length < cols || full.last().isWhitespace()) return false
        val token = full.takeLastWhile { !it.isWhitespace() }
        if (token.length < minOf(HARD_SPLIT_TOKEN_MIN, cols / 2) || token.toSet().size < TOKEN_MIN_DISTINCT) return false
        return wholeRowText(buffer, row + 1, cols).firstOrNull()?.isWhitespace() == false
    }

    /** Every column of row [row], empty when the emulator no longer holds that row. */
    private fun wholeRowText(buffer: com.termux.terminal.TerminalBuffer, row: Int, cols: Int): String = try {
        buffer.getSelectedText(0, row, cols, row) ?: ""
    } catch (e: Exception) {
        Logger.w("TerminalView", "row $row is not readable: ${e.message}")
        ""
    }

    /**
     * True when row [row]'s own content (independent of what is selected)
     * fills every column with non-space text — the same full-width heuristic
     * isRowSoftWrapped() uses, kept in sync with it deliberately.
     */
    private fun rowFillsWidth(buffer: com.termux.terminal.TerminalBuffer, row: Int, cols: Int): Boolean {
        val full = try {
            buffer.getSelectedText(0, row, cols, row) ?: ""
        } catch (e: Exception) {
            ""
        }
        return full.trimEnd().length >= cols
    }

    /**
     * Normalise the (anchor, focus) pair into (startRow, startCol,
     * endRow, endCol) so that startRow ≤ endRow, and on a single-row
     * selection startCol ≤ endCol. Returns a 4-int destructurable
     * tuple — Kotlin's compiler-generated component1..N over a data
     * class is overkill here, so we use a private inline value class.
     */
    private fun normalisedSelection(): SelectionRange {
        val a = selectionAnchorRow
        val b = selectionFocusRow
        return if (a < b || (a == b && selectionAnchorCol <= selectionFocusCol)) {
            SelectionRange(a, selectionAnchorCol, b, selectionFocusCol)
        } else {
            SelectionRange(b, selectionFocusCol, a, selectionAnchorCol)
        }
    }

    private data class SelectionRange(
        val startRow: Int,
        val startCol: Int,
        val endRow: Int,
        val endCol: Int
    )

    /**
     * Hit-test the touch against the two selection handles. Returns
     * 0 for anchor, 1 for focus, -1 for neither.
     */
    private fun hitTestHandle(x: Float, y: Float): Int {
        if (!selectionActive) return -1
        val anchorPx = cellCenterPx(selectionAnchorCol, selectionAnchorRow + 1)
        val focusPx = cellCenterPx(selectionFocusCol, selectionFocusRow + 1)
        val dxA = x - anchorPx.first
        val dyA = y - anchorPx.second
        val dxF = x - focusPx.first
        val dyF = y - focusPx.second
        val da = dxA * dxA + dyA * dyA
        val df = dxF * dxF + dyF * dyF
        val r2 = handleHitRadiusPx * handleHitRadiusPx
        return when {
            da <= r2 && da <= df -> 0
            df <= r2 -> 1
            else -> -1
        }
    }

    /** Pixel-center of the bottom edge of a given cell (where handles sit). */
    private fun cellCenterPx(col: Int, row: Int): Pair<Float, Float> {
        val px = paddingLeft + col * cellWidth + cellWidth / 2f
        val py = gridTop + row * cellHeight
        return px to py
    }

    /**
     * Show the selection magnifier locked onto the vertical center of [row].
     * The finger rides the handle at the BOTTOM edge of the selected row, so
     * magnifying the raw touch point shows the boundary between two rows
     * (reads as "the wrong line") — TextView solves this by locking the
     * magnifier's source to the text line being adjusted; do the same.
     */
    private fun showSelectionMagnifierAtRow(x: Float, row: Int) {
        val sourceY = gridTop + (row + 0.5f) * cellHeight
        getOrCreateSelectionMagnifier()?.show(x, sourceY)
    }

    /**
     * Draw the highlight rectangles + handle bubbles for the active
     * selection. Called from `renderTermuxBuffer` after the row glyphs
     * are drawn so the highlight overlays — alpha is low enough that
     * text underneath remains readable.
     */
    private fun drawSelectionOverlay(canvas: Canvas) {
        if (!selectionActive || cellWidth <= 0f || cellHeight <= 0f) return
        val (startRow, startCol, endRow, endCol) = normalisedSelection()
        val startX = paddingLeft.toFloat()
        val startY = gridTop

        val range = SelectionRange(startRow, startCol, endRow, endCol)
        // A selection can reach rows that are scrolled off the screen; only the visible ones are drawn.
        for (row in maxOf(startRow, 0)..minOf(endRow, terminalRows - 1)) {
            val span = selectionColumns(row, range) ?: continue
            val colA = span.first
            val colB = span.last
            val left = startX + colA * cellWidth
            val right = startX + (colB + 1) * cellWidth
            val top = startY + row * cellHeight
            val bottom = top + cellHeight
            canvas.drawRect(left, top, right, bottom, selectionPaint)
        }

        val (ax, ay) = cellCenterPx(selectionAnchorCol, selectionAnchorRow + 1)
        val (fx, fy) = cellCenterPx(selectionFocusCol, selectionFocusRow + 1)
        canvas.drawCircle(ax, ay, handleDrawRadiusPx, selectionHandlePaint)
        canvas.drawCircle(fx, fy, handleDrawRadiusPx, selectionHandlePaint)
    }

    /**
     * Draw amber highlights over every visible search match.
     *
     * [scrollRows]: how many rows above the live screen are currently scrolled
     * into view (same value used by [renderTermuxBuffer]). A match at external
     * row `extRow` occupies visual row `extRow + scrollRows`; only rows in
     * `[0, terminalRows)` are visible.
     */
    private fun drawSearchHighlights(canvas: Canvas, scrollRows: Int) {
        if (searchMatches.isEmpty() || cellWidth <= 0f || cellHeight <= 0f) return
        val startX = paddingLeft.toFloat()
        val startY = gridTop
        for ((idx, match) in searchMatches.withIndex()) {
            val visualRow = match.externalRow + scrollRows
            if (visualRow < 0 || visualRow >= terminalRows) continue
            val left = startX + match.colStart * cellWidth
            val right = startX + match.colEnd.coerceAtMost(terminalCols) * cellWidth
            val top = startY + visualRow * cellHeight
            val bottom = top + cellHeight
            canvas.drawRect(
                left,
                top,
                right,
                bottom,
                if (idx == searchCurrentMatchIndex) searchCurrentMatchPaint else searchHighlightPaint
            )
        }
    }

    /**
     * Selection-aware portion of touch dispatch. Called from `onTouch`
     * BEFORE the gestureDetector path so we
     * can swallow taps and drags while the user is shaping a
     * selection. Returns true if the event was handled here and
     * should not be forwarded to the gesture detectors.
     */
    private fun handleSelectionTouch(event: MotionEvent): Boolean {
        if (!selectionActive) return false
        // Only react to single-finger touches; multi-finger gestures are
        // handled elsewhere.
        if (event.pointerCount > 1) return false

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                selectionTouchX = event.x
                selectionTouchY = event.y
                val handle = hitTestHandle(event.x, event.y)
                if (handle >= 0) {
                    selectionDragHandle = handle
                    showSelectionMagnifierAtRow(
                        event.x,
                        if (handle == 0) selectionAnchorRow else selectionFocusRow
                    )
                    return true
                }

                // Handle hit-test missed, but the user may be tapping near a
                // handle. The handles are drawn below the selection highlight
                // (at the bottom of the last selected row), so pixelToCell
                // maps that region to a row OUTSIDE sr..er. Without this
                // guard, any tap on a visible handle circle immediately calls
                // exitSelectionMode() — the selection vanishes and the user
                // must long-press again. Chrome-style: only exit on a tap
                // that is clearly away from both handles.
                val anchorPx = cellCenterPx(selectionAnchorCol, selectionAnchorRow + 1)
                val focusPx = cellCenterPx(selectionFocusCol, selectionFocusRow + 1)
                // Generous proximity threshold: 2× the visual radius so the
                // whole handle area is forgiving.
                val snapRadius2 = (handleHitRadiusPx * 2f).let { it * it }
                val dxA = event.x - anchorPx.first
                val dyA = event.y - anchorPx.second
                val dxF = event.x - focusPx.first
                val dyF = event.y - focusPx.second
                val nearAnchor = dxA * dxA + dyA * dyA <= snapRadius2
                val nearFocus = dxF * dxF + dyF * dyF <= snapRadius2
                if (nearFocus || nearAnchor) {
                    // Snap to the closest handle so the subsequent drag
                    // works even though the precise hit-test missed.
                    val da = dxA * dxA + dyA * dyA
                    val df = dxF * dxF + dyF * dyF
                    selectionDragHandle = if (nearAnchor && da <= df) 0 else 1
                    showSelectionMagnifierAtRow(
                        event.x,
                        if (selectionDragHandle == 0) selectionAnchorRow else selectionFocusRow
                    )
                    return true
                }

                // Touch on a non-handle cell: did the user tap inside
                // the existing highlight (do nothing — let the action
                // mode stay) or outside (exit selection mode)?
                val (col, row) = pixelToCell(event.x, event.y)
                val (sr, sc, er, ec) = normalisedSelection()
                val insideRow = row in sr..er
                val insideCol = when {
                    sr == er -> col in sc..ec
                    row == sr -> col >= sc
                    row == er -> col <= ec
                    else -> insideRow
                }
                if (!(insideRow && insideCol)) {
                    exitSelectionMode()
                    return true
                }
                // Tap inside selection — claim the focus handle so a
                // drag from inside expands the selection naturally.
                selectionDragHandle = 1
                selectionFocusCol = col
                selectionFocusRow = row
                invalidate()
                onSelectionBoundsChanged?.invoke()
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (selectionDragHandle < 0) return false
                val (col, row) = pixelToCell(event.x, event.y)
                if (selectionDragHandle == 0) {
                    selectionAnchorCol = col
                    selectionAnchorRow = row
                } else {
                    selectionFocusCol = col
                    selectionFocusRow = row
                }
                showSelectionMagnifierAtRow(event.x, row)
                selectionTouchX = event.x
                selectionTouchY = event.y
                updateSelectionAutoScroll()
                invalidate()
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val wasDragging = selectionDragHandle >= 0
                removeCallbacks(selectionAutoScroll)
                selectionDragHandle = -1
                selectionMagnifier?.dismiss()
                if (wasDragging) onSelectionBoundsChanged?.invoke()
                return true
            }
        }
        return false
    }

    /**
     * Select word at touch position (for double-tap gesture)
     */
    private fun selectWordAtPosition(x: Float, y: Float) {
        // Get text at touch position using existing method
        val result = getTextAtPosition(x, y) ?: return
        // Extract string from Pair<Int, String>
        val text = result.second

        // Guard against empty text
        if (text.isEmpty()) return

        // Find the word at this position
        val col = ((x - paddingLeft) / cellWidth).toInt().coerceIn(0, text.length - 1)

        if (text.isBlank() || col >= text.length) return

        // Find word boundaries
        var wordStart = col
        var wordEnd = col

        // Expand left to find word start
        while (wordStart > 0 && !text[wordStart - 1].isWhitespace()) {
            wordStart--
        }

        // Expand right to find word end
        while (wordEnd < text.length - 1 && !text[wordEnd + 1].isWhitespace()) {
            wordEnd++
        }

        // Extract the word
        val word = text.substring(wordStart, wordEnd + 1).trim()

        if (word.isNotBlank()) {
            // Visually highlight the word so the user sees handles and the
            // ActionMode bar. The host activity's onSelectionStarted callback
            // raises the floating Copy/Select All/Paste bar.
            selectionAnchorRow = result.first
            selectionAnchorCol = wordStart
            selectionFocusRow = result.first
            selectionFocusCol = wordEnd
            selectionActive = true
            selectionDragHandle = -1
            requestFocus()
            invalidate()
            onSelectionStarted?.invoke()

            // `terminal_copy_on_select` (default true) auto-copies on double-tap.
            // Off → visual selection only; user must tap Copy in the ActionMode bar.
            val copyOnSelect = io.github.tabssh.storage.preferences.PreferenceManager.of(context).isCopyOnSelect()
            if (copyOnSelect) {
                io.github.tabssh.utils.ClipboardHelper.copy(
                    context,
                    label = "Selected Text",
                    text = word,
                    sensitive = false
                )
            }
            Logger.d("TerminalView", "Double-tap selected word: xxxxx (${word.length} chars, copied=$copyOnSelect)")
        }
    }

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            // Clamp to current maxScrollYPx() — the scrollback buffer can shrink
            // mid-fling (e.g. the user types `clear`) leaving scroller.currY above
            // the new maximum, which produces a blank strip at the bottom of the view.
            scrollYf = scroller.currY.toFloat().coerceIn(0f, maxScrollYPx().toFloat())
            postInvalidateOnAnimation()
        }
    }

    // ── Scrollbar helpers ────────────────────────────────────────────────────

    /**
     * Exclude the scrollbar's touch strip from the OS's system gesture
     * navigation (edge-swipe back). The strip sits within [thumbTouchStripPx]
     * (24dp) of the true right edge of the screen — squarely inside Android's
     * default ~24dp system gesture inset on gesture-navigation devices/OS
     * versions. Without this, a touch-down there is consumed by the system
     * gesture overlay before it ever reaches this view's onTouch(), so the
     * thumb never even sees ACTION_DOWN — drags there silently do nothing,
     * while drags elsewhere on screen (outside the inset) work normally.
     */
    private fun updateSystemGestureExclusion(w: Int, h: Int) {
        if (w <= 0 || h <= 0) return
        val stripLeft = (w - thumbTouchStripPx).toInt().coerceAtLeast(0)
        val wheelZoneRight = thumbTouchStripPx.toInt().coerceAtMost(w)
        ViewCompat.setSystemGestureExclusionRects(
            this,
            listOf(
                android.graphics.Rect(stripLeft, 0, w, h),
                android.graphics.Rect(0, 0, wheelZoneRight, h)
            )
        )
    }

    /**
     * True when the thumb can accept a touch-down: no text selection owns
     * the touch stream. The bar always owns vertical drags in its strip —
     * even with nothing to scroll back through (alt-screen app, empty
     * transcript) it claims and consumes the drag doing nothing, exactly
     * like xfce4-terminal's scrollbar. Without that claim the drag falls
     * through to the swipe path, which converts it into wheel/arrow
     * forwarding — a desktop scrollbar never synthesizes keys.
     */
    private fun isThumbInteractive(): Boolean = !selectionActive

    /** Draw the persistent scrollbar — called last in onDraw so it sits on top. */
    private fun drawScrollThumb(canvas: Canvas) {
        val trackH = height.toFloat()
        if (trackH <= 0f) return
        val maxScroll = maxScrollYPx().toFloat()
        val w = if (thumbDragging) thumbDragWidthPx else thumbWidthPx
        val right = width - thumbEdgeMarginPx
        val radius = w / 2f
        // Theme-derived color: the terminal foreground already contrasts the
        // terminal background by definition, so a translucent fg bar reads on
        // every theme — never a hardcoded hue.
        val fg = currentTheme?.foreground ?: Color.WHITE
        // Full-height track, faint (12%), at the idle thumb width.
        trackPaint.color = fg
        trackPaint.alpha = (255f * 0.12f).toInt()
        val trackRadius = thumbWidthPx / 2f
        canvas.drawRoundRect(
            right - thumbWidthPx,
            0f,
            right,
            trackH,
            trackRadius,
            trackRadius,
            trackPaint
        )
        // Thumb: maps the scrollback position; fills the whole track when
        // there is nothing to scroll back through (konsole disabled look).
        val len: Float
        val top: Float
        if (maxScroll <= 0f) {
            len = trackH
            top = 0f
        } else {
            len = ScrollbarThumbGeometry.thumbLengthPx(trackH, maxScroll, thumbMinLenPx)
            top = ScrollbarThumbGeometry.thumbTopPx(trackH, maxScroll, scrollYf, len)
        }
        if (len <= 0f) return
        val baseAlpha = if (thumbDragging) 0.70f else 0.40f
        thumbPaint.color = fg
        thumbPaint.alpha = (255f * baseAlpha).toInt()
        canvas.drawRoundRect(right - w, top, right, top + len, radius, radius, thumbPaint)
    }

    /**
     * Thumb touch handling — runs BEFORE the gesture detector.
     *
     * ACTION_DOWN never claims (returns false) so the gestureDetector always
     * sees the full stream; the claim happens on the first ACTION_MOVE whose
     * movement is predominantly vertical, at which point the gestureDetector
     * gets a synthetic ACTION_CANCEL and the thumb scrubs scrollYf until the
     * pointer lifts. With no scrollback (alt-screen app, empty transcript)
     * the full-track thumb still claims vertical drags and consumes them
     * doing nothing — a desktop scrollbar is inert there, and letting the
     * drag fall through would turn it into wheel/arrow forwarding via the
     * swipe path. Horizontal movement or a touch off the thumb leave the
     * event stream completely untouched — taps, tab edge-swipes, and
     * selection near the right edge behave exactly as before.
     */
    private fun handleThumbTouch(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                thumbDragging = false
                thumbDragCandidate = false
                if (isThumbInteractive()) {
                    val trackH = height.toFloat()
                    val maxScroll = maxScrollYPx().toFloat()
                    // Full-track thumb when there is no scrollback — the whole
                    // strip is the grab target, mirroring drawScrollThumb.
                    val len: Float
                    val top: Float
                    if (maxScroll <= 0f) {
                        len = trackH
                        top = 0f
                    } else {
                        len = ScrollbarThumbGeometry.thumbLengthPx(trackH, maxScroll, thumbMinLenPx)
                        top = ScrollbarThumbGeometry.thumbTopPx(trackH, maxScroll, scrollYf, len)
                    }
                    if (ScrollbarThumbGeometry.isInThumbTouchTarget(
                            event.x,
                            event.y,
                            width.toFloat(),
                            thumbTouchStripPx,
                            top,
                            len,
                            thumbTouchPadPx
                        )
                    ) {
                        thumbDragCandidate = true
                        thumbDownX = event.x
                        thumbDownY = event.y
                        thumbLastDragY = event.y
                    }
                }
                return false
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                // A second finger before the claim → the thumb drag is not started.
                if (!thumbDragging) thumbDragCandidate = false
                // Extra fingers during an active drag are ignored — the drag
                // keeps the pointer until the gesture ends.
                return thumbDragging
            }

            MotionEvent.ACTION_MOVE -> {
                if (thumbDragging) {
                    val dy = event.y - thumbLastDragY
                    thumbLastDragY = event.y
                    val trackH = height.toFloat()
                    val maxScroll = maxScrollYPx().toFloat()
                    if (maxScroll > 0f) {
                        val len = ScrollbarThumbGeometry.thumbLengthPx(trackH, maxScroll, thumbMinLenPx)
                        val delta = ScrollbarThumbGeometry.dragScrollDelta(dy, trackH, maxScroll, len)
                        scrollYf = (scrollYf + delta).coerceIn(0f, maxScroll)
                        Logger.d(
                            "TerminalView.Scroll",
                            "handleThumbTouch: BRANCH=thumbDrag dy=$dy delta=$delta scrollYf=$scrollYf"
                        )
                    }
                    // maxScroll == 0 (alt-screen app, empty transcript): the
                    // drag is still consumed — doing nothing — so it can never
                    // fall through to the swipe path and get converted into
                    // wheel/arrow forwarding. xfce4-terminal's scrollbar is
                    // inert on the alternate screen; it never synthesizes keys.
                    invalidate()
                    return true
                }
                if (thumbDragCandidate) {
                    val dx = event.x - thumbDownX
                    val dy = event.y - thumbDownY
                    when (ScrollbarThumbGeometry.classifyDrag(dx, dy, thumbClaimSlopPx)) {
                        ScrollbarThumbGeometry.DragClaim.CLAIM -> {
                            thumbDragCandidate = false
                            thumbDragging = true
                            // Stop any in-flight fling — the finger owns the
                            // position now.
                            scroller.forceFinished(true)
                            // The gestureDetector saw the DOWN and the slop
                            // moves; cancel it so it can neither scroll nor
                            // fling (tab switch) from this pointer anymore.
                            val cancel = MotionEvent.obtain(event)
                            cancel.action = MotionEvent.ACTION_CANCEL
                            gestureDetector.onTouchEvent(cancel)
                            cancel.recycle()
                            // Anchor the scrub at the current finger position
                            // so the claim itself causes no jump.
                            thumbLastDragY = event.y
                            invalidate()
                            return true
                        }

                        ScrollbarThumbGeometry.DragClaim.PASS -> {
                            // Predominantly horizontal — release the pointer
                            // so the Issue #168 edge-swipe tab fling (and any
                            // other gesture) proceeds exactly as before.
                            thumbDragCandidate = false
                        }

                        ScrollbarThumbGeometry.DragClaim.UNDECIDED -> {}
                    }
                }
                return false
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                thumbDragCandidate = false
                if (thumbDragging) {
                    thumbDragging = false
                    // Redraw at the idle thumb width now that the finger is up.
                    invalidate()
                    return true
                }
                return false
            }
        }
        return false
    }

    /**
     * Fire [rawNotches] wheel notches (each worth [wheelLinesPerNotch] lines)
     * from the left-edge wheel zone, routed through the same target
     * selection as onScroll(): remote mouse-tracking forward, alt-screen
     * arrow-key forward, or local scrollback. rawNotches > 0 means the
     * finger moved toward the top of the screen (swipe up == toward older
     * content), before reverseScrollDirection is applied — same convention
     * as onScroll's distanceY. The mouse-wheel-forward branch intentionally
     * ignores reverseScrollDirection, mirroring onScroll's own branch.
     */
    private fun scrollByNotches(rawNotches: Int, atX: Float, atY: Float) {
        if (rawNotches == 0) return
        val lines = Math.abs(rawNotches) * wheelLinesPerNotch
        val termuxEmulator = termuxBridge?.getEmulator()
        val cellH = if (cellHeight > 0f) cellHeight else 20f
        Logger.d(
            "TerminalView.Scroll",
            "scrollByNotches: rawNotches=$rawNotches " +
                "mouseTracking=${termuxEmulator?.isMouseTrackingActive()} " +
                "altScreen=${termuxEmulator?.isAlternateBufferActive()} " +
                "appCursorKeys=${termuxEmulator?.isCursorKeysApplicationMode()}"
        )
        if (termuxEmulator != null && termuxEmulator.isMouseTrackingActive()) {
            val col = ((atX / (if (cellWidth > 0f) cellWidth else cellH)) + 1)
                .toInt().coerceIn(1, terminalCols)
            val row = ((atY / cellH) + 1).toInt().coerceIn(1, terminalRows)
            val button = if (rawNotches > 0) {
                com.termux.terminal.TerminalEmulator.MOUSE_WHEELUP_BUTTON
            } else {
                com.termux.terminal.TerminalEmulator.MOUSE_WHEELDOWN_BUTTON
            }
            repeat(lines) { termuxEmulator.sendMouseEvent(button, col, row, true) }
            Logger.d("TerminalView.Scroll", "scrollByNotches: BRANCH=mouseWheel lines=$lines")
            return
        }
        if (termuxEmulator != null && termuxEmulator.isAlternateBufferActive()) {
            if (!termuxEmulator.isCursorKeysApplicationMode()) return
            val notches = if (reverseScrollDirection) -rawNotches else rawNotches
            val up = "\u001bOA".toByteArray()
            val down = "\u001bOB".toByteArray()
            val key = if (notches > 0) up else down
            repeat(lines) { termuxBridge?.write(key) }
            Logger.d(
                "TerminalView.Scroll",
                "scrollByNotches: BRANCH=altScreenArrowKeys rawNotches=$rawNotches lines=$lines"
            )
            return
        }
        val notches = if (reverseScrollDirection) -rawNotches else rawNotches
        val sign = if (notches > 0) 1f else -1f
        scrollYf = (scrollYf + sign * lines * cellH).coerceIn(0f, maxScrollYPx().toFloat())
        Logger.d(
            "TerminalView.Scroll",
            "scrollByNotches: BRANCH=localScrollback rawNotches=$rawNotches scrollYf=$scrollYf"
        )
        invalidate()
    }

    /**
     * Left-edge wheel zone touch handling — mirrors handleThumbTouch's
     * claim discipline (never claims on ACTION_DOWN, claims on the first
     * predominantly-vertical ACTION_MOVE, sends the gestureDetector a
     * synthetic ACTION_CANCEL at that point) but scrolls in discrete
     * wheel-notch steps instead of scrubbing a thumb: a sustained drag
     * fires one notch per cellHeight of travel (the "many scrolls" case);
     * a quick flick that never reaches a full notch of travel during the
     * move phase fires exactly one notch on release instead (the "single
     * scroll" case), so a short deliberate swipe always does something.
     */
    private fun handleWheelZoneTouch(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                wheelZoneDragging = false
                wheelZoneDragCandidate = false
                if (!selectionActive && event.x <= thumbTouchStripPx) {
                    wheelZoneDragCandidate = true
                    wheelZoneDownX = event.x
                    wheelZoneDownY = event.y
                    wheelZoneLastDragY = event.y
                }
                return false
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                if (!wheelZoneDragging) wheelZoneDragCandidate = false
                return wheelZoneDragging
            }

            MotionEvent.ACTION_MOVE -> {
                if (wheelZoneDragging) {
                    val dy = event.y - wheelZoneLastDragY
                    wheelZoneLastDragY = event.y
                    wheelZoneAccum += -dy
                    val cellH = if (cellHeight > 0f) cellHeight else 20f
                    val notches = (wheelZoneAccum / cellH).toInt()
                    if (notches != 0) {
                        wheelZoneAccum -= notches * cellH
                        wheelZoneNotchFired = true
                        scrollByNotches(notches, event.x, event.y)
                    }
                    return true
                }
                if (wheelZoneDragCandidate) {
                    val dx = event.x - wheelZoneDownX
                    val dy = event.y - wheelZoneDownY
                    when (ScrollbarThumbGeometry.classifyDrag(dx, dy, thumbClaimSlopPx)) {
                        ScrollbarThumbGeometry.DragClaim.CLAIM -> {
                            wheelZoneDragCandidate = false
                            wheelZoneDragging = true
                            wheelZoneAccum = 0f
                            wheelZoneNotchFired = false
                            val cancel = MotionEvent.obtain(event)
                            cancel.action = MotionEvent.ACTION_CANCEL
                            gestureDetector.onTouchEvent(cancel)
                            cancel.recycle()
                            wheelZoneLastDragY = event.y
                            return true
                        }

                        ScrollbarThumbGeometry.DragClaim.PASS -> {
                            wheelZoneDragCandidate = false
                        }

                        ScrollbarThumbGeometry.DragClaim.UNDECIDED -> {}
                    }
                }
                return false
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                wheelZoneDragCandidate = false
                if (wheelZoneDragging) {
                    wheelZoneDragging = false
                    if (!wheelZoneNotchFired) {
                        val totalDy = event.y - wheelZoneDownY
                        val rawNotches = if (totalDy < 0) {
                            1
                        } else if (totalDy > 0) {
                            -1
                        } else {
                            0
                        }
                        scrollByNotches(rawNotches, event.x, event.y)
                    }
                    wheelZoneAccum = 0f
                    return true
                }
                return false
            }
        }
        return false
    }

    /**
     * Maximum scrollY in pixels — backed by the Termux transcript (SSH path)
     * or the custom TerminalBuffer scrollback (standalone path).
     */

    /** Test seam: a fixed scrollback height in pixels instead of reading the emulator's transcript. */
    internal var maxScrollPxOverride: Int? = null

    private fun maxScrollYPx(): Int {
        maxScrollPxOverride?.let { return it }
        if (cellHeight <= 0f) return 0
        val rows = termuxBridge?.getScreen()?.activeTranscriptRows
            ?: terminalBuffer?.getScrollbackSize()
            ?: 0
        return (rows * cellHeight).toInt()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // ViewPager2 detaches off-screen pages (onDetachedFromWindow clears
        // currentBridgeListener). Re-register the listener and restart cursor
        // blink when the view is re-attached so the tab is live again.
        val bridge = termuxBridge
        if (bridge != null && currentBridgeListener == null) {
            attachTerminalEmulator(bridge)
            Logger.d("TerminalView", "Re-attached bridge listener on window attach")
        }
        // Ensure this view has focus so key events and the soft keyboard work
        // without requiring the user to tap the terminal first.
        requestFocus()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        // Clean up old terminal emulator listener
        terminalListener?.let { listener ->
            terminalEmulator?.removeListener(listener)
        }
        terminalListener = null

        // Clean up Termux bridge listener
        currentBridgeListener?.let { listener ->
            termuxBridge?.removeListener(listener)
            Logger.d("TerminalView", "Removed bridge listener on detach")
        }
        currentBridgeListener = null
        stopCursorBlink()
        pendingResize?.let { resizeHandler.removeCallbacks(it) }
        pendingResize = null
        // A ViewPager2 page can be detached and recycled while the long-press
        // selection arm is still queued; letting it fire would arm selection on
        // a view that is no longer showing this tab.
        selectionArmRunnable?.let { removeCallbacks(it) }
        selectionArmRunnable = null
        mainHandler.removeCallbacksAndMessages(null)
        // Stop any fling in flight so computeScroll() cannot keep driving
        // scrollYf after detach.
        scroller.forceFinished(true)
        // Emit anything the IME was still composing before the connection is
        // dropped, then release the InputConnection so a recycled page cannot
        // flush it into the wrong tab.
        activeInputConnection?.flushComposing()
        activeInputConnection = null
        // Drop the scrollbar drag state so a ViewPager2 page detach can never
        // leave a stale claimed pointer.
        thumbDragging = false
        thumbDragCandidate = false
        // Same reasoning, mirrored for the left-edge wheel zone.
        wheelZoneDragging = false
        wheelZoneDragCandidate = false
        wheelZoneAccum = 0f
        wheelZoneNotchFired = false
    }

    // ── Cursor blink helpers ─────────────────────────────────────────────────

    private fun startCursorBlink() {
        cursorBlinkHandler.removeCallbacks(cursorBlinkRunnable)
        cursorBlinkPhase = true
        cursorBlinkHandler.postDelayed(cursorBlinkRunnable, CURSOR_BLINK_INTERVAL_MS)
    }

    private fun stopCursorBlink() {
        cursorBlinkHandler.removeCallbacks(cursorBlinkRunnable)
        // leave cursor visible when blink stops
        cursorBlinkPhase = true
    }

    companion object {
        // Long enough for a tap to be confirmed after the double-tap window, short enough that a
        // scroll or long press that never became a tap cannot swallow a later real tap
        private const val FOCUS_SWITCH_TAP_WINDOW_MS = 700L

        /** Pointer travel per pixel of finger travel in trackpad mode. */
        private const val TRACKPAD_GAIN = 1.5f

        /** A second touch-down within this window of a tap becomes a held-button drag. */
        private const val TAP_DRAG_WINDOW_MS = 300L

        // Vertical-line glyphs that draw a pane border in vim, neovim, tmux, herdr and similar programs.
        private const val PANE_BORDER_CHARS = "|\u00a6\u2502\u2503\u2506\u2507\u250a\u250b\u254e\u254f\u2551\u258f\u2595\u258e\u258c\u2590"

        /**
         * Pane borders: columns holding a vertical-line glyph on an unbroken run of rows at least a sixth of the screen
         * tall (and at least three). A run, not every row, because a program may draw a border only beside part of the
         * screen (herdr's agents list) while the pane edge is the same column all the way down.
         */
        internal fun paneSeparatorColumns(rowTexts: List<String>): List<Int> {
            val minRun = maxOf(3, rowTexts.size / 6)
            if (rowTexts.size < minRun) return emptyList()
            val run = HashMap<Int, Int>()
            val best = HashMap<Int, Int>()
            for (text in rowTexts) {
                val hit = HashSet<Int>()
                text.forEachIndexed { col, ch -> if (ch in PANE_BORDER_CHARS) hit += col }
                for (col in run.keys.toList()) if (col !in hit) run[col] = 0
                for (col in hit) {
                    val n = (run[col] ?: 0) + 1
                    run[col] = n
                    if (n > (best[col] ?: 0)) best[col] = n
                }
            }
            return best.filterValues { it >= minRun }.keys.sorted()
        }

        /** A token this long that runs to a pane edge was split by the wrap, not broken between words. */
        private const val HARD_SPLIT_TOKEN_MIN = 24
        private const val TOKEN_MIN_DISTINCT = 4

        /** Milliseconds between scroll steps while a selection handle is held at an edge. */
        private const val SELECTION_SCROLL_TICK_MS = 50L

        /** Most rows scrolled in one step, reached with the finger at (or past) the very edge. */
        private const val SELECTION_SCROLL_MAX_ROWS = 3

        /**
         * Rows to scroll for a finger at [touchY], positive toward older content and negative toward newer, or 0 outside
         * the two edge zones (a row and a half tall, at the top and bottom of the [gridHeight] tall grid that starts at
         * [gridTop]). The closer to the edge, or past it, the faster, up to [SELECTION_SCROLL_MAX_ROWS].
         */
        internal fun selectionScrollStep(touchY: Float, gridTop: Float, gridHeight: Float, cellHeight: Float): Int {
            if (cellHeight <= 0f || gridHeight <= 0f) return 0
            val zone = cellHeight * 1.5f
            val intoTop = gridTop + zone - touchY
            val intoBottom = touchY - (gridTop + gridHeight - zone)
            fun rows(depth: Float) = (1 + (depth.coerceAtMost(zone) / zone * (SELECTION_SCROLL_MAX_ROWS - 1)).toInt())
            return when {
                intoTop > 0f -> rows(intoTop)
                intoBottom > 0f -> -rows(intoBottom)
                else -> 0
            }
        }

        /** The column ranges between pane borders (the whole width when there are none); a border column belongs to no pane. */
        internal fun paneRanges(separators: List<Int>, cols: Int): List<IntRange> {
            val out = ArrayList<IntRange>()
            var start = 0
            for (sep in separators) {
                if (sep - 1 >= start) out += start..(sep - 1)
                start = sep + 1
            }
            if (start <= cols - 1) out += start..(cols - 1)
            return out
        }

        /**
         * The columns row [row] contributes to a run-of-text selection from ([startRow], [startCol]) to ([endRow], [endCol]):
         * the usual first-row-from-the-start, last-row-to-the-end shape, but confined to the border-to-border pane
         * that holds the start. With no [separators] that pane is the whole width.
         */
        internal fun selectionSpan(
            row: Int,
            startRow: Int,
            startCol: Int,
            endRow: Int,
            endCol: Int,
            cols: Int,
            separators: List<Int>
        ): IntRange? {
            val paneLeft = (separators.lastOrNull { it < startCol }?.plus(1)) ?: 0
            val paneRight = (separators.firstOrNull { it > startCol }?.minus(1)) ?: (cols - 1)
            val from = if (row == startRow) maxOf(startCol, paneLeft) else paneLeft
            val to = if (row == endRow) minOf(endCol, paneRight) else paneRight
            return if (from <= to) from..to else null
        }

        /** The inclusive column span of a rectangular selection, whichever handle is further left. */
        internal fun blockColumns(anchorCol: Int, focusCol: Int): Pair<Int, Int> = minOf(anchorCol, focusCol) to maxOf(anchorCol, focusCol)

        // Raw URL in [text] whose range contains [offset], or null when none does
        internal fun urlCoveringOffset(text: String, offset: Int, pattern: Regex): String? = findUrlRanges(text, pattern).firstOrNull { offset in it }?.let { text.substring(it) }

        // Characters a bare URL body may not contain (same set the base pattern excludes)
        private fun isUrlStop(c: Char): Boolean = c.isWhitespace() || c in "<>\"')[]\\"

        private fun countOf(text: String, from: Int, toInclusive: Int, c: Char): Int {
            var n = 0
            for (i in from..toInclusive) if (text[i] == c) n++
            return n
        }

        // A quote closes a quoted URL when whatever follows could not continue the URL
        private fun closesQuotedUrl(text: String, next: Int): Boolean = next >= text.length || text[next].isWhitespace() || text[next] in ",;)]}>."

        // Extends a base match: a quoted URL runs to its closing quote (so inner ' and ) stay in),
        // and a ")" that closes a "(" inside the URL is kept (Wikipedia-style links).
        internal fun extendUrlRange(text: String, base: IntRange): IntRange {
            val start = base.first
            if (start > 0 && (text[start - 1] == '"' || text[start - 1] == '\'')) {
                val quote = text[start - 1]
                var j = start
                while (j < text.length && !text[j].isWhitespace()) {
                    if (text[j] == quote && closesQuotedUrl(text, j + 1)) {
                        if (j - 1 >= base.last) return start..(j - 1)
                        break
                    }
                    j++
                }
            }
            var end = base.last
            while (end + 1 < text.length && text[end + 1] == ')' &&
                countOf(text, start, end, '(') > countOf(text, start, end, ')')
            ) {
                end++
                while (end + 1 < text.length && !isUrlStop(text[end + 1])) end++
            }
            return start..end
        }

        // Every URL range in [text]: base pattern matches, extended, never overlapping
        internal fun findUrlRanges(text: String, pattern: Regex): List<IntRange> {
            val out = ArrayList<IntRange>()
            var nextFree = 0
            for (match in pattern.findAll(text)) {
                if (match.range.first < nextFree) continue
                val range = extendUrlRange(text, match.range)
                out.add(range)
                nextFree = range.last + 1
            }
            return out
        }

        // Strips sentence punctuation from the end; a ")" stays when it closes a "(" in the URL
        internal fun trimUrlTail(raw: String): String {
            var end = raw.length
            while (end > 0) {
                val c = raw[end - 1]
                if (c !in ".,;:!?)]'\"") break
                if (c == ')' && countOf(raw, 0, end - 1, '(') >= countOf(raw, 0, end - 1, ')')) break
                end--
            }
            return raw.substring(0, end)
        }

        private const val TP_MULTI_UNDECIDED = 0
        private const val TP_MULTI_SCROLL = 1

        /** xterm button code for the right button. */
        private const val TRACKPAD_RIGHT_BUTTON = 2

        /**
         * 1-based terminal cell for a pixel coordinate, clamped to the grid.
         * Mouse protocols address cells from 1, and a touch outside the grid
         * (padding, the scrollbar gutter) must still map to a valid cell.
         */
        internal fun mouseCell(pos: Float, origin: Float, cellSize: Float, cells: Int): Int {
            val size = if (cellSize > 0f) cellSize else 1f
            return (((pos - origin) / size).toInt() + 1).coerceIn(1, cells.coerceAtLeast(1))
        }

        private const val CURSOR_BLINK_INTERVAL_MS = 500L

        // Keyboard open/close animation fires two onSizeChanged events ~30 ms
        // apart. Debounce longer than the animation gap so only the settled
        // final size is forwarded to the SSH server via SIGWINCH.
        private const val RESIZE_DEBOUNCE_MS = 80L
    }
}

/**
 * Custom InputConnection for terminal input handling
 */
private class TerminalInputConnection(private val terminalView: TerminalView) : InputConnection {

    // Last provisional composing string. A terminal has no editable buffer and
    // cannot un-send bytes, so composing text must NOT be forwarded on every
    // setComposingText() update (CJK/pinyin, glide typing and predictive IMEs
    // call it repeatedly with the growing partial word — sending each update
    // duplicated every character). We hold the composition here and emit it only
    // when the IME finalises it: commitText() replaces the composition with its
    // own text, finishComposingText() accepts the composition as-is.
    private var composingText: String = ""

    // See [armDeleteSuppressionWindow] / [deleteBefore]. Non-zero
    // while a stray post-submit deleteSurroundingText() is still eligible to
    // be swallowed; SystemClock.uptimeMillis() timestamp, or 0L when idle.
    private var suppressNextDeleteUntilMs: Long = 0L

    override fun getHandler(): android.os.Handler? = null

    override fun getTextBeforeCursor(n: Int, flags: Int): CharSequence = ""

    override fun getTextAfterCursor(n: Int, flags: Int): CharSequence = ""

    override fun getSelectedText(flags: Int): CharSequence = ""

    override fun getCursorCapsMode(reqModes: Int): Int = 0

    override fun getExtractedText(request: ExtractedTextRequest?, flags: Int): ExtractedText? = null

    override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
        deleteBefore(beforeLength)
        return true
    }

    override fun deleteSurroundingTextInCodePoints(beforeLength: Int, afterLength: Int): Boolean {
        // Handle deletion in code points (for multi-byte characters)
        deleteBefore(beforeLength)
        return true
    }

    /**
     * Delete [beforeLength] characters ahead of the cursor. Characters still
     * held in the composition are dropped locally instead of being sent, and
     * the remaining count is bounded — an IME (or a malformed one) asking for
     * a huge deletion must not turn into an unbounded burst of DEL bytes on
     * the wire.
     */
    private fun deleteBefore(beforeLength: Int) {
        var remaining = beforeLength.coerceIn(0, MAX_DELETE_BEFORE)
        if (remaining == 0) return
        // Some Gboard builds occasionally fire one deleteSurroundingText()
        // immediately after a finalising event — finishComposingText()/an
        // Enter submit, or a plain commitText() (e.g. its space-triggered
        // word-commit) — apparently still believing the just-finalised text
        // sits in an editable buffer (we report an empty one). A real
        // backspace never arrives on this path — it comes through
        // sendKeyEvent() instead — so it is safe to swallow exactly one such
        // call, and only when there is no local composing text left to
        // legitimately trim.
        if (composingText.isEmpty() && isWithinDeleteSuppressionWindow()) {
            suppressNextDeleteUntilMs = 0L
            return
        }
        suppressNextDeleteUntilMs = 0L
        if (composingText.isNotEmpty()) {
            val trimmed = minOf(remaining, composingText.length)
            composingText = composingText.dropLast(trimmed)
            remaining -= trimmed
        }
        // DEL (0x7F), not BS — matches the KEYCODE_DEL path.
        repeat(remaining) { terminalView.sendText("\u007F") }
    }

    private fun isWithinDeleteSuppressionWindow(): Boolean = suppressNextDeleteUntilMs > 0L &&
        android.os.SystemClock.uptimeMillis() < suppressNextDeleteUntilMs

    /**
     * Arm the delete-suppression mitigation window right after text is
     * finalised — a composition accepted as-is (finishComposingText / Enter
     * submit) or a plain commitText() (e.g. Gboard's space-triggered word
     * commit) — see [deleteBefore]. Any subsequent real input event (a key
     * event, or the start of a fresh commit/compose) clears the window again
     * before re-arming its own, so the suppression can only ever consume the
     * one stray delete immediately following the event that armed it, never
     * a legitimate one that happens to follow something else.
     */
    private fun armDeleteSuppressionWindow() {
        suppressNextDeleteUntilMs = android.os.SystemClock.uptimeMillis() + DELETE_SUPPRESS_WINDOW_MS
    }

    override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
        // Track the provisional text only; do not forward it (see composingText).
        composingText = text?.toString() ?: ""
        suppressNextDeleteUntilMs = 0L
        return true
    }

    override fun setComposingRegion(start: Int, end: Int): Boolean = false

    override fun finishComposingText(): Boolean {
        // The IME accepted the composition as final (no commitText). Emit it
        // now, converting newline to CR for shell submit, then clear.
        flushComposing()
        armDeleteSuppressionWindow()
        return true
    }

    override fun setSelection(start: Int, end: Int): Boolean = false

    override fun performEditorAction(editorAction: Int): Boolean {
        // Issue #49: terminals always interpret the IME's ENTER button as a
        // line submit, regardless of which action the IME chose to bind to
        // it (DONE, GO, SEND, NEXT, UNSPECIFIED, NONE — Gboard sends
        // UNSPECIFIED with TYPE_NULL fields, which our previous switch
        // ignored, swallowing every ENTER press).
        // This bypasses the composition, so emit any pending composing text
        // before the submit rather than after it.
        flushComposing()
        armDeleteSuppressionWindow()
        terminalView.sendText("\r")
        return true
    }

    override fun performContextMenuAction(id: Int): Boolean = false

    override fun beginBatchEdit(): Boolean = false

    override fun endBatchEdit(): Boolean = false

    override fun sendKeyEvent(event: KeyEvent): Boolean {
        // Key events are written straight to the terminal by onKeyDown, which
        // would otherwise race ahead of an unfinished composition.
        flushComposing()
        // A real key event means item 42's suppression window no longer
        // applies — whatever follows now is a fresh input, not the stray
        // post-submit delete it exists to catch.
        suppressNextDeleteUntilMs = 0L
        terminalView.dispatchKeyEvent(event)
        return true
    }

    override fun clearMetaKeyStates(states: Int): Boolean = false

    override fun reportFullscreenMode(enabled: Boolean): Boolean = false

    override fun performPrivateCommand(action: String?, data: Bundle?): Boolean = false

    override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
        // A commit replaces any active composition with this text, so the tracked
        // provisional string is superseded and must not be re-emitted on a later
        // finishComposingText().
        composingText = ""
        // Invalidate whatever suppression window an earlier event armed — this
        // commit is the real, current input. A fresh window is armed below, at
        // the end of the plain-send path, since THIS commit can trigger the
        // same stray post-finalize deleteSurroundingText() item 42 already
        // mitigates after finishComposingText()/performEditorAction().
        suppressNextDeleteUntilMs = 0L
        text?.let {
            val raw = it.toString()
            // Multiline commits with other text — e.g. an IME (Gboard, etc.) delivering a
            // clipboard paste through commitText() — go through the paste path, which never
            // presses Enter (see PastePayload). A commit of only line breaks is the Enter key
            // itself and falls through to be sent as CR below.
            if ((raw.contains('\n') || raw.contains('\r')) && raw.any { c -> c != '\n' && c != '\r' }) {
                terminalView.consumePendingPrefix()
                terminalView.pasteText(raw)
                return true
            }
            // Convert newline to carriage return for SSH compatibility
            val converted = raw.replace("\n", "\r")
            // Fire any armed PREFIX latch before this text arrives at the terminal.
            // This makes the PRE bar key work for soft-keyboard and hardware-key
            // input, not just for custom-bar taps.
            terminalView.consumePendingPrefix()
            // If the bar has CTL/ALT pending and we got a single character,
            // apply the modifier so chords like CTL+c work via IME (Issue #37).
            if (converted.length == 1 &&
                (terminalView.isPendingCtrl() || terminalView.isPendingAlt()) &&
                terminalView.sendCharWithPendingModifier(converted[0])
            ) {
                return true
            }
            terminalView.sendText(converted)
            // Item 42 (broadened): Gboard's word-boundary autocorrect finalizes
            // a word via commitText() at a space press (e.g. commitText("do ", 2)
            // or separate "do"/" " commits) — the same fake-empty-buffer desync
            // that produces a stray post-Enter deleteSurroundingText() can fire
            // right after this kind of commit too, deleting the character this
            // commitText() just sent (observed on-device: the space between
            // "do" and "this" eaten, producing "dothis"). Arm the same one-shot
            // suppression window here so that stray delete is swallowed instead
            // of removing a just-committed character.
            armDeleteSuppressionWindow()
        }
        return true
    }

    override fun commitCompletion(text: CompletionInfo?): Boolean = false

    override fun commitCorrection(correctionInfo: CorrectionInfo?): Boolean = false

    override fun requestCursorUpdates(cursorUpdateMode: Int): Boolean = false

    /**
     * Send any non-empty composing text through the normal terminal write
     * path and clear it. Called before the connection is torn down and
     * before any write that bypasses the InputConnection (bar/hardware-key
     * escape sequences) so composing text is never silently dropped.
     */
    fun flushComposing() {
        if (composingText.isNotEmpty()) {
            terminalView.sendText(composingText.replace("\n", "\r"))
            composingText = ""
        }
    }

    /**
     * Move any pending composing text onto a replacement connection created
     * by a fresh onCreateInputConnection() call, so a focus/config-triggered
     * recreate does not lose it.
     */
    fun transferComposingTo(replacement: TerminalInputConnection) {
        if (composingText.isNotEmpty()) {
            replacement.composingText = composingText
            composingText = ""
        }
    }

    private companion object {
        // Upper bound on a single IME deletion request. Nothing legitimate
        // deletes more than a line's worth of characters in one call.
        const val MAX_DELETE_BEFORE = 1024

        // How long after a composition finalises a stray
        // deleteSurroundingText() is still eligible to be swallowed. Wide
        // enough to cover one IME dispatch round-trip, narrow enough that it
        // never spans into the next unrelated keystroke.
        const val DELETE_SUPPRESS_WINDOW_MS = 120L
    }

    override fun closeConnection() {
        // Composing text has no editable buffer to survive teardown in —
        // flush it now rather than silently discarding it.
        flushComposing()
    }

    override fun commitContent(inputContentInfo: android.view.inputmethod.InputContentInfo, flags: Int, opts: android.os.Bundle?): Boolean {
        // Terminal doesn't support rich content input
        return false
    }
}
