package io.github.tabssh.ui.tabs

import io.github.tabssh.hypervisor.console.rfb.RfbClient
import io.github.tabssh.hypervisor.vnc.VncBackgroundSessionStore
import io.github.tabssh.ssh.connection.ConnectionState
import io.github.tabssh.ssh.connection.SSHConnection
import io.github.tabssh.storage.database.TabSSHDatabase
import io.github.tabssh.storage.database.entities.ConnectionProfile
import io.github.tabssh.storage.database.entities.ConnectionSettingDefaults
import io.github.tabssh.terminal.TermuxBridge
import io.github.tabssh.utils.logging.Logger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Tab limit used when no Max Tabs setting is supplied. */
private const val DEFAULT_MAX_TABS = 10

/**
 * Browser-style tab management for SSH (and, as of the VNC-tab-swipe
 * integration, VNC) sessions. Core innovation of TabSSH.
 *
 * VNC-tab-swipe integration: the
 * backing store is now the sealed [Tab] type so a future [VncTab] can live
 * in the same ordered list as [SSHTab]s. Every pre-existing accessor
 * (`getActiveTab()`, `getAllTabs()`, `getTab()`, `tabsFlow`,
 * `TabManagerListener`) keeps its original SSH-only signature and
 * behavior, filtered from the sealed list. New sealed-aware accessors
 * (`getAllTabsSealed()`, `getActiveTabSealed()`, `allTabsFlow`,
 * `createVncTab()`, `createConsoleTab()`) live alongside them.
 *
 * IMPORTANT: [getAllTabs] is filtered, so a position in that list is NOT
 * a valid index into the unified `tabs` list once any VNC/console tab
 * exists — feeding one into [closeTab]/[switchToTab] closes or switches
 * to the wrong tab (dual-index-space bug, fixed by routing every
 * SSH-only-derived caller through [closeTabById]/[switchToTabById]
 * instead). Only use [closeTab]/[switchToTab] with an index that already
 * came from the unified list (`getAllTabsSealed()`, `getActiveTabIndex()`,
 * or a `ViewPager2` position).
 */
