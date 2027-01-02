package io.github.tabssh.ui.adapters

import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.recyclerview.widget.RecyclerView
import io.github.tabssh.hypervisor.console.rfb.RfbClient
import io.github.tabssh.hypervisor.console.rfb.RfbConstants
import io.github.tabssh.hypervisor.console.rfb.RfbListener
import io.github.tabssh.hypervisor.spice.SpiceClient
import io.github.tabssh.hypervisor.spice.SpiceConstants
import io.github.tabssh.hypervisor.spice.SpiceListener
import io.github.tabssh.hypervisor.vnc.console.VncConsoleChannel
import io.github.tabssh.terminal.TermuxBridge
import io.github.tabssh.themes.definitions.Theme
import io.github.tabssh.ui.tabs.ConsoleDisplayMode
import io.github.tabssh.ui.tabs.ConsoleTab
import io.github.tabssh.ui.tabs.PaneWindow
import io.github.tabssh.ui.tabs.PanesTab
import io.github.tabssh.ui.tabs.Tab
import io.github.tabssh.ui.tabs.VncTab
import io.github.tabssh.ui.views.PanesGridView
import io.github.tabssh.ui.views.SpiceView
import io.github.tabssh.ui.views.TerminalView
import io.github.tabssh.ui.views.VncView
import io.github.tabssh.utils.logging.Logger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * ViewPager2 adapter for swipeable tabs. Each page is an SSH terminal
 * ([TerminalViewHolder]), a VNC framebuffer ([VncViewHolder]), or a
 * hypervisor console ([ConsoleViewHolder]), per the VNC-tab-swipe
 * integration.
 * [getItemViewType] picks the holder type; all three share the same
 * [ViewPager2] and swipe gate.
 */