class TabManager(
    private val database: TabSSHDatabase,
    // Read on every limit check, so a change to the Max Tabs setting applies without a restart.
    private val maxTabsProvider: () -> Int = { DEFAULT_MAX_TABS },
    private val settingDefaultsProvider: () -> ConnectionSettingDefaults? = { null },
    private val multiplexerTypeProvider: () -> String = { "tmux" },
    private val applicationScopeProvider: (() -> CoroutineScope)? = null
) {

    private val maxTabs: Int get() = maxTabsProvider().coerceAtLeast(1)

    private val tabs = mutableListOf<Tab>()
    private var activeTabIndex = 0

    // tabs is a plain ArrayList but is mutated from more than the UI thread:
    // createTab() is invoked from TaskerWorker (a WorkManager background thread)
    // and SessionPersistenceManager as well as the activity. A monitor lock
    // (reentrant, so nested helper calls like sshTabs()/publishTabs() are safe)
    // serializes every read and mutation of the list and activeTabIndex.
    private val tabsLock = Any()

    /** SSH-only view of [tabs], preserving the pre-step-3 iteration order. */
    private fun sshTabs(): List<SSHTab> = synchronized(tabsLock) {
        tabs.filterIsInstance<Tab.Ssh>().map { it.sshTab }
    }

    // Live snapshot of [tabs] for cross-screen observers (e.g. the
    // Connections-tab "Active Sessions" strip). Re-emitted every time
    // a tab is created/closed/moved. Title-changes already arrive via
    // each SSHTab's own `title` Flow — observers should collect both
    // this and the per-tab title flows.
    //
    // SSH-only, kept for callers that still want only SSH tabs — the
    // "Active Sessions" strip now consumes [allTabsFlow], the sealed-type
    // equivalent that also carries VNC and console tabs.
    private val _tabsFlow = MutableStateFlow<List<SSHTab>>(emptyList())
    val tabsFlow: StateFlow<List<SSHTab>> = _tabsFlow.asStateFlow()

    // Sealed-type snapshot of [tabs], for VNC-aware consumers (steps 4-6:
    // TerminalPagerAdapter, swipe gating, entry-point consolidation).
    private val _allTabsFlow = MutableStateFlow<List<Tab>>(emptyList())
    val allTabsFlow: StateFlow<List<Tab>> = _allTabsFlow.asStateFlow()

    private fun publishTabs() = synchronized(tabsLock) {
        _tabsFlow.value = sshTabs()
        _allTabsFlow.value = tabs.toList()
    }

    // Per-tab observer jobs that bridge SSHTab.connectionState into the
    // TabManagerListener.onTabConnectionStateChanged callback. Without this
    // the activity never sees DISCONNECTED transitions and the auto-close
    // path in TabTerminalActivity.updateTabIcon() never fires (Issue #50).
    private val tabObserverScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val tabObservers = mutableMapOf<String, Job>()

    // Pane cleanup must outlive Activity recreation with the app-owned tabs.
    private val panesTabObservers = mutableMapOf<String, Job>()

    // Background scope for work closeTab() defers off the caller's thread:
    // per-tab cleanup() (blocking JSch/stream teardown) and the matching
    // persisted-session-row delete. Separate from tabObserverScope (Main)
    // so a blocking call here never runs on the Main dispatcher. Owned by
    // TabManager (an Application-scoped singleton), so a pending cleanup
    // outlives the Activity that triggered it — same lifetime guarantee
    // TabTerminalActivity.closeSplitPane() already relies on via
    // app.applicationScope.
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * Get active tab index
     */
    fun getActiveTabIndex(): Int = synchronized(tabsLock) { activeTabIndex }

    // CopyOnWriteArrayList: add/remove happens on UI thread; the four
    // notify* helpers may be called from whichever thread published a
    // state change — matching the pattern used by SSHSessionManager,
    // SSHConnection, PortForwardingManager, and TerminalEmulator.
    private val listeners = java.util.concurrent.CopyOnWriteArrayList<TabManagerListener>()

    /**
     * Create new tab with connection profile
     * @param cursorStyle 0=block, 1=underline, 2=bar (I-beam)
     * @param transcriptRows scrollback size for the new tab, from
     *   `PreferenceManager.getTranscriptRows()`; the default is only for
     *   callers with no access to preferences
     */
    fun createTab(
        profile: ConnectionProfile,
        cursorStyle: Int = 2,
        transcriptRows: Int = 2000,
        settingDefaults: ConnectionSettingDefaults? = null
    ): SSHTab? = synchronized(tabsLock) {
        if (tabs.size >= maxTabs) {
            // Tabs restored from a saved session come back without a connection, so enough of them
            // used to fill the limit and lock the user out of every new connection until they were
            // closed by hand. A tab with no connection never blocks a live one: the oldest is closed.
            val deadIndex = tabs.indices.firstOrNull { i ->
                val entry = tabs[i]
                i != activeTabIndex && entry is Tab.Ssh && entry.sshTab.connectionState.value.let {
                    it == io.github.tabssh.ssh.connection.ConnectionState.DISCONNECTED ||
                        it == io.github.tabssh.ssh.connection.ConnectionState.ERROR
                }
            }
            if (deadIndex != null) {
                Logger.i("TabManager", "At the tab limit ($maxTabs): closing the unconnected tab at $deadIndex")
                closeTab(deadIndex)
            }
        }
        if (tabs.size >= maxTabs) {
            Logger.w("TabManager", "Maximum tabs reached: $maxTabs")
            return null
        }

        // Create Termux terminal emulator bridge for the new tab
        val termuxBridge = TermuxBridge(
            columns = 80,
            rows = 24,
            transcriptRows = transcriptRows,
            cursorStyle = cursorStyle
        )

        val tab = SSHTab(
            profile = profile,
            termuxBridge = termuxBridge,
            settingDefaults = settingDefaults ?: settingDefaultsProvider(),
            multiplexerTypeProvider = multiplexerTypeProvider,
            applicationScope = applicationScopeProvider?.invoke() ?: tabObserverScope
        )

        tabs.add(Tab.Ssh(tab))
        activeTabIndex = tabs.size - 1

        // Observe this tab's connection state so the activity learns about
        // DISCONNECTED transitions (Issue #50). Without this, exiting the
        // shell ends the SSH read loop but the UI hangs on the dead tab.
        //
        // CRITICAL guard against the auto-close-on-create regression: a
        // brand-new SSHTab starts at DISCONNECTED. The previous attempt
        // (`drop(1).distinctUntilChanged()`) was supposed to swallow the
        // StateFlow replay but the user still hit the auto-close 60 ms
        // after createTab — most likely because the StateFlow re-emits
        // DISCONNECTED at a moment our `drop(1)` couldn't reach (e.g. the
        // launch's coroutine resuming after another DISCONNECTED was set).
        //
        // Bullet-proof fix: track whether the tab has EVER been CONNECTED.
        // DISCONNECTED is only forwarded to the activity (where it triggers
        // auto-close) if the tab actually reached CONNECTED at some point.
        // Other states (CONNECTING, AUTHENTICATING, ERROR) always forward.
        tabObservers[tab.tabId] = tabObserverScope.launch {
            var hasBeenConnected = false
            // StateFlow is already distinct so no distinctUntilChanged()
            // (Kotlin coroutines flags it as a deprecated no-op).
            tab.connectionState.collect { state ->
                when (state) {
                    io.github.tabssh.ssh.connection.ConnectionState.CONNECTED -> {
                        hasBeenConnected = true
                        notifyTabConnectionStateChanged(tab, state)
                    }

                    io.github.tabssh.ssh.connection.ConnectionState.DISCONNECTED -> {
                        if (hasBeenConnected) {
                            notifyTabConnectionStateChanged(tab, state)
                        }
                        // else: initial replay or pre-connect; suppress.
                    }

                    else -> {
                        notifyTabConnectionStateChanged(tab, state)
                    }
                }
            }
        }

        Logger.d("TabManager", "Created new tab: ${profile.name}")
        publishTabs()
        notifyTabCreated(tab)
        return tab
    }

    /**
     * Create a new VNC tab (VNC-tab-swipe integration step 3). Unlike
     * [createTab] this does not wire a [TabManagerListener] observer —
     * that interface is SSH-only (see class doc); VNC/console tabs are
     * observed directly from [allTabsFlow] by their consumers
     * (TabTerminalActivity's close-policy gate, the Active Sessions strip).
     */
    fun createVncTab(vncHost: io.github.tabssh.storage.database.entities.VncHost?, ephemeralDisplayName: String? = null): VncTab? = synchronized(tabsLock) {
        if (tabs.size >= maxTabs) {
            Logger.w("TabManager", "Maximum tabs reached: $maxTabs")
            return null
        }

        val tab = VncTab(vncHost = vncHost, ephemeralDisplayName = ephemeralDisplayName)
        tabs.add(Tab.Vnc(tab))
        activeTabIndex = tabs.size - 1

        Logger.d("TabManager", "Created new VNC tab: ${tab.getDisplayTitle()}")
        publishTabs()
        return tab
    }

    /**
     * Create a new hypervisor-console tab (VNC-tab-swipe integration step
     * 6b). Same discipline as [createVncTab]: no [TabManagerListener]
     * observer wiring (that interface stays SSH-only) and no
     * [saveTabState] persistence — console tabs are session-only, same as
     * VNC tabs are today. Entry-point callers land in step 6e.
     */
    fun createConsoleTab(connectParams: ConsoleConnectParams): ConsoleTab? = synchronized(tabsLock) {
        if (tabs.size >= maxTabs) {
            Logger.w("TabManager", "Maximum tabs reached: $maxTabs")
            return null
        }

        val tab = ConsoleTab(connectParams)
        tabs.add(Tab.Console(tab))
        activeTabIndex = tabs.size - 1

        Logger.d("TabManager", "Created new console tab: ${tab.getDisplayTitle()}")
        publishTabs()
        return tab
    }

    /**
     * Create a new Panes tab — up to 6 tiled SSH sessions in one tab-strip
     * slot. Same discipline as [createVncTab]/[createConsoleTab]: no
     * [TabManagerListener] observer wiring (SSH-only) and no [saveTabState]
     * persistence (session-only, matching VNC/Console precedent).
     * [entries]' [SSHTab]s must already be connected by the caller
     * (`TabTerminalActivity.connectPaneMember`) before this is called.
     */
    fun createPanesTab(
        groupId: String,
        groupName: String,
        entries: List<PaneWindow>,
        splitDirection: String = "grid"
    ): PanesTab? = synchronized(tabsLock) {
        if (entries.isEmpty()) {
            Logger.w("TabManager", "Rejected empty Panes tab for group $groupId")
            return null
        }
        if (tabs.size >= maxTabs) {
            Logger.w("TabManager", "Maximum tabs reached: $maxTabs")
            return null
        }

        val tab = PanesTab(groupId, groupName, entries, splitDirection)
        tabs.add(Tab.Panes(tab))
        activeTabIndex = tabs.size - 1
        observePanesTab(tab)

        Logger.d("TabManager", "Created new panes tab: ${tab.getDisplayTitle()} (${entries.size} panes)")
        publishTabs()
        return tab
    }

    /**
     * Panes tabs kept alive in the background ("Keep Running in Background"
     * — see AI.md Panes plan Step 4), keyed by [PaneGroup.id]/groupId. Unlike
     * [VncBackgroundSessionStore]'s RFB-specific pause/resume/idle-sweep
     * machinery, SSH sessions need no pause step — they're kept alive
     * independently by `SSHConnectionService`/`SSHSessionManager` merely by
     * staying connected, so a plain map is sufficient here.
     */
    private val parkedPanesTabs = mutableMapOf<String, PanesTab>()

    /**
     * Park a Panes tab: remove it from the tab strip without disconnecting
     * any of its panes. Reverse of [reclaimParkedPanesTab]. The caller
     * (`TabTerminalActivity`) is responsible for driving the "Disconnect
     * All vs Keep Running in Background" choice and for the UI rebuild via
     * the existing `onGraphicalTabClosed` callback, reused here unchanged.
     */
    fun parkPanesTab(tabId: String): Boolean = synchronized(tabsLock) {
        val index = tabs.indexOfFirst { it.tabId == tabId }
        if (index < 0) return false
        val entry = tabs[index] as? Tab.Panes ?: return false
        parkedPanesTabs[entry.panesTab.groupId] = entry.panesTab
        tabs.removeAt(index)
        tabObservers.remove(entry.tabId)?.cancel()
        panesTabObservers.remove(entry.tabId)?.cancel()
        if (activeTabIndex >= index && activeTabIndex > 0) {
            activeTabIndex--
        }
        Logger.d("TabManager", "Parked panes tab: ${entry.tabId} (group ${entry.panesTab.groupId})")
        publishTabs()
        notifyGraphicalTabClosed(entry, index)
        return true
    }

    /**
     * Reclaim a previously parked Panes tab (relaunch/reattach by
     * `PaneGroup.id`), re-inserting it into the tab strip and switching to
     * it. Returns null if [groupId] has no parked tab.
     */
    fun reclaimParkedPanesTab(groupId: String): PanesTab? = synchronized(tabsLock) {
        val tab = parkedPanesTabs.remove(groupId) ?: return null
        tabs.add(Tab.Panes(tab))
        activeTabIndex = tabs.size - 1
        observePanesTab(tab)
        Logger.d("TabManager", "Reclaimed parked panes tab: ${tab.tabId} (group $groupId)")
        publishTabs()
        return tab
    }

    /** True if a Panes tab for [groupId] is currently parked in the background. */
    fun hasParkedPanesTab(groupId: String): Boolean = synchronized(tabsLock) {
        parkedPanesTabs.containsKey(groupId)
    }

    /**
     * Index in the live tab strip of an already-open (not parked) Panes tab
     * for [groupId], or -1 if none. Used so relaunching a saved group from
     * the Panes list attaches to the session already open in the strip
     * instead of dialing a second, duplicate set of connections — see
     * `TabTerminalActivity.openPaneGroup`.
     */
    fun findActivePanesTabIndex(groupId: String): Int = synchronized(tabsLock) {
        tabs.indexOfFirst { it is Tab.Panes && it.panesTab.groupId == groupId }
    }

    /**
     * VNC-tab-swipe integration step 6e background-parking parity: pause
     * and park every live, connected `Tab.Vnc`/graphical `Tab.Console`
     * session into [VncBackgroundSessionStore], so [TabTerminalActivity]
     * can start `VncKeepAliveService` and keep the process (socket + reader
     * thread) alive while the app is backgrounded — the same protection SSH
     * tabs already get from `SSHConnectionService`. Unlike `VMConsoleActivity`'s
     * single-session ownership handoff, tabs keep their own `rfbClient`
     * reference the whole time (they are Application-scoped and survive
     * activity destruction on their own); parking here only pauses the
     * client and registers it with the store/service so the OS doesn't
     * reclaim the process — nothing is torn down or unwired.
     *
     * Respects `VncHost.keepAliveInBackground` (default true, AI.md
     * §11.7.2) for persisted `VncTab`s — a host that explicitly opted out
     * is left unparked, exactly like `VMConsoleActivity`'s handling of the
     * same flag. Ephemeral `VncTab`s (no `VncHost` row) and hypervisor
     * `ConsoleTab`s have no such toggle, so they default to parked.
     *
     * @return true if at least one session was parked (caller should start
     *   `VncKeepAliveService`).
     */
    fun parkBackgroundSessions(): Boolean = synchronized(tabsLock) {
        var parkedAny = false
        tabs.forEach { entry ->
            when (entry) {
                is Tab.Vnc -> {
                    val tab = entry.vncTab
                    val keepAlive = tab.vncHost?.keepAliveInBackground ?: true
                    if (keepAlive && parkOne(
                            tab.storeKey,
                            tab.getDisplayTitle(),
                            tab.rfbClient,
                            tab.connectionState.value,
                            // The tab object outlives the park, so capturing it is safe;
                            // the hook is what closes an SSH channel or port forward
                            // behind an RFB stream the store has no Socket for.
                            transportTeardown = { tab.onCleanup?.invoke() }
                        )
                    ) {
                        parkedAny = true
                    }
                }

                is Tab.Console -> {
                    val tab = entry.consoleTab
                    if (tab.isGraphicalMode.value &&
                        parkOne(
                            tab.storeKey,
                            tab.getDisplayTitle(),
                            tab.rfbClient,
                            tab.connectionState.value,
                            // A graphical console tab's RFB stream is carried by the
                            // manager's WebSocket, not a Socket — only disconnect()
                            // releases it.
                            transportTeardown = {
                                tab.consoleManager?.disconnect()
                                tab.onCleanup?.invoke()
                            }
                        )
                    ) {
                        parkedAny = true
                    }
                }

                is Tab.Ssh -> Unit

                // Panes tabs use their own park mechanism (parkPanesTab/
                // reclaimParkedPanesTab) — SSH sessions need no RFB-style
                // pause, so this VNC/console-specific path skips them.
                is Tab.Panes -> Unit
            }
        }
        if (parkedAny) {
            Logger.d("TabManager", "Parked ${VncBackgroundSessionStore.count} background VNC/console session(s)")
        }
        return parkedAny
    }

    private fun parkOne(
        storeKey: String,
        displayName: String,
        rfbClient: RfbClient?,
        state: ConnectionState,
        transportTeardown: (() -> Unit)? = null
    ): Boolean {
        if (rfbClient == null || state != ConnectionState.CONNECTED) return false
        rfbClient.pause()
        VncBackgroundSessionStore.park(
            VncBackgroundSessionStore.ParkedSession(
                key = storeKey,
                vmName = displayName,
                rfbClient = rfbClient,
                socket = null,
                disableResize = false,
                parkedAtMillis = System.currentTimeMillis(),
                transportTeardown = transportTeardown
            )
        )
        parkedKeys.add(storeKey)
        return true
    }

    /**
     * Reverse of [parkBackgroundSessions]: reclaim (un-pause) every tab
     * whose session is still parked when the app returns to the
     * foreground, or mark it disconnected if `VncKeepAliveService`'s idle
     * sweep fully suspended it while backgrounded (mirrors
     * `VMConsoleActivity.onResume()`'s parked-but-swept handling, except
     * tabs don't auto-reconnect — the user reopens the host/console like
     * any other disconnected tab).
     */
    fun reclaimBackgroundSessions() = synchronized(tabsLock) {
        tabs.forEach { entry ->
            when (entry) {
                is Tab.Vnc -> {
                    val tab = entry.vncTab
                    reclaimOne(tab.storeKey) { tab.setConnectionState(it) }
                }

                is Tab.Console -> {
                    val tab = entry.consoleTab
                    reclaimOne(tab.storeKey) { tab.setConnectionState(it) }
                }

                is Tab.Ssh -> Unit

                is Tab.Panes -> Unit
            }
        }
    }

    /**
     * [parkedKeys] tracks exactly which store keys *this* [TabManager]
     * parked, so [reclaimOne] can tell "never parked" (key absent — nothing
     * to do, leave connection state untouched) apart from "parked, then
     * swept by `VncKeepAliveService`'s idle sweep" (key present but the
     * store no longer holds it — `VncBackgroundSessionStore.discardInternal`
     * already stopped the `rfbClient`, so the tab must be surfaced as
     * disconnected rather than showing a stale "Connected" state).
     */
    private val parkedKeys = mutableSetOf<String>()

    private fun reclaimOne(storeKey: String, setState: (ConnectionState) -> Unit) {
        if (!parkedKeys.remove(storeKey)) return
        val parked = VncBackgroundSessionStore.take(storeKey)
        if (parked != null) {
            parked.rfbClient.resume()
            setState(ConnectionState.CONNECTED)
        } else {
            // Swept by the idle timeout while backgrounded — rfbClient was
            // already stopped by VncBackgroundSessionStore.discardInternal().
            setState(ConnectionState.DISCONNECTED)
            Logger.d("TabManager", "Session $storeKey was idle-swept while parked; marked disconnected")
        }
    }

    /**
     * Close tab by index in the unified (sealed) list order.
     *
     * CAVEAT: `index` must come from the unified list ([getAllTabsSealed],
     * [getActiveTabIndex], or a `ViewPager2` position) — never from the
     * SSH-only [getAllTabs]. A tab id derived from `getAllTabs()` must go
     * through [closeTabById] instead.
     */
    fun closeTab(index: Int) = synchronized(tabsLock) {
        if (index in 0 until tabs.size) {
            val entry = tabs[index]
            tabs.removeAt(index)
            tabObservers.remove(entry.tabId)?.cancel()
            panesTabObservers.remove(entry.tabId)?.cancel()

            // Adjust active tab index
            if (activeTabIndex >= index && activeTabIndex > 0) {
                activeTabIndex--
            }

            Logger.d("TabManager", "Closed tab: ${entry.tabId}")
            publishTabs()
            if (entry is Tab.Ssh) {
                notifyTabClosed(entry.sshTab, index)
            } else {
                // Vnc/Console closes never reach the SSH-typed onTabClosed;
                // fire the sealed-aware callback so the activity can rebuild
                // the pager and the session service can drop the tab's
                // notification — regardless of which component initiated the
                // close (toolbar, palette, or the notification-shade action).
                notifyGraphicalTabClosed(entry, index)
            }

            // cleanup() = disconnect() + termuxBridge.cleanup() + connectionScope.cancel()
            // (SSHTab) or rfbClient.stop() + VncBackgroundSessionStore.discard() (VncTab).
            // Blocking (JSch socket teardown / stream close) — dispatched to
            // ioScope so closeTab (called from Main-thread click handlers and
            // AlertDialog button listeners, e.g. the Panes tile close button
            // and "Disconnect All") never blocks the UI thread. The list
            // mutation and every notify* callback above still run
            // synchronously under tabsLock, unchanged — only the actual
            // session teardown moves off-thread.
            //
            // Also deletes this tab's persisted TabSession row (if any) so a
            // closed tab is not restored as a stale/zombie tab on the next
            // cold start — previously that row lingered until the next
            // saveTabState()/onPause() cycle, which a process death between
            // close and that cycle could skip entirely. Only Tab.Ssh has a
            // persisted row (SessionPersistenceManager/saveTabState are
            // SSH-only for now).
            ioScope.launch {
                when (entry) {
                    is Tab.Ssh -> entry.sshTab.cleanup()
                    is Tab.Vnc -> entry.vncTab.cleanup()
                    is Tab.Console -> entry.consoleTab.cleanup()
                    is Tab.Panes -> entry.panesTab.cleanup()
                }
                if (entry is Tab.Ssh) {
                    try {
                        database.tabSessionDao().deleteSessionByTabId(entry.tabId)
                    } catch (e: Exception) {
                        Logger.w("TabManager", "Failed to delete persisted session for ${entry.tabId}", e)
                    }
                }
            }
        }
    }

    private fun observePanesTab(tab: PanesTab) {
        panesTabObservers.remove(tab.tabId)?.cancel()
        panesTabObservers[tab.tabId] = tabObserverScope.launch {
            combine(tab.entries, tab.disconnectedWindowIds) { entries, disconnectedIds ->
                entries.isEmpty() || (
                    entries.isNotEmpty() && entries.all { window ->
                        window.sshTab?.tabId?.let(disconnectedIds::contains) == true
                    }
                    )
            }.first { it }
            closeTabByIdSealed(tab.tabId)
        }
    }

    /**
     * Close ANY tab (SSH, VNC, or console) by its stable [Tab.tabId].
     * Sealed-aware counterpart of [closeTabById] — used by the
     * notification-shade Disconnect action, which must be able to end
     * graphical sessions too. Lookup and close run atomically under
     * [tabsLock], mirroring [closeTabById].
     *
     * @return the closed [Tab], or null if no tab with that id exists.
     */
    fun closeTabByIdSealed(tabId: String): Tab? = synchronized(tabsLock) {
        val index = tabs.indexOfFirst { it.tabId == tabId }
        if (index < 0) return null
        val entry = tabs[index]
        closeTab(index)
        entry
    }

    /**
     * Close an SSH tab by its stable [SSHTab.tabId]. Lookup and close run
     * atomically under [tabsLock] so a concurrent createTab/closeTab/moveTab
     * can't shift the index between the find and the removal (the
     * notification-shade Disconnect action resolves tabs by id, not index).
     *
     * @return the closed [SSHTab], or null if no tab with that id exists
     *   (already closed — e.g. a stale notification action).
     */
    fun closeTabById(tabId: String): SSHTab? = (closeTabByIdSealed(tabId) as? Tab.Ssh)?.sshTab

    /**
     * Switch to tab by index
     */
    fun switchToTab(index: Int) = synchronized(tabsLock) {
        if (index in 0 until tabs.size && index != activeTabIndex) {
            activeTabIndex = index
            val newTab = getActiveTabSealed()

            Logger.d("TabManager", "Switched to tab: ${newTab?.tabId}")
            notifyActiveTabChanged(index)
        }
    }

    /**
     * Switch to a tab by its stable [Tab.tabId] (whichever kind it is).
     * Lookup and switch run atomically under [tabsLock] so a concurrent
     * createTab/closeTab/moveTab can't shift the index between the find
     * and the switch — mirrors [closeTabById]. Callers that only ever had
     * an SSH-only-filtered list (e.g. [getAllTabs]) must resolve the tab
     * id first and switch through here rather than deriving a positional
     * index and calling [switchToTab] directly.
     *
     * @return true if a tab with that id was found and switched to.
     */
    fun switchToTabById(tabId: String): Boolean = synchronized(tabsLock) {
        val index = tabs.indexOfFirst { it.tabId == tabId }
        if (index < 0) return false
        switchToTab(index)
        true
    }

    /**
     * Get active tab. SSH-only — returns `null` if the active tab is a VNC
     * tab. See [getActiveTabSealed] for the VNC-aware equivalent.
     */
    fun getActiveTab(): SSHTab? = (getActiveTabSealed() as? Tab.Ssh)?.sshTab

    /** Get active tab, whichever kind it is (VNC-tab-swipe integration step 3). */
    fun getActiveTabSealed(): Tab? = synchronized(tabsLock) {
        if (activeTabIndex in 0 until tabs.size) {
            tabs[activeTabIndex]
        } else {
            null
        }
    }

    /**
     * Get all tabs. SSH-only, in unified-list order.
     *
     * CAVEAT: now that VNC/console tabs are actually created, the index of
     * a tab in this filtered list no longer matches its index in the
     * unified `ViewPager2`/`tabs` order. Never derive a
     * `ViewPager2`/`switchToTab`/`getTab`/`closeTab` index from
     * `getAllTabs().indexOfFirst { ... }` — resolve the tab id and use
     * [switchToTabById]/[closeTabById], or switch to [getAllTabsSealed]
     * first if a unified-list index is genuinely needed.
     */
    fun getAllTabs(): List<SSHTab> = sshTabs()

    /** Get all tabs, whichever kind they are, in unified-list (pager) order. */
    fun getAllTabsSealed(): List<Tab> = synchronized(tabsLock) { tabs.toList() }

    /**
     * Every live terminal session this manager owns, paired with the id of the
     * tab it belongs to. A Panes tab contributes one entry per window, so a
     * 6-window group is accounted for as six sessions rather than one.
     */
    private fun terminalSessions(): List<Pair<String, TermuxBridge>> = getAllTabsSealed().flatMap { tab ->
        when (tab) {
            is Tab.Ssh -> listOf(tab.tabId to tab.sshTab.termuxBridge)

            is Tab.Panes -> tab.panesTab.currentEntries()
                .mapNotNull { window -> window.sshTab?.let { tab.tabId to it.termuxBridge } }

            is Tab.Vnc, is Tab.Console -> emptyList()
        }
    }

    /**
     * Whether any live tab or pane window still holds a session on
     * [profileId]. [SSHSessionManager]'s connection pool is keyed by
     * profile id with no reference count, so every caller about to
     * release a pooled connection must check this first, or closing one
     * tab/pane tears down a connection a sibling tab/pane on the same
     * host is still using. Modeled on [terminalSessions] so the sealed
     * hierarchy stays exhaustive: a Panes tab is checked window-by-window
     * since each window owns its own [SSHTab], and Vnc/Console tabs never
     * reference an SSH connection profile.
     *
     * [exclude], when given, is a specific [SSHTab] to ignore even if it
     * is still present in the live list — needed by a tab's own
     * disconnect observer, where the tab itself remains in its parent's
     * entry list (a Panes window is only removed by an explicit
     * [PanesTab.closeWindow], not by disconnecting) but must not count as
     * "still using" the profile it just lost.
     */
    fun isProfileInUse(profileId: String, exclude: SSHTab? = null): Boolean = getAllTabsSealed().any { tab ->
        when (tab) {
            is Tab.Ssh -> tab.sshTab !== exclude && tab.sshTab.profile.id == profileId

            is Tab.Panes -> tab.panesTab.currentEntries().any { window ->
                window.sshTab != null && window.sshTab !== exclude && window.sshTab?.profile?.id == profileId
            }

            is Tab.Vnc, is Tab.Console -> false
        }
    }

    /**
     * Most recent terminal activity on this tab, used to pick trim victims.
     * A Panes tab is as recent as its most recently active window, and a tab
     * with no terminal session of its own (VNC, hypervisor console) sorts
     * first, since it has no scrollback to lose either way.
     */
    private fun Tab.lastTerminalActivity(): Long = when (this) {
        is Tab.Ssh -> sshTab.lastActivity.value

        is Tab.Panes -> panesTab.currentEntries()
            .mapNotNull { it.sshTab?.lastActivity?.value }
            .maxOrNull() ?: 0L

        is Tab.Vnc, is Tab.Console -> 0L
    }

    /**
     * Estimated heap currently held by terminal scrollback across every open
     * tab, in bytes. See [TermuxBridge.estimateTranscriptBytes] for where the
     * per-cell figure comes from.
     */
    fun estimateTranscriptMemoryBytes(): Long = terminalSessions().sumOf { (_, bridge) -> bridge.estimateTranscriptBytes() }

    /**
     * Drops scrollback from the least-recently-active tabs until the total
     * estimate is back under [budgetBytes], and returns the number of bytes
     * this is estimated to have freed.
     *
     * The tab identified by [protectTabId] is never trimmed — dropping the
     * scrollback the user is looking at is more disruptive than the memory is
     * worth, and it is also the tab most likely to be scrolled back through
     * next. Sessions are trimmed oldest-activity-first and only as far as the
     * budget requires, so a single runaway tab does not cost every other tab
     * its history.
     *
     * This is deliberately only driven by real OS memory pressure (see
     * `TabSSHApplication.onTrimMemory`). Enforcing a budget during normal
     * operation would silently delete history a user had every reason to
     * expect, which is a worse outcome than the memory use it would prevent.
     */
    fun trimTranscriptsToBudget(budgetBytes: Long, protectTabId: String?): Long {
        val sessions = terminalSessions()
        if (sessions.sumOf { (_, bridge) -> bridge.estimateTranscriptBytes() } <= budgetBytes) return 0L

        val lastActivity = getAllTabsSealed().associate { it.tabId to it.lastTerminalActivity() }
        val candidates = sessions
            .filter { (tabId, _) -> tabId != protectTabId }
            .sortedBy { (tabId, _) -> lastActivity[tabId] ?: 0L }

        // Only the trimmable sessions are counted against the budget. Including
        // the protected tab here would make the target unreachable whenever that
        // one tab is itself over budget, and the loop would then clear every
        // other tab's history without ever satisfying the condition it was
        // clearing them for.
        var total = candidates.sumOf { (_, bridge) -> bridge.estimateTranscriptBytes() }

        var freed = 0L
        for ((tabId, bridge) in candidates) {
            if (total <= budgetBytes) break
            val bytes = bridge.clearTranscript()
            if (bytes <= 0L) continue
            freed += bytes
            total -= bytes
            Logger.d("TabManager", "Trimmed ${bytes / 1024}KB of scrollback from tab $tabId")
        }
        return freed
    }

    /**
     * Add tab listener
     */
    fun addListener(listener: TabManagerListener) {
        listeners.add(listener)
    }

    /**
     * Remove tab listener
     */
    fun removeListener(listener: TabManagerListener) {
        listeners.remove(listener)
    }

    // Notification methods
    private fun notifyTabCreated(tab: SSHTab) {
        listeners.forEach { it.onTabCreated(tab) }
    }

    private fun notifyTabClosed(tab: SSHTab, index: Int) {
        listeners.forEach { it.onTabClosed(tab, index) }
    }

    private fun notifyGraphicalTabClosed(tab: Tab, index: Int) {
        listeners.forEach { it.onGraphicalTabClosed(tab, index) }
    }

    private fun notifyActiveTabChanged(index: Int) {
        listeners.forEach { it.onActiveTabChanged(index) }
    }

    private fun notifyTabConnectionStateChanged(tab: SSHTab, state: io.github.tabssh.ssh.connection.ConnectionState) {
        listeners.forEach { it.onTabConnectionStateChanged(tab, state) }
    }

    /**
     * Get tab count
     */
    fun getTabCount(): Int = synchronized(tabsLock) { tabs.size }

    /**
     * Move tab position
     */
    fun moveTab(fromIndex: Int, toIndex: Int) = synchronized(tabsLock) {
        if (fromIndex in 0 until tabs.size && toIndex in 0 until tabs.size) {
            val tab = tabs.removeAt(fromIndex)
            tabs.add(toIndex, tab)

            // Adjust active index
            when {
                activeTabIndex == fromIndex -> activeTabIndex = toIndex

                activeTabIndex in (minOf(fromIndex, toIndex) + 1)..maxOf(fromIndex, toIndex) -> {
                    activeTabIndex += if (fromIndex < toIndex) -1 else 1
                }
            }

            Logger.d("TabManager", "Moved tab from $fromIndex to $toIndex")
            publishTabs()
        }
    }

    /**
     * Get tab by index. SSH-only — returns `null` if the tab at that index
     * is a VNC tab. See [getTabSealed] for the VNC-aware equivalent.
     */
    fun getTab(index: Int): SSHTab? = (getTabSealed(index) as? Tab.Ssh)?.sshTab

    /** Get tab by index, whichever kind it is. */
    fun getTabSealed(index: Int): Tab? = synchronized(tabsLock) {
        if (index in 0 until tabs.size) tabs[index] else null
    }

    /**
     * Set active tab
     */
    fun setActiveTab(index: Int) {
        switchToTab(index)
    }

    /**
     * Switch to previous tab
     */
    fun switchToPreviousTab() = synchronized(tabsLock) {
        if (tabs.isNotEmpty()) {
            val prevIndex = if (activeTabIndex == 0) tabs.size - 1 else activeTabIndex - 1
            switchToTab(prevIndex)
        }
    }

    /**
     * Switch to next tab
     */
    fun switchToNextTab() = synchronized(tabsLock) {
        if (tabs.isNotEmpty()) {
            val nextIndex = (activeTabIndex + 1) % tabs.size
            switchToTab(nextIndex)
        }
    }

    /**
     * Switch to tab by number (1-based)
     */
    fun switchToTabNumber(number: Int) = synchronized(tabsLock) {
        val index = number - 1
        if (index in 0 until tabs.size) {
            switchToTab(index)
        }
    }

    /**
     * Close all tabs
     */
    fun closeAllTabs() = synchronized(tabsLock) {
        tabs.indices.reversed().forEach { index ->
            closeTab(index)
        }
    }

    /**
     * Persist the current tab list to the database so it can be restored
     * after a process death. Called from onPause() on Dispatchers.IO.
     * Upserts each live tab and removes any stale sessions for tabs that
     * are no longer open.
     */
    suspend fun saveTabState() {
        Logger.d("TabManager", "Saving tab states to database")
        val dao = database.tabSessionDao()
        val now = System.currentTimeMillis()
        val liveIds = mutableSetOf<String>()

        val connDao = database.connectionDao()
        // Snapshot: tabs is a plain ArrayList mutated on the main thread.
        // saveTabState runs on Dispatchers.IO; iterating the live list
        // races with addTab/closeTab and causes ConcurrentModificationException.
        // SSH-only for now — VncTab and ConsoleTab have no TabSession
        // row/restore path yet (both default to session-only, decided in
        // step 6b for console tabs to match VNC's existing behavior).
        // Index is taken from the full unified list so ordering stays
        // stable once VNC/console tabs are interspersed, rather than
        // renumbering around them.
        val snapshot = synchronized(tabsLock) { tabs.toList() }
        snapshot.forEachIndexed { index, entry ->
            val tab = (entry as? Tab.Ssh)?.sshTab ?: return@forEachIndexed
            liveIds.add(tab.tabId)

            // Guard: the TabSession FK requires the connection profile to exist
            // in the `connections` table. Ephemeral / quick-connect profiles are
            // created in-memory and never persisted, so inserting a session for
            // them would throw SQLITE_CONSTRAINT_FOREIGNKEY. Skip those tabs.
            val profileInDb = connDao.getConnectionById(tab.profile.id)
            if (profileInDb == null) {
                Logger.d("TabManager", "Skipping session save for ephemeral profile: ${tab.getDisplayTitle()}")
                return@forEachIndexed
            }

            val tabStats = tab.getConnectionStats()
            val tabSession = io.github.tabssh.storage.database.entities.TabSession(
                sessionId = tab.tabId,
                tabId = tab.tabId,
                connectionId = tab.profile.id,
                tabOrder = index,
                isActive = tab.isActive.value,
                terminalRows = tabStats.terminalRows,
                terminalCols = tabStats.terminalCols,
                terminalContent = tab.getTerminalContent(),
                // The real cursor position from the emulator. This used to
                // persist `terminalRows / 2` and a hardcoded column 0 — an
                // invented mid-screen position that had nothing to do with
                // where the cursor actually was.
                cursorRow = tab.termuxBridge.getCursorRow(),
                cursorCol = tab.termuxBridge.getCursorCol(),
                title = tab.getDisplayTitle(),
                lastActivity = tabStats.lastActivity,
                createdAt = now,
                environmentVars = "",
                workingDirectory = ""
            )
            val existing = dao.getSessionByTabId(tab.tabId)
            if (existing != null) {
                dao.updateSession(tabSession)
            } else {
                dao.insertSession(tabSession)
            }
            Logger.d("TabManager", "Saved tab: ${tab.getDisplayTitle()} (order=$index)")
        }

        // Remove sessions for tabs that are no longer open.
        val allSaved = dao.getAllTabs()
        allSaved.filter { it.tabId !in liveIds }.forEach { stale ->
            dao.deleteSession(stale)
        }

        Logger.i("TabManager", "Tab state persistence: ${snapshot.size} tab(s) saved")
    }

    /**
     * Cleanup resources
     */
    fun cleanup() {
        Logger.d("TabManager", "Cleaning up tab manager")
        tabObservers.values.forEach { it.cancel() }
        tabObservers.clear()
        panesTabObservers.values.forEach { it.cancel() }
        panesTabObservers.clear()
        val activeEntries: List<Tab>
        val parkedEntries: List<PanesTab>
        synchronized(tabsLock) {
            activeEntries = tabs.toList()
            parkedEntries = parkedPanesTabs.values.toList()
            tabs.clear()
            parkedPanesTabs.clear()
            publishTabs()
        }
        listeners.clear()
        // cleanup() also tears down each tab's connection scope, terminal
        // bridge, recorder writers and graphical transport. Keep that work
        // out of a caller's UI thread and outside tabsLock.
        ioScope.launch {
            activeEntries.forEach(::cleanupEntry)
            parkedEntries.forEach { panesTab ->
                try {
                    panesTab.cleanup()
                } catch (e: Exception) {
                    Logger.w("TabManager", "Parked panes cleanup failed: ${e.javaClass.simpleName}")
                }
            }
        }
    }

    private fun cleanupEntry(entry: Tab) {
        try {
            when (entry) {
                is Tab.Ssh -> entry.sshTab.cleanup()
                is Tab.Vnc -> entry.vncTab.cleanup()
                is Tab.Console -> entry.consoleTab.cleanup()
                is Tab.Panes -> entry.panesTab.cleanup()
            }
        } catch (e: Exception) {
            Logger.w("TabManager", "Tab cleanup failed: ${e.javaClass.simpleName}")
        }
    }
}

/**
 * Tab manager event listener
 */
interface TabManagerListener {
    fun onTabCreated(tab: SSHTab) {}
    fun onTabClosed(tab: SSHTab, index: Int) {}

    // Sealed-aware close callback for Vnc/Console tabs — the SSH-typed
    // onTabClosed can never carry them. Fired with the unified-list index
    // the tab occupied, matching onTabClosed's contract.
    fun onGraphicalTabClosed(tab: Tab, index: Int) {}
    fun onActiveTabChanged(index: Int) {}
    fun onTabConnectionStateChanged(tab: SSHTab, state: io.github.tabssh.ssh.connection.ConnectionState) {}
}