class TerminalPagerAdapter(
    private val tabs: List<Tab>,
    private val fontSize: Int = 14,
    private val fontValue: String = "monospace",
    private val onUrlDetected: ((String) -> Unit)? = null,
    private var currentTheme: Theme? = null,
    /**
     * Invoked when the user enters selection mode on a per-page
     * TerminalView (e.g. via "Select Text…" in the clipboard menu + drag).
     * Receives the TerminalView so the host activity can start the floating
     * Copy ActionMode against the right view.
     */
    private val onSelectionStarted: ((TerminalView) -> Unit)? = null,
    /**
     * Invoked when selection is cleared from a path other than the
     * ActionMode's own Cancel button (e.g. tap-outside-to-dismiss). Lets
     * the host activity finish the floating ActionMode it started, so
     * swipe-suspend doesn't get stuck. See TerminalView.onSelectionEnded.
     */
    private val onSelectionEnded: (() -> Unit)? = null,
    private val onContextMenuRequested: ((Float, Float) -> Unit)? = null,
    /**
     * Invoked when the user taps Reconnect on a Panes tile whose session
     * ended. Receives the tab and the window's grid index; the host
     * activity owns the actual re-dial (see `PanesViewHolder`).
     */
    private val onPaneReconnect: ((PanesTab, Int) -> Unit)? = null,
    private var reverseScrollDirection: Boolean = false,
    private var wheelLinesPerNotch: Int = 3,
    private var lineSpacingPercent: Int = 120,
    /**
     * Resolves a [io.github.tabssh.storage.database.entities.ConnectionProfile.theme]
     * value to a [Theme], for applying a per-connection theme override on top
     * of the global [currentTheme]. Null (unresolvable id, or no resolver
     * supplied) falls back to the global theme.
     */
    private val themeResolver: ((String) -> Theme?)? = null
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    companion object {
        private const val VIEW_TYPE_SSH = 0
        private const val VIEW_TYPE_VNC = 1
        private const val VIEW_TYPE_CONSOLE = 2
        private const val VIEW_TYPE_PANES = 3
    }

    // Track bound view holders (all kinds) for theme/pref updates and lookup.
    private val boundViewHolders = mutableSetOf<RecyclerView.ViewHolder>()

    private fun boundTerminalHolders(): List<TerminalViewHolder> = boundViewHolders.filterIsInstance<TerminalViewHolder>()

    private fun boundConsoleHolders(): List<ConsoleViewHolder> = boundViewHolders.filterIsInstance<ConsoleViewHolder>()

    /**
     * Update theme for all bound terminal views — SSH pages and console
     * pages currently in text mode. VNC pages have no text theme to apply.
     */
    fun setTheme(theme: Theme) {
        currentTheme = theme
        boundTerminalHolders().forEach { holder ->
            holder.terminalView.applyTheme(theme)
        }
        boundConsoleHolders().forEach { holder -> holder.applyTheme(theme) }
    }

    /**
     * Update scroll direction on all bound terminal views.
     * Called from applyTerminalUiPrefs() when the user changes the preference.
     */
    fun setReverseScrollDirection(reversed: Boolean) {
        reverseScrollDirection = reversed
        // Snapshot to avoid ConcurrentModificationException if a layout pass
        // triggered by the update causes RecyclerView to recycle a view.
        boundTerminalHolders().forEach { it.terminalView.reverseScrollDirection = reversed }
        boundConsoleHolders().forEach { it.terminalView.reverseScrollDirection = reversed }
    }

    /**
     * Update the left-edge wheel zone's lines-per-notch on all bound
     * terminal views. Called from applyTerminalUiPrefs() when the user
     * changes the preference.
     */
    fun setWheelLinesPerNotch(lines: Int) {
        wheelLinesPerNotch = lines
        boundTerminalHolders().forEach { it.terminalView.wheelLinesPerNotch = lines }
        boundConsoleHolders().forEach { it.terminalView.wheelLinesPerNotch = lines }
    }

    /**
     * Update line spacing on all bound terminal views.
     * Called from applyTerminalUiPrefs() when the user changes the preference.
     */
    fun setLineSpacingPercent(percent: Int) {
        lineSpacingPercent = percent
        boundTerminalHolders().forEach { it.terminalView.setLineSpacingPercent(percent) }
        boundConsoleHolders().forEach { it.terminalView.setLineSpacingPercent(percent) }
    }

    /**
     * Get terminal view at position (for theme application). Returns null
     * for a VNC page or a console page currently in graphical mode.
     */
    fun getTerminalViewAt(position: Int): TerminalView? {
        boundTerminalHolders().find { it.bindingAdapterPosition == position }?.let { return it.terminalView }
        return boundConsoleHolders().find { it.bindingAdapterPosition == position && !it.isGraphicalMode }
            ?.terminalView
    }

    /**
     * Get the VNC view at position (for zoom/reconnect controls). Returns
     * null for an SSH page or a console page currently in text or SPICE mode.
     */
    fun getVncViewAt(position: Int): VncView? {
        boundViewHolders.filterIsInstance<VncViewHolder>()
            .find { it.bindingAdapterPosition == position }?.let { return it.vncView }
        return boundConsoleHolders().find { it.bindingAdapterPosition == position && it.isRfbMode }
            ?.vncView
    }

    override fun getItemViewType(position: Int): Int = when (tabs[position]) {
        is Tab.Ssh -> VIEW_TYPE_SSH
        is Tab.Vnc -> VIEW_TYPE_VNC
        is Tab.Console -> VIEW_TYPE_CONSOLE
        is Tab.Panes -> VIEW_TYPE_PANES
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder = when (viewType) {
        VIEW_TYPE_PANES -> {
            val gridView = PanesGridView(parent.context)
            gridView.layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            PanesViewHolder(
                gridView,
                fontSize,
                fontValue,
                reverseScrollDirection,
                wheelLinesPerNotch,
                lineSpacingPercent,
                onContextMenuRequested,
                onPaneReconnect,
                themeResolver,
                onSelectionStarted,
                onSelectionEnded
            )
        }

        VIEW_TYPE_VNC -> {
            val vncView = VncView(parent.context)
            vncView.layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            VncViewHolder(vncView, onContextMenuRequested)
        }

        VIEW_TYPE_CONSOLE -> {
            val terminalView = TerminalView(parent.context)
            terminalView.layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            terminalView.reverseScrollDirection = reverseScrollDirection
            terminalView.wheelLinesPerNotch = wheelLinesPerNotch
            terminalView.setLineSpacingPercent(lineSpacingPercent)
            // The console's text side selects like any terminal, so it raises the same Copy bar
            onSelectionStarted?.let { cb -> terminalView.onSelectionStarted = { cb(terminalView) } }
            onSelectionEnded?.let { cb -> terminalView.onSelectionEnded = cb }
            val vncView = VncView(parent.context)
            vncView.layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            val spiceView = SpiceView(parent.context)
            spiceView.layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            spiceView.visibility = View.GONE
            val container = FrameLayout(parent.context)
            container.layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            container.addView(terminalView)
            container.addView(vncView)
            container.addView(spiceView)
            ConsoleViewHolder(
                container,
                terminalView,
                vncView,
                spiceView,
                fontSize,
                fontValue,
                onContextMenuRequested
            )
        }

        else -> {
            val terminalView = TerminalView(parent.context)
            terminalView.layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            terminalView.reverseScrollDirection = reverseScrollDirection
            terminalView.wheelLinesPerNotch = wheelLinesPerNotch
            terminalView.setLineSpacingPercent(lineSpacingPercent)
            TerminalViewHolder(
                terminalView,
                fontSize,
                fontValue,
                onUrlDetected,
                onSelectionStarted,
                onSelectionEnded,
                onContextMenuRequested
            )
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        if (position >= tabs.size) return
        when (val tab = tabs[position]) {
            is Tab.Ssh -> {
                if (holder !is TerminalViewHolder) return
                holder.bind(tab.sshTab)
                val theme = themeResolver?.invoke(tab.sshTab.profile.theme) ?: currentTheme
                theme?.let { holder.terminalView.applyTheme(it) }
            }

            is Tab.Vnc -> {
                if (holder !is VncViewHolder) return
                holder.bind(tab.vncTab)
            }

            is Tab.Console -> {
                if (holder !is ConsoleViewHolder) return
                holder.bind(tab.consoleTab)
                currentTheme?.let { theme -> holder.applyTheme(theme) }
            }

            is Tab.Panes -> {
                if (holder !is PanesViewHolder) return
                holder.bind(tab.panesTab)
                currentTheme?.let { theme -> holder.applyTheme(theme) }
            }
        }
        boundViewHolders.add(holder)
    }

    override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
        super.onViewRecycled(holder)
        if (holder is VncViewHolder) holder.unbind()
        if (holder is ConsoleViewHolder) holder.unbind()
        if (holder is PanesViewHolder) holder.unbind()
        boundViewHolders.remove(holder)
    }

    override fun getItemCount(): Int = tabs.size

    /**
     * ViewHolder for terminal view in ViewPager2
     */
    class TerminalViewHolder(
        val terminalView: TerminalView,
        private val fontSize: Int,
        private val fontValue: String,
        private val onUrlDetected: ((String) -> Unit)?,
        private val onSelectionStarted: ((TerminalView) -> Unit)? = null,
        private val onSelectionEnded: (() -> Unit)? = null,
        private val onContextMenuRequested: ((Float, Float) -> Unit)? = null
    ) : RecyclerView.ViewHolder(terminalView) {

        fun bind(tab: io.github.tabssh.ui.tabs.SSHTab) {
            // Attach terminal emulator to this view
            terminalView.attachTerminalEmulator(tab.termuxBridge)

            // Apply font
            terminalView.setFont(fontValue)

            // Apply font size — a per-connection override wins over the
            // global preference.
            terminalView.setFontSize(tab.profile.fontSizeOverride ?: fontSize)

            // Set up URL detection callback
            if (onUrlDetected != null) {
                terminalView.onUrlDetected = onUrlDetected
            }

            // Long-press: show the terminal bottom-sheet menu so the user can
            // access new tab, tab list, session controls, and settings. x/y are
            // passed by TerminalView but not needed since the sheet is full-width.
            terminalView.onContextMenuRequested = onContextMenuRequested

            // Selection-mode entered ("Select Text…" in the clipboard menu + drag, or double-tap)
            // → activity starts the floating Copy ActionMode against THIS view.
            onSelectionStarted?.let { cb ->
                terminalView.onSelectionStarted = { cb(terminalView) }
            }
            onSelectionEnded?.let { cb ->
                terminalView.onSelectionEnded = cb
            }

            // Theme (global, or this profile's override) is applied by the
            // caller right after bind() returns — see onBindViewHolder.

            Logger.d("TerminalPagerAdapter", "Bound terminal for tab: ${tab.profile.getDisplayName()}")
        }
    }

    /**
     * ViewHolder for a VNC framebuffer page in ViewPager2. Wires [VncView]'s
     * input/render callbacks to the tab's [VncTab.rfbClient] through the same
     * [VncConsoleChannel] wrapper `VMConsoleActivity` uses, so pointer/key
     * behavior stays identical between the standalone viewer and the
     * swipeable tab. `rfbClient` is null until an entry-point activity
     * (VncHostsActivity, etc.) has connected the socket and constructed the
     * client — until then the page renders blank with no input wired, and
     * re-binds cleanly once a client is attached.
     */
    class VncViewHolder(
        val vncView: VncView,
        private val onContextMenuRequested: ((Float, Float) -> Unit)? = null
    ) : RecyclerView.ViewHolder(vncView) {

        private var channel: VncConsoleChannel? = null

        // Tracked so unbind() can detach this now-recycled ViewHolder's
        // listener from the client, which outlives the ViewHolder (it lives
        // on VncTab). Without this, a recycled page's stale VncView keeps
        // receiving RfbListener callbacks after it's no longer showing this
        // tab — corrupting whatever page the RecyclerView recycles it into.
        private var boundClient: RfbClient? = null
        private var boundListener: RfbListener? = null

        fun bind(vncTab: VncTab) {
            unwireCallbacks()
            val rfbClient = vncTab.rfbClient
            if (rfbClient == null) {
                Logger.d("TerminalPagerAdapter", "Bound VNC tab with no live session yet: ${vncTab.getDisplayTitle()}")
                return
            }
            val ch = VncConsoleChannel(rfbClient)
            channel = ch
            boundClient = rfbClient
            // Wrapped so the view's size is sent once the server says it accepts resizes
            val listener = ch.wrapListener(vncView.asRfbListener())
            boundListener = listener
            rfbClient.listener = listener
            vncView.onPointerEvent = { x, y, mask -> ch.sendPointerEvent(x, y, mask) }
            // Forward down AND up states raw — collapsing to sendKey() on down
            // turned every modifier press into an immediate press+release, so
            // Ctrl/Alt/Shift chords (hardware keyboards and the console keybar's
            // modifier bracketing via VncView.sendKey) never arrived held-down.
            vncView.onKeyEvent = { keysym, down -> ch.sendRawKeyEvent(keysym, down) }
            vncView.onTextInput = { text -> ch.sendText(text) }
            vncView.onPasteText = ch::pasteText
            vncView.onBackspace = { ch.sendKey(RfbConstants.KEY_BACK_SPACE) }
            vncView.onViewSizeReady = { w, h -> ch.resizeToPixels(w, h) }
            vncView.onContextMenuRequested = onContextMenuRequested
            // VNC-tab-swipe integration step 6c — entry-point activities
            // (VncHostsActivity, etc.) only open the socket and construct the
            // RfbClient; they never call start() themselves. Driving the
            // handshake is this ViewHolder's job, deferred until the page
            // actually renders. On a rebind (page recycled while swiping away,
            // then swiped back to) the client is already running and
            // onConnected will not refire — RfbClient.start() is idempotent
            // (a no-op past the first call), so replay the retained
            // framebuffer state manually first, same pattern
            // VMConsoleActivity uses for background reattach.
            if (rfbClient.framebufferWidth > 0 && rfbClient.framebufferHeight > 0) {
                listener.onConnected(
                    rfbClient.framebufferWidth,
                    rfbClient.framebufferHeight,
                    rfbClient.serverDesktopName,
                    rfbClient.framebufferPixels
                )
            }
            rfbClient.start()
            Logger.d("TerminalPagerAdapter", "Bound VNC tab: ${vncTab.getDisplayTitle()}")
        }

        /** Called from [onViewRecycled] — drop the channel and callbacks so a recycled page can't drive a stale client. */
        fun unbind() {
            // Detach this ViewHolder's listener from the client it was bound
            // to — the client outlives the ViewHolder (it lives on VncTab),
            // so leaving the listener wired would let a recycled page keep
            // painting into whatever this ViewHolder gets reused for next.
            // asRfbListener() returns a fresh object per call, so compare
            // against the exact instance bind() assigned, not a new one.
            if (boundClient?.listener === boundListener) {
                boundClient?.listener = null
            }
            boundClient = null
            boundListener = null
            unwireCallbacks()
        }

        private fun unwireCallbacks() {
            // close() stops the channel's dedicated writer thread — nulling
            // without close leaks the thread (same fix as
            // ConsoleViewHolder.unwireVnc). The RfbClient itself lives on
            // VncTab and is not torn down here.
            channel?.close()
            channel = null
            vncView.onPointerEvent = null
            vncView.onKeyEvent = null
            vncView.onTextInput = null
            vncView.onPasteText = null
            vncView.onBackspace = null
            vncView.onViewSizeReady = null
            vncView.onContextMenuRequested = null
        }
    }

    /**
     * ViewHolder for a hypervisor-console page in ViewPager2 (VNC-tab-swipe
     * integration step 6c). A console session resolves to either text mode
     * ([TerminalView], [ConsoleTab.termuxBridge]-driven, same wiring as
     * [TerminalViewHolder]) or graphical mode ([VncView],
     * [ConsoleTab.rfbClient]-driven through [VncConsoleChannel], same wiring
     * as [VncViewHolder]) — [container] holds both views and toggles their
     * visibility as [ConsoleTab.isGraphicalMode] flips. That flip is
     * one-way (see [ConsoleTab]), so once graphical mode is bound this
     * holder never falls back to text mode for the same tab. Until entry
     * points are consolidated onto this tab system,
     * `termuxBridge`/`rfbClient` are null for most tabs — the relevant page
     * then renders blank with no input wired, same discipline
     * [VncViewHolder] already uses for un-consolidated VNC tabs.
     */
    class ConsoleViewHolder(
        private val container: FrameLayout,
        val terminalView: TerminalView,
        val vncView: VncView,
        val spiceView: SpiceView,
        private val fontSize: Int,
        private val fontValue: String,
        private val onContextMenuRequested: ((Float, Float) -> Unit)? = null
    ) : RecyclerView.ViewHolder(container) {

        private var channel: VncConsoleChannel? = null
        private var boundClient: RfbClient? = null
        private var boundListener: RfbListener? = null
        private var boundSpiceClient: SpiceClient? = null
        private var boundSpiceListener: SpiceListener? = null
        private var modeJob: Job? = null
        private var currentTheme: Theme? = null

        // var, not val: unbind() cancels and replaces it so bind() (which
        // calls unbind() first) always has a live scope to launch modeJob on.
        private var holderScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

        // A paste's characters must land in order with nothing else
        // interleaved into the same PS/2 stream — mirrors
        // VncConsoleChannel's single-thread writeExecutor guarantee, since
        // Dispatchers.IO itself is a multi-threaded pool and would let two
        // overlapping pastes (or a paste racing an IME commit) interleave.
        // var, not val: rebuilt alongside holderScope in unbind() so a
        // recycled page can't inherit a stale dispatcher.
        private var spicePasteDispatcher = Dispatchers.IO.limitedParallelism(1)

        private companion object {
            // Gap between characters of a multi-character SPICE paste — see
            // sendSpiceText(). Mirrors VncConsoleChannel.PASTE_CHAR_DELAY_MS.
            private const val SPICE_PASTE_CHAR_DELAY_MS = 5L
        }

        /** True once this page is showing a graphical (RFB or SPICE) side. */
        var isGraphicalMode: Boolean = false
            private set

        /** True only when the graphical side is RFB-driven — gates [getVncViewAt]. */
        var isRfbMode: Boolean = false
            private set

        fun bind(consoleTab: ConsoleTab) {
            unbind()
            modeJob = holderScope.launch {
                // Combine with graphicalAttachSeq so a re-markGraphical with a
                // NEW client while already in RFB mode (reconnect) still
                // re-emits and rewires — displayMode alone dedupes equal values.
                combine(consoleTab.displayMode, consoleTab.graphicalAttachSeq) { mode, _ -> mode }
                    .collect { mode ->
                        when (mode) {
                            ConsoleDisplayMode.TEXT -> bindText(consoleTab)
                            ConsoleDisplayMode.RFB -> bindGraphical(consoleTab)
                            ConsoleDisplayMode.SPICE -> bindSpice(consoleTab)
                        }
                    }
            }
        }

        fun applyTheme(theme: Theme) {
            currentTheme = theme
            if (!isGraphicalMode) terminalView.applyTheme(theme)
        }

        private fun bindText(consoleTab: ConsoleTab) {
            isGraphicalMode = false
            isRfbMode = false
            terminalView.visibility = View.VISIBLE
            vncView.visibility = View.GONE
            spiceView.visibility = View.GONE
            unwireVnc()
            unwireSpice()
            val bridge = consoleTab.termuxBridge
            if (bridge == null) {
                Logger.d(
                    "TerminalPagerAdapter",
                    "Bound console tab with no live text session yet: ${consoleTab.getDisplayTitle()}"
                )
                return
            }
            terminalView.attachTerminalEmulator(bridge)
            terminalView.setFont(fontValue)
            terminalView.setFontSize(fontSize)
            terminalView.onContextMenuRequested = onContextMenuRequested
            currentTheme?.let { theme -> terminalView.applyTheme(theme) }
            Logger.d("TerminalPagerAdapter", "Bound console tab (text mode): ${consoleTab.getDisplayTitle()}")
        }

        private fun bindGraphical(consoleTab: ConsoleTab) {
            isGraphicalMode = true
            isRfbMode = true
            terminalView.visibility = View.GONE
            vncView.visibility = View.VISIBLE
            spiceView.visibility = View.GONE
            unwireVnc()
            unwireSpice()
            val rfbClient = consoleTab.rfbClient
            if (rfbClient == null) {
                Logger.d(
                    "TerminalPagerAdapter",
                    "Bound console tab with no live graphical session yet: ${consoleTab.getDisplayTitle()}"
                )
                return
            }
            val ch = VncConsoleChannel(rfbClient)
            channel = ch
            boundClient = rfbClient
            // Wrapped so the view's size is sent once the server says it accepts resizes
            val listener = ch.wrapListener(vncView.asRfbListener())
            boundListener = listener
            rfbClient.listener = listener
            vncView.onPointerEvent = { x, y, mask -> ch.sendPointerEvent(x, y, mask) }
            // Forward down AND up states raw — collapsing to sendKey() on down
            // turned every modifier press into an immediate press+release, so
            // Ctrl/Alt/Shift chords (hardware keyboards and the console keybar's
            // modifier bracketing via VncView.sendKey) never arrived held-down.
            vncView.onKeyEvent = { keysym, down -> ch.sendRawKeyEvent(keysym, down) }
            vncView.onTextInput = { text -> ch.sendText(text) }
            vncView.onPasteText = ch::pasteText
            vncView.onBackspace = { ch.sendKey(RfbConstants.KEY_BACK_SPACE) }
            vncView.onViewSizeReady = { w, h -> ch.resizeToPixels(w, h) }
            vncView.onContextMenuRequested = onContextMenuRequested
            // Same discipline as VncViewHolder.bind() — driving the handshake
            // and replaying retained framebuffer state on rebind is this
            // holder's job, not the entry-point activity's (see that method's
            // comment for the full rationale).
            if (rfbClient.framebufferWidth > 0 && rfbClient.framebufferHeight > 0) {
                listener.onConnected(
                    rfbClient.framebufferWidth,
                    rfbClient.framebufferHeight,
                    rfbClient.serverDesktopName,
                    rfbClient.framebufferPixels
                )
            }
            rfbClient.start()
            Logger.d("TerminalPagerAdapter", "Bound console tab (graphical mode): ${consoleTab.getDisplayTitle()}")
        }

        private fun bindSpice(consoleTab: ConsoleTab) {
            isGraphicalMode = true
            isRfbMode = false
            terminalView.visibility = View.GONE
            vncView.visibility = View.GONE
            spiceView.visibility = View.VISIBLE
            unwireVnc()
            unwireSpice()
            val client = consoleTab.spiceClient
            if (client == null) {
                Logger.d(
                    "TerminalPagerAdapter",
                    "Bound console tab with no live SPICE session yet: ${consoleTab.getDisplayTitle()}"
                )
                return
            }
            boundSpiceClient = client
            val listener = spiceView.asSpiceListener()
            boundSpiceListener = listener
            client.listener = listener
            spiceView.onKeyEvent = { scancode, down -> client.sendKeyEvent(scancode, down) }
            spiceView.onPointerMove = { x, y, mask -> client.sendPointerMove(x, y, mask) }
            spiceView.onPointerButton = { button, state, down -> client.sendPointerButton(button, state, down) }
            // Soft-keyboard text arrives as strings; each char maps to a PS/2
            // make/break pair when possible, otherwise the vdagent clipboard
            // carries it (covers non-Latin input the scancode table can't).
            // SpiceKeyMap has no scancode entry for '\r'/'\n' — sendChar()
            // returned false for a line break, so it silently fell through to
            // the clipboard branch instead of pressing Enter, collapsing a
            // multi-line paste onto one line. Route line breaks through
            // SC_ENTER explicitly; a "\r\n" pair is treated as one Enter.
            // onTextInput also fires for a single-character IME commit during
            // normal typing (see SpiceView.onCreateInputConnection) — only a
            // real multi-character paste is worth pacing, and pacing must not
            // block the caller's thread, which for a plain clipboard paste
            // (TabTerminalActivity.pasteFromClipboard) is the main thread.
            // Route the paced case onto holderScope's IO dispatcher; leave the
            // single-character case exactly as before.
            spiceView.onTextInput = { text ->
                if (text.length > 1) {
                    holderScope.launch(spicePasteDispatcher) { sendSpiceText(client, spiceView, text, paced = true) }
                } else {
                    sendSpiceText(client, spiceView, text, paced = false)
                }
            }
            spiceView.onPasteText = { text ->
                if (!client.clipboardAgentConnected) {
                    false
                } else {
                    holderScope.launch(spicePasteDispatcher) {
                        if (client.clipboardAgentConnected) {
                            client.sendClipboardText(text)
                            Thread.sleep(100L)
                            if (client.clipboardAgentConnected) {
                                client.sendKeyEvent(SpiceConstants.SC_LEFT_CTRL, true)
                                client.sendKeyEvent(SpiceConstants.SC_V, true)
                                client.sendKeyEvent(SpiceConstants.SC_V, false)
                                client.sendKeyEvent(SpiceConstants.SC_LEFT_CTRL, false)
                            }
                        }
                    }
                    true
                }
            }
            spiceView.onBackspace = {
                client.sendKeyEvent(SpiceConstants.SC_BACKSPACE, true)
                client.sendKeyEvent(SpiceConstants.SC_BACKSPACE, false)
            }
            spiceView.onContextMenuRequested = onContextMenuRequested
            // A SpiceClient is single-shot (no restart after stop), so exactly
            // one bind may call start(); the tab arbitrates via an atomic flag.
            // On rebind after page recycling the native session keeps running —
            // the fresh listener repaints as display updates arrive (no local
            // framebuffer replay is available from the native side this round).
            if (consoleTab.shouldStartSpice()) {
                if (!client.start()) {
                    Logger.w("TerminalPagerAdapter", "SpiceClient.start() failed for ${consoleTab.getDisplayTitle()}")
                }
            }
            Logger.d("TerminalPagerAdapter", "Bound console tab (SPICE mode): ${consoleTab.getDisplayTitle()}")
        }

        /**
         * Shared body for [SpiceView.onTextInput]: send each character as a
         * PS/2 make/break pair (falling back to the vdagent clipboard for
         * chars the scancode table can't reach), routing line breaks through
         * SC_ENTER. When [paced], a short gap follows each character — see
         * [SPICE_PASTE_CHAR_DELAY_MS] — to stop an emulated PS/2 controller
         * from dropping keystrokes during a fast paste.
         */
        private fun sendSpiceText(client: SpiceClient, spiceView: SpiceView, text: String, paced: Boolean) {
            var i = 0
            while (i < text.length) {
                val ch = text[i]
                if (ch == '\r' || ch == '\n') {
                    client.sendKeyEvent(SpiceConstants.SC_ENTER, true)
                    client.sendKeyEvent(SpiceConstants.SC_ENTER, false)
                    i += if (ch == '\r' && i + 1 < text.length && text[i + 1] == '\n') 2 else 1
                } else {
                    if (!spiceView.sendChar(ch)) client.sendClipboardText(ch.toString())
                    i++
                }
                if (paced && i < text.length) Thread.sleep(SPICE_PASTE_CHAR_DELAY_MS)
            }
        }

        /** Called from [onViewRecycled] — drop the mode collector and VNC/SPICE callbacks so a recycled page can't drive a stale session. */
        fun unbind() {
            modeJob?.cancel()
            modeJob = null
            unwireVnc()
            unwireSpice()
            holderScope.cancel()
            holderScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
            spicePasteDispatcher = Dispatchers.IO.limitedParallelism(1)
        }

        private fun unwireSpice() {
            // Detach only if the client still points at THIS holder's listener —
            // same identity-compare discipline as unwireVnc(); never stop the
            // client, it outlives the ViewHolder (it lives on ConsoleTab).
            if (boundSpiceClient?.listener === boundSpiceListener) {
                boundSpiceClient?.listener = null
            }
            boundSpiceClient = null
            boundSpiceListener = null
            spiceView.onKeyEvent = null
            spiceView.onPointerMove = null
            spiceView.onPointerButton = null
            spiceView.onTextInput = null
            spiceView.onPasteText = null
            spiceView.onBackspace = null
            spiceView.onViewSizeReady = null
            spiceView.onContextMenuRequested = null
        }

        private fun unwireVnc() {
            // Detach this ViewHolder's listener from the client it was bound
            // to — see VncViewHolder.unbind() for the full rationale.
            if (boundClient?.listener === boundListener) {
                boundClient?.listener = null
            }
            boundClient = null
            boundListener = null
            // Release the writer executor + resize-debouncer threads — dropping
            // the reference without close() leaked one thread pair per rebind.
            channel?.close()
            channel = null
            vncView.onPointerEvent = null
            vncView.onKeyEvent = null
            vncView.onTextInput = null
            vncView.onPasteText = null
            vncView.onBackspace = null
            vncView.onViewSizeReady = null
            vncView.onContextMenuRequested = null
        }
    }

    /**
     * ViewHolder for a Panes page (up to 6 tiled SSH terminals in one
     * tab-strip slot). Each pane's [TerminalView] is created lazily on
     * first bind and reused across rebinds of the same [PanesTab]; click on
     * a tile moves [PanesTab.focusedPaneIndex] and drives the highlighted
     * border via [PanesGridView.setFocusedIndex].
     */
    class PanesViewHolder(
        private val gridView: PanesGridView,
        private val fontSize: Int,
        private val fontValue: String,
        private val reverseScrollDirection: Boolean,
        private val wheelLinesPerNotch: Int,
        private val lineSpacingPercent: Int,
        // Wired to showTerminalMenu() by TabTerminalActivity, same as every
        // other ViewHolder type (Ssh/Vnc/Console/Split). Previously omitted
        // here, so long-pressing a pane opened nothing — the bottom-sheet
        // terminal menu (tab list, Toggle System Keyboard, Close Current
        // Tab, etc.) was unreachable from inside a Panes tile.
        private val onContextMenuRequested: ((Float, Float) -> Unit)? = null,
        // Invoked by a dead tile's Reconnect button. Re-dialling needs the
        // host row and the session manager, so the work itself belongs to
        // TabTerminalActivity — this holder only reports which window of
        // which tab the user asked to bring back.
        private val onPaneReconnect: ((PanesTab, Int) -> Unit)? = null,
        // Resolves a pane's ConnectionProfile.theme to a Theme, for a
        // per-connection override on top of the tab-wide currentTheme.
        private val themeResolver: ((String) -> Theme?)? = null,
        // Selection mode in a pane raises the same Copy / Select All / Paste bar as a single tab; without
        // these the pane selected text but nothing could copy it.
        private val onSelectionStarted: ((TerminalView) -> Unit)? = null,
        private val onSelectionEnded: (() -> Unit)? = null
    ) : RecyclerView.ViewHolder(gridView) {

        private var boundPanesTab: PanesTab? = null
        private companion object {
            private const val TAG = "PanesViewHolder"
        }

        // Keyed by grid index, not hostId — the same hostId can legitimately
        // appear in more than one window (same host, different working
        // directories; see PaneWindowConfig's doc comment), and keying by
        // hostId collapsed those into a single shared TerminalView/bridge
        // attachment.
        private var paneTerminalViews: MutableMap<Int, TerminalView> = mutableMapOf()

        // The PaneWindow.windowId each entry of paneTerminalViews was built
        // for. Read by terminalViewFor to detect that a view now holds a
        // different window's session and must be thrown away rather than
        // rebound — see its doc comment.
        private var paneWindowIds: MutableMap<Int, String> = mutableMapOf()

        // The TermuxBridge each view is currently attached to. windowId alone
        // is not a sufficient key: reconnectPaneWindow replaces a window's
        // SSHTab (and so its bridge) while keeping the same windowId, which
        // would rebind the live view onto a brand-new session and leave it
        // carrying the dead one's scroll offset and underline cache. Tracking
        // the bridge catches that too — it is the object the view is actually
        // bound to.
        private var paneTerminalBridges: MutableMap<Int, TermuxBridge> = mutableMapOf()
        private var focusJob: Job? = null
        private var entriesJob: Job? = null
        private var disconnectedJob: Job? = null

        // var, not val: unbind() cancels and replaces it so bind() (which
        // calls unbind() first) always has a live scope to launch on.
        private var holderScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        private var currentTheme: Theme? = null

        fun bind(panesTab: PanesTab) {
            unbind()
            boundPanesTab = panesTab
            rebuildTiles(panesTab)
            focusJob = holderScope.launch {
                var lastFocusedIndex: Int? = null
                panesTab.focusedPaneIndex.combine(panesTab.syncInputEnabled) { index, sync -> index to sync }
                    .collect { (index, sync) ->
                        gridView.setFocusedIndex(index, highlightAll = sync)
                        // A sync toggle alone must not re-grab input focus; only a real focus move does.
                        if (index == lastFocusedIndex) return@collect
                        val view = paneTerminalViews[index]
                        // bind() runs before the holder's itemView is attached,
                        // and requestFocus()/restartInput() on an unattached
                        // view are no-ops — so the first emission would latch
                        // lastFocusedIndex with the focus never actually taken.
                        // Don't latch until the view is in a window, so a real
                        // focus move retries once the holder is attached.
                        if (view != null && !view.isAttachedToWindow) {
                            Logger.d(TAG, "Panes focus $index deferred — view not attached")
                            return@collect
                        }
                        lastFocusedIndex = index
                        // The border alone is not what makes a pane active —
                        // without this the IME keeps typing into the previously
                        // focused tile until the keyboard is toggled.
                        view?.focusForPaneInput()
                    }
            }
            entriesJob = holderScope.launch {
                panesTab.entries.combine(panesTab.layout) { _, _ -> }.collect { rebuildTiles(panesTab) }
            }
            disconnectedJob = holderScope.launch {
                panesTab.disconnectedWindowIds.collect { applyDisconnectedOverlays(panesTab) }
            }
            // Pick up the focus hand-off that bind()'s first emission had to
            // defer (itemView isn't attached yet at bind time). Re-apply once
            // attached; the grid's tile set can change while it was detached,
            // so resolve the view at this point rather than capturing it.
            itemView.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {
                    v.removeOnAttachStateChangeListener(this)
                    val index = panesTab.focusedPaneIndex.value
                    Logger.d(TAG, "Panes holder attached — taking focus for pane $index")
                    paneTerminalViews[index]?.focusForPaneInput()
                }

                override fun onViewDetachedFromWindow(v: View) = Unit
            })
            Logger.d(TAG, "Panes bound: ${panesTab.currentEntries().size} window(s)")
        }

        /**
         * Translate the tab's set of dead session ids into grid indices for
         * [PanesGridView.setDisconnectedIndices]. Resolved against the live
         * entry list on every call, never cached, so closing one window
         * cannot leave the overlay stranded on the wrong tile.
         */
        private fun applyDisconnectedOverlays(panesTab: PanesTab) {
            val deadIds = panesTab.disconnectedWindowIds.value
            val deadIndices = panesTab.currentEntries()
                .mapIndexedNotNull { index, entry ->
                    index.takeIf { entry.sshTab?.tabId in deadIds }
                }
                .toSet()
            gridView.setDisconnectedIndices(deadIndices)
        }

        fun applyTheme(theme: Theme) {
            currentTheme = theme
            val entries = boundPanesTab?.currentEntries().orEmpty()
            paneTerminalViews.forEach { (index, view) ->
                view.applyTheme(themeForIndex(index, entries) ?: theme)
            }
        }

        /** A pane's own connection-profile theme override, resolved via [themeResolver]. */
        private fun themeForIndex(index: Int, entries: List<PaneWindow>): Theme? = entries.getOrNull(index)?.sshTab?.let { sshTab -> themeResolver?.invoke(sshTab.profile.theme) }

        /**
         * The [TerminalView] rendering the window at [index], keyed by
         * [PaneWindow.windowId] rather than by grid position.
         *
         * A view's `TerminalView` is bound to one session for its whole
         * lifetime. Keying by index let a different window inherit a view
         * still wired to the previous occupant's bridge; the rebind called
         * `attachTerminalEmulator`, which only clears the modifier latches
         * (`resetPerTabTransientState`) and leaves everything else — scroll
         * offset, URL underline map, cursor phase, cell metrics — pointing at
         * the old session. The new pane then opened scrolled wherever the old
         * one had been left.
         *
         * When the window at an index is no longer the one that view was
         * built for, the view is discarded and a fresh one constructed: a
         * brand-new view carries no state from any previous window, which
         * closes the whole class of bug rather than enumerating fields to
         * reset, and the next added field can't silently be missed.
         */
        private fun terminalViewFor(index: Int): TerminalView {
            val entry = boundPanesTab?.currentEntries()?.getOrNull(index)
                ?: return newTerminalView(index)
            // Evict on either signal: a different window now occupies this
            // grid slot (close/reorder), or this same window was handed a new
            // session (reconnect). Both mean the view is stale.
            val bridge = entry.sshTab?.termuxBridge
            val existingWindowId = paneWindowIds[index]
            val existingBridge = paneTerminalBridges[index]
            // A null bridge means this window has no session yet (it is still
            // resolving, or has dropped) — there is nothing new to bind, so
            // leave the existing view alone. Comparing it as a *change* would
            // evict the view on every rebuild for the whole connect window.
            val windowChanged = existingWindowId != null && existingWindowId != entry.windowId
            val sessionChanged = bridge != null && existingBridge != null && existingBridge !== bridge
            if (windowChanged || sessionChanged) {
                Logger.i(
                    TAG,
                    "Stale terminal view at index $index (windowChanged=$windowChanged, " +
                        "sessionChanged=$sessionChanged) — rebuilding"
                )
                paneTerminalViews.remove(index)
                paneTerminalBridges.remove(index)
                paneWindowIds.remove(index)
            }
            return paneTerminalViews.getOrPut(index) { newTerminalView(index) }.also {
                paneWindowIds[index] = entry.windowId
                bridge?.let { b -> paneTerminalBridges[index] = b }
            }
        }

        private fun newTerminalView(index: Int): TerminalView = TerminalView(gridView.context).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            this.reverseScrollDirection = this@PanesViewHolder.reverseScrollDirection
            this.wheelLinesPerNotch = this@PanesViewHolder.wheelLinesPerNotch
            setLineSpacingPercent(this@PanesViewHolder.lineSpacingPercent)
            setFont(fontValue)
            setFontSize(fontSize)
            // This TerminalView's own tap gesture (see onPaneTapped's
            // doc comment) consumes every touch, so PanesGridView.Tile's
            // OnClickListener never fires — route pane-focus selection
            // through this callback instead so a tap both selects the
            // pane (updating the highlighted border) and hands the pane
            // its keyboard input. setFocusedPane drives
            // focusForPaneInput() on the newly focused view, which
            // rebinds the InputConnection and raises the IME when it
            // wasn't already up.
            onPaneTapped = {
                boundPanesTab?.setFocusedPane(index)
                // Also drive the focus hand-off directly. When this
                // tile is ALREADY the focused pane, setFocusedPane
                // writes the same value and the focusedPaneIndex
                // StateFlow does not re-emit, so the collector
                // below never calls focusForPaneInput() and the tap
                // raised nothing — the tile read as refusing input.
                // The call is idempotent, so running it when focus
                // did move is harmless.
                focusForPaneInput()
            }
            // Long-press opens the same bottom-sheet terminal menu
            // (tab list, Toggle System Keyboard, Close Current Tab,
            // etc.) every other tab type already gets — see the
            // PanesViewHolder constructor doc comment.
            onContextMenuRequested = { _, _ -> this@PanesViewHolder.onContextMenuRequested?.invoke(0f, 0f) }
            this@PanesViewHolder.onSelectionStarted?.let { cb -> onSelectionStarted = { cb(this) } }
            this@PanesViewHolder.onSelectionEnded?.let { cb -> onSelectionEnded = cb }
        }

        private fun rebuildTiles(panesTab: PanesTab) {
            val entries = panesTab.currentEntries()
            Logger.d(
                TAG,
                "rebuildTiles: group=${panesTab.groupId} windows=${entries.size} " +
                    "connected=${entries.count { it.sshTab != null }} " +
                    "layout=${panesTab.layout.value} focus=${panesTab.focusedPaneIndex.value}"
            )
            // Drop terminal views for grid slots no longer present (e.g. a
            // pane was closed independently), so their TermuxBridge
            // attachment isn't held onto past its tile's lifetime.
            val liveIndices = entries.indices.toSet()
            (paneTerminalViews.keys - liveIndices).forEach {
                paneTerminalViews.remove(it)
                paneWindowIds.remove(it)
                paneTerminalBridges.remove(it)
            }

            val contents = entries.mapIndexed { index, entry ->
                val terminalView = terminalViewFor(index)
                entry.sshTab?.let { sshTab ->
                    terminalView.attachTerminalEmulator(sshTab.termuxBridge)
                    // Per-connection overrides win over the tab-wide font size
                    // and theme, same as a single (non-paned) SSH tab.
                    sshTab.profile.fontSizeOverride?.let { terminalView.setFontSize(it) }
                }
                val theme = themeForIndex(index, entries) ?: currentTheme
                theme?.let { terminalView.applyTheme(it) }
                terminalView
            }
            gridView.setContents(
                contents,
                layout = panesTab.layout.value,
                onTileClicked = { index -> boundPanesTab?.setFocusedPane(index) },
                onTileClosed = { index -> boundPanesTab?.closeWindow(index) },
                onTileReconnect = { index ->
                    boundPanesTab?.let { tab -> onPaneReconnect?.invoke(tab, index) }
                }
            )
            gridView.setFocusedIndex(panesTab.focusedPaneIndex.value, highlightAll = panesTab.syncInputEnabled.value)
            // setContents built fresh tiles, so every overlay is back to
            // hidden — re-apply the tab's dead windows to the new tiles.
            applyDisconnectedOverlays(panesTab)
        }

        /**
         * The currently-focused pane's [TerminalView], or null if nothing is
         * bound/focused. Used by TabTerminalActivity's getActiveTerminalView/
         * getActiveInputView so keyboard input and the PREFIX-key visual
         * route to the right pane, not just "some" pane.
         */
        fun focusedTerminalView(): TerminalView? {
            val tab = boundPanesTab ?: return null
            tab.focusedEntry() ?: return null
            return paneTerminalViews[tab.focusedPaneIndex.value]
        }

        /**
         * Called from [onViewRecycled] — drop the collectors so a recycled
         * page can't drive a stale tab, and clear [paneTerminalViews] so a
         * rebind never hands [focusedTerminalView] a `TerminalView` that was
         * built for a since-recycled page (and may no longer be attached to
         * a window, silently breaking [toggleKeyboard]'s `showSoftInput`
         * call). [rebuildTiles] repopulates the map from scratch via
         * [terminalViewFor] on the next [bind].
         */
        fun unbind() {
            focusJob?.cancel()
            focusJob = null
            entriesJob?.cancel()
            entriesJob = null
            disconnectedJob?.cancel()
            disconnectedJob = null
            boundPanesTab = null
            paneTerminalViews.clear()
            paneWindowIds.clear()
            paneTerminalBridges.clear()
            holderScope.cancel()
            holderScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        }
    }
}
