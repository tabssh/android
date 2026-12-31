package io.github.tabssh.ui.activities

import android.annotation.SuppressLint
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.text.TextUtils
import android.view.ActionMode
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.AutoCompleteTextView
import android.widget.Button
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.flowWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.tabs.TabLayout
import com.google.android.material.tabs.TabLayoutMediator
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import io.github.tabssh.R
import io.github.tabssh.TabSSHApplication
import io.github.tabssh.crypto.storage.SecurePasswordManager
import io.github.tabssh.databinding.ActivityTabTerminalBinding
import io.github.tabssh.hypervisor.console.ConsoleDisconnectReason
import io.github.tabssh.hypervisor.vnc.VncBackgroundSessionStore
import io.github.tabssh.hypervisor.vnc.VncDirectConnector
import io.github.tabssh.network.ConnectionDiagnostic
import io.github.tabssh.protocols.mosh.MoshHandoff
import io.github.tabssh.protocols.mosh.MoshNativeClient
import io.github.tabssh.protocols.mosh.TermuxMoshLauncher
import io.github.tabssh.services.SSHConnectionService
import io.github.tabssh.services.SessionRecordingService
import io.github.tabssh.services.VncKeepAliveService
import io.github.tabssh.sftp.RemoteFileOpener
import io.github.tabssh.sftp.SFTPManager
import io.github.tabssh.ssh.HistoryFetcher
import io.github.tabssh.ssh.auth.AuthType
import io.github.tabssh.ssh.connection.ConnectionState
import io.github.tabssh.ssh.connection.SSHConnection
import io.github.tabssh.ssh.connection.SSHConnectionErrorInfo
import io.github.tabssh.ssh.connection.SSHErrorClassifier
import io.github.tabssh.ssh.connection.SSHErrorKind
import io.github.tabssh.ssh.connection.TelnetConnection
import io.github.tabssh.storage.database.entities.ConnectableHost
import io.github.tabssh.storage.database.entities.ConnectionProfile
import io.github.tabssh.storage.database.entities.ConnectionSettingsResolver
import io.github.tabssh.storage.database.entities.Macro
import io.github.tabssh.storage.database.entities.Snippet
import io.github.tabssh.storage.database.entities.Workspace
import io.github.tabssh.storage.registry.ConnectableHostRegistry
import io.github.tabssh.storage.registry.ConnectableHostResolver
import io.github.tabssh.sync.tombstone.TombstoneRecorder
import io.github.tabssh.terminal.TermuxBridge
import io.github.tabssh.terminal.gestures.PrefixParser
import io.github.tabssh.terminal.recording.AsciinemaCastWriter
import io.github.tabssh.terminal.recording.SessionRecorder
import io.github.tabssh.terminal.search.ScrollbackSearchController
import io.github.tabssh.themes.definitions.BuiltInThemes
import io.github.tabssh.ui.adapters.TerminalPagerAdapter
import io.github.tabssh.ui.dialogs.DialogFields
import io.github.tabssh.ui.keyboard.ConsoleKeyMapper
import io.github.tabssh.ui.keyboard.KeyboardKey
import io.github.tabssh.ui.keyboard.KeyboardLayoutManager
import io.github.tabssh.ui.keyboard.MultiRowKeyboardView
import io.github.tabssh.ui.tabs.ConsoleDisplayMode
import io.github.tabssh.ui.tabs.ConsoleTab
import io.github.tabssh.ui.tabs.PaneWindow
import io.github.tabssh.ui.tabs.PanesTab
import io.github.tabssh.ui.tabs.SSHTab
import io.github.tabssh.ui.tabs.Tab
import io.github.tabssh.ui.tabs.TabManager
import io.github.tabssh.ui.tabs.TabManagerListener
import io.github.tabssh.ui.tabs.VncTab
import io.github.tabssh.ui.tabs.connectionDisplayName
import io.github.tabssh.ui.tabs.connectionState
import io.github.tabssh.ui.tabs.shortTitle
import io.github.tabssh.ui.utils.ConnectableHostLabels
import io.github.tabssh.ui.utils.showSoftInputExplicitly
import io.github.tabssh.ui.views.PaletteDialog
import io.github.tabssh.ui.views.PerformanceOverlayView
import io.github.tabssh.ui.views.SpiceView
import io.github.tabssh.ui.views.TerminalView
import io.github.tabssh.ui.views.VncView
import io.github.tabssh.utils.ClipboardHelper
import io.github.tabssh.utils.NotificationHelper
import io.github.tabssh.utils.RecordingActions
import io.github.tabssh.utils.ShellCommandEscaper
import io.github.tabssh.utils.TerminalLinkClassifier
import io.github.tabssh.utils.ThrowableMapper
import io.github.tabssh.utils.VideoRecordingStorage
import io.github.tabssh.utils.logging.Logger
import io.github.tabssh.utils.recordConnection
import io.github.tabssh.utils.showAccessibleSnackbar
import io.github.tabssh.utils.showError
import io.github.tabssh.utils.showErrorSnackbar
import io.github.tabssh.utils.tabSSHApp
import java.util.Collections
import java.util.UUID
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

/**
 * Main terminal activity with tabbed SSH sessions
 * This is the core innovation of TabSSH - browser-style SSH tabs
 */
// `cont.resume(value, onCancellation)` (used in promptForPassword) is
// flagged @ExperimentalCoroutinesApi. Rather than tag every transitive
// caller, opt-in once at the class level.
@OptIn(ExperimentalCoroutinesApi::class)
class TabTerminalActivity : TabSSHActivity() {

    // Session screen: the drawer stays reachable from the toolbar hamburger but
    // never from an edge swipe, because the terminal itself needs edge gestures.
    override val drawerMode: DrawerMode = DrawerMode.TOOLBAR_ONLY

    companion object {
        // Delay before the menu's Show/Hide keyboard action so the activity window has regained focus.
        private const val KEYBOARD_ACTION_DELAY_MS = 250L

        // Shared instance for quick-connect embedded-profile JSON decoding —
        // creating a new Json{} per call is measurably slower under repeated use.
        private val quickConnectJson = Json { ignoreUnknownKeys = true }

        const val EXTRA_CONNECTION_PROFILE_ID = "connection_profile_id"
        const val EXTRA_CONNECTION_PROFILE = "connection_profile"
        const val EXTRA_PANE_GROUP_ID = "pane_group_id"
        const val EXTRA_AUTO_CONNECT = "auto_connect"

        // Issue #165 — used by the Connections-tab "Active Sessions" strip
        // to focus an already-running tab instead of (re)connecting. The
        // activity reads this in handleIntent(), looks up the tab in the
        // shared TabManager, and switches to its index.
        const val EXTRA_TAB_ID = "tab_id"

        // When true, bypass the reattach short-circuit in connectToProfile and always
        // open a brand-new tab. Set by ConnectionLauncher when the user explicitly
        // chooses "New connection" from the reattach dialog.
        const val EXTRA_FORCE_NEW = "force_new"

        // Preference key that persists whether the custom function-key bar is visible.
        const val PREF_KEY_BAR_VISIBLE = "key_bar_visible"

        // Set when the user explicitly shows the bar while a hardware keyboard is
        // attached. Auto-hiding on HW-keyboard attach is only a default guess, and
        // it guesses wrong on tablets whose cover/Bluetooth keyboard is reported
        // even when the user still wants the CTRL/ALT/ESC row. This flag records
        // that the user overruled the guess, so the bar stays put.
        const val PREF_KEY_BAR_SHOW_WITH_HW = "key_bar_show_with_hw"

        // Set by LinkHandlerActivity for a tapped sftp:// link: once the transient
        // quick-connect profile embedded in this intent finishes connecting, open
        // SFTPActivity at this remote path instead of just landing on the terminal.
        // Never set for normal (non-link) connects.
        const val EXTRA_OPEN_SFTP_PATH = "open_sftp_path"

        // Custom-keyboard-bar key ids handled as activity-level actions rather
        // than terminal/console input — handleCustomKeyPress() never routes
        // these to sendConsoleKeyPress() even on a graphical console tab.
        private val CONSOLE_BAR_ACTION_KEY_IDS = setOf(
            "PASTE",
            "CLIPBOARD",
            "MENU",
            "TOGGLE",
            "STOP_RECORDING",
            "PREFIX"
        )

        fun createIntent(
            context: Context,
            profile: ConnectionProfile,
            autoConnect: Boolean = true,
            forceNew: Boolean = false
        ): Intent = Intent(context, TabTerminalActivity::class.java).apply {
            putExtra(EXTRA_CONNECTION_PROFILE_ID, profile.id)
            // Also embed the full profile as JSON so unsaved (quick-connect) profiles work
            putExtra(
                EXTRA_CONNECTION_PROFILE,
                Json.encodeToString(ConnectionProfile.serializer(), profile)
            )
            putExtra(EXTRA_AUTO_CONNECT, autoConnect)
            if (forceNew) putExtra(EXTRA_FORCE_NEW, true)
        }
    }

    private lateinit var binding: ActivityTabTerminalBinding
    private lateinit var app: TabSSHApplication
    private lateinit var tabManager: TabManager

    // file:// "Open" round trip for tapped file:// terminal links (see
    // showRemoteFileDialog). Constructed here, before onCreate finishes, so
    // it can observe this activity's lifecycle for the post-edit resume
    // check.
    private val remoteFileOpener = RemoteFileOpener(this) {
        tabSSHApp.preferencesManager.getFileOpenSizeLimitMb()
    }

    /**
     * Set to `true` while a Reconnect-from-disconnect-dialog flow is in
     * flight. The reconnect path must close the dead tab before opening
     * the new one (so the strip slot is reused), but `closeTab` drives
     * `onTabClosed` → `if (count == 0) finish()` — which would tear
     * down this activity AND cancel the just-launched reconnect
     * coroutine via lifecycleScope. With this flag set, the
     * onTabClosed handler skips the auto-finish; the reconnect
     * coroutine clears the flag in its finally{} and finishes the
     * activity itself if the connection failed and no tabs remain.
     *
     * @Volatile because onTabClosed posts to the main looper but the
     * flip happens from coroutine continuations that may run on
     * worker threads.
     */
    @Volatile private var isReconnecting = false

    /**
     * Profile IDs with a Retry currently in flight from the SSH
     * connection-error dialog — guards against a user hammering Retry and
     * spawning overlapping connect attempts against a down host.
     */
    private val sshRetryInFlight = mutableSetOf<String>()

    /**
     * Consecutive connect-failure count per profile ID, used only
     * to escalate the Retry delay after the second straight failure. Reset
     * to zero (key removed) the moment that profile connects successfully.
     */
    private val sshRetryFailureStreak = mutableMapOf<String, Int>()

    /**
     * Profile IDs for which a silent mosh→SSH fallback has already been
     * attempted in the current activity lifetime. Prevents a fallback loop
     * if SSH itself also fails — the second failure goes to the normal
     * reconnect dialog instead of looping back into another silent retry.
     * In-memory only: a fresh activity (or app restart) gets a clean slate
     * so the user can retry mosh later (e.g. after switching networks).
     */
    private val moshFallbackAttempted: MutableSet<String> = Collections.synchronizedSet(mutableSetOf())

    // True when this onCreate invocation is a config-change recreation (e.g. rotation).
    // Used to suppress "Reattached" toasts that would fire on every rotate.
    private var isRecreated = false

    // Held as a field so onDestroy can call tabManager.removeListener — see
    // setupTabManager() for the construction site and the leak rationale.
    private var tabManagerListener: TabManagerListener? = null
    private var sessionWarningListener: io.github.tabssh.ssh.connection.SessionManagerListener? = null

    // Session video recorder — MediaProjection consent
    // flow + per-tab recording state. Registered as a field so the launcher
    // is available before onCreate reaches STARTED, per the
    // registerForActivityResult contract.
    private val mediaProjectionManager: MediaProjectionManager by lazy {
        getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
    }
    private val screenRecordLauncher: ActivityResultLauncher<Intent> =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val tab = pendingRecordingTab
            val includeCast = pendingRecordingIncludeCast
            pendingRecordingTab = null
            val projectionData = result.data
            if (result.resultCode != Activity.RESULT_OK || projectionData == null || tab == null) {
                showErrorSnackbar(message = getString(R.string.video_recording_permission_denied))
                return@registerForActivityResult
            }
            beginVideoRecording(tab, result.resultCode, projectionData, includeCast)
        }
    private var pendingRecordingTab: Tab? = null
    private var pendingRecordingIncludeCast: Boolean = false

    // Id of the tab currently being video-recorded (any tab type — full-screen
    // capture is type-agnostic) and, when the SSH-only "Video + Terminal
    // Cast" option was chosen, the SSHTab whose castWriter needs tearing down
    // on stop. Both cleared together in stopVideoRecording().
    private var recordingTabId: String? = null
    private var recordingSshTabRef: SSHTab? = null
    private var recordingVideoFilename: String? = null
    private var recordingCastFilename: String? = null

    // Local broadcast receiver for SessionRecordingService self-stops (cap
    // hit, MediaProjection revoked from the system status bar) so the UI
    // resets even when the stop didn't originate from this Activity's own
    // stopVideoRecording() call.
    private var recordingStoppedReceiver: BroadcastReceiver? = null

    // UI components
    private var terminalView: TerminalView? = null
    private var viewPager: ViewPager2? = null
    private var pagerAdapter: TerminalPagerAdapter? = null
    private var tabLayoutMediator: TabLayoutMediator? = null
    private var swipeEnabled: Boolean = true

    // Edge-zone swipe: when > 0, a horizontal tab swipe only starts if the
    // finger goes down within this many pixels of the left or right edge;
    // touches that begin in the middle fall through to the terminal (so
    // vim/tmux horizontal gestures and text selection aren't hijacked). 0
    // disables the gate (swipe from anywhere, legacy behaviour). Set from
    // the "ui.swipe_edge_dp" preference in setupTerminalView().
    private var tabSwipeEdgePx: Int = 0

    // True only while text selection is active — fully suspends swipe
    // regardless of where the finger goes down (see edge-zone listener).
    private var swipeSuspendedForSelection: Boolean = false

    // Per-gesture state for the edge-zone reject feedback (haptic + glow) in
    // applyEdgeSwipeGate() — a mid-screen swipe that gets rejected by the
    // edge-zone check otherwise fails completely silently, which reads as
    // "broken" rather than "by design". Down coords are raw (screen-space)
    // because the gate runs in dispatchTouchEvent. Reset on every ACTION_DOWN.
    private var edgeGateDownX: Float = 0f
    private var edgeGateDownY: Float = 0f
    private var edgeGateRejectedForGesture: Boolean = false
    private var edgeGateFeedbackFiredForGesture: Boolean = false

    // Set to true while updateViewPagerAdapter() is swapping the adapter.
    // ViewPager2 fires onPageSelected(0) when a new adapter is assigned
    // (it resets to page 0), and setCurrentItem() fires onPageSelected for
    // the target page. Both callbacks queue onActiveTabChanged handlers that
    // fight each other and produce a bounce loop. Suppressing both during
    // the swap and re-syncing TabManager once manually breaks the cycle.
    private var isUpdatingAdapter = false

    // Performance overlay
    private var performanceOverlay: PerformanceOverlayView? = null
    private var performanceUpdateJob: Job? = null

    // Custom keyboard
    private var customKeyboardVisible: Boolean = true

    /** Coroutine that mirrors the active tab's multiplexer StateFlow to the PREFIX key visual state. */
    private var multiplexerObserverJob: Job? = null

    /**
     * True while the PREFIX key is "armed" — user tapped it once and is about
     * to tap the tmux/screen command key. A second tap on PRE cancels (disarms)
     * without sending anything. Any other key tap sends the prefix then the key.
     * Mirrors the latch behaviour of CTL/ALT on the keyboard bar.
     */
    private var prefixArmed = false

    /**
     * The multiplexer type string that was active when [prefixArmed] was set.
     * Stored so the arm-handler can recall it without querying the tab again
     * (the tab's detection state could theoretically change between arm and fire).
     */
    private var prefixArmedType: String? = null

    /**
     * Latched CTL/ALT/SFT id (bar's [MultiRowKeyboardView] modifier state)
     * pending for the next key sent to a graphical console tab (RFB/SPICE).
     * TerminalView tracks its own pending-modifier state internally
     * ([TerminalView.setPendingModifier]); VncView/SpiceView have no such
     * concept, so [sendConsoleKeyPress] brackets the next key with this
     * modifier and clears it — same one-shot-latch contract as the
     * terminal path.
     */
    private var consolePendingModifier: String? = null

    // Find-in-scrollback
    private var searchController: ScrollbackSearchController? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        Logger.d("TabTerminalActivity", "onCreate")
        isRecreated = savedInstanceState != null

        app = tabSSHApp
        binding = ActivityTabTerminalBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupToolbar()
        setupTabManager()
        setupSessionWarnings()
        setupTabLayout()
        setupTerminalView()
        // NEW: Edge tap gestures for menu/toolbar
        setupTerminalGestures()
        setupFunctionKeys()
        setupCustomKeyboard()
        setupPerformanceOverlay()
        setupBackPressHandler()
        setupMenuFab()
        // NEW: Bottom toolbar setup
        setupBottomActionBar()
        setupSearchOverlay()
        applyTerminalUiPrefs()
        // Host-key verification dialogs are wired application-wide via
        // TabSSHApplication.wireGlobalHostKeyCallbacks(). The previous
        // per-activity setup was kept around briefly while migrating; it
        // was redundant once the central wiring landed and is now removed.

        // Handle intent
        handleIntent(intent)

        registerRecordingStoppedReceiver()

        Logger.i("TabTerminalActivity", "Terminal activity created")
    }

    /**
     * Resets the "Record Video" button/toast state when
     * [SessionRecordingService] stops itself (recording cap hit, or the
     * system's own "Stop sharing" projection control) rather than via this
     * Activity's [stopVideoRecording]. Local broadcast, same process only.
     */
    private fun registerRecordingStoppedReceiver() {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent?.getBooleanExtra(SessionRecordingService.EXTRA_RECORDING_SAVED, false) != true) {
                    recordingVideoFilename = null
                }
                recordingSshTabRef?.let { sshTab ->
                    sshTab.castWriter?.stopRecording()
                    sshTab.castWriter = null
                }
                recordingSshTabRef = null
                recordingTabId = null
                Snackbar.make(findViewById<android.view.View>(android.R.id.content), getString(R.string.video_recording_stopped), Snackbar.LENGTH_SHORT).show()
                offerShareForFinishedRecording()
            }
        }
        recordingStoppedReceiver = receiver
        val filter = IntentFilter(SessionRecordingService.ACTION_RECORDING_STOPPED)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(receiver, filter)
        }
    }

    // singleTop: new intent arrives while this instance is at the top of the
    // stack (e.g. notification tap, widget tap, or MainActivity re-launching
    // while the terminal is already visible). Route through handleIntent() so
    // the reattach short-circuit in connectToProfile() fires as usual.
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun setupBackPressHandler() {
        // BACK handler reads IME visibility via WindowInsetsCompat at
        // press-time (see handleBackToMainActivity). An earlier
        // OnGlobalLayoutListener that mirrored IME state into a field
        // was removed — the field was never read, and the listener fired
        // on every layout pass while the activity was alive.
        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    Logger.i("TabTerminalActivity", "BACK pressed — handler invoked")
                    handleBackToMainActivity()
                }
            }
        )
    }

    /**
     * BACK behaviour: hide IME if shown, otherwise surface MainActivity and
     * finish this activity. SSH tabs and their TermuxBridges survive because
     * onDestroy() no longer calls tabManager.cleanup() — the TabManager is
     * Application-scoped and outlives any individual activity instance. The
     * next TabTerminalActivity (started from MainActivity or a notification)
     * picks the tabs back up in setupTabManager() and rebinds the ViewPager.
     *
     * REORDER_TO_FRONT on the MainActivity intent handles the edge case where
     * MainActivity is not already in the back stack (e.g. launched from a
     * widget) — it brings or creates a MainActivity instead of leaving a
     * blank back stack after finish().
     */
    private fun handleBackToMainActivity() {
        // Dismiss the search overlay first if it is visible.
        val sc = searchController
        if (sc != null && sc.isVisible) {
            sc.dismiss()
            Logger.d("TabTerminalActivity", "BACK: dismissed search overlay")
            return
        }

        val terminalView = getActiveTerminalView()
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE)
            as InputMethodManager
        // Snapshot the mutable terminalView ref so a concurrent assignment
        // (tab swap on a different thread) cannot null it between the IME
        // visibility check and hideSoftInputFromWindow().
        val tv = terminalView
        if (tv != null) {
            val imeShown = ViewCompat.getRootWindowInsets(tv)
                ?.isVisible(WindowInsetsCompat.Type.ime()) == true
            if (imeShown) {
                imm.hideSoftInputFromWindow(tv.windowToken, 0)
                Logger.d("TabTerminalActivity", "BACK: hid IME, staying in terminal")
                return
            }
        }

        Logger.i(
            "TabTerminalActivity",
            "BACK: finishing activity, ${tabManager.getTabCount()} tab(s) survive in TabManager"
        )
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        }
        startActivity(intent)
        finish()
    }

    private fun setupToolbar() {
        setSupportActionBar(binding.toolbar)
        supportActionBar?.apply {
            title = getString(R.string.settings_terminal)
        }
    }

    private fun setupTabManager() {
        // Use the Application-scoped TabManager so tabs survive activity
        // destruction. Back-button finishes the activity but the SSH
        // session was already pooled in SSHSessionManager (prior fix), so
        // the only thing missing for true reattach was a TabManager that
        // also outlives the activity. Now the activity is a *view* over
        // the shared tab list, not its owner — recreating the activity
        // rebinds existing TermuxBridges to fresh TerminalViews, and the
        // emulator buffer (which lives on the bridge) shows up restored.
        //
        // `ui_max_tabs` is read by the app-scoped manager on every limit
        // check (the provider in TabSSHApplication), so it applies live.
        tabManager = app.tabManager

        // Stored as a field (not anonymous-inline) so onDestroy can call
        // tabManager.removeListener(it). Anonymous listeners hold an
        // implicit `this@TabTerminalActivity` reference and prevented the
        // activity from being collected across reconnect cycles.
        val listener = object : TabManagerListener {
            override fun onTabCreated(tab: SSHTab) {
                Handler(Looper.getMainLooper()).post {
                    addTabToUI(tab)
                    Logger.d("TabTerminalActivity", "Tab created: ${tab.profile.getDisplayName()}")
                }
            }

            override fun onTabClosed(tab: SSHTab, index: Int) {
                Handler(Looper.getMainLooper()).post {
                    if (tab.tabId == splitOwnerTabId) closeSplitPane()
                    // Auto-stop an in-flight video recording if the closed
                    // tab is the one being recorded — see stopVideoRecording.
                    if (tab.tabId == recordingTabId) {
                        stopVideoRecording(tabClosed = true)
                    }

                    // Drop any cached remote history for this tab so the map
                    // does not grow without bound across many open/close cycles.
                    historyCache.remove(tab.tabId)
                    removeTabFromUI(index)

                    // Release the SSH session in SSHSessionManager once
                    // the last tab for this profile is gone. Without
                    // this, the foreground-service "N active sessions"
                    // notification stays stuck — `SSHTab.disconnect()`
                    // closes only the per-tab channel; the underlying
                    // Session is owned by SSHSessionManager and lives
                    // on until something explicitly calls
                    // closeConnection(). closeConnection() fires both
                    // onConnectionClosed (service recomputes count)
                    // AND onConnectionStateChanged(..., DISCONNECTED)
                    // (wireGlobalNotifications swaps the "Connected to
                    // X" toast for "Disconnected from X").
                    // getAllTabs() used to back this check, but it is
                    // SSH-only-filtered and blind to Panes-tab windows on
                    // the same profile — closing this tab could release a
                    // connection a Panes window elsewhere was still using.
                    // isProfileInUse() walks every tab kind, including
                    // Panes windows. Safe here without an `exclude`: this
                    // tab was already removed from tabManager's live list
                    // (closeTab() removes before firing onTabClosed) by
                    // the time this callback runs.
                    val profileId = tab.profile.id
                    val anyRemaining = tabManager.isProfileInUse(profileId)
                    if (!anyRemaining) {
                        // closeConnection is now suspend — dispatch to IO so
                        // the Handler.post callback (Main thread) doesn't block
                        // on JSch session teardown.
                        lifecycleScope.launch(Dispatchers.IO) {
                            try {
                                app.sshSessionManager.closeConnection(profileId)
                            } catch (e: Exception) {
                                Logger.w("TabTerminalActivity", "Failed to release SSH session for $profileId on tab close", e)
                            }
                        }
                    }

                    // Close activity if no tabs remain — UNLESS we're
                    // mid-reconnect, in which case a new tab is about to
                    // be created. See `isReconnecting` doc.
                    if (tabManager.getTabCount() == 0 && !isReconnecting) {
                        finish()
                    }
                }
            }

            override fun onGraphicalTabClosed(tab: Tab, index: Int) {
                // Vnc/Console counterpart of onTabClosed: rebuild the pager
                // and finish when the last tab is gone. Centralised here so a
                // close initiated OUTSIDE this activity (the notification-shade
                // Disconnect action) updates the UI exactly like a toolbar
                // close — closeConsoleTab no longer does its own UI work.
                Handler(Looper.getMainLooper()).post {
                    if (isFinishing || isDestroyed) return@post
                    if (tab.tabId == splitOwnerTabId) closeSplitPane()
                    // The PRE key's remembered multiplexer is tab-scoped —
                    // drop it with the tab so a recycled id can't inherit it.
                    consoleMultiplexerType.remove(tab.tabId)
                    // Auto-stop an in-flight video recording if the closed
                    // tab is the one being recorded — see stopVideoRecording.
                    if (tab.tabId == recordingTabId) {
                        stopVideoRecording(tabClosed = true)
                    }
                    removeTabFromUI(index)
                    if (tabManager.getTabCount() == 0 && !isReconnecting) {
                        finish()
                    }
                }
            }

            override fun onActiveTabChanged(index: Int) {
                Handler(Looper.getMainLooper()).post {
                    // Guard against the swipe feedback loop: when the user swiped
                    // to this page, onPageSelected already fired and ViewPager is
                    // settled on the target. Calling setCurrentItem here would
                    // re-fire onPageSelected → tabManager.switchToTab → this
                    // callback → setCurrentItem indefinitely. Skip the pager move
                    // if it's already on the requested page — but the per-tab UI
                    // sync (PREFIX key visual/latch, recording indicator, focus)
                    // must still run either way, since a real swipe only goes
                    // through this path and previously got skipped entirely by
                    // this guard, leaving the PREFIX key showing the previous
                    // tab's enable/armed state after every swipe.
                    if (viewPager?.currentItem != index) {
                        switchToTab(index)
                    } else {
                        syncActiveTabUi(index)
                    }
                }
            }

            override fun onTabConnectionStateChanged(tab: SSHTab, state: ConnectionState) {
                Handler(Looper.getMainLooper()).post {
                    updateTabIcon(tab, state)
                    // TalkBack gets no spoken feedback on connect
                    // outcomes otherwise — only announce the visible tab's
                    // terminal transitions (CONNECTED/ERROR), never the
                    // transient CONNECTING/AUTHENTICATING states, and never
                    // a background tab the user isn't looking at.
                    if (tab === tabManager.getActiveTab() &&
                        (state == ConnectionState.CONNECTED || state == ConnectionState.ERROR)
                    ) {
                        val label = tab.profile.getDisplayName()
                        val stateText = if (state == ConnectionState.CONNECTED) {
                            getString(R.string.status_connected)
                        } else {
                            getString(R.string.accessibility_connection_error)
                        }
                        showAccessibleSnackbar(getString(R.string.accessibility_announce_tab_state, label, stateText))
                    }
                }
            }
        }
        tabManagerListener = listener
        tabManager.addListener(listener)

        // VNC/SPICE tabs have no TabManagerListener coverage (it is SSH-typed
        // by design) — wire their close-policy observers separately.
        wireConsoleClosePolicy()

        // Pick up tabs that already exist in the shared manager — they
        // were created by a previous activity instance and outlived its
        // destruction. The listener's onTabCreated only fires for NEW
        // tabs (post-addListener), so existing ones need an explicit
        // rebuild or the ViewPager renders empty until the user creates
        // one. Calling updateViewPagerAdapter() once is enough — it
        // pulls the whole tab list from the shared manager.
        //
        // Posted (not called inline) so the ViewPager + TabLayout are
        // fully attached to the window first; addTabToUI's update path
        // touches both.
        // Sealed list, not getAllTabs() — that one returns SSH tabs only, so an
        // activity launched for a VNC/SPICE tab (VncHostsActivity creates the tab
        // then starts this activity) saw an empty list, skipped the adapter
        // rebuild, and left the console page unbound — RfbClient.start() is only
        // called from the pager's bind, so the framebuffer stayed black.
        val existingTabs = tabManager.getAllTabsSealed()
        if (existingTabs.isNotEmpty()) {
            Logger.i(
                "TabTerminalActivity",
                "Reattaching to ${existingTabs.size} existing tab(s) from shared TabManager"
            )
            Handler(Looper.getMainLooper()).post {
                updateViewPagerAdapter()
            }
        }
    }

    private fun setupSessionWarnings() {
        val listener = object : io.github.tabssh.ssh.connection.SessionManagerListener {
            override fun onConnectionWarning(profileId: String, message: String) {
                Handler(Looper.getMainLooper()).post {
                    if (!isFinishing && !isDestroyed && tabManager.isProfileInUse(profileId)) {
                        Snackbar.make(binding.root, message, Snackbar.LENGTH_LONG).show()
                    }
                }
            }
        }
        sessionWarningListener = listener
        app.sshSessionManager.addListener(listener)
    }

    private fun setupMenuFab() {
        binding.fabMenu.setOnClickListener {
            showTerminalMenu()
        }
    }

    /**
     * Setup bottom action bar with slide-up functionality
     */
    private fun setupBottomActionBar() {
        // `show_bottom_nav` preference (default false). Per UX feedback the
        // bar sandwiched between the custom multi-row keyboard and the Android
        // keyboard felt redundant — same actions are reachable from the
        // terminal long-press menu. Users who liked it can re-enable it in
        // Settings → Terminal → Custom Keyboard → Show bottom nav bar.
        val persistent = app.preferencesManager.isShowBottomNav()
        binding.bottomActionBar.visibility = if (persistent) View.VISIBLE else View.GONE

        binding.btnKeyboard.setOnClickListener {
            toggleKeyboard()
            if (!persistent) hideBottomActionBar()
        }
        binding.btnSnippets.setOnClickListener {
            showSnippetsDialog()
            if (!persistent) hideBottomActionBar()
        }
        binding.btnFiles.setOnClickListener {
            openFileManager()
            if (!persistent) hideBottomActionBar()
        }
        binding.btnPaste.setOnClickListener {
            pasteFromClipboard()
            if (!persistent) hideBottomActionBar()
        }
        binding.btnMenu.setOnClickListener {
            showTerminalMenu()
            if (!persistent) hideBottomActionBar()
        }
    }

    /**
     * Setup edge tap gestures for showing UI elements. Lint flags this
     * as ClickableViewAccessibility because we can't override
     * performClick() on a CoordinatorLayout instance we didn't subclass —
     * we delegate via `v.performClick()` inside the listener instead,
     * which is the framework-recommended fallback.
     */
    @SuppressLint("ClickableViewAccessibility")
    private fun setupTerminalGestures() {
        // Get the root view
        val rootView = binding.root

        rootView.setOnTouchListener { v, event ->
            if (event.action == MotionEvent.ACTION_DOWN) {
                val x = event.x
                val y = event.y
                val width = rootView.width
                val height = rootView.height

                // Tap on left edge (first 10%) shows menu FAB temporarily
                if (x < width * 0.1f && y < height * 0.5f) {
                    showMenuFabTemporarily()
                    v.performClick()
                    return@setOnTouchListener true
                }

                // Tap on bottom edge (last 10%) shows bottom action bar
                if (y > height * 0.9f) {
                    toggleBottomActionBar()
                    v.performClick()
                    return@setOnTouchListener true
                }
            }
            false
        }
    }

    private fun showMenuFabTemporarily() {
        // Fallback for users who've hidden the multi-row keyboard bar
        // (the primary menu entry is the ☰ key there). Edge tap on the
        // top-left reveals the FAB for 3 seconds; tapping the FAB opens
        // the same bottom-sheet menu the keyboard key opens.
        //
        // Use View.postDelayed so the queued runnable is dropped automatically
        // when the view is detached (activity destroyed) — a Handler on the
        // main Looper would keep firing into a dead activity and leak the
        // binding reference for the full 3-second window.
        binding.fabMenu.visibility = View.VISIBLE
        binding.fabMenu.postDelayed({
            if (!isFinishing && !isDestroyed) {
                binding.fabMenu.visibility = View.GONE
            }
        }, 3000)
    }

    private fun toggleBottomActionBar() {
        if (binding.bottomActionBar.visibility == View.VISIBLE) {
            hideBottomActionBar()
        } else {
            showBottomActionBar()
        }
    }

    private fun showBottomActionBar() {
        binding.bottomActionBar.visibility = View.VISIBLE

        // Auto-hide after 5 seconds. View.postDelayed (not Handler) so the
        // runnable is dropped when the view detaches on activity destroy.
        binding.bottomActionBar.postDelayed({
            if (!isFinishing && !isDestroyed) hideBottomActionBar()
        }, 5000)
    }

    private fun hideBottomActionBar() {
        binding.bottomActionBar.visibility = View.GONE
    }

    private fun showTerminalMenu() {
        val bottomSheet = BottomSheetDialog(this)
        val view = layoutInflater.inflate(R.layout.bottom_sheet_terminal_menu, null)

        // Snapshot tab state at open time so the list is stable while the sheet is open.
        // getAllTabsSealed() (not the SSH-only getAllTabs()) so VNC/console/
        // Panes tabs all show up here too — getActiveTabIndex() is already
        // an index into this same unified list, so this also fixes the
        // active-row highlight being wrong whenever a non-SSH tab preceded
        // the active one.
        val tabs = tabManager.getAllTabsSealed()
        val activeIndex = tabManager.getActiveTabIndex()

        // Connection-identity labels, not raw OSC tab titles — a mosh/shell
        // -set title (e.g. mosh's own "[mosh]" placeholder) doesn't tell the
        // user which host a row is, so this list shows the same profile-
        // name/user@host label as the Active sub-tab's session strip
        // (see Tab.connectionDisplayName doc). Same "(#N)" disambiguation
        // for multiple tabs to the same-looking label.
        val rawLabels = tabs.map { it to it.connectionDisplayName() }
        val labelOccurrences = rawLabels.groupingBy { it.second }.eachCount()
        val labelSeen = mutableMapOf<String, Int>()
        val tabLabels = rawLabels.associate { (tab, label) ->
            val total = labelOccurrences[label] ?: 1
            val finalLabel = if (total > 1) {
                val n = (labelSeen[label] ?: 0) + 1
                labelSeen[label] = n
                getString(R.string.connections_session_duplicate_fmt, label, n)
            } else {
                label
            }
            tab.tabId to finalLabel
        }

        // Build the tab rows programmatically inside the RecyclerView.
        val tabsRecyclerView = view.findViewById<RecyclerView>(R.id.tabs_recycler_view)
        tabsRecyclerView.layoutManager = LinearLayoutManager(this)
        tabsRecyclerView.isNestedScrollingEnabled = false

        val tabAdapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

            inner class TabRowHolder(val row: LinearLayout) : RecyclerView.ViewHolder(row)

            override fun onCreateViewHolder(
                parent: ViewGroup,
                viewType: Int
            ): RecyclerView.ViewHolder {
                val ctx = parent.context

                // Outer row: horizontal LinearLayout, 48dp min height, 16dp horizontal padding.
                val row = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    minimumHeight = ctx.resources.getDimensionPixelSize(R.dimen.min_touch_target)
                    val horizontalPadding = ctx.resources.getDimensionPixelSize(R.dimen.space_md)
                    setPadding(horizontalPadding, 0, horizontalPadding, 0)
                    gravity = Gravity.CENTER_VERTICAL
                    isClickable = true
                    isFocusable = true
                    val rippleAttrs = intArrayOf(android.R.attr.selectableItemBackground)
                    val typedArray = ctx.obtainStyledAttributes(rippleAttrs)
                    background = typedArray.getDrawable(0)
                    typedArray.recycle()
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                }

                // State dot icon: 20×20dp.
                val stateIconSize = ctx.resources.getDimensionPixelSize(R.dimen.icon_size_action)
                val stateIcon = ImageView(ctx).apply {
                    id = View.generateViewId()
                    layoutParams = LinearLayout.LayoutParams(
                        stateIconSize,
                        stateIconSize
                    ).also { it.marginEnd = ctx.resources.getDimensionPixelSize(R.dimen.space_12dp) }
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }

                // Tab name label: takes all remaining horizontal space.
                val nameLabel = TextView(ctx).apply {
                    id = View.generateViewId()
                    layoutParams = LinearLayout.LayoutParams(
                        0,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        1f
                    )
                    textSize = 16f
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    val textColorAttrs = intArrayOf(android.R.attr.textColorPrimary)
                    val ta = ctx.obtainStyledAttributes(textColorAttrs)
                    setTextColor(ta.getColorStateList(0))
                    ta.recycle()
                }

                // Right-side status icon: 16×16dp, visible only to distinguish active vs navigable.
                val rightIconSize = ctx.resources.getDimensionPixelSize(R.dimen.icon_size_small)
                val rightIcon = ImageView(ctx).apply {
                    id = View.generateViewId()
                    layoutParams = LinearLayout.LayoutParams(
                        rightIconSize,
                        rightIconSize
                    ).also { it.marginStart = ctx.resources.getDimensionPixelSize(R.dimen.space_sm) }
                    scaleType = ImageView.ScaleType.FIT_CENTER
                }

                row.addView(stateIcon)
                row.addView(nameLabel)
                row.addView(rightIcon)

                // Tag the child views by position index so onBindViewHolder can find them.
                row.tag = Triple(stateIcon, nameLabel, rightIcon)
                return TabRowHolder(row)
            }

            override fun onBindViewHolder(
                holder: RecyclerView.ViewHolder,
                position: Int
            ) {
                val tab = tabs[position]
                val rowHolder = holder as TabRowHolder
                val ctx = rowHolder.row.context
                // A stale/unexpected tag must not crash the row —
                // skip binding this row's icons/label rather than throwing a
                // ClassCastException.
                val tagTriple = rowHolder.row.tag as? Triple<*, *, *>
                val stateView = tagTriple?.first as? ImageView
                val nameView = tagTriple?.second as? TextView
                val rightView = tagTriple?.third as? ImageView
                if (stateView == null || nameView == null || rightView == null) {
                    Logger.w("TabTerminalActivity", "Tab row tag mismatch at position $position — skipping bind")
                    return
                }
                val isActive = position == activeIndex

                // Connection-state dot with semantic tint. connectionState()
                // is a unified extension covering all four Tab variants
                // (Ssh/Vnc/Console/Panes) — see Tab.kt.
                val connectionState = tab.connectionState()
                when (connectionState) {
                    ConnectionState.CONNECTED -> {
                        stateView.setImageResource(R.drawable.ic_connected)
                        stateView.imageTintList = ColorStateList.valueOf(
                            ContextCompat.getColor(ctx, R.color.status_success)
                        )
                        stateView.contentDescription = getString(R.string.status_connected)
                    }

                    ConnectionState.CONNECTING -> {
                        stateView.setImageResource(R.drawable.ic_connecting)
                        stateView.imageTintList = ColorStateList.valueOf(
                            ContextCompat.getColor(ctx, R.color.status_warning)
                        )
                        stateView.contentDescription = getString(R.string.accessibility_connecting)
                    }

                    ConnectionState.AUTHENTICATING -> {
                        stateView.setImageResource(R.drawable.ic_connecting)
                        stateView.imageTintList = ColorStateList.valueOf(
                            ContextCompat.getColor(ctx, R.color.status_warning)
                        )
                        stateView.contentDescription = getString(R.string.accessibility_authenticating)
                    }

                    ConnectionState.ERROR -> {
                        stateView.setImageResource(R.drawable.ic_error)
                        stateView.imageTintList = ColorStateList.valueOf(
                            ContextCompat.getColor(ctx, R.color.status_error)
                        )
                        stateView.contentDescription = getString(R.string.accessibility_connection_error)
                    }

                    ConnectionState.DISCONNECTED -> {
                        stateView.setImageResource(R.drawable.ic_disconnect)
                        val onSurfaceVariantAttrs = intArrayOf(com.google.android.material.R.attr.colorOnSurfaceVariant)
                        val ta = ctx.obtainStyledAttributes(onSurfaceVariantAttrs)
                        stateView.imageTintList = ta.getColorStateList(0)
                        ta.recycle()
                        stateView.contentDescription = getString(R.string.status_disconnected)
                    }
                }

                // Tab name: bold when active. Connection-identity label, not
                // the tab strip's shortTitle() — see the tabLabels doc above.
                val displayName = tabLabels.getValue(tab.tabId)
                nameView.text = displayName
                nameView.setTypeface(
                    nameView.typeface,
                    if (isActive) Typeface.BOLD else Typeface.NORMAL
                )
                // Content description for the whole row assists TalkBack.
                val stateDesc = stateView.contentDescription
                rowHolder.row.contentDescription =
                    "$displayName, $stateDesc${if (isActive) getString(R.string.terminal_tab_row_active_suffix) else ""}"

                // Right icon: filled checkmark for active row, chevron for others.
                if (isActive) {
                    rightView.setImageResource(R.drawable.ic_connected)
                    rightView.imageTintList = ColorStateList.valueOf(
                        ContextCompat.getColor(ctx, R.color.status_success)
                    )
                    rightView.visibility = View.VISIBLE
                    rightView.contentDescription = getString(R.string.terminal_tab_row_active)
                } else {
                    rightView.setImageResource(R.drawable.ic_forward)
                    val onSurfaceVariantAttrs = intArrayOf(com.google.android.material.R.attr.colorOnSurfaceVariant)
                    val ta = ctx.obtainStyledAttributes(onSurfaceVariantAttrs)
                    rightView.imageTintList = ta.getColorStateList(0)
                    ta.recycle()
                    rightView.visibility = View.VISIBLE
                    rightView.contentDescription = null
                }

                rowHolder.row.setOnClickListener {
                    // Switch by tabId, not the snapshot position — tabs may
                    // have been closed or reordered while the sheet was open,
                    // so the snapshot position could point to the wrong tab
                    // in the live list by the time this fires.
                    if (tabManager.switchToTabById(tab.tabId)) {
                        val liveIdx = tabManager.getAllTabsSealed()
                            .indexOfFirst { it.tabId == tab.tabId }
                        if (liveIdx >= 0) switchToTab(liveIdx)
                    }
                    bottomSheet.dismiss()
                }
            }

            override fun getItemCount() = tabs.size
        }
        tabsRecyclerView.adapter = tabAdapter

        // Primary action — new tab.
        view.findViewById<MaterialButton>(R.id.btn_new_tab)
            ?.setOnClickListener {
                bottomSheet.dismiss()
                showConnectionSelector()
            }

        // Terminal section.
        val systemKeyboardBtn = view.findViewById<MaterialButton>(R.id.btn_toggle_system_keyboard)
        val imeShowing = window.decorView.let { ViewCompat.getRootWindowInsets(it) }
            ?.isVisible(WindowInsetsCompat.Type.ime()) == true
        systemKeyboardBtn?.text = getString(
            if (imeShowing) {
                R.string.terminal_menu_hide_system_keyboard
            } else {
                R.string.terminal_menu_show_system_keyboard
            }
        )
        systemKeyboardBtn?.setOnClickListener {
            bottomSheet.dismiss()
            // Act on the state the label showed, not on a fresh read: opening the sheet moves
            // window focus away from the activity, which hides the IME. Also wait for the
            // activity window to regain focus, or showSoftInput is silently dropped.
            window.decorView.postDelayed({ setSystemKeyboardVisible(!imeShowing) }, KEYBOARD_ACTION_DELAY_MS)
        }

        val keyBarBtn = view.findViewById<MaterialButton>(R.id.btn_toggle_key_bar)
        keyBarBtn?.text = if (customKeyboardVisible) getString(R.string.terminal_hide_key_bar) else getString(R.string.terminal_show_key_bar)
        keyBarBtn?.setOnClickListener {
            bottomSheet.dismiss()
            if (customKeyboardVisible) hideCustomKeyboardBar() else showCustomKeyboardBar()
        }

        view.findViewById<MaterialButton>(R.id.btn_find_in_scrollback)
            ?.setOnClickListener {
                bottomSheet.dismiss()
                showSearchOverlay()
            }

        view.findViewById<MaterialButton>(R.id.btn_snippets)
            ?.setOnClickListener {
                bottomSheet.dismiss()
                showSnippetsDialog()
            }

        view.findViewById<MaterialButton>(R.id.btn_toggle_recording)
            ?.apply {
                text = if (tabManager.getActiveTab()?.sessionRecorder?.isRecording() == true) {
                    getString(R.string.terminal_stop_recording)
                } else {
                    getString(R.string.terminal_menu_start_recording)
                }
                setOnClickListener {
                    bottomSheet.dismiss()
                    toggleRecording()
                }
            }

        view.findViewById<MaterialButton>(R.id.btn_record_video)
            ?.apply {
                text = if (isVideoRecordingActive()) {
                    getString(R.string.terminal_menu_stop_video_recording)
                } else {
                    getString(R.string.terminal_menu_record_video)
                }
                setOnClickListener {
                    bottomSheet.dismiss()
                    if (isVideoRecordingActive()) {
                        stopVideoRecording()
                    } else {
                        startVideoRecordingFlow()
                    }
                }
            }

        view.findViewById<MaterialButton>(R.id.btn_recordings)
            ?.setOnClickListener {
                bottomSheet.dismiss()
                startActivity(Intent(this, RecordingsActivity::class.java))
            }

        // Session section. When opened from inside a Panes tab, broadcasting
        // "to all tabs" is misleading — getAllTabs() only returns top-level
        // Tab.Ssh entries and silently excludes every window living inside a
        // Panes tab. Swap the action (and its label) for a pane-scoped,
        // tmux synchronize-panes style toggle instead, matching what the
        // user is actually looking at.
        val activeTabSealed = tabManager.getActiveTabSealed()
        val broadcastButton = view.findViewById<MaterialButton>(R.id.btn_cluster_broadcast)
        if (activeTabSealed is Tab.Panes) {
            val panesTab = activeTabSealed.panesTab
            view.findViewById<MaterialButton>(R.id.btn_pane_layout)?.apply {
                visibility = View.VISIBLE
                setOnClickListener {
                    bottomSheet.dismiss()
                    showPanesLayoutDialog(panesTab)
                }
            }
            broadcastButton?.text = if (panesTab.syncInputEnabled.value) {
                getString(R.string.terminal_menu_sync_input_disable)
            } else {
                getString(R.string.terminal_menu_sync_input_enable)
            }
            broadcastButton?.setOnClickListener {
                bottomSheet.dismiss()
                togglePanesSyncInput(panesTab)
            }
        } else {
            broadcastButton?.setOnClickListener {
                bottomSheet.dismiss()
                showClusterBroadcastDialog()
            }
        }

        view.findViewById<MaterialButton>(R.id.btn_broadcast_targets)
            ?.setOnClickListener {
                bottomSheet.dismiss()
                showBroadcastTargetsDialog()
            }

        view.findViewById<MaterialButton>(R.id.btn_split_horizontal)
            ?.setOnClickListener {
                bottomSheet.dismiss()
                showSplitConnectionPicker()
            }

        view.findViewById<MaterialButton>(R.id.btn_save_workspace)
            ?.setOnClickListener {
                bottomSheet.dismiss()
                showSaveWorkspaceDialog()
            }

        view.findViewById<MaterialButton>(R.id.btn_open_workspace)
            ?.setOnClickListener {
                bottomSheet.dismiss()
                showOpenWorkspaceDialog()
            }

        val mouseBridge = when (activeTabSealed) {
            is Tab.Ssh -> activeTabSealed.sshTab.termuxBridge
            is Tab.Console -> activeTabSealed.consoleTab.termuxBridge
            is Tab.Panes -> activeTabSealed.panesTab.focusedEntry()?.sshTab?.termuxBridge
            else -> null
        }
        view.findViewById<MaterialButton>(R.id.btn_toggle_mouse)?.let { mouseButton ->
            if (mouseBridge == null) return@let
            mouseButton.visibility = View.VISIBLE
            mouseButton.text = getString(
                if (mouseBridge.touchMouseMode) {
                    R.string.terminal_menu_mouse_disable
                } else {
                    R.string.terminal_menu_mouse_enable
                }
            )
            mouseButton.setOnClickListener {
                bottomSheet.dismiss()
                mouseBridge.setTouchMouseMode(!mouseBridge.touchMouseMode)
            }
        }

        view.findViewById<MaterialButton>(R.id.btn_record_macro)
            ?.setOnClickListener {
                bottomSheet.dismiss()
                toggleMacroRecording()
            }

        view.findViewById<MaterialButton>(R.id.btn_replay_macro)
            ?.setOnClickListener {
                bottomSheet.dismiss()
                showMacroPicker()
            }

        view.findViewById<MaterialButton>(R.id.btn_port_forwarding)
            ?.setOnClickListener {
                bottomSheet.dismiss()
                openPortForwarding()
            }

        view.findViewById<MaterialButton>(R.id.btn_close_tab)
            ?.setOnClickListener {
                bottomSheet.dismiss()
                closeCurrentTab()
            }

        // Nothing to destroy with zero tabs — disable rather than
        // offer a live "destroy everything" action that silently no-ops.
        view.findViewById<MaterialButton>(R.id.btn_disconnect_all)?.apply {
            isEnabled = tabs.isNotEmpty()
            setOnClickListener {
                bottomSheet.dismiss()
                disconnectAllTabs()
            }
        }

        // Settings.
        view.findViewById<MaterialButton>(R.id.btn_settings)
            ?.setOnClickListener {
                bottomSheet.dismiss()
                startActivity(Intent(this, SettingsActivity::class.java))
            }

        bottomSheet.setContentView(view)
        bottomSheet.show()
    }

    private fun setupTabLayout() {
        binding.tabLayout.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                // Suppress during adapter swap — see isUpdatingAdapter.
                if (isUpdatingAdapter) return
                val position = tab.position
                tabManager.setActiveTab(position)
                // Guard: TabLayoutMediator fires onTabSelected in response to a
                // ViewPager swipe — the pager is already on this page. Calling
                // setCurrentItem here would restart the scroll animation and
                // re-fire onPageSelected, creating a feedback loop.
                // Only scroll programmatically when the pager isn't already there
                // (i.e. the user tapped the tab bar directly).
                if (viewPager?.currentItem != position) {
                    switchToTab(position)
                }
            }

            override fun onTabUnselected(tab: TabLayout.Tab) {}
            override fun onTabReselected(tab: TabLayout.Tab) {}
        })
    }

    // Edge-zone swipe gate — evaluated at Activity dispatch level so it sees
    // EVERY touch event unconditionally. The previous implementation was a
    // RecyclerView.OnItemTouchListener on ViewPager2's inner RecyclerView,
    // but ViewPager2's RecyclerViewImpl.onInterceptTouchEvent short-circuits
    // as `isAllowedToScroll() && super.onInterceptTouchEvent(ev)` — so the
    // instant the gate set isUserInputEnabled=false on a mid-screen
    // ACTION_DOWN, the listener stopped receiving events entirely (including
    // the ACTION_UP that was supposed to reset the flag) and tab swiping
    // stayed permanently dead after the first mid-screen touch.
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        updateSplitPaneFocusFromTouch(ev)
        applyEdgeSwipeGate(ev)
        return super.dispatchTouchEvent(ev)
    }

    private fun updateSplitPaneFocusFromTouch(event: MotionEvent) {
        if (event.actionMasked != MotionEvent.ACTION_DOWN || splitTab == null) return
        val splitPane = findViewById<View>(R.id.split_bottom_pane)
        if (isTouchInsideView(event, findViewById(R.id.split_bottom_controls))) return
        if (isTouchInsideView(event, splitPane)) {
            val moved = !bottomPaneFocused
            setBottomPaneFocused(true)
            if (moved) bottomTerminalView?.focusSwitchTouchAt = event.eventTime
            return
        }

        val topPane = if (swipeEnabled) viewPager else terminalView
        if (topPane != null && isTouchInsideView(event, topPane)) {
            val moved = bottomPaneFocused
            setBottomPaneFocused(false)
            if (moved) getActiveTerminalView()?.focusSwitchTouchAt = event.eventTime
        }
    }

    private fun isTouchInsideView(event: MotionEvent, view: View): Boolean {
        if (view.visibility != View.VISIBLE || view.width <= 0 || view.height <= 0) return false
        val location = IntArray(2)
        view.getLocationOnScreen(location)
        return event.rawX >= location[0] && event.rawX < location[0] + view.width &&
            event.rawY >= location[1] && event.rawY < location[1] + view.height
    }

    // Per-gesture gate: on ACTION_DOWN decide whether THIS gesture may swipe
    // tabs — allowed when the finger goes down anywhere along the full height
    // of the left/right edge strip (strip width = tabSwipeEdgePx from the
    // tab_swipe_edge_dp preference; 0 = swipe from anywhere) — then toggle
    // ViewPager2.isUserInputEnabled accordingly and reset it on UP/CANCEL.
    private fun applyEdgeSwipeGate(ev: MotionEvent) {
        val pager = viewPager ?: return
        if (!swipeEnabled || pager.visibility != View.VISIBLE) return
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // Activity-dispatch coordinates are window-relative; convert
                // to pager-local via the pager's on-screen position so the
                // edge math is exact regardless of toolbar/tab-bar height.
                val loc = IntArray(2)
                pager.getLocationOnScreen(loc)
                val x = ev.rawX - loc[0]
                val y = ev.rawY - loc[1]
                val insidePager = x >= 0f && x <= pager.width && y >= 0f && y <= pager.height
                // VNC's pointer-forwarding touch model needs the same
                // carve-out SSH text-selection already has: every touch
                // inside a VNC page is potentially a remote click/drag,
                // never a page-turn gesture, so it must never be eaten
                // by a mid-page swipe — even when the SSH "swipe from
                // anywhere" preference (tab_swipe_edge_dp = 0) is
                // active. Force the same 96dp default edge-only width
                // used elsewhere for VNC tabs (and graphical-mode
                // hypervisor console tabs — step 6d); SSH tabs, and
                // text-mode console tabs, keep the user's configured
                // tabSwipeEdgePx (including 0) unchanged.
                // ConsoleTab.isGraphicalMode is read fresh on every
                // ACTION_DOWN (not cached), so a mode flip mid-session
                // (text console → graphical, or back) is picked up by
                // the very next touch.
                val activeTab = tabManager.getActiveTabSealed()
                val forceEdgeOnly = when (activeTab) {
                    is Tab.Vnc -> true
                    is Tab.Console -> activeTab.consoleTab.isGraphicalMode.value
                    else -> false
                }
                val effectiveEdgePx = if (forceEdgeOnly && tabSwipeEdgePx <= 0) {
                    resources.getDimensionPixelSize(R.dimen.tab_swipe_edge_width)
                } else {
                    tabSwipeEdgePx
                }
                val rejectedByEdgeZone = insidePager &&
                    !swipeSuspendedForSelection &&
                    effectiveEdgePx > 0 &&
                    !(x <= effectiveEdgePx || x >= pager.width - effectiveEdgePx)
                val allowed = when {
                    swipeSuspendedForSelection -> false

                    // Touch began outside the pager (toolbar, tab bar, key
                    // bar) — the pager never sees this gesture, so leave
                    // input enabled and start the next gesture clean.
                    !insidePager -> true

                    effectiveEdgePx <= 0 -> true

                    else -> !rejectedByEdgeZone
                }
                pager.isUserInputEnabled = allowed
                edgeGateDownX = ev.rawX
                edgeGateDownY = ev.rawY
                edgeGateRejectedForGesture = rejectedByEdgeZone
                edgeGateFeedbackFiredForGesture = false
                Logger.d("TabTerminalActivity", "edgeSwipeGate ACTION_DOWN — swipeSuspendedForSelection=$swipeSuspendedForSelection, isUserInputEnabled=$allowed")
            }

            MotionEvent.ACTION_MOVE -> {
                // Fire the reject-feedback cue at most once per gesture,
                // and only once the touch has actually become a real
                // horizontal drag (not a tap or a vertical scroll) —
                // otherwise every rejected tap would glow needlessly.
                if (edgeGateRejectedForGesture && !edgeGateFeedbackFiredForGesture) {
                    val dx = ev.rawX - edgeGateDownX
                    val dy = ev.rawY - edgeGateDownY
                    val touchSlop = ViewConfiguration.get(this).scaledTouchSlop
                    if (abs(dx) > touchSlop && abs(dx) > abs(dy)) {
                        edgeGateFeedbackFiredForGesture = true
                        val loc = IntArray(2)
                        pager.getLocationOnScreen(loc)
                        showSwipeEdgeRejectionFeedback(edgeGateDownX - loc[0], pager.width)
                    }
                }
            }

            MotionEvent.ACTION_UP,
            MotionEvent.ACTION_CANCEL -> {
                // Reset to enabled so programmatic paging and the next
                // gesture's own DOWN check start from a known state —
                // unless a text selection is actively suspending swipe.
                if (!swipeSuspendedForSelection) {
                    pager.isUserInputEnabled = true
                } else {
                    Logger.d("TabTerminalActivity", "edgeSwipeGate ACTION_UP/CANCEL — swipe stays suspended (selection active)")
                }
            }
        }
    }

    // Haptic tick + a brief alpha-fade glow at the screen edge nearer the
    // rejected touch — fired once per gesture from applyEdgeSwipeGate() when
    // a mid-screen swipe is genuinely rejected by the edge-zone check (never
    // for selection-suspended swipes, which are a separate, intentional
    // state). Without this cue the rejection is silent and indistinguishable
    // from a bug. CLOCK_TICK is used (not REJECT) because REJECT requires
    // API 30+ and this app's minSdk is 21.
    private fun showSwipeEdgeRejectionFeedback(downX: Float, containerWidth: Int) {
        // FLAG_IGNORE_GLOBAL_SETTING is deprecated (API 33) and no longer has
        // any effect — haptic feedback settings are always respected now.
        binding.viewPager.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        val nearStart = downX <= containerWidth - downX
        val glow = if (nearStart) binding.swipeEdgeGlowStart else binding.swipeEdgeGlowEnd
        glow.animate().cancel()
        glow.alpha = 0f
        glow.animate()
            .alpha(1f)
            .setDuration(90)
            .withEndAction {
                glow.animate()
                    .alpha(0f)
                    .setDuration(220)
                    .setStartDelay(60)
                    .start()
            }
            .start()
    }

    private fun setupTerminalView() {
        // Check if swipe is enabled
        swipeEnabled = app.preferencesManager.isSwipeBetweenTabs()

        // Edge-zone width for tab swiping. 0 dp = swipe from anywhere on the
        // page (legacy). A positive value restricts the swipe start to a strip
        // of this width at each side. Default 96 dp (two Material touch
        // targets) — wide enough to hit reliably from either side without
        // requiring pixel-precise aim, while still leaving the page body free
        // for terminal gestures (vim/tmux navigation, text selection). A
        // rejected mid-screen swipe attempt now also surfaces haptic + visual
        // feedback (see showSwipeEdgeRejectionFeedback()) so the gate reads
        // as "by design" rather than "broken".
        val edgeDp = app.preferencesManager.getTabSwipeEdgeDp()
        tabSwipeEdgePx = if (edgeDp <= 0) 0 else (edgeDp * resources.displayMetrics.density).toInt()

        if (swipeEnabled) {
            // Use ViewPager2 for swipeable tabs
            viewPager = binding.viewPager
            binding.viewPager.visibility = View.VISIBLE
            binding.terminalView.visibility = View.GONE

            // ViewPager2 will be set up when tabs are created
            Logger.d("TabTerminalActivity", "Swipe between tabs enabled")
        } else {
            // Use single TerminalView (classic mode)
            terminalView = binding.terminalView
            binding.viewPager.visibility = View.GONE
            binding.terminalView.visibility = View.VISIBLE

            // Set up terminal view
            binding.terminalView.apply {
                // Load font from preferences
                val fontValue = app.preferencesManager.getFontFamily()
                setFont(fontValue)

                // Load font size from preferences
                val fontSize = app.preferencesManager.getFontSizeSp()
                setFontSize(fontSize)

                reverseScrollDirection = app.preferencesManager.isReverseScrollDirection()
                wheelLinesPerNotch = app.preferencesManager.getWheelLinesPerNotch()

                // URL detection is opt-in via preference; the long-press
                // context menu is ALWAYS available so users have a discoverable
                // way to copy/paste/select/send-text/change-font-size, matching
                // JuiceSSH's terminal long-press menu.
                val urlDetectionEnabled = app.preferencesManager.isDetectUrls()
                if (urlDetectionEnabled) {
                    onUrlDetected = { url ->
                        showUrlDialog(url)
                    }
                }
                // Long-press: show the terminal bottom-sheet menu for new tab,
                // tab list, session controls, and settings.
                val viewRef = this
                onContextMenuRequested = { _, _ ->
                    showTerminalMenu()
                }

                // Selection-mode entered ("Select Text…" + drag, or double-tap)
                // → raise the floating Copy ActionMode for this view.
                onSelectionStarted = {
                    startTerminalSelectionActionMode(viewRef)
                }

                // Tap-outside-to-dismiss clears local selection state without
                // going through the ActionMode's Cancel button — finish the
                // ActionMode here too, or swipe-suspend gets stuck permanently.
                onSelectionEnded = {
                    selectionActionMode?.finish()
                }

                // Issue #168 — edge-swipe tab switching. Acts as a backup
                // path for users who turned off ViewPager2 swipe-mode and
                // would otherwise have no touch gesture for tab switching.
                // Honors the same tab_swipe_edge_dp preference as pager
                // mode (0 = fling from anywhere along the terminal).
                // Direction: -1 = previous tab, +1 = next tab.
                edgeSwipeDp = edgeDp
                onEdgeSwipe = { direction ->
                    val count = tabManager.getTabCount()
                    if (count > 1) {
                        if (direction < 0) {
                            tabManager.switchToPreviousTab()
                        } else {
                            tabManager.switchToNextTab()
                        }
                        switchToTab(tabManager.getActiveTabIndex())
                    }
                }

                // Terminal view will be connected to active tab's terminal
            }

            Logger.d("TabTerminalActivity", "Single terminal view mode (swipe disabled)")
        }

        // Apply current theme to terminal
        applyCurrentTheme()
    }

    /**
     * Apply the current terminal theme to all terminal views
     */
    private fun applyCurrentTheme() {
        val themeId = app.preferencesManager.getTheme()
        var theme = app.themeManager.getThemeById(themeId) ?: BuiltInThemes.dracula()

        // `accessibility_high_contrast` (default off) overrides whatever
        // theme was selected with pure black/white. The user's choice still
        // wins for everything else (font, spacing, cursor) — only the
        // foreground/background pair is swapped. Cheap, predictable,
        // honest implementation that doesn't pretend to do AAA contrast
        // tuning.
        if (app.preferencesManager.isHighContrastMode()) {
            theme = theme.copy(
                background = 0xFF000000.toInt(),
                foreground = 0xFFFFFFFF.toInt(),
                cursor = 0xFFFFFFFF.toInt()
            )
        }

        Logger.d(
            "TabTerminalActivity",
            "Applying theme: ${theme.name}" +
                if (app.preferencesManager.isHighContrastMode()) " (high contrast)" else ""
        )

        binding.terminalView.applyTheme(theme)
        pagerAdapter?.setTheme(theme)
    }

    /**
     * Show dialog for a detected terminal link. The dialog kind and its
     * actions depend on the link's scheme (see TerminalLinkClassifier) — the
     * user may have long-pressed by accident (terminals are touch-noisy), so
     * nothing is ever auto-launched.
     */
    private fun showUrlDialog(url: String) {
        if (isFinishing || isDestroyed) return
        when (val action = TerminalLinkClassifier.classify(url)) {
            is TerminalLinkClassifier.LinkAction.Ssh ->
                showSshLinkDialog(action)

            is TerminalLinkClassifier.LinkAction.Sftp ->
                showSftpLinkDialog(action)

            is TerminalLinkClassifier.LinkAction.RemoteFile ->
                showRemoteFileDialog(action)

            is TerminalLinkClassifier.LinkAction.ExternalScheme ->
                showExternalSchemeDialog(action)

            is TerminalLinkClassifier.LinkAction.Browser ->
                showBrowserLinkDialog(action.url)

            is TerminalLinkClassifier.LinkAction.NotALink ->
                // Non-allowlisted remote-supplied scheme (intent:, javascript:,
                // content:, …) — reject outright: no dialog, no Intent. Redact
                // before logging; the URL may carry userinfo.
                Logger.w("TabTerminalActivity", "Rejected non-allowlisted link scheme: ${Logger.urlForLogging(action.url)}")
        }
    }

    /**
     * http(s)/www. links — unchanged flow: opens in the device's browser.
     */
    private fun showBrowserLinkDialog(url: String) {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.terminal_open_url_title)
            .setMessage(getString(R.string.terminal_open_url_message, url))
            .setPositiveButton(R.string.container_option_open) { _, _ ->
                openUrl(url)
            }
            .setNeutralButton(R.string.copy_button) { _, _ ->
                copyToClipboard("URL", url)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /**
     * ssh:// links — parsed into user/host/port and handled entirely in-app:
     * Connect starts a new tab against a transient (unsaved) ConnectionProfile,
     * the same "quick connect" path MainActivity uses for ad-hoc connections.
     */
    private fun showSshLinkDialog(action: TerminalLinkClassifier.LinkAction.Ssh) {
        val display = (action.username?.let { "$it@" } ?: "") + action.host +
            if (action.port != 22) ":${action.port}" else ""
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.terminal_clip_label_ssh_link)
            .setMessage(getString(R.string.terminal_ssh_link_message, display))
            .setPositiveButton(R.string.connect_button) { _, _ ->
                connectSshLink(action)
            }
            .setNeutralButton(R.string.copy_button) { _, _ ->
                copyToClipboard(getString(R.string.terminal_clip_label_ssh_link), action.url)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /**
     * Starts a new session for a tapped ssh:// link via a transient (never
     * persisted) ConnectionProfile — mirrors MainActivity.quickConnect().
     * No stored password/key exists for it, so KEYBOARD_INTERACTIVE auth
     * makes connectToProfile() prompt for a password like any quick connect.
     */
    private fun connectSshLink(action: TerminalLinkClassifier.LinkAction.Ssh) {
        val username = action.username?.takeIf { it.isNotBlank() }
            ?: app.preferencesManager.getDefaultUsername().trim().takeIf { it.isNotBlank() }
            ?: "root"
        val profile = ConnectionProfile(
            id = UUID.randomUUID().toString(),
            name = "$username@${action.host}",
            host = action.host,
            port = action.port,
            username = username,
            authType = AuthType.KEYBOARD_INTERACTIVE.name,
            keyId = null,
            groupId = null
        )
        val intent = createIntent(this, profile, autoConnect = true, forceNew = true)
        startActivity(intent)
        Logger.i("TabTerminalActivity", "Connecting SSH link: $username@${action.host}:${action.port}")
    }

    /**
     * sftp:// links tapped inside the terminal — same transient quick-connect
     * as ssh:// links, but the new session opens straight into the SFTP
     * browser at the link's path instead of landing on the terminal.
     */
    private fun showSftpLinkDialog(action: TerminalLinkClassifier.LinkAction.Sftp) {
        val display = (action.username?.let { "$it@" } ?: "") + action.host +
            if (action.port != 22) ":${action.port}" else ""
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.terminal_clip_label_sftp_link)
            .setMessage(getString(R.string.terminal_sftp_link_message, display, action.path))
            .setPositiveButton(R.string.connect_button) { _, _ ->
                connectSftpLink(action)
            }
            .setNeutralButton(R.string.copy_button) { _, _ ->
                copyToClipboard(getString(R.string.terminal_clip_label_sftp_link), action.url)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /**
     * Starts a new session for a tapped sftp:// link via a transient (never
     * persisted) ConnectionProfile — same shape as connectSshLink(), plus
     * EXTRA_OPEN_SFTP_PATH so handleIntent() opens SFTPActivity once the
     * connection comes up instead of just landing on the terminal.
     */
    private fun connectSftpLink(action: TerminalLinkClassifier.LinkAction.Sftp) {
        val username = action.username?.takeIf { it.isNotBlank() }
            ?: app.preferencesManager.getDefaultUsername().trim().takeIf { it.isNotBlank() }
            ?: "root"
        val profile = ConnectionProfile(
            id = UUID.randomUUID().toString(),
            name = "$username@${action.host}",
            host = action.host,
            port = action.port,
            username = username,
            authType = AuthType.KEYBOARD_INTERACTIVE.name,
            keyId = null,
            groupId = null
        )
        val intent = createIntent(this, profile, autoConnect = true, forceNew = true).apply {
            putExtra(EXTRA_OPEN_SFTP_PATH, action.path)
        }
        startActivity(intent)
        Logger.i("TabTerminalActivity", "Connecting SFTP link: $username@${action.host}:${action.port}${action.path}")
    }

    /**
     * file:// links — the path is on the remote host's filesystem, never
     * this device. "Open" (download + hand off to an external app) and
     * "Open in SFTP" only appear when the active tab has a live connection
     * to fetch the file over.
     */
    private fun showRemoteFileDialog(action: TerminalLinkClassifier.LinkAction.RemoteFile) {
        val activeTab = tabManager.getActiveTab()
        val canBrowse = activeTab != null && activeTab.isConnected()
        val openLabel = getString(R.string.terminal_remote_file_open)
        val openSftpLabel = getString(R.string.terminal_remote_file_open_sftp)
        val copyPathLabel = getString(R.string.terminal_remote_file_copy_path)
        val items = if (canBrowse) {
            arrayOf(openLabel, openSftpLabel, copyPathLabel)
        } else {
            arrayOf(copyPathLabel)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.terminal_remote_file_title)
            .setMessage(getString(R.string.terminal_remote_file_message, action.path))
            .setItems(items) { _, which ->
                if (which < 0 || which >= items.size) return@setItems
                when (items[which]) {
                    // The Open entries are only in `items` when canBrowse is
                    // true, which already requires a non-null connected tab.
                    openLabel -> activeTab?.let { openRemoteFileExternally(it, action.path) }

                    openSftpLabel -> activeTab?.let { openSftpAtPath(it, action.path) }

                    copyPathLabel -> copyToClipboard(getString(R.string.terminal_clip_label_path), action.path)
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /**
     * file:// "Open" round trip for a file:// link tapped in the terminal —
     * downloads it over the active tab's connection to cacheDir/file-links/,
     * then hands it to an external app via FileProvider (RemoteFileOpener).
     * Opens an ad-hoc SFTPManager for the tab's SSH connection, mirroring
     * RemoteFileEditorActivity's in-app editor.
     */
    private fun openRemoteFileExternally(tab: SSHTab, path: String) {
        val ssh = app.sshSessionManager.getConnection(tab.profile.id)
        if (ssh == null) {
            showErrorSnackbar(message = getString(R.string.sftp_error_connection_inactive))
            return
        }
        lifecycleScope.launch {
            val sftp = SFTPManager(ssh, app.uiTextResolver)
            val connected = withContext(Dispatchers.IO) { sftp.connect() }
            if (!connected) {
                showErrorSnackbar(message = getString(R.string.remote_editor_sftp_failed))
                return@launch
            }
            remoteFileOpener.open(sftp, path, path.substringAfterLast('/'), ownsManager = true)
        }
    }

    /**
     * Launches the SFTP browser for the active tab's connection, navigated
     * straight to the tapped file:// link's directory.
     */
    private fun openSftpAtPath(tab: SSHTab, path: String) {
        val startDir = path.substringBeforeLast('/', "/").ifEmpty { "/" }
        openSftpAt(tab, startDir)
    }

    /**
     * Launches the SFTP browser for [tab]'s connection at [dirPath] directly
     * (no filename-stripping — callers that already have a directory, such
     * as the sftp:// link handoff in handleIntent(), use this).
     */
    private fun openSftpAt(tab: SSHTab, dirPath: String) {
        val intent = Intent(this, SFTPActivity::class.java).apply {
            putExtra(SFTPActivity.EXTRA_CONNECTION_ID, tab.profile.id)
            putExtra(SFTPActivity.EXTRA_INITIAL_REMOTE_PATH, dirPath)
        }
        startActivity(intent)
        Logger.d("TabTerminalActivity", "Opening SFTP at path: $dirPath")
    }

    /**
     * git:// ftp:// ftps:// svn:// links — "Open" is only offered when
     * resolveActivity() finds a handler for the scheme (Android 11+ package
     * visibility requires the matching <queries> entry in AndroidManifest.xml);
     * otherwise the dialog offers only Copy.
     */
    private fun showExternalSchemeDialog(action: TerminalLinkClassifier.LinkAction.ExternalScheme) {
        val url = action.url
        val hasHandler = try {
            Intent(Intent.ACTION_VIEW, Uri.parse(url)).resolveActivity(packageManager) != null
        } catch (e: Exception) {
            false
        }
        val message = if (hasHandler) {
            getString(R.string.terminal_open_link_handler_message, url, action.scheme)
        } else {
            getString(R.string.terminal_open_link_no_handler_message, url, action.scheme)
        }
        val builder = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.terminal_open_link_title)
            .setMessage(message)
            .setNeutralButton(R.string.copy_button) { _, _ ->
                copyToClipboard("URL", url)
            }
            .setNegativeButton(R.string.cancel, null)
        if (hasHandler) {
            builder.setPositiveButton(R.string.container_option_open) { _, _ ->
                openUrl(url)
            }
        }
        builder.show()
    }

    /**
     * Open URL in browser
     */
    private fun openUrl(url: String) {
        try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
            startActivity(intent)
            Logger.d("TabTerminalActivity", "Opening URL: $url")
        } catch (e: Exception) {
            Logger.e("TabTerminalActivity", "Failed to open URL: $url", e)
            showError(getString(R.string.terminal_error_failed_open_url), getString(R.string.status_error))
        }
    }

    /**
     * Copy arbitrary link text (URL, SSH link, or remote path) to clipboard.
     */
    private fun copyToClipboard(label: String, text: String) {
        // Terminal links aren't usually secret; mark non-sensitive so they
        // don't get hidden behind the system clipboard preview shield.
        ClipboardHelper.copy(this, label, text, sensitive = false)
        Snackbar.make(findViewById<android.view.View>(android.R.id.content), getString(R.string.terminal_copied_to_clipboard_fmt, label), Snackbar.LENGTH_SHORT).show()
        // Log label + length only — the copied text may be a path or link
        // that reveals private infrastructure details, never the contents.
        Logger.d("TabTerminalActivity", "Copied $label to clipboard (${text.length} chars)")
    }

    /**
     * Show comprehensive SSH connection error dialog
     */
    private fun showSSHConnectionErrorDialog(
        profile: ConnectionProfile,
        errorInfo: SSHConnectionErrorInfo
    ) {
        // Bail if the activity is already gone — the connect coroutine can
        // resume after onDestroy/finish (back press during connect, or an
        // earlier error already called finish()), and Dialog.show() against
        // a dead window token throws BadTokenException. The notification
        // path still surfaces the error to the user.
        if (isFinishing || isDestroyed) {
            Logger.w("TabTerminalActivity", "Skipping SSH error dialog — activity already gone")
            return
        }

        // Reaching this dialog means this profile's connect attempt
        // just failed — bump its consecutive-failure streak so Retry can
        // apply an escalating delay if the user keeps hammering it.
        sshRetryFailureStreak[profile.id] = (sshRetryFailureStreak[profile.id] ?: 0) + 1

        val dialogView = layoutInflater.inflate(R.layout.dialog_ssh_connection_error, null)

        // Populate connection details
        dialogView.findViewById<TextView>(R.id.text_connection_name)?.text =
            getString(R.string.terminal_error_report_connection_fmt, profile.getDisplayName())
        dialogView.findViewById<TextView>(R.id.text_connection_host)?.text =
            getString(R.string.terminal_error_report_host_fmt, profile.host, profile.port)
        dialogView.findViewById<TextView>(R.id.text_connection_username)?.text =
            getString(R.string.terminal_error_report_username_fmt, profile.username)
        dialogView.findViewById<TextView>(R.id.text_auth_type)?.text =
            getString(R.string.terminal_error_report_auth_fmt, profile.authType)

        // Set error message
        dialogView.findViewById<TextView>(R.id.text_error_message)?.text = errorInfo.userMessage

        // Set technical details
        val technicalDetails = dialogView.findViewById<TextView>(R.id.text_technical_details)
        technicalDetails?.text = errorInfo.technicalDetails

        // Set solutions — drop the "enable debug logging" suggestion when
        // it's already on (mirrors Logger.kt:1005-1020's existing
        // debugMode-gated wording, applied here at the single display site
        // rather than in each classifier branch).
        val debugLoggingAlreadyOn = app.preferencesManager.isDebugLoggingEnabled()
        val debugLoggingSolutions = listOf(
            R.string.ssh_err_sol_debug_logging,
            R.string.ssh_err_sol_debug_details
        ).map { SSHErrorClassifier.BULLET + getString(it) }
        val solutions = if (debugLoggingAlreadyOn) {
            errorInfo.possibleSolutions.filterNot {
                it in debugLoggingSolutions
            }
        } else {
            errorInfo.possibleSolutions
        }
        val solutionsText = solutions.joinToString("\n")
        dialogView.findViewById<TextView>(R.id.text_solutions)?.text = solutionsText

        // Toggle technical details visibility — a real MaterialButton (not a
        // plain TextView) so TalkBack announces it as a button, gets the
        // standard ripple/48dp touch target for free, and its icon flips to
        // reflect expanded/collapsed state.
        val showTechnicalButton = dialogView.findViewById<MaterialButton>(R.id.text_show_technical)
        showTechnicalButton?.setOnClickListener {
            if (technicalDetails?.visibility == View.GONE) {
                technicalDetails.visibility = View.VISIBLE
                showTechnicalButton.text = getString(R.string.terminal_hide_technical_details)
                showTechnicalButton.setIconResource(R.drawable.ic_expand_less)
            } else {
                technicalDetails?.visibility = View.GONE
                showTechnicalButton.text = getString(R.string.dialog_ssh_error_show_technical)
                showTechnicalButton.setIconResource(R.drawable.ic_expand_more)
            }
        }

        // Inline credential re-entry — only offered for a rejected auth attempt,
        // since connectToProfile() only auto-prompts when no credential is
        // stored at all (an existing wrong stored password/passphrase is
        // otherwise never re-prompted). Storage key mirrors the convention
        // already used by connectToProfile()/SSHConnection: an encrypted key's
        // passphrase lives under "key_passphrase_$keyId"; everything else
        // (plain password, keyboard-interactive) lives under profile.id.
        val retryCredentialLayout = dialogView.findViewById<TextInputLayout>(R.id.layout_retry_credential)
        val retryCredentialInput = dialogView.findViewById<TextInputEditText>(R.id.input_retry_credential)
        val isKeyPassphrase = profile.authType == AuthType.PUBLIC_KEY.name && !profile.keyId.isNullOrBlank()
        val retryCredentialStorageKey = if (isKeyPassphrase) "key_passphrase_${profile.keyId}" else profile.id
        if (errorInfo.kind == SSHErrorKind.AUTH_FAILED) {
            retryCredentialLayout?.visibility = View.VISIBLE
            retryCredentialLayout?.hint = getString(
                if (isKeyPassphrase) R.string.key_passphrase_hint else R.string.password_hint
            )
        }

        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.terminal_ssh_failed_title, errorInfo.errorType))
            .setView(dialogView)
            .setOnCancelListener { finish() }
            .create()

        // Copy Error button
        dialogView.findViewById<MaterialButton>(R.id.button_copy_error)
            ?.setOnClickListener {
                val fullError = buildString {
                    appendLine(getString(R.string.terminal_error_report_header))
                    appendLine()
                    appendLine(getString(R.string.terminal_error_report_connection_fmt, profile.getDisplayName()))
                    appendLine(getString(R.string.terminal_error_report_host_fmt, profile.host, profile.port))
                    appendLine(getString(R.string.terminal_error_report_username_fmt, profile.username))
                    appendLine(getString(R.string.terminal_error_report_auth_fmt, profile.authType))
                    appendLine()
                    appendLine(getString(R.string.terminal_error_report_error_type_fmt, errorInfo.errorType))
                    appendLine()
                    appendLine(getString(R.string.terminal_error_report_message_label))
                    appendLine(errorInfo.userMessage)
                    appendLine()
                    appendLine(getString(R.string.terminal_error_report_technical_label))
                    appendLine(errorInfo.technicalDetails)
                    appendLine()
                    appendLine(getString(R.string.terminal_error_report_solutions_label))
                    errorInfo.possibleSolutions.forEach {
                        appendLine(it)
                    }
                }

                ClipboardHelper.copy(this, getString(R.string.terminal_clip_label_ssh_error), fullError, sensitive = false)
                Snackbar.make(findViewById<android.view.View>(android.R.id.content), getString(R.string.terminal_error_details_copied), Snackbar.LENGTH_SHORT).show()
            }

        // Edit Connection button
        dialogView.findViewById<MaterialButton>(R.id.button_edit_connection)
            ?.setOnClickListener {
                dialog.dismiss()
                startActivity(ConnectionEditActivity.createIntent(this, profile.id, reconnectAfterSave = true))
                // Close TabTerminalActivity — unless other tabs are still open.
                if (!isFinishing && !isDestroyed && tabManager.getTabCount() == 0) {
                    finish()
                }
            }

        // Retry button — if the inline credential field is showing and the user
        // typed a replacement, store it under the same key connectToProfile()
        // itself reads/writes before retrying, so the new value is what the
        // retry attempt actually uses instead of the stale rejected one.
        dialogView.findViewById<MaterialButton>(R.id.button_retry)
            ?.setOnClickListener { retryButton ->
                // Refuse a second tap while a retry for this profile is
                // already in flight, and apply a short escalating delay once the
                // profile has failed twice or more in a row, so a user hammering
                // Retry against a down host doesn't spawn overlapping attempts.
                if (!sshRetryInFlight.add(profile.id)) {
                    return@setOnClickListener
                }
                retryButton.isEnabled = false
                val streak = sshRetryFailureStreak[profile.id] ?: 0
                val retryDelayMs = if (streak >= 2) minOf((streak - 1) * 1000L, 5000L) else 0L
                val newCredential = retryCredentialInput?.text?.toString()?.takeIf { it.isNotBlank() }
                dialog.dismiss()
                lifecycleScope.launch {
                    try {
                        if (newCredential != null) {
                            withContext(Dispatchers.IO) {
                                app.securePasswordManager.storePassword(
                                    retryCredentialStorageKey,
                                    newCredential,
                                    SecurePasswordManager.StorageLevel.SESSION_ONLY
                                )
                            }
                        }
                        if (retryDelayMs > 0) {
                            delay(retryDelayMs)
                        }
                        // forceNew=true: the failed tab is gone; always open a fresh session.
                        connectToProfile(profile, forceNew = true)
                    } finally {
                        sshRetryInFlight.remove(profile.id)
                    }
                }
            }

        // Close button
        dialogView.findViewById<MaterialButton>(R.id.button_close)
            ?.setOnClickListener {
                dialog.dismiss()
                // Close TabTerminalActivity
                finish()
            }

        dialog.show()
    }

    /**
     * Cluster broadcast — prompts for a command, then sends it (with a
     * trailing newline so it actually executes) to every open SSH tab
     * after a confirm step. Distinct from ClusterCommandActivity, which
     * targets stored profiles rather than the currently-open tabs.
     */
    private fun showClusterBroadcastDialog() {
        val tabs = tabManager.getAllTabs()
        if (tabs.isEmpty()) {
            com.google.android.material.snackbar.Snackbar.make(findViewById(android.R.id.content), getString(R.string.terminal_no_active_sessions), com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
            return
        }
        // setMessage and setView both occupy the dialog body — using both silently
        // drops the message. Count is in the title; hint on the field adds context.
        val form = DialogFields.form(this)
        val input = DialogFields.addText(
            form,
            hint = getString(R.string.cluster_broadcast_command_hint, tabs.size),
            inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS,
            monospace = true
        )
        MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.terminal_cluster_broadcast_title, tabs.size))
            .setView(form.root)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.next) { _, _ ->
                val cmd = input.text.toString()
                if (cmd.isBlank()) {
                    com.google.android.material.snackbar.Snackbar.make(findViewById(android.R.id.content), getString(R.string.terminal_empty_command), com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                // Confirm step — the user explicitly asked for it. Lists
                // the host names so a slip ("did I really pick prod?") is
                // catchable before the keys hit the wire.
                val hostList = tabs.joinToString("\n") { "• ${it.profile.getDisplayName()}" }
                MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.terminal_confirm_broadcast_title)
                    .setMessage(getString(R.string.terminal_confirm_broadcast_message, tabs.size, cmd, hostList))
                    .setNegativeButton(R.string.cancel, null)
                    .setPositiveButton(R.string.terminal_send_to_all) { _, _ ->
                        val payload = (cmd + "\n").toByteArray(Charsets.UTF_8)
                        // Route via each tab's TermuxBridge so the write hits
                        // the writeScope (Dispatchers.IO) + writeLock funnel
                        // instead of the main thread. Writing directly to
                        // JSch's ChannelOutputStream here threw
                        // NetworkOnMainThreadException, the catch swallowed
                        // it silently, and the toast lied "Sent to N".
                        var sent = 0
                        tabs.forEach { tab ->
                            try {
                                tab.termuxBridge.write(payload)
                                sent++
                            } catch (e: Exception) {
                                Logger.w("TabTerminalActivity", "Cluster send to ${tab.profile.getDisplayName()} failed", e)
                            }
                        }
                        Snackbar.make(findViewById<android.view.View>(android.R.id.content), getString(R.string.terminal_sent_to_fmt, sent, tabs.size), Snackbar.LENGTH_SHORT).show()
                    }
                    .show()
            }
            .show()
    }

    /**
     * Let the user rearrange an open Panes tab (auto grid, side by side, stacked, one large pane on
     * the left or on top). The tab redraws at once and the choice is saved on the group, so it is
     * kept the next time the group opens and travels with sync and backup.
     */
    private fun showPanesLayoutDialog(panesTab: io.github.tabssh.ui.tabs.PanesTab) {
        val layouts = io.github.tabssh.ui.views.PanesLayout.ALL
        val count = panesTab.currentEntries().size
        val current = io.github.tabssh.ui.views.PanesLayout.resolve(panesTab.layout.value, count)
        val labels = layouts.map { getString(io.github.tabssh.ui.views.PanesLayout.labelRes(it)) }.toTypedArray()
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.pane_layout_title)
            .setSingleChoiceItems(labels, layouts.indexOf(current).coerceAtLeast(0)) { dialog, which ->
                val chosen = layouts[which]
                panesTab.setLayout(chosen)
                app.applicationScope.launch(Dispatchers.IO) {
                    app.database.paneGroupDao().updateLayout(panesTab.groupId, chosen, System.currentTimeMillis())
                }
                dialog.dismiss()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /**
     * Pane sync-input toggle — the Panes-tab counterpart of
     * [showClusterBroadcastDialog], reworked to behave like tmux's
     * synchronize-panes rather than a compose-then-send input box.
     * [tabManager.getAllTabs] only surfaces top-level [Tab.Ssh] entries, so a
     * Panes tab's windows are invisible to the tab-wide broadcast; this
     * flips [io.github.tabssh.ui.tabs.PanesTab.syncInputEnabled] for
     * [panesTab] instead, which makes every keystroke typed into the
     * focused window mirror live to the pane group's other windows via
     * [io.github.tabssh.terminal.TermuxBridge.broadcastTargets] — no
     * separate dialog, no command composed up front.
     */
    private fun togglePanesSyncInput(panesTab: io.github.tabssh.ui.tabs.PanesTab) {
        val windows = panesTab.currentEntries().filter { it.sshTab != null }
        if (windows.size < 2) {
            com.google.android.material.snackbar.Snackbar.make(findViewById(android.R.id.content), getString(R.string.terminal_no_pane_windows), com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
            return
        }
        val enabling = !panesTab.syncInputEnabled.value
        panesTab.setSyncInputEnabled(enabling)
        val message = if (enabling) {
            getString(R.string.terminal_pane_sync_input_on_fmt, windows.size)
        } else {
            getString(R.string.terminal_pane_sync_input_off)
        }
        Snackbar.make(findViewById<android.view.View>(android.R.id.content), message, Snackbar.LENGTH_SHORT).show()
    }

    /**
     * Find-in-scrollback: inflate the overlay bar on first use, then show it.
     * Subsequent calls just show the existing overlay (preserving any query).
     */
    private fun setupSearchOverlay() {
        val overlayRoot = binding.searchOverlay.root
        val tv = getActiveTerminalView() ?: terminalView ?: return
        searchController = ScrollbackSearchController(
            context = this,
            overlayRoot = overlayRoot,
            terminalView = tv,
            scope = lifecycleScope,
            activeTabProvider = { tabManager.getActiveTab() }
        )
    }

    private fun showSearchOverlay() {
        // Lazily initialise the controller the first time it is needed — at
        // onCreate() time there is no active TerminalView yet (tabs haven't been
        // created), so setupSearchOverlay() called from onCreate() always produces
        // a null controller. Re-attempt here against the live active view.
        if (searchController == null) setupSearchOverlay()
        val controller = searchController ?: run {
            com.google.android.material.snackbar.Snackbar.make(findViewById(android.R.id.content), getString(R.string.terminal_no_active_session), com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
            return
        }
        controller.show()
    }

    /**
     * Copy the visible terminal screen + recent scrollback to clipboard.
     */
    private fun copyTerminalScreen() {
        val tab = tabManager.getActiveTab()
        if (tab == null) {
            com.google.android.material.snackbar.Snackbar.make(findViewById(android.R.id.content), getString(R.string.terminal_no_active_session), com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
            return
        }
        val visible = try {
            tab.getTerminalContent()
        } catch (e: Exception) {
            ""
        }
        if (visible.isBlank()) {
            com.google.android.material.snackbar.Snackbar.make(findViewById(android.R.id.content), getString(R.string.terminal_nothing_on_screen_to_copy), com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
            return
        }
        ClipboardHelper.copy(this, getString(R.string.settings_terminal), visible, sensitive = false)
        Snackbar.make(findViewById<android.view.View>(android.R.id.content), getString(R.string.terminal_screen_copied), Snackbar.LENGTH_SHORT).show()
    }

    /**
     * Drag-to-select range copy (issue #73). Driven from the long-press
     * context menu's "Select text…" item: enter selection mode on the
     * active TerminalView at the long-press point, then start a
     * floating ActionMode with a Copy button. Single shared
     * `selectionActionMode` reference so `exitSelection` can finish
     * the bar from any code path (tap-outside, tab switch, activity
     * teardown).
     */
    private var selectionActionMode: ActionMode? = null

    // The selection bar's switch between rectangular and run-of-text selection names the mode it would change to.
    private fun blockToggleTitle(view: TerminalView): String = getString(if (view.isBlockSelection()) R.string.terminal_select_lines else R.string.terminal_select_block)

    private fun startTerminalSelectionActionMode(view: TerminalView) {
        // Dismiss any stale bar first — guards against the user
        // entering selection twice without finishing the previous one
        // (e.g. switching tabs while a bar is still up).
        selectionActionMode?.finish()

        // Callback2 lets the floating bar anchor to the selected text; a plain Callback makes
        // Android place it against the whole view, on top of the key bar.
        val callback = object : ActionMode.Callback2() {
            override fun onGetContentRect(mode: ActionMode, v: View, outRect: android.graphics.Rect) {
                if (!view.getSelectionBounds(outRect)) super.onGetContentRect(mode, v, outRect)
            }

            override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
                mode.title = null
                menu.add(0, 1, 0, getString(R.string.copy_button))
                    .setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
                menu.add(0, 2, 1, getString(R.string.select_all))
                    .setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
                menu.add(0, 3, 2, getString(R.string.paste))
                    .setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
                menu.add(0, 4, 3, getString(R.string.cancel))
                    .setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
                menu.add(0, 5, 4, blockToggleTitle(view))
                    .setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
                return true
            }
            override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean {
                menu.findItem(5)?.title = blockToggleTitle(view)
                return true
            }
            override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
                when (item.itemId) {
                    1 -> {
                        val text = view.getSelectedText()
                        if (text.isNullOrEmpty()) {
                            com.google.android.material.snackbar.Snackbar.make(findViewById(android.R.id.content), getString(R.string.terminal_nothing_selected), com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
                        } else {
                            ClipboardHelper.copy(this@TabTerminalActivity, getString(R.string.terminal_clip_label_selection), text, sensitive = false)
                            Snackbar.make(findViewById<android.view.View>(android.R.id.content), getString(R.string.terminal_copied_toast), Snackbar.LENGTH_SHORT).show()
                        }
                        mode.finish()
                        return true
                    }

                    2 -> {
                        view.selectAll()
                        return true
                    }

                    3 -> {
                        // Paste directly to the captured `view` — do NOT use
                        // getActiveTerminalView() here. mode.finish() may trigger
                        // a RecyclerView relayout (and ACTION_MODE_FINISHED events),
                        // during which findViewHolderForAdapterPosition returns null,
                        // causing a silent no-op. `view` is captured in this closure
                        // and is always the correct TerminalView to paste into.
                        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE)
                            as ClipboardManager
                        val text = clipboard.primaryClip?.getItemAt(0)
                            ?.coerceToText(this@TabTerminalActivity)?.toString()
                        if (text.isNullOrEmpty()) {
                            com.google.android.material.snackbar.Snackbar.make(findViewById(android.R.id.content), getString(R.string.terminal_clipboard_empty), com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
                        } else {
                            view.pasteText(text)
                        }
                        mode.finish()
                        return true
                    }

                    4 -> {
                        mode.finish()
                        return true
                    }

                    5 -> {
                        view.setBlockSelection(!view.isBlockSelection())
                        mode.invalidate()
                        return true
                    }
                }
                return false
            }
            override fun onDestroyActionMode(mode: ActionMode) {
                // Null out BEFORE exitSelectionMode() — it fires
                // onSelectionEnded, which calls selectionActionMode?.finish().
                // Nulling first makes that a no-op instead of a re-entrant
                // finish() on the mode currently being destroyed.
                if (selectionActionMode === mode) selectionActionMode = null
                view.onSelectionBoundsChanged = null
                view.exitSelectionMode()
                // Re-enable swipe now that text selection is done.
                swipeSuspendedForSelection = false
                viewPager?.isUserInputEnabled = true
                Logger.d("TabTerminalActivity", "onDestroyActionMode — swipeSuspendedForSelection=false, isUserInputEnabled=true")
            }
        }
        selectionActionMode = view.startActionMode(callback, ActionMode.TYPE_FLOATING)
        if (selectionActionMode != null) {
            view.onSelectionBoundsChanged = { selectionActionMode?.invalidateContentRect() }
            // Disable swipe while the user is selecting text so a horizontal
            // drag does not accidentally switch tabs mid-selection.
            swipeSuspendedForSelection = true
            viewPager?.isUserInputEnabled = false
            Logger.d("TabTerminalActivity", "startActionMode succeeded — swipeSuspendedForSelection=true, isUserInputEnabled=false")
        } else {
            // startActionMode() can transiently return null (e.g. window
            // losing focus mid-gesture). Without a live ActionMode there is
            // no onDestroyActionMode to ever flip swipeSuspendedForSelection
            // back — leaving it unset here would permanently disable swipe
            // for the rest of the activity's lifetime. Bail out of the
            // selection attempt instead.
            Logger.w("TabTerminalActivity", "startActionMode returned null — aborting selection, swipe stays enabled")
            view.exitSelectionMode()
        }
    }

    /**
     * Apply terminal-screen UI prefs that aren't covered by the global
     * Application-level lifecycle (which handles FLAG_SECURE and
     * keep-screen-on). Called once after the views are bound; cheap to
     * re-run via onResume if the prefs change while the user is in
     * Settings.
     */
    private fun applyTerminalUiPrefs() {
        val prefs = app.preferencesManager

        // Fullscreen mode: hide system bars while a tab is active. Uses
        // WindowInsetsController on API 30+, falls back to flag-based on
        // older versions. Android 16 (API 36) requires the modern API.
        if (prefs.isFullscreenMode()) {
            try {
                val controller = WindowCompat
                    .getInsetsController(window, window.decorView)
                controller.systemBarsBehavior = WindowInsetsControllerCompat
                    .BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                controller.hide(WindowInsetsCompat.Type.systemBars())
            } catch (e: Exception) {
                Logger.w("TabTerminalActivity", "Fullscreen apply failed: ${e.message}")
            }
        } else {
            try {
                val controller = WindowCompat
                    .getInsetsController(window, window.decorView)
                controller.show(WindowInsetsCompat.Type.systemBars())
            } catch (e: Exception) {
                // best effort
            }
        }

        // Custom keyboard bar is always visible — it carries CTL/ALT/ESC/
        // arrows/symbols that the system IME does not provide and the user
        // expects in every terminal. The old `ui_show_function_keys` pref and
        // its hidden function-key row were removed entirely (redundant with
        // the custom keyboard). Manual show/hide is still available via
        // showCustomKeyboardBar / hideCustomKeyboardBar (toolbar action).

        // Line-spacing and scroll-direction — push to all bound terminal views
        // so every tab gets the current setting, not just the one visible at
        // the moment this method runs.
        val spacing = prefs.getLineSpacingPercent()
        val reversed = prefs.isReverseScrollDirection()
        val wheelLines = prefs.getWheelLinesPerNotch()
        try {
            val adapter = pagerAdapter
            if (adapter != null) {
                adapter.setLineSpacingPercent(spacing)
                adapter.setReverseScrollDirection(reversed)
                adapter.setWheelLinesPerNotch(wheelLines)
            } else {
                // Classic (non-swipe) mode: one TerminalView in the layout.
                terminalView?.setLineSpacingPercent(spacing)
                terminalView?.let { it.reverseScrollDirection = reversed }
                terminalView?.let { it.wheelLinesPerNotch = wheelLines }
            }
        } catch (e: Exception) {
            Logger.w("TabTerminalActivity", "Terminal pref apply failed: ${e.message}")
        }

        // `terminal_word_wrap` (default ON) → DECAWM on the LOCAL emulator.
        // We inject the standard ANSI sequence straight into Termux's
        // processor — no traffic to the remote. OFF gives vt100 semantics:
        // cursor sits at the right edge for over-long lines (same as
        // `setterm -linewrap off` on Linux).
        val wrap = prefs.isWordWrap()
        val seq = if (wrap) "\u001B[?7h".toByteArray() else "\u001B[?7l".toByteArray()
        try {
            tabManager.getAllTabs().forEach { it.termuxBridge.injectLocally(seq) }
        } catch (e: Exception) {
            Logger.w("TabTerminalActivity", "Word-wrap apply failed: ${e.message}")
        }

        // `accessibility_large_touch_targets` (default off): bump the
        // minimum tap target on every interactive child of the root view
        // from Material's 48dp to 64dp. Walks the view hierarchy once;
        // matters mainly for buttons/icons in the bottom toolbar and the
        // floating menu FAB.
        if (prefs.isLargeTouchTargets()) {
            val targetPx = resources.getDimensionPixelSize(R.dimen.accessibility_touch_target_boost)
            applyLargeTouchTargets(binding.root, targetPx)
        }
    }

    private fun applyLargeTouchTargets(view: View, minPx: Int) {
        // Buttons / image buttons / FABs → bump min height + width.
        if (view is Button ||
            view is ImageButton ||
            view is FloatingActionButton
        ) {
            view.minimumHeight = minPx
            view.minimumWidth = minPx
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                applyLargeTouchTargets(view.getChildAt(i), minPx)
            }
        }
    }

    private fun setupPerformanceOverlay() {
        // Check if performance overlay is enabled in settings
        val showOverlay = app.preferencesManager.isShowPerformanceOverlay()

        if (showOverlay) {
            // Create overlay view
            performanceOverlay = PerformanceOverlayView(this)

            // Add to root view
            binding.root.addView(performanceOverlay)

            // Start updating metrics
            // lifecycleScope defaults to Main — withContext(Main) would be a redundant no-op.
            performanceUpdateJob = lifecycleScope.launch {
                app.performanceManager.performanceMetrics.collect { metrics ->
                    performanceOverlay?.updateMetrics(metrics)
                }
            }

            Logger.d("TabTerminalActivity", "Performance overlay enabled")
        }
    }

    private fun setupFunctionKeys() {
        // Bottom action bar
        binding.btnKeyboard.setOnClickListener { toggleKeyboard() }
        binding.btnSnippets.setOnClickListener { showSnippetsDialog() }
        binding.btnFiles.setOnClickListener { openFileManager() }
        binding.btnPaste.setOnClickListener { pasteFromClipboard() }
    }

    private fun handleIntent(intent: Intent?) {
        if (intent == null) return

        // Issue #165 — Connections-tab "Active Sessions" tap. Look up the
        // running tab in the shared TabManager and switch to it. No new
        // connection is created; if the tab is gone (race with cleanup),
        // fall through to the normal connection-by-profile path below.
        // VNC-tab-swipe integration step 6c — VNC/console tabs are created
        // directly by their entry-point activities (VncHostsActivity etc.)
        // against the shared app-scoped TabManager, then focused here via
        // EXTRA_TAB_ID, same as the SSH "Active Sessions" path above. Must
        // search the sealed list, not the SSH-only getAllTabs().
        val tabId = intent.getStringExtra(EXTRA_TAB_ID)
        if (tabId != null) {
            val idx = tabManager.getAllTabsSealed().indexOfFirst { it.tabId == tabId }
            if (idx >= 0) {
                Logger.d("TabTerminalActivity", "Focusing tab $tabId at index $idx")
                tabManager.setActiveTab(idx)
                switchToTab(idx)
                return
            } else {
                Logger.w("TabTerminalActivity", "EXTRA_TAB_ID=$tabId not found; falling through")
            }
        }

        // Panes plan Step 3 — PanesFragment's "open" action passes the
        // PaneGroup id. Reattach to an already-parked group's tab first
        // (Step 4's "Keep Running in Background" relaunch path) before
        // dialing fresh connections for every member.
        val paneGroupId = intent.getStringExtra(EXTRA_PANE_GROUP_ID)
        if (paneGroupId != null) {
            openPaneGroup(paneGroupId)
            return
        }

        // Check for widget connection intent
        val widgetConnectionId = intent.getStringExtra("connection_id")
        if (widgetConnectionId != null) {
            Logger.d("TabTerminalActivity", "Handling widget connection: $widgetConnectionId")
            lifecycleScope.launch {
                val profile = withContext(Dispatchers.IO) {
                    app.database.connectionDao().getConnectionById(widgetConnectionId)
                }
                if (profile != null) {
                    connectToProfile(profile)
                } else {
                    Logger.w("TabTerminalActivity", "Widget connection profile not found: $widgetConnectionId")
                    com.google.android.material.snackbar.Snackbar.make(findViewById(android.R.id.content), getString(R.string.terminal_connection_not_found), com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
                }
            }
            return
        }

        // Handle normal connection intent
        val connectionProfileId = intent.getStringExtra(EXTRA_CONNECTION_PROFILE_ID)
        val connectionProfileJson = intent.getStringExtra(EXTRA_CONNECTION_PROFILE)
        val autoConnect = intent.getBooleanExtra(EXTRA_AUTO_CONNECT, true)
        val forceNew = intent.getBooleanExtra(EXTRA_FORCE_NEW, false)

        Logger.d("TabTerminalActivity", "Intent extras: profileId=$connectionProfileId, autoConnect=$autoConnect, forceNew=$forceNew")

        if (connectionProfileId != null) {
            lifecycleScope.launch {
                // Always fetch from DB first to get latest changes (including identity)
                // Only fall back to embedded JSON for quick-connect (unsaved) profiles
                var profile: ConnectionProfile? = withContext(Dispatchers.IO) {
                    app.database.connectionDao().getConnectionById(connectionProfileId)
                }

                // If not in DB, try embedded JSON (for quick-connect)
                if (profile == null && connectionProfileJson != null) {
                    try {
                        profile = quickConnectJson
                            .decodeFromString(ConnectionProfile.serializer(), connectionProfileJson)
                        Logger.d("TabTerminalActivity", "Using embedded profile (quick-connect)")
                    } catch (e: Exception) {
                        Logger.w("TabTerminalActivity", "Failed to decode profile JSON", e)
                    }
                }

                if (profile != null) {
                    Logger.d("TabTerminalActivity", "Found profile: ${profile.name}, identityId: ${profile.identityId}")
                    if (autoConnect) {
                        connectToProfile(profile, forceNew = forceNew)
                        // sftp:// link handoff (see EXTRA_OPEN_SFTP_PATH) — only
                        // open SFTP if the connect above actually produced a
                        // live tab; a failed/cancelled connect leaves nothing
                        // to browse and the user already saw why.
                        val openSftpPath = intent.getStringExtra(EXTRA_OPEN_SFTP_PATH)
                        if (openSftpPath != null) {
                            val connectedTab = tabManager.getAllTabs()
                                .firstOrNull { it.profile.id == profile.id && it.isConnected() }
                            if (connectedTab != null) {
                                openSftpAt(connectedTab, openSftpPath)
                            } else {
                                Logger.w("TabTerminalActivity", "sftp:// link: connect did not produce a live tab, not opening SFTP")
                            }
                        }
                    } else {
                        // autoConnect=false means "surface the existing session" (e.g. notification tap).
                        // connectToProfile already handles the reattach short-circuit, but we must
                        // not open a NEW connection. Find a live tab and switch to it; if none
                        // exists the session is dead — close this activity so the user lands on
                        // MainActivity rather than a blank terminal screen.
                        val existing = tabManager.getAllTabs().firstOrNull {
                            it.profile.id == profile.id && it.isConnected()
                        }
                        if (existing != null) {
                            // Switch by tabId, not a position from the SSH-only
                            // getAllTabs() — that position is not a valid index
                            // into the unified list once VNC/console tabs exist.
                            Logger.i("TabTerminalActivity", "Surfacing live tab ${existing.tabId} for ${profile.name}")
                            if (tabManager.switchToTabById(existing.tabId)) {
                                val idx = tabManager.getAllTabsSealed().indexOfFirst { it.tabId == existing.tabId }
                                if (idx >= 0) switchToTab(idx)
                            }
                        } else {
                            Logger.w(
                                "TabTerminalActivity",
                                "Notification tap: no live tab for ${profile.name} — closing activity"
                            )
                            if (!isFinishing && !isDestroyed && tabManager.getTabCount() == 0) {
                                finish()
                            }
                        }
                    }
                } else {
                    Logger.e("TabTerminalActivity", "Profile not found for ID: $connectionProfileId")
                    com.google.android.material.snackbar.Snackbar.make(findViewById(android.R.id.content), getString(R.string.terminal_connection_profile_not_found), com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
                }
            }
        } else {
            Logger.w("TabTerminalActivity", "No connection profile ID in intent")
        }
    }

    private suspend fun connectToProfile(profile: ConnectionProfile, forceNew: Boolean = false) {
        try {
            // Reattach short-circuit: if the TabManager already has one or more live tabs
            // for this profile, surface one instead of dialing a new session.
            //
            // Skipped when forceNew=true — callers that explicitly open a NEW tab (the
            // connection selector, workspace restore, reconnect-after-close) set this so
            // the user always gets a fresh session rather than being bounced to an existing one.
            //
            // Disconnected stale tabs always fall through to the normal connect path.
            if (!forceNew) {
                val liveTabs = tabManager.getAllTabs().filter {
                    it.profile.id == profile.id && it.isConnected()
                }
                if (liveTabs.isNotEmpty()) {
                    Logger.i(
                        "TabTerminalActivity",
                        "Reattaching: ${liveTabs.size} live tab(s) for ${profile.getDisplayName()}"
                    )
                    if (liveTabs.size == 1) {
                        // Single live tab — surface it directly by tabId, not
                        // a position from the SSH-only getAllTabs() (not a
                        // valid unified-list index once VNC/console tabs exist).
                        val liveTabId = liveTabs[0].tabId
                        runOnUiThread {
                            if (tabManager.switchToTabById(liveTabId)) {
                                val idx = tabManager.getAllTabsSealed().indexOfFirst { it.tabId == liveTabId }
                                if (idx >= 0) switchToTab(idx)
                            }
                            if (!isRecreated) {
                                Snackbar.make(findViewById<android.view.View>(android.R.id.content), getString(R.string.terminal_reattached_to_fmt, profile.name), Snackbar.LENGTH_SHORT).show()
                            }
                        }
                        return
                    }
                    // Multiple live tabs for the same profile — ask the user which one to surface.
                    // "Open new" dismisses the dialog and falls through to create another session.
                    val chosen = suspendCancellableCoroutine<SSHTab?> { cont ->
                        runOnUiThread {
                            val labels = liveTabs.mapIndexed { i, tab ->
                                "Session ${i + 1}: ${tab.getShortTitle()}"
                            }.toTypedArray()
                            MaterialAlertDialogBuilder(this)
                                .setTitle(getString(R.string.terminal_multiple_sessions_title, profile.name))
                                .setItems(labels) { _, which -> cont.resumeWith(Result.success(liveTabs[which])) }
                                .setNegativeButton(R.string.terminal_open_new) { _, _ -> cont.resumeWith(Result.success(null)) }
                                .setOnCancelListener { cont.resumeWith(Result.success(null)) }
                                .show()
                        }
                    }
                    if (chosen != null) {
                        // Surface the chosen tab by id — see the single-live-tab
                        // branch above for why an index from getAllTabs() can't
                        // be used here.
                        val chosenTabId = chosen.tabId
                        runOnUiThread {
                            if (tabManager.switchToTabById(chosenTabId)) {
                                val idx = tabManager.getAllTabsSealed().indexOfFirst { it.tabId == chosenTabId }
                                if (idx >= 0) switchToTab(idx)
                            }
                        }
                        return
                    }
                    // User chose "Open new" — fall through to normal connect path below.
                }
            }

            Logger.i("TabTerminalActivity", "🚀 Starting connection to ${profile.getDisplayName()}")
            runOnUiThread {
                Snackbar.make(findViewById<android.view.View>(android.R.id.content), getString(R.string.xcpng_connecting_fmt, profile.name), Snackbar.LENGTH_SHORT).show()
            }

            // Resolve linked identity if set (for effective credentials)
            val linkedIdentity = if (profile.identityId != null) {
                withContext(Dispatchers.IO) {
                    try {
                        app.database.identityDao().getIdentityById(profile.identityId)?.also {
                            Logger.i("TabTerminalActivity", "Using identity '${it.name}' for connection")
                        }
                    } catch (e: Exception) {
                        Logger.w("TabTerminalActivity", "Error loading linked identity", e)
                        null
                    }
                }
            } else {
                null
            }

            // Use effective credentials: identity overrides profile
            val effectiveUsername = linkedIdentity?.username?.takeIf { it.isNotBlank() } ?: profile.username
            val effectiveAuthType = linkedIdentity?.authType ?: AuthType.fromString(profile.authType)
            val effectiveKeyId = linkedIdentity?.keyId ?: profile.keyId

            // Check authentication requirements and prompt for password if needed
            val hasStoredPassword = withContext(Dispatchers.IO) {
                // Check identity password first, then profile password
                val identityPw = linkedIdentity?.let {
                    app.securePasswordManager.retrievePassword("identity_${it.id}")
                }
                identityPw != null || app.securePasswordManager.retrievePassword(profile.id) != null
            }

            // Check if SSH key is available when PUBLIC_KEY auth is configured
            val keyAvailable = if (effectiveKeyId != null) {
                withContext(Dispatchers.IO) {
                    val keyExists = app.database.keyDao().getKeyById(effectiveKeyId) != null
                    val jschBytes = app.keyStorage.retrieveJSchBytes(effectiveKeyId)
                    val privateKey = if (jschBytes == null) {
                        app.keyStorage.retrievePrivateKey(effectiveKeyId)
                    } else {
                        null
                    }
                    keyExists && (jschBytes != null || privateKey != null)
                }
            } else {
                false
            }

            // Determine if we need to prompt for password:
            // 1. KEYBOARD_INTERACTIVE with no password and no key
            // 2. PUBLIC_KEY auth but key is not available (fallback to password)
            // 3. PASSWORD auth with no stored password
            val needPasswordPrompt = when {
                effectiveAuthType == AuthType.KEYBOARD_INTERACTIVE && !hasStoredPassword && !keyAvailable -> true

                effectiveAuthType == AuthType.PUBLIC_KEY && !keyAvailable && !hasStoredPassword -> {
                    Logger.w("TabTerminalActivity", "SSH key not available (keyId=$effectiveKeyId), falling back to password")
                    true
                }

                effectiveAuthType == AuthType.PASSWORD && !hasStoredPassword -> true

                else -> false
            }

            if (needPasswordPrompt) {
                val promptMessage = if (effectiveAuthType == AuthType.PUBLIC_KEY && !keyAvailable) {
                    getString(R.string.terminal_ssh_key_not_found_prompt_fmt, effectiveUsername, profile.host)
                } else {
                    getString(R.string.terminal_password_required_prompt_fmt, effectiveUsername, profile.host)
                }
                val enteredPassword = promptForPassword(promptMessage)
                if (enteredPassword == null) {
                    Logger.i("TabTerminalActivity", "User cancelled password prompt - closing activity")
                    Snackbar.make(findViewById<android.view.View>(android.R.id.content), getString(R.string.terminal_connection_cancelled), Snackbar.LENGTH_SHORT).show()
                    if (!isFinishing && !isDestroyed && tabManager.getTabCount() == 0) {
                        finish()
                    }
                    return
                }
                withContext(Dispatchers.IO) {
                    // Store password for the profile (SSHConnection will look it up)
                    app.securePasswordManager.storePassword(
                        profile.id,
                        enteredPassword,
                        SecurePasswordManager.StorageLevel.SESSION_ONLY
                    )
                }
            }

            // Wave 2.3 — Telnet branch (no auth, no JSch).
            if (profile.protocol.equals("telnet", ignoreCase = true)) {
                connectTelnetProfile(profile)
                return
            }

            // Create SSH connection
            Logger.d("TabTerminalActivity", "Creating SSH connection via SSHSessionManager")
            val sshConnection = app.sshSessionManager.connectToServer(profile)

            if (sshConnection != null) {
                Logger.i("TabTerminalActivity", "SSH connection established, creating tab")

                // Create new tab with the connection (using user's preferred cursor style)
                val cursorStyle = app.preferencesManager.getCursorStyleInt()
                val tab = tabManager.createTab(profile, cursorStyle, app.preferencesManager.getTranscriptRows())

                if (tab != null) {
                    Logger.d("TabTerminalActivity", "Tab created successfully: ${tab.tabId}")

                    // Auto-start recording if enabled
                    if (app.preferencesManager.isAutoRecordSessions()) {
                        Logger.d("TabTerminalActivity", "Starting session recording")
                        tab.sessionRecorder = SessionRecorder(
                            this,
                            profile.getDisplayName()
                        )
                        tab.sessionRecorder?.startRecording()
                        updateRecordingKeyIndicator()
                    }

                    // Yield to the main dispatcher so the Handler.post { addTabToUI() }
                    // queued by onTabCreated() runs before we call tab.connect(). Both
                    // are posted to the same main looper — onTabCreated's post was
                    // enqueued first, so it executes before our withContext(Main) body.
                    withContext(Dispatchers.Main) {}

                    // Connect the tab's terminal to SSH streams.
                    // For mosh modes ("auto"/"on"): bootstrap mosh-server FIRST
                    // without opening a shell channel — avoids the SSH shell
                    // flashing lastlog on screen then getting wiped when
                    // mosh-client takes over. The mosh-server's own login shell
                    // is the only one; lastlog/MOTD prints normally through it.
                    // For "off" (or telnet): open the SSH shell directly.
                    Logger.i("TabTerminalActivity", "🔌 Connecting terminal to SSH streams...")
                    // Mosh cannot carry a RemoteCommand: mosh-server always starts a
                    // login shell, so handing off would silently drop the command and
                    // land the user in a plain shell (docker exec tabs, forced-command
                    // jails, SFTP-only accounts). Those profiles stay on the SSH channel.
                    val moshMode = if (!profile.remoteCommand.isNullOrBlank()) "off" else profile.moshMode
                    val binaryAvailable = MoshNativeClient.resolveBinary(this) != null
                    val connected: Boolean
                    if (moshMode != "off" && binaryAvailable) {
                        // Mosh path: init connection tracking, bootstrap, then decide.
                        tab.initConnectionForMosh(sshConnection)
                        val moshCmd = profile.advancedSettings?.let { raw ->
                            try {
                                org.json.JSONObject(raw).optString("moshServerCommand")
                                    .takeIf { it.isNotBlank() }
                            } catch (_: Exception) {
                                null
                            }
                        }
                        showToast("Connecting… (trying Mosh)")
                        val handoff = MoshHandoff.bootstrap(
                            sshConnection,
                            this@TabTerminalActivity,
                            app.uiTextResolver,
                            profile.username,
                            profile.host,
                            commandOverride = moshCmd
                        )
                        if (handoff is MoshHandoff.Result.Success) {
                            val moshOk = tab.connectMosh(
                                this,
                                handoff.info.host,
                                handoff.info.port,
                                handoff.info.keyBase64
                            )
                            if (moshOk) {
                                Logger.i("TabTerminalActivity", "✅ MOSH attached for ${profile.getDisplayName()}")
                                showToast("Mosh: ${profile.getDisplayName()}")
                                connected = true
                            } else {
                                // mosh-client process failed to start — fall back.
                                // The mosh-server we just bootstrapped now has no
                                // client and would linger on the host until its
                                // network timeout; reap it now while the SSH
                                // session is still open (best-effort).
                                Logger.w("TabTerminalActivity", "Mosh attach failed; falling back to SSH")
                                MoshHandoff.reapServer(
                                    sshConnection,
                                    handoff.info.serverPid,
                                    handoff.info.port
                                )
                                connected = tab.connect(sshConnection)
                                if (moshMode == "on") {
                                    showErrorSnackbar(message = getString(R.string.terminal_mosh_failed_using_ssh))
                                } else {
                                    showToast(getString(R.string.terminal_connected_to_fmt, profile.getDisplayName()))
                                }
                            }
                        } else {
                            val errMsg = (handoff as? MoshHandoff.Result.Error)?.message
                            Logger.w("TabTerminalActivity", "Mosh bootstrap failed: $errMsg")
                            connected = tab.connect(sshConnection)
                            if (moshMode == "on") {
                                showErrorSnackbar(message = getString(R.string.terminal_mosh_not_available_using_ssh))
                            } else {
                                showToast(getString(R.string.terminal_connected_to_fmt, profile.getDisplayName()))
                            }
                        }
                    } else if (moshMode != "off" && !binaryAvailable) {
                        // Mosh mode requested but no native binary for this ABI.
                        // Open SSH shell; for "on" offer the server-side handoff.
                        connected = tab.connect(sshConnection)
                        if (connected && moshMode == "on") {
                            showToast(getString(R.string.terminal_connected_to_fmt, profile.getDisplayName()))
                            runOnUiThread { showMoshHandoff() }
                        } else {
                            showToast(getString(R.string.terminal_connected_to_fmt, profile.getDisplayName()))
                        }
                    } else {
                        // "off" mode — plain SSH shell.
                        connected = tab.connect(sshConnection)
                        showToast(getString(R.string.terminal_connected_to_fmt, profile.getDisplayName()))
                    }
                    if (connected) {
                        Logger.i("TabTerminalActivity", "TERMINAL CONNECTED SUCCESSFULLY to ${profile.getDisplayName()}")
                        // Connection succeeded — the retry-backoff streak for this
                        // profile no longer applies.
                        sshRetryFailureStreak.remove(profile.id)

                        // Auto-switch to the newly connected tab so the user lands
                        // on it immediately. createTab() already advanced the
                        // TabManager's activeTabIndex; we just need to reflect that
                        // in the UI. Resolve the tab's position in the unified list
                        // by tabId rather than getActiveTabIndex() (in case another
                        // tab was added concurrently) or getAllTabs().indexOf(tab)
                        // (SSH-only list — not a valid unified-list index once
                        // VNC/console tabs exist).
                        val newIdx = tabManager.getAllTabsSealed().indexOfFirst { it.tabId == tab.tabId }
                        runOnUiThread {
                            if (newIdx >= 0) switchToTab(newIdx)
                        }

                        // Update connection statistics (count + timestamp)
                        try {
                            app.database.connectionDao().updateLastConnected(profile.id)
                            Logger.d("TabTerminalActivity", "Updated connection count for ${profile.getDisplayName()}")
                        } catch (e: Exception) {
                            Logger.e("TabTerminalActivity", "Failed to update connection stats", e)
                        }

                        // Observe non-fatal warnings (e.g. X11 server not found).
                        // Shown as a one-time Snackbar so as not to block the terminal.
                        // Cancel any prior collector before launching a new one — prevents
                        // N parallel collectors accumulating after N successful connects.
                        warningsJob?.cancel()
                        warningsJob = lifecycleScope.launch {
                            sshConnection.warnings.collect { message ->
                                runOnUiThread {
                                    val root = window.decorView.rootView
                                    Snackbar.make(root, message, Snackbar.LENGTH_LONG).show()
                                }
                            }
                        }

                        // Per-host status notification is owned by
                        // SSHConnectionService (one notification per active
                        // host, dynamic title). Don't post the legacy
                        // "Connected to … Logged in as root" toast-style one
                        // here — it'd duplicate the service-posted row.
                    } else {
                        Logger.e("TabTerminalActivity", "Failed to connect terminal to SSH for ${profile.getDisplayName()}")
                        showError(getString(R.string.terminal_error_failed_connect_terminal), getString(R.string.status_error))

                        // Check for detailed error info
                        val errorInfo = sshConnection.detailedError.value
                        if (errorInfo != null) {
                            Logger.e("TabTerminalActivity", "Error details: ${errorInfo.userMessage}")
                            runOnUiThread {
                                showSSHConnectionErrorDialog(profile, errorInfo)
                            }

                            // Show error notification
                            NotificationHelper.showConnectionError(
                                this,
                                profile.getDisplayName(),
                                errorInfo.userMessage
                            )
                        }
                    }
                } else {
                    // createTab() returns null only when the tab limit (ui_max_tabs)
                    // is reached. Give the user actionable feedback instead of a
                    // generic "Failed to create terminal tab" message.
                    val limit = tabManager.getTabCount()
                    Logger.e("TabTerminalActivity", "Tab limit reached ($limit tabs open) — cannot open ${profile.getDisplayName()}")
                    showError(
                        getString(R.string.terminal_tab_limit_reached_fmt, limit),
                        getString(R.string.terminal_cannot_open_tab_title)
                    )
                    // Tear down the SSH connection we just established — it can never
                    // be wired to a tab and would otherwise leak until process exit.
                    try {
                        sshConnection.disconnect()
                    } catch (swallowed: Exception) {
                        io.github.tabssh.utils.logging.Logger.d("TabTerminalActivity", "Ignored ${swallowed.javaClass.simpleName}: ${swallowed.message}", swallowed)
                    }
                    // No tab was created — no terminal to show; close the activity so
                    // the user isn't left on a blank screen with no way to recover,
                    // unless other tabs are still open (tab limit was hit *because*
                    // other tabs exist — don't tear them down too).
                    if (!isFinishing && !isDestroyed && tabManager.getTabCount() == 0) {
                        finish()
                    }
                }
            } else {
                // Connection failed - try to get detailed error from last connection attempt
                Logger.e("TabTerminalActivity", "SSH connection returned NULL for ${profile.getDisplayName()}")

                // Get the connection that failed (it may still exist even though connect() returned null)
                val failedConnection = app.sshSessionManager.getConnection(profile.id)
                val errorInfo = failedConnection?.detailedError?.value

                if (errorInfo != null) {
                    runOnUiThread {
                        showSSHConnectionErrorDialog(profile, errorInfo)
                    }

                    // Show error notification
                    NotificationHelper.showConnectionError(
                        this,
                        profile.getDisplayName(),
                        errorInfo.userMessage
                    )
                } else {
                    // Fallback to simple toast if no detailed error available
                    showError(getString(R.string.terminal_ssh_connection_failed_fmt, failedConnection?.loginUser ?: profile.username, profile.host, profile.port), getString(R.string.status_error))

                    // Show generic error notification
                    NotificationHelper.showConnectionError(
                        this,
                        profile.getDisplayName(),
                        getString(R.string.terminal_ssh_connection_failed_fmt, failedConnection?.loginUser ?: profile.username, profile.host, profile.port)
                    )

                    // No tab, no session — close the activity so the user is not
                    // left on a blank screen, unless other tabs are still open.
                    Logger.i("TabTerminalActivity", "Closing activity due to connection failure")
                    if (!isFinishing && !isDestroyed && tabManager.getTabCount() == 0) {
                        finish()
                    }
                }
            }
        } catch (e: CancellationException) {
            // Activity is going away mid-connect. Make sure we don't leave a
            // half-authenticated SSH session orphan in SSHSessionManager —
            // closeConnection is idempotent. Re-throw cancellation so the
            // launching scope sees it correctly.
            Logger.i("TabTerminalActivity", "connectToProfile cancelled for ${profile.getDisplayName()} — closing any orphan SSH session")
            try {
                app.sshSessionManager.closeConnection(profile.id)
            } catch (swallowed: Throwable) {
                io.github.tabssh.utils.logging.Logger.d("TabTerminalActivity", "Ignored ${swallowed.javaClass.simpleName}: ${swallowed.message}", swallowed)
            }
            throw e
        } catch (e: Exception) {
            Logger.e("TabTerminalActivity", "Error connecting to ${profile.getDisplayName()}", e)

            // Try to create a detailed error info from the exception
            val errorInfo = SSHConnectionErrorInfo(
                kind = SSHErrorKind.UNKNOWN,
                errorType = getString(R.string.terminal_connection_error_title),
                userMessage = ThrowableMapper.map(
                    this@TabTerminalActivity,
                    "TabTerminalActivity",
                    e,
                    "SSH connection failed"
                ).message,
                technicalDetails = buildString {
                    appendLine(getString(R.string.terminal_error_exception_fmt, e.javaClass.simpleName))
                },
                possibleSolutions = listOf(
                    getString(R.string.terminal_error_solution_restart_app),
                    getString(R.string.terminal_error_solution_check_settings),
                    getString(R.string.terminal_error_solution_verify_network),
                    getString(R.string.terminal_error_solution_check_logs)
                ),
                exception = e
            )

            runOnUiThread {
                showSSHConnectionErrorDialog(profile, errorInfo)
            }

            // Show error notification
            NotificationHelper.showConnectionError(
                this,
                profile.getDisplayName(),
                errorInfo.userMessage
            )
        }
    }

    /**
     * Wave 2.3 — Telnet connect path (no JSch, no auth).
     */
    private suspend fun connectTelnetProfile(profile: ConnectionProfile) {
        Logger.i("TabTerminalActivity", "Telnet connect to ${profile.getDisplayName()}")
        val telnet = TelnetConnection(profile.host, profile.port.takeIf { it > 0 } ?: 23, app.networkDetector)

        val cursorStyle = app.preferencesManager.getCursorStyleInt()
        val tab = tabManager.createTab(profile, cursorStyle, app.preferencesManager.getTranscriptRows())
        if (tab == null) {
            Logger.e("TabTerminalActivity", "Failed to create tab for ${profile.getDisplayName()}")
            showError(getString(R.string.terminal_error_failed_create_tab), getString(R.string.status_error))
            if (!isFinishing && !isDestroyed && tabManager.getTabCount() == 0) {
                finish()
            }
            return
        }
        withContext(Dispatchers.Main) {}

        val ok = tab.connect(telnet)
        if (ok) {
            showToast(getString(R.string.terminal_connected_telnet_fmt, profile.getDisplayName()))
            try {
                app.database.connectionDao().updateLastConnected(profile.id)
            } catch (e: Exception) {
                Logger.e("TabTerminalActivity", "Failed to update telnet connection stats", e)
            }
            // Per-host status notification is owned by SSHConnectionService
            // (also for telnet — the service tracks the wrapper state). No
            // legacy showConnectionSuccess here.
        } else {
            showError(getString(R.string.terminal_telnet_connection_failed_fmt, profile.host, profile.port), getString(R.string.terminal_connection_error_title))
            NotificationHelper.showConnectionError(
                this,
                profile.getDisplayName(),
                getString(R.string.terminal_telnet_connect_failed_fmt, profile.host, profile.port.takeIf { it > 0 } ?: 23)
            )
            if (!isFinishing && !isDestroyed && tabManager.getTabCount() == 0) {
                finish()
            }
        }
    }

    private fun addTabToUI(tab: SSHTab) {
        if (swipeEnabled) {
            // Rebuild ViewPager2 adapter with updated tabs
            updateViewPagerAdapter()
            Logger.d("TabTerminalActivity", "Added tab to ViewPager2: ${tab.profile.getDisplayName()}")
        } else {
            // Classic mode: add tab to TabLayout only
            val tabLayout = binding.tabLayout
            val newTab = tabLayout.newTab()

            newTab.text = tab.getShortTitle()
            newTab.tag = tab.tabId

            tabLayout.addTab(newTab)

            // Select the new tab
            newTab.select()

            // Attach the terminal to the view
            terminalView?.attachTerminalEmulator(tab.termuxBridge)

            Logger.d("TabTerminalActivity", "Added tab to UI: ${tab.profile.getDisplayName()}")
        }
    }

    /**
     * Update ViewPager2 adapter with current tabs
     */
    private fun updateViewPagerAdapter() {
        // Finish any in-flight text-selection ActionMode before the adapter
        // swap below recycles its anchor TerminalView — a detached
        // TYPE_FLOATING ActionMode is not guaranteed by the framework to
        // fire onDestroyActionMode, which would otherwise leave
        // swipeSuspendedForSelection stuck true forever (permanently
        // disabling tab-switch swipes until the activity is recreated).
        selectionActionMode?.finish()

        val allTabs = tabManager.getAllTabsSealed()

        // Get font preferences
        val fontSize = app.preferencesManager.getFontSizeSp()
        val fontValue = app.preferencesManager.getFontFamily()

        // Create URL detection callback if enabled
        val urlDetectionCallback = if (app.preferencesManager.isDetectUrls()) {
            { url: String -> showUrlDialog(url) }
        } else {
            null
        }

        if (pagerAdapter == null) {
            // First time setup
            pagerAdapter = TerminalPagerAdapter(
                allTabs,
                fontSize,
                fontValue,
                urlDetectionCallback,
                onSelectionStarted = { tv -> startTerminalSelectionActionMode(tv) },
                onSelectionEnded = { selectionActionMode?.finish() },
                onContextMenuRequested = { _, _ -> showTerminalMenu() },
                onPaneReconnect = { panesTab, index -> reconnectPaneWindow(panesTab, index) },
                reverseScrollDirection = app.preferencesManager.isReverseScrollDirection(),
                wheelLinesPerNotch = app.preferencesManager.getWheelLinesPerNotch(),
                lineSpacingPercent = app.preferencesManager.getLineSpacingPercent(),
                themeResolver = { themeId -> app.themeManager.getThemeById(themeId) }
            )
            // Suppress onPageSelected / onTabSelected while the adapter is
            // being installed. viewPager.adapter resets the pager to page 0,
            // then setCurrentItem scrolls to the target — both fire
            // onPageSelected asynchronously via the Choreographer layout pass,
            // AFTER this synchronous code returns. Registering the callback
            // here (while the flag is still true) and deferring the flag clear
            // via viewPager.post ensures those async events are still suppressed
            // when the layout frame fires.
            isUpdatingAdapter = true
            viewPager?.adapter = pagerAdapter

            // Edge-zone swipe gating is handled by the dispatchTouchEvent
            // override (applyEdgeSwipeGate) — nothing to install on the pager.

            // Jump to the tab that was active before this activity was created.
            val activeIdx = tabManager.getActiveTabIndex().coerceIn(0, (allTabs.size - 1).coerceAtLeast(0))
            viewPager?.setCurrentItem(activeIdx, false)

            // Setup TabLayoutMediator to sync TabLayout with ViewPager2
            tabLayoutMediator?.detach()
            tabLayoutMediator = TabLayoutMediator(binding.tabLayout, binding.viewPager) { tab, position ->
                tab.text = allTabs.getOrNull(position)?.shortTitle() ?: "Tab ${position + 1}"
                tab.tag = allTabs.getOrNull(position)?.tabId
            }
            tabLayoutMediator?.attach()

            // Register page change callback while flag is still true so any
            // adapter-reset onPageSelected events (fired in the next layout
            // frame) are suppressed before the flag is cleared.
            viewPager?.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
                override fun onPageSelected(position: Int) {
                    // Suppress during adapter swap — see isUpdatingAdapter.
                    if (isUpdatingAdapter) return
                    tabManager.switchToTab(position)
                    // Focus the newly visible page's input view so keyboard
                    // input (hardware + IME) works immediately after a swipe,
                    // without requiring an extra tap (console keyboard fix).
                    viewPager?.post { getActiveInputView()?.requestFocus() }
                    Logger.d("TabTerminalActivity", "Swiped to tab $position")
                }
            })

            // Defer the flag clear to after the Choreographer layout pass so
            // the async onPageSelected(0) from the adapter reset is still
            // caught by the guard above.
            viewPager?.post { isUpdatingAdapter = false }
        } else {
            // Recreate adapter with new tabs list. The existing onPageChangeCallback
            // is already registered; isUpdatingAdapter suppresses it during the
            // swap. Both viewPager.adapter (resets to page 0) and setCurrentItem
            // fire onPageSelected asynchronously via the Choreographer layout pass —
            // defer the flag clear via viewPager.post so those async events are still
            // suppressed when the layout frame fires.
            isUpdatingAdapter = true
            pagerAdapter = TerminalPagerAdapter(
                allTabs,
                fontSize,
                fontValue,
                urlDetectionCallback,
                onSelectionStarted = { tv -> startTerminalSelectionActionMode(tv) },
                onSelectionEnded = { selectionActionMode?.finish() },
                onContextMenuRequested = { _, _ -> showTerminalMenu() },
                onPaneReconnect = { panesTab, index -> reconnectPaneWindow(panesTab, index) },
                reverseScrollDirection = app.preferencesManager.isReverseScrollDirection(),
                wheelLinesPerNotch = app.preferencesManager.getWheelLinesPerNotch(),
                lineSpacingPercent = app.preferencesManager.getLineSpacingPercent(),
                themeResolver = { themeId -> app.themeManager.getThemeById(themeId) }
            )
            viewPager?.adapter = pagerAdapter

            // Navigate to wherever TabManager says is active (covers both the
            // "new tab added" and "tab removed" cases correctly).
            val targetPosition = tabManager.getActiveTabIndex().coerceIn(0, (allTabs.size - 1).coerceAtLeast(0))
            viewPager?.setCurrentItem(targetPosition, false)

            // Re-attach mediator
            tabLayoutMediator?.detach()
            tabLayoutMediator = TabLayoutMediator(binding.tabLayout, binding.viewPager) { tab, position ->
                tab.text = allTabs.getOrNull(position)?.shortTitle() ?: "Tab ${position + 1}"
                tab.tag = allTabs.getOrNull(position)?.tabId
            }
            tabLayoutMediator?.attach()

            // Defer the flag clear to after the layout pass — same reasoning as
            // the first-time setup path above.
            viewPager?.post { isUpdatingAdapter = false }
        }

        // Push the current theme into the freshly-created adapter so pages
        // are rendered with the correct colors from the first onBindViewHolder
        // call. Without this, pagerAdapter.currentTheme stays null (the default)
        // and each terminal page shows the default theme regardless of what the
        // user has selected. applyCurrentTheme() is idempotent — calling it here
        // costs nothing and guarantees correctness whether this is first setup or
        // a tab-count change triggered recreation.
        applyCurrentTheme()
    }

    private fun removeTabFromUI(index: Int) {
        if (swipeEnabled) {
            // Rebuild ViewPager2 adapter
            updateViewPagerAdapter()
        } else {
            // Classic mode: remove from TabLayout
            val tabLayout = binding.tabLayout
            if (index < tabLayout.tabCount) {
                tabLayout.removeTabAt(index)
            }
        }
    }

    /**
     * Observe [tab]'s multiplexer StateFlow and update the PREFIX key visual
     * state in real time. Cancels any previous observer so only one tab's state
     * drives the keyboard bar at a time.
     *
     * - Green + full alpha: multiplexer attached → prefix sends correctly
     * - Dim + still clickable: no multiplexer → click shows type picker
     *
     * RepeatOnLifecycleWrongUsage is suppressed deliberately: the check
     * assumes repeat-per-call leaks duplicate collectors, but this observer
     * is keyed to the active tab (not the view), must restart on every tab
     * switch, and cancels the previous job before launching — exactly one
     * collector exists at any time.
     */
    @SuppressLint("RepeatOnLifecycleWrongUsage")
    private fun observeMultiplexerState(tab: SSHTab?) {
        multiplexerObserverJob?.cancel()
        // The picker's item lambda captures the tab it was built for, so a
        // dialog left over from the previous tab would drive a session the
        // user is no longer looking at.
        dismissMultiplexerDialogs()
        if (tab == null) {
            // A graphical tab has no SSHTab to observe, but it may still have a
            // multiplexer the user picked for it — keep the PRE key green so
            // the remembered choice stays visible after a tab switch.
            val consoleType = tabManager.getActiveTabSealed()
                ?.takeIf { activeGraphicalDisplayMode() != null }
                ?.let { consoleMultiplexerType[it.tabId] }
            updatePrefixKeyVisual(consoleType)
            return
        }
        multiplexerObserverJob = lifecycleScope.launch {
            // STARTED-scoped: a request that lands while the activity is
            // backgrounded must not show() on a stopped window; the StateFlow
            // replays it on return to the foreground.
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    tab.activeMultiplexerTypeFlow.collect { type ->
                        updatePrefixKeyVisual(type)
                    }
                }
                // ASK-mode picker (IDEA.md feature 21): the tab publishes a
                // pending request after connect; show the attach/create dialog
                // when this tab is the one being observed. StateFlow retention
                // means a request raised while another tab was active still
                // surfaces on switch-back.
                launch {
                    tab.multiplexerAskRequestFlow.collect { req ->
                        if (req != null) showMultiplexerAskDialog(tab, req)
                    }
                }
            }
        }
    }

    // Tracks the visible ASK-mode picker so a re-emission (tab switch,
    // config change re-collect) never stacks a second dialog.
    private var multiplexerAskDialog: AlertDialog? = null

    // The follow-up name prompt is tracked for the same reason, and because
    // both must be torn down before the window they are attached to.
    private var multiplexerCreateDialog: AlertDialog? = null

    /** Tears down any visible ASK-mode dialog; safe to call repeatedly. */
    private fun dismissMultiplexerDialogs() {
        multiplexerCreateDialog?.dismiss()
        multiplexerCreateDialog = null
        multiplexerAskDialog?.dismiss()
        multiplexerAskDialog = null
    }

    /**
     * ASK-mode multiplexer picker: lists the remote's existing sessions with
     * an attach action each, plus "Create new session". Cancel/skip leaves
     * the plain shell (the tab clears its request so the dialog won't recur).
     */
    private fun showMultiplexerAskDialog(
        tab: SSHTab,
        req: SSHTab.MultiplexerAskRequest
    ) {
        if (multiplexerAskDialog?.isShowing == true || multiplexerCreateDialog?.isShowing == true) return
        val labels = req.sessions.map { getString(R.string.terminal_multiplexer_attach_fmt, it) } + getString(R.string.terminal_multiplexer_create_new_session)
        multiplexerAskDialog = MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.terminal_multiplexer_sessions_title, req.type, tab.profile.host))
            .setItems(labels.toTypedArray()) { _, which ->
                // setItems auto-dismisses, so drop the reference before the
                // create prompt checks the stacking guard.
                multiplexerAskDialog = null
                if (which < req.sessions.size) {
                    tab.attachMultiplexerSession(req.type, req.sessions[which])
                } else {
                    showMultiplexerCreateDialog(tab, req)
                }
            }
            .setNegativeButton(R.string.terminal_skip) { _, _ -> tab.dismissMultiplexerAsk() }
            .setOnCancelListener { tab.dismissMultiplexerAsk() }
            .show()
    }

    /**
     * Name prompt for the ASK-mode "Create new session" choice, prefilled
     * with the profile's default session name.
     */
    private fun showMultiplexerCreateDialog(
        tab: SSHTab,
        req: SSHTab.MultiplexerAskRequest
    ) {
        val form = DialogFields.form(this)
        val input = DialogFields.addText(
            form,
            hint = getString(R.string.multiplexer_session_name_hint),
            initial = req.defaultSessionName
        )
        input.setSelection(input.text?.length ?: 0)
        multiplexerCreateDialog = MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.terminal_new_multiplexer_session_title, req.type))
            .setMessage(R.string.terminal_new_multiplexer_session_message)
            .setView(form.root)
            .setPositiveButton(R.string.container_create) { _, _ ->
                val name = input.text.toString().trim()
                if (name.isNotEmpty() && !name.contains(' ')) {
                    tab.createMultiplexerSession(req.type, name)
                } else {
                    // Re-prompt rather than clearing the request: a typo must not
                    // strand the user on a plain shell with no way back to the picker.
                    com.google.android.material.snackbar.Snackbar.make(findViewById(android.R.id.content), getString(R.string.terminal_session_name_invalid), com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
                    multiplexerCreateDialog = null
                    showMultiplexerCreateDialog(tab, req)
                }
            }
            .setNegativeButton(R.string.cancel) { _, _ -> tab.dismissMultiplexerAsk() }
            .setOnCancelListener { tab.dismissMultiplexerAsk() }
            .show()
    }

    /**
     * Panes plan Step 3 — [updatePrefixKeyVisual]'s "is PRE key disabled for
     * this connection" check is keyed off [SSHTab.isPrefixKeyEnabled], which
     * only exists on SSH tabs. `tabManager.getActiveTab()` already returns
     * null for a Tab.Panes active tab (it's SSH-only by design), so without
     * this resolver the PRE key would silently fall back to the generic
     * "no mux" grey state for every Panes tab instead of reflecting the
     * focused pane's actual SSHTab. One small resolver here — rather than
     * threading a Panes-aware tab lookup through updatePrefixKeyVisual's
     * ~11 call sites — keeps the fix isolated and additive.
     */
    private fun resolveActiveSshTabForPrefixKey(): SSHTab? {
        if (bottomPaneFocused) return splitTab
        return when (val entry = tabManager.getActiveTabSealed()) {
            is Tab.Ssh -> entry.sshTab
            is Tab.Panes -> entry.panesTab.focusedEntry()?.sshTab
            else -> null
        }
    }

    private fun updatePrefixKeyVisual(multiplexerType: String?) {
        // Four distinct visual states:
        //   0. Disabled (picker's per-connection "Disable PRE key" row) → forced heavy dim,
        //      regardless of armed/mux state — the key stays tappable/long-pressable
        //      (tap logs a no-op, long-press still opens the re-enable picker) but
        //      must *look* inert so a disabled key never appears to be live.
        //   1. Armed (prefixArmed = true)     → solid green fill — latch ready to fire
        //   2. Mux detected (type != null)    → green outline only — mux present, not armed
        //   3. No mux                         → default grey — nothing to send
        // The active=true solid fill is reserved for the armed state only so the user
        // can tell the difference between "mux running" and "about to send prefix".
        val muxGreen = ContextCompat.getColor(this, R.color.status_success)
        val activeTab = resolveActiveSshTabForPrefixKey()
        val activeMultiplexerType = if (activeTab != null) activeTab.activeMultiplexerType else multiplexerType
        when {
            activeTab != null && !activeTab.isPrefixKeyEnabled ->
                binding.multiRowKeyboard.setKeyState(
                    "PREFIX",
                    active = false,
                    enabled = true,
                    dimmed = true
                )

            prefixArmed ->
                binding.multiRowKeyboard.setKeyState("PREFIX", active = true, enabled = true)

            activeMultiplexerType != null ->
                binding.multiRowKeyboard.setKeyState(
                    "PREFIX",
                    active = false,
                    enabled = true,
                    accentColor = muxGreen
                )

            else ->
                binding.multiRowKeyboard.setKeyState("PREFIX", active = false, enabled = true)
        }
        // Label is always "PRE"; brackets indicate the latch is armed.
        val label = if (prefixArmed) "[PRE]" else "PRE"
        binding.multiRowKeyboard.setKeyLabel("PREFIX", label)
    }

    /**
     * Resolve the PRE-key prefix binding to use for [type] (tmux, screen,
     * zellij, or Herdr) on [profile]'s connection. Precedence: [profile]'s own
     * per-host override for that type (`ConnectionProfile
     * .multiplexerPrefixTmuxOverride`/`...ScreenOverride`/`...ZellijOverride`)
     * if set and valid > the app-wide global default
     * (`PreferenceManager.getMultiplexerPrefix(type)`). Lets one host bind
     * PRE to "C-b" for tmux while every other host keeps the global "C-Space",
     * independently for tmux/screen/zellij. Herdr uses its global setting.
     */
    private fun resolvePrefixBinding(profile: ConnectionProfile?, type: String?): String {
        val override = when (type) {
            "tmux" -> profile?.multiplexerPrefixTmuxOverride
            "screen" -> profile?.multiplexerPrefixScreenOverride
            "zellij" -> profile?.multiplexerPrefixZellijOverride
            "herdr" -> null
            else -> null
        }
        if (!override.isNullOrBlank() && PrefixParser.isValid(override)) {
            return override
        }
        return app.preferencesManager.getMultiplexerPrefix(type ?: "tmux")
    }

    /**
     * Convert a prefix notation string to a compact key label.
     * "C-b" → "^B", "C-Space" → "^Sp", "M-b" → "M-b", literals pass through.
     */
    private fun prefixToShortLabel(notation: String): String {
        val t = notation.trim()
        return when {
            t.matches(Regex("^(C-|\\^|Ctrl[-+])([a-zA-Z])$", RegexOption.IGNORE_CASE)) ->
                "^${t.last().uppercaseChar()}"

            t.matches(Regex("^(C-|\\^|Ctrl[-+])Space$", RegexOption.IGNORE_CASE)) ->
                "^Sp"

            t.matches(Regex("^(M-|Alt[-+])([a-zA-Z])$", RegexOption.IGNORE_CASE)) ->
                "M-${t.last()}"

            t.length <= 4 -> t

            else -> t.take(4)
        }
    }

    /**
     * Show the PRE-key picker (long-press on the PREFIX key). A picked type
     * takes effect immediately AND is persisted as a per-connection override
     * (`ConnectionProfile.multiplexerOverride`) so it survives reconnects and
     * app restarts. Precedence: override > live detection > global default.
     * "Auto (detect)" clears the override and hands control back to the
     * detection loop. There is no global on/off toggle — PRE key
     * enablement is per-connection only: the last row disables the PRE key
     * for this connection and, once disabled, toggles in place back to
     * "Enable PRE key" so long-press remains the only way to re-enable it.
     */
    private fun showMultiplexerPickerDialog() {
        val prefs = app.preferencesManager
        val tab = resolveActiveSshTabForPrefixKey() ?: return
        val tmuxLabel = prefixToShortLabel(prefs.getMultiplexerPrefix("tmux"))
        val zellijLabel = prefixToShortLabel(prefs.getMultiplexerPrefix("zellij"))
        val screenLabel = prefixToShortLabel(prefs.getMultiplexerPrefix("screen"))
        val herdrLabel = prefixToShortLabel(prefs.getMultiplexerPrefix("herdr"))
        val isEnabled = tab.isPrefixKeyEnabled
        val types = arrayOf(
            getString(R.string.terminal_pre_key_picker_auto),
            getString(R.string.terminal_pre_key_picker_tmux, tmuxLabel),
            getString(R.string.terminal_pre_key_picker_zellij, zellijLabel),
            getString(R.string.terminal_pre_key_picker_screen, screenLabel),
            getString(R.string.terminal_pre_key_picker_herdr, herdrLabel),
            if (isEnabled) {
                getString(R.string.terminal_pre_key_picker_disable)
            } else {
                getString(R.string.terminal_pre_key_picker_enable)
            }
        )
        val keys = arrayOf("auto", "tmux", "zellij", "screen", "herdr", "toggle_off")
        // setMessage and setItems both occupy the dialog body — using both silently
        // hides the item list. Move the hint into the title so the list renders.
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.terminal_pre_key_multiplexer_title)
            .setItems(types) { _, which ->
                // "auto" means no override — stored as NULL. The last row is
                // "off" when currently enabled, or back to "auto" (re-enable)
                // when currently disabled — it never writes a literal "off"
                // while already off.
                val override = when (keys[which]) {
                    "auto" -> null
                    "toggle_off" -> if (isEnabled) "off" else null
                    else -> keys[which]
                }
                tab.applyMultiplexerOverride(override)
                persistMultiplexerOverride(tab.profile.id, override)
                if (keys[which] == "toggle_off" && override == "off" && prefixArmed) {
                    prefixArmed = false
                    prefixArmedType = null
                    getActiveTerminalView()?.let { tv ->
                        tv.setPendingPrefix(null)
                        tv.onPrefixConsumed = null
                    }
                }
                updatePrefixKeyVisual(tab.activeMultiplexerType)
                Logger.i(
                    "TabTerminalActivity",
                    "Multiplexer override set to ${override ?: "auto"} for ${tab.profile.getDisplayName()}"
                )
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /**
     * Persist the per-connection PRE-key override picked in the long-press
     * dialog. Re-reads the row before writing so a concurrent edit in
     * ConnectionEditActivity isn't clobbered with the tab's stale in-memory
     * profile snapshot.
     */
    private fun persistMultiplexerOverride(connectionId: String, override: String?) {
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val dao = app.database.connectionDao()
                val fresh = dao.getConnectionById(connectionId) ?: return@launch
                dao.updateConnection(fresh.copy(multiplexerOverride = override))
            } catch (e: Exception) {
                Logger.w("TabTerminalActivity", "Failed to persist multiplexer override: ${e.message}")
            }
        }
    }

    private fun switchToTab(index: Int) {
        if (swipeEnabled) {
            // Use smooth=false so programmatic jumps (tab-bar tap, keyboard shortcut,
            // onActiveTabChanged) never trigger an animation that can re-fire
            // onPageSelected. User swipes already have their own smooth animation
            // handled by ViewPager2 internally — no need for us to add one.
            viewPager?.setCurrentItem(index, false)
        } else {
            // Classic mode: attach terminal to single view
            val tab = tabManager.getTab(index)
            if (tab != null) {
                // Connect terminal view to the tab's terminal emulator
                val terminal = tab.termuxBridge
                terminalView?.attachTerminalEmulator(terminal)

                // Per-connection font size / theme override win over the
                // global preference, same as a swipeable (pager) tab.
                val fontSize = tab.profile.fontSizeOverride
                    ?: app.preferencesManager.getFontSizeSp()
                terminalView?.setFontSize(fontSize)
                app.themeManager.getThemeById(tab.profile.theme)?.let { theme ->
                    terminalView?.applyTheme(theme)
                } ?: applyCurrentTheme()

                // Deactivate previous tab
                tabManager.getActiveTab()?.deactivate()

                // Activate new tab
                tab.activate()

                // Update toolbar title
                supportActionBar?.title = tab.getDisplayTitle()

                Logger.d("TabTerminalActivity", "Switched to tab: ${tab.profile.getDisplayName()}")
            }
        }
        syncActiveTabUi(index)
    }

    /**
     * Re-sync all per-tab UI state (PREFIX key visual/armed-latch, recording
     * indicator, input focus) to whichever tab is now active. Split out from
     * [switchToTab] because `onActiveTabChanged`'s re-entrancy guard skips
     * calling `switchToTab` whenever the ViewPager2 already landed on the
     * target page itself (every real user swipe — `onPageSelected` moves
     * `viewPager.currentItem` before this fires) — without this as a
     * standalone call, that guard silently starved the PREFIX key's visual
     * (and recording indicator) of ever re-syncing on a swipe, so it kept
     * showing whichever tab's state was last synced by a programmatic
     * switch, making PRE's enable/disable state appear to "follow" across
     * every tab instead of being per-tab.
     */
    private fun syncActiveTabUi(index: Int) {
        syncSplitPaneForActiveTab()
        // Disarm any pending PREFIX latch — the latch belongs to the previous tab's
        // terminal session and must not bleed into the new tab.
        if (prefixArmed) {
            prefixArmed = false
            prefixArmedType = null
            getActiveTerminalView()?.let { tv ->
                tv.setPendingPrefix(null)
                tv.onPrefixConsumed = null
            }
        }
        // Mirror the new tab's multiplexer detection state to the PREFIX key.
        observeMultiplexerState(tabManager.getTab(index))
        // Recording is tracked per-tab — sync the keyboard's stop-recording
        // key to whatever the newly active tab's actual state is.
        updateRecordingKeyIndicator()
        // Screen capture mirrors the whole display — pause the mp4 while any
        // tab other than the recorded one is visible, resume when it returns.
        syncVideoRecordingPause(index)
        // Give the newly active tab's input view focus so hardware key events
        // and the IME attach to it immediately, without requiring a tap first
        // (Issue: console keyboard input silently dropped after a tab switch).
        getActiveInputView()?.requestFocus()
    }

    private fun updateTabIcon(tab: SSHTab, state: ConnectionState) {
        val tabLayout = binding.tabLayout

        // Find the tab by ID
        for (i in 0 until tabLayout.tabCount) {
            val tabLayoutTab = tabLayout.getTabAt(i)
            if (tabLayoutTab?.tag == tab.tabId) {
                // Update tab appearance based on connection state
                when (state) {
                    ConnectionState.CONNECTED -> {
                        // Green indicator or checkmark
                        tabLayoutTab.setIcon(R.drawable.ic_connected)
                    }

                    ConnectionState.CONNECTING -> {
                        // Orange/yellow indicator
                        tabLayoutTab.setIcon(R.drawable.ic_connecting)
                    }

                    ConnectionState.ERROR -> {
                        // Red error indicator
                        tabLayoutTab.setIcon(R.drawable.ic_error)
                    }

                    ConnectionState.DISCONNECTED -> {
                        // Gray or no icon
                        tabLayoutTab.icon = null

                        // Wave 1.1 — instead of auto-closing the tab after 2s,
                        // show a Reconnect / Close dialog so the user can resume
                        // the session in one tap. Common case: SSH timeout, server
                        // restart, brief network blip — auto-close was destroying
                        // the user's tab + scrollback unnecessarily.
                        //
                        // Refinement: if the remote shell reported a clean exit
                        // (status 0 from `exit`/`logout`) just close the tab —
                        // the user explicitly ended the session, so prompting
                        // them to reconnect is friction. The reconnect dialog
                        // is for *unexpected* disconnects (status -1 = no
                        // exit-status message, or non-zero = abnormal exit).
                        // SSH connection exit status takes precedence.
                        // For mosh/telnet/standalone (connection == null) fall back
                        // to the PTY session exit code captured in TermuxBridge.
                        // Exit 0 = user explicitly exited; non-zero = unexpected.
                        val exitStatus = tab.connection?.getShellExitStatus()
                            ?: tab.termuxBridge.moshLastExitCode
                        Logger.i(
                            "TabTerminalActivity",
                            "Tab ${tab.tabId} disconnected (exit=$exitStatus)"
                        )
                        if (exitStatus == 0) {
                            // closeTabById → SSHTab.cleanup() → disconnect() is
                            // blocking I/O (JSch socket teardown + termux bridge
                            // stream close) — same hazard closeSplitPane() already
                            // guards against. A half-closed socket right after the
                            // remote drops the channel can block on the OS TCP
                            // timeout, hanging the UI thread on a clean `exit`.
                            // onTabClosed's own callbacks already post back to the
                            // main looper, so it is safe to close off-thread here.
                            // closeTabById fires onTabClosed which calls finish()
                            // when tab count reaches 0 — don't call finish()
                            // here too or we get a double-finish race.
                            app.applicationScope.launch(Dispatchers.IO) {
                                tabManager.closeTabById(tab.tabId)
                            }
                        } else {
                            showReconnectDialog(tab)
                        }
                    }

                    else -> {}
                }
                break
            }
        }
    }

    /**
     * Wave 1.1 — when a tab's SSH session ends (server-side exit, timeout,
     * network blip), keep the tab and show a Reconnect / Close dialog
     * instead of auto-destroying it. The user's scrollback stays visible
     * behind the dialog so they can read the last output before deciding.
     *
     * When mosh fails fast (UDP blocked — "nothing received from server on port"),
     * a neutral "Try SSH instead" button is offered so the user can fall back
     * without editing the profile.
     */
    private fun showReconnectDialog(tab: SSHTab) {
        if (isFinishing || isDestroyed) return

        val tabId = tab.tabId
        val profile = tab.profile
        // Mosh "nothing received from server" exits quickly with a non-zero code.
        // Offer SSH fallback only when mosh was actually attempted and failed fast.
        val isMoshFastFail = tab.termuxBridge.moshFailedFast && profile.moshMode != "off"

        // Silent mosh→SSH fallback: when mosh exits fast (UDP blocked by carrier,
        // host firewall, etc.) and we haven't already fallen back for this profile,
        // transparently reconnect over plain SSH. Per the fallback-chain policy,
        // intermediate failures are logged at INFO and never surfaced as errors —
        // the user only sees a dialog if SSH *also* fails.
        if (isMoshFastFail && !moshFallbackAttempted.contains(profile.id)) {
            moshFallbackAttempted.add(profile.id)
            Logger.i(
                "TabTerminalActivity",
                "Mosh failed fast for tab $tabId — silently falling back to SSH (UDP likely blocked)"
            )
            isReconnecting = true
            tabManager.closeTabById(tabId)
            lifecycleScope.launch {
                try {
                    // Re-read from DB: `profile` is the tab's construction-time
                    // snapshot, which goes stale if settings (e.g. the PRE key
                    // multiplexer override) were changed and persisted mid-session.
                    val fresh = withContext(Dispatchers.IO) {
                        app.database.connectionDao().getConnectionById(profile.id)
                    } ?: profile
                    connectToProfile(fresh.copy(moshMode = "off"), forceNew = true)
                } finally {
                    isReconnecting = false
                    if (!isFinishing && !isDestroyed && tabManager.getTabCount() == 0) {
                        Logger.i(
                            "TabTerminalActivity",
                            "Silent SSH fallback produced no tabs — finishing activity"
                        )
                        finish()
                    }
                }
            }
            return
        }

        val builder = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.terminal_connection_closed_title)
            .setMessage(getString(R.string.terminal_disconnected_diagnosing, profile.getDisplayName()))
            .setCancelable(false)
            .setPositiveButton(R.string.terminal_reconnect) { _, _ ->
                Logger.i("TabTerminalActivity", "User chose RECONNECT for tab $tabId")
                // Close the dead tab object then start a fresh connect to the
                // same profile — keeps the slot in the tab strip. The
                // `isReconnecting` flag prevents `onTabClosed` from
                // auto-finishing this activity in the brief window between
                // closeTab and the new tab being created. Cleared in the
                // coroutine's finally{} so a failed reconnect still lets
                // the activity finish if no tabs remain.
                isReconnecting = true
                tabManager.closeTabById(tabId)
                lifecycleScope.launch {
                    try {
                        // Re-read from DB: `profile` is the tab's construction-time
                        // snapshot, which goes stale if settings (e.g. the PRE key
                        // multiplexer override) were changed and persisted mid-session.
                        val fresh = withContext(Dispatchers.IO) {
                            app.database.connectionDao().getConnectionById(profile.id)
                        } ?: profile
                        // forceNew=true: old tab was just closed; always open a fresh session.
                        connectToProfile(fresh, forceNew = true)
                    } finally {
                        isReconnecting = false
                        // If the reconnect failed (no new tab landed) and
                        // we're still alive, walk out the same as a normal
                        // close-on-empty would.
                        if (!isFinishing && !isDestroyed && tabManager.getTabCount() == 0) {
                            Logger.i("TabTerminalActivity", "Reconnect produced no tabs — finishing activity")
                            finish()
                        }
                    }
                }
            }
            .setNegativeButton(R.string.terminal_close_tab) { _, _ ->
                Logger.i("TabTerminalActivity", "User chose CLOSE for tab $tabId")
                if (tabManager.closeTabById(tabId) != null) {
                    if (tabManager.getTabCount() == 0) finish()
                }
            }

        if (isMoshFastFail) {
            // UDP is likely blocked by the carrier. Offer a one-shot SSH reconnect
            // without permanently changing the saved profile.
            builder.setNeutralButton(R.string.terminal_try_ssh_instead) { _, _ ->
                Logger.i("TabTerminalActivity", "User chose SSH FALLBACK for mosh tab $tabId")
                isReconnecting = true
                tabManager.closeTabById(tabId)
                lifecycleScope.launch {
                    try {
                        // Re-read from DB: `profile` is the tab's construction-time
                        // snapshot, which goes stale if settings (e.g. the PRE key
                        // multiplexer override) were changed and persisted mid-session.
                        val fresh = withContext(Dispatchers.IO) {
                            app.database.connectionDao().getConnectionById(profile.id)
                        } ?: profile
                        connectToProfile(fresh.copy(moshMode = "off"), forceNew = true)
                    } finally {
                        isReconnecting = false
                        if (!isFinishing && !isDestroyed && tabManager.getTabCount() == 0) {
                            Logger.i("TabTerminalActivity", "SSH fallback produced no tabs — finishing activity")
                            finish()
                        }
                    }
                }
            }
        }

        val dialog = builder.show()

        // Run the reachability ladder off the main thread and rewrite the
        // dialog body with a specific reason (DNS / host down / SSH down /
        // mosh UDP blocked) instead of leaving the user with the generic
        // socket error JSch surfaced. The dialog stays interactive while
        // the probe runs — worst case it finishes ~4 s later.
        // A probe from this device says nothing about a server behind a jump host or proxy
        if (tab.connection?.isRouted == true) return
        lifecycleScope.launch {
            val result = ConnectionDiagnostic.diagnose(
                host = profile.host,
                sshPort = profile.port,
                moshFailedFast = isMoshFastFail
            )
            if (!isFinishing && !isDestroyed && dialog.isShowing) {
                dialog.setMessage(getString(R.string.terminal_disconnected_detail, profile.getDisplayName(), result.userMessage))
            }
        }
    }

    // Per-tab connectionState observers for Vnc/Console tabs, keyed by tabId.
    // The SSH equivalent lives in TabManager (SSH-typed listener); these are
    // activity-scoped so they die with the UI that would show the dialog.
    private val consoleGateObservers = mutableMapOf<String, Job>()

    /**
     * VNC/SPICE close policy — mirrors the SSH exit-code gate in
     * [updateTabIcon]: a session that ended cleanly (orderly server EOF /
     * native SPICE disconnect) closes its tab like `exit` status 0; an
     * abrupt drop (reset, mid-stream EOF, protocol or native error) shows a
     * reconnect dialog. Each Vnc/Console tab's connectionState is observed
     * with the same has-been-connected gating TabManager applies to SSH
     * tabs, so a freshly created (still DISCONNECTED) tab is never treated
     * as a dead session.
     */
    private fun wireConsoleClosePolicy() {
        lifecycleScope.launch {
            tabManager.allTabsFlow.collect { tabs ->
                // Drop observers for tabs that no longer exist.
                val live = tabs.map { it.tabId }.toSet()
                (consoleGateObservers.keys - live).forEach { id ->
                    consoleGateObservers.remove(id)?.cancel()
                }
                tabs.forEach { tab ->
                    if (tab.tabId in consoleGateObservers) return@forEach
                    val stateFlow = when (tab) {
                        is Tab.Ssh -> return@forEach

                        is Tab.Vnc -> tab.vncTab.connectionState

                        is Tab.Console -> tab.consoleTab.connectionState

                        // Panes tabs have no single connection state to gate a
                        // close policy on — each pane's own SSHTab already goes
                        // through the SSH close-policy path independently.
                        is Tab.Panes -> return@forEach
                    }
                    consoleGateObservers[tab.tabId] = lifecycleScope.launch {
                        var hasBeenConnected = false
                        stateFlow.collect { state ->
                            if (state == ConnectionState.CONNECTED) {
                                hasBeenConnected = true
                                // Live graphical session → make sure the session
                                // service is running so the per-tab "Connected"
                                // notification (with its Disconnect action) is
                                // posted — the SSH path starts it from
                                // SSHSessionManager, which VNC/SPICE never touch.
                                SSHConnectionService.startService(applicationContext)
                            } else if (state == ConnectionState.DISCONNECTED && hasBeenConnected) {
                                hasBeenConnected = false
                                handleConsoleTabDisconnected(tab)
                            }
                        }
                    }
                }
            }
        }
    }

    /**
     * DISCONNECTED-after-CONNECTED handler for a Vnc/Console tab. The reason
     * recorded by the client hooks (RfbClient/SpiceClient.onSessionEnded via
     * VncTab/ConsoleTab) discriminates: CLEAN → auto-close like exit 0;
     * ERROR → reconnect dialog. A null reason means the state flipped without
     * the hooks firing — either a user-initiated close (tab already removed;
     * the existence check below drops it) or a text-console/manager-driven
     * disconnect, which is unexpected from the user's view → dialog.
     */
    private fun handleConsoleTabDisconnected(tab: Tab) {
        val (reason, detail) = when (tab) {
            is Tab.Ssh -> return
            is Tab.Vnc -> Pair(tab.vncTab.lastDisconnectReason, tab.vncTab.lastDisconnectMessage)
            is Tab.Console -> Pair(tab.consoleTab.lastDisconnectReason, tab.consoleTab.lastDisconnectMessage)
            is Tab.Panes -> return
        }
        Logger.i(
            "TabTerminalActivity",
            "Console tab ${tab.tabId} disconnected (reason=$reason, detail=$detail)"
        )
        runOnUiThread {
            if (isFinishing || isDestroyed) return@runOnUiThread
            // User-initiated closes also pass DISCONNECTED on their way out —
            // by the time this runs, closeTab has already removed the tab, so
            // a missing tab means the user ended the session: do nothing.
            if (tabManager.getAllTabsSealed().none { it.tabId == tab.tabId }) return@runOnUiThread
            if (reason == ConsoleDisconnectReason.CLEAN) {
                // Clean server EOF — the session ended normally (e.g. the VM
                // shut down or the server closed it): close like exit 0.
                closeConsoleTab(tab.tabId)
            } else {
                showConsoleReconnectDialog(tab, detail)
            }
        }
    }

    /**
     * Close a Vnc/Console tab by id. UI work (pager rebuild, finish when
     * empty) happens in the [TabManagerListener.onGraphicalTabClosed]
     * callback that [TabManager.closeTab] fires — the same callback path a
     * notification-shade Disconnect takes, so both routes stay consistent.
     */
    private fun closeConsoleTab(tabId: String) {
        tabManager.closeTabByIdSealed(tabId)
    }

    /**
     * Reconnect / Close dialog for a Vnc/Console tab that dropped with an
     * error — the console counterpart of [showReconnectDialog]. Reconnect is
     * only offered for persisted-VncHost tabs: ephemeral hypervisor consoles
     * need live authenticated API clients/tickets held by their manager
     * activities (and libvirt SPICE needs its SSH port forward re-created),
     * so those tabs get Close / Keep instead — the frozen framebuffer stays
     * visible so the user can read the last screen before deciding.
     */
    private fun showConsoleReconnectDialog(tab: Tab, detail: String?) {
        val title = when (tab) {
            is Tab.Ssh -> return
            is Tab.Vnc -> tab.vncTab.getDisplayTitle()
            is Tab.Console -> tab.consoleTab.getDisplayTitle()
            is Tab.Panes -> return
        }
        val reconnectableHost = (tab as? Tab.Vnc)?.vncTab?.vncHost
        val body = buildString {
            append(title).append(" disconnected.")
            if (!detail.isNullOrBlank()) append("\n\n").append(detail)
        }
        val builder = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.terminal_connection_closed_title)
            .setMessage(body)
            .setCancelable(false)
            .setNegativeButton(R.string.terminal_close_tab) { _, _ ->
                Logger.i("TabTerminalActivity", "User chose CLOSE for console tab ${tab.tabId}")
                closeConsoleTab(tab.tabId)
            }
            .setNeutralButton(R.string.terminal_keep_open) { d, _ -> d.dismiss() }
        if (reconnectableHost != null) {
            builder.setPositiveButton(R.string.terminal_reconnect) { _, _ ->
                Logger.i("TabTerminalActivity", "User chose RECONNECT for VNC tab ${tab.tabId}")
                reconnectVncTab(tab.vncTab)
            }
        }
        builder.show()
    }

    /**
     * In-place reconnect for a persisted-VncHost [io.github.tabssh.ui.tabs.VncTab]:
     * resolve credentials the same way VncHostsActivity.openVncConsole does,
     * dial a fresh RfbClient via VncDirectConnector, swap it onto the tab
     * (the rfbClient setter rewires the close-policy hook), and rebind the
     * page so VncViewHolder attaches + starts the new client.
     */
    private fun reconnectVncTab(vncTab: VncTab) {
        val host = vncTab.vncHost ?: return
        lifecycleScope.launch {
            try {
                val (password, username) = withContext(Dispatchers.IO) {
                    val identityId = host.identityId
                    // Per-host password override always takes priority.
                    val hostPw = try {
                        app.securePasswordManager.retrievePassword("vnc_host_${host.id}")
                    } catch (e: Exception) {
                        Logger.w("TabTerminalActivity", "Could not retrieve VNC host password: ${e.message}")
                        null
                    }
                    if (hostPw != null) {
                        val identityUsername = if (identityId != null) {
                            app.database.vncIdentityDao().getById(identityId)?.username
                        } else {
                            null
                        }
                        Pair(hostPw, identityUsername)
                    } else if (identityId != null) {
                        val identity = app.database.vncIdentityDao().getById(identityId)
                        val pw = try {
                            app.securePasswordManager.retrievePassword("vnc_identity_$identityId")
                        } catch (e: Exception) {
                            Logger.w("TabTerminalActivity", "Could not retrieve VNC identity password: ${e.message}")
                            null
                        }
                        Pair(pw, identity?.username)
                    } else {
                        Pair(null, null)
                    }
                }
                val (rfbClient, _) = withContext(Dispatchers.IO) {
                    VncDirectConnector.connect(host, password, username, applicationContext, app.uiTextResolver)
                }
                // Drop whatever dead session is still parked under this tab's
                // key so the rebind below can't reclaim the old client.
                VncBackgroundSessionStore.discard(vncTab.storeKey)
                vncTab.rfbClient = rfbClient
                vncTab.setConnectionState(ConnectionState.CONNECTED)
                withContext(Dispatchers.IO) {
                    app.database.vncHostDao().updateLastConnected(host.id, System.currentTimeMillis())
                }
                val idx = tabManager.getAllTabsSealed().indexOfFirst { it.tabId == vncTab.tabId }
                if (idx >= 0) pagerAdapter?.notifyItemChanged(idx)
                // Give the rebound VncView focus so hardware key events and the IME
                // attach to it again — notifyItemChanged() rebinds the ViewHolder to
                // the fresh rfbClient asynchronously, so the focus request is posted
                // to run after that rebind lands (same "console keyboard fix" pattern
                // as syncActiveTabUi()/onPageSelected()).
                viewPager?.post { getActiveInputView()?.requestFocus() }
            } catch (e: Exception) {
                val mapped = ThrowableMapper.map(
                    this@TabTerminalActivity,
                    "TabTerminalActivity",
                    e,
                    "VNC reconnect failed for '${host.name}'"
                )
                if (!isFinishing && !isDestroyed) {
                    showErrorSnackbar(message = getString(R.string.terminal_reconnect_failed_fmt, mapped.message))
                    // Put the decision back in front of the user.
                    showConsoleReconnectDialog(Tab.Vnc(vncTab), mapped.message)
                }
            }
        }
    }

    // No options menu: this screen's app bar is `visibility="gone"`, so the
    // bottom sheet (`bottom_sheet_terminal_menu.xml`) is the terminal's only
    // menu. The old `terminal_menu.xml` was never inflated — every action it
    // declared is now either in the sheet or on a keyboard shortcut.

    /**
     * Wave 2.10 — Per-tab cache of remote shell history. Lazy-fetched on
     * first Ctrl+R for that tab so we don't pay the round-trip until the
     * user actually wants the palette.
     */
    private val historyCache = mutableMapOf<String, List<String>>()

    private fun showHistoryPalette() {
        val active = tabManager.getActiveTab()
        if (active == null) {
            com.google.android.material.snackbar.Snackbar.make(findViewById(android.R.id.content), getString(R.string.terminal_no_active_tab), com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
            return
        }
        val ssh = active.connection
        if (ssh == null) {
            com.google.android.material.snackbar.Snackbar.make(findViewById(android.R.id.content), getString(R.string.terminal_not_ssh_tab_history), com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
            return
        }
        val cached = historyCache[active.tabId]
        if (cached != null) {
            showHistoryDialog(cached)
            return
        }
        Snackbar.make(findViewById<android.view.View>(android.R.id.content), getString(R.string.terminal_fetching_history), Snackbar.LENGTH_SHORT).show()
        lifecycleScope.launch {
            val hist = HistoryFetcher(ssh).fetch()
            historyCache[active.tabId] = hist
            runOnUiThread {
                if (hist.isEmpty()) {
                    com.google.android.material.snackbar.Snackbar.make(findViewById(android.R.id.content), getString(R.string.terminal_no_history_found), com.google.android.material.snackbar.Snackbar.LENGTH_LONG).show()
                } else {
                    showHistoryDialog(hist)
                }
            }
        }
    }

    private fun showHistoryDialog(history: List<String>) {
        val items = history.map { line ->
            PaletteDialog.Item(
                title = line,
                subtitle = null
            ) { getActiveTerminalView()?.sendText(line) }
        }
        PaletteDialog.show(this, getString(R.string.terminal_remote_history_title_fmt, history.size), items)
    }

    /**
     * Wave 2.7 — Broadcast input across tabs.
     *
     * The active tab keeps typing as normal; in addition, every keystroke is
     * fanned out to the SSH outputStream of each selected target tab.
     * Implementation: we mutate `termuxBridge.broadcastTargets` on the ACTIVE
     * tab to the list of (peer-tab broadcast sinks — transport-agnostic, so a
     * mosh-connected target tab works too). When the user switches
     * tabs we don't currently re-thread the targets — they stay attached to
     * whichever tab was active when the dialog committed. That's the simple
     * intended semantic: "I'm typing here, mirror to those".
     */
    private val broadcastTargetIds = mutableSetOf<String>()

    private fun showBroadcastTargetsDialog() {
        val tabs = tabManager.getAllTabs()
        if (tabs.size < 2) {
            com.google.android.material.snackbar.Snackbar.make(findViewById(android.R.id.content), getString(R.string.terminal_open_at_least_2_tabs), com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
            return
        }
        val active = tabManager.getActiveTab()
        val others = tabs.filter { it.tabId != active?.tabId }
        val labels = others.map { it.profile.getDisplayName() }.toTypedArray()
        val checked = BooleanArray(others.size) { i -> broadcastTargetIds.contains(others[i].tabId) }

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.terminal_broadcast_input_title)
            .setMultiChoiceItems(labels, checked) { _, which, isChecked ->
                val tabId = others[which].tabId
                if (isChecked) broadcastTargetIds.add(tabId) else broadcastTargetIds.remove(tabId)
            }
            .setPositiveButton(R.string.terminal_apply) { _, _ -> applyBroadcastTargets() }
            .setNeutralButton(R.string.terminal_stop_broadcasting) { _, _ ->
                broadcastTargetIds.clear()
                applyBroadcastTargets()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun applyBroadcastTargets() {
        val active = tabManager.getActiveTab() ?: return
        val targetSinks = tabManager.getAllTabs()
            .filter { broadcastTargetIds.contains(it.tabId) && it.tabId != active.tabId }
            .map { it.termuxBridge.broadcastSink }
        active.termuxBridge.broadcastTargets = targetSinks
        // Clear targets on every other tab so we don't accidentally double-broadcast.
        tabManager.getAllTabs().filter { it.tabId != active.tabId }
            .forEach { it.termuxBridge.broadcastTargets = emptyList() }
        if (targetSinks.isEmpty()) {
            Snackbar.make(findViewById<android.view.View>(android.R.id.content), getString(R.string.terminal_broadcast_off), Snackbar.LENGTH_SHORT).show()
        } else {
            Snackbar.make(findViewById<android.view.View>(android.R.id.content), getString(R.string.terminal_broadcasting_to_tabs_fmt, targetSinks.size), Snackbar.LENGTH_SHORT).show()
        }
    }

    /**
     * Wave 2.5 — Save the currently open tabs (their connection IDs, in tab
     * order) as a named workspace. Reopening the workspace later will fan
     * out connectToProfile to each one in sequence with a small inter-open
     * delay so we don't slam every host at once.
     */
    private fun showSaveWorkspaceDialog() {
        val tabs = tabManager.getAllTabs()
        if (tabs.isEmpty()) {
            com.google.android.material.snackbar.Snackbar.make(findViewById(android.R.id.content), getString(R.string.terminal_no_open_tabs), com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
            return
        }
        val form = DialogFields.form(this)
        val edit = DialogFields.addText(
            form,
            hint = getString(R.string.save_workspace_name_hint)
        )
        MaterialAlertDialogBuilder(this)
            .setTitle(resources.getQuantityString(R.plurals.terminal_save_workspace_title, tabs.size, tabs.size))
            .setView(form.root)
            .setPositiveButton(R.string.save) { _, _ ->
                val name = edit.text.toString().trim().ifBlank { "Workspace ${System.currentTimeMillis() / 1000}" }
                val ids = tabs.map { it.profile.id }
                val json = org.json.JSONArray(ids).toString()
                lifecycleScope.launch {
                    try {
                        withContext(Dispatchers.IO) {
                            app.database.workspaceDao().upsert(
                                Workspace(
                                    name = name,
                                    connectionIdsJson = json
                                )
                            )
                        }
                        runOnUiThread {
                            Snackbar.make(findViewById<android.view.View>(android.R.id.content), getString(R.string.terminal_saved_workspace_fmt, name), Snackbar.LENGTH_SHORT).show()
                        }
                    } catch (e: Exception) {
                        Logger.e("TabTerminalActivity", "Save workspace failed", e)
                    }
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun showOpenWorkspaceDialog() {
        lifecycleScope.launch {
            val all = try {
                withContext(Dispatchers.IO) { app.database.workspaceDao().getAll() }
            } catch (e: Exception) {
                Logger.e("TabTerminalActivity", "Load workspaces failed", e)
                emptyList()
            }
            runOnUiThread {
                if (all.isEmpty()) {
                    Snackbar.make(findViewById<android.view.View>(android.R.id.content), getString(R.string.terminal_no_workspaces_saved), Snackbar.LENGTH_SHORT).show()
                    return@runOnUiThread
                }
                val labels = all.map { ws ->
                    val n = try {
                        org.json.JSONArray(ws.connectionIdsJson).length()
                    } catch (_: Exception) {
                        0
                    }
                    resources.getQuantityString(R.plurals.terminal_workspace_tab_count, n, ws.name, n)
                }.toTypedArray()
                MaterialAlertDialogBuilder(this@TabTerminalActivity)
                    .setTitle(R.string.terminal_open_workspace_title)
                    .setItems(labels) { _, which -> openWorkspace(all[which]) }
                    .setNeutralButton(R.string.terminal_delete_workspace_action) { _, _ -> showDeleteWorkspaceDialog(all) }
                    .setNegativeButton(R.string.cancel, null)
                    .show()
            }
        }
    }

    private fun openWorkspace(ws: Workspace) {
        val ids: List<String> = try {
            val arr = org.json.JSONArray(ws.connectionIdsJson)
            (0 until arr.length()).map { arr.getString(it) }
        } catch (e: Exception) {
            Logger.e("TabTerminalActivity", "Workspace ${ws.id} has malformed connection list", e)
            emptyList()
        }
        if (ids.isEmpty()) {
            com.google.android.material.snackbar.Snackbar.make(findViewById(android.R.id.content), getString(R.string.terminal_workspace_empty), com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
            return
        }
        lifecycleScope.launch {
            var opened = 0
            var skipped = 0
            for (id in ids) {
                val profile = try {
                    app.database.connectionDao().getConnectionById(id)
                } catch (_: Exception) {
                    null
                }
                if (profile == null) {
                    skipped++
                    continue
                }
                // forceNew=true: workspace restore always opens a fresh tab per entry.
                connectToProfile(profile, forceNew = true)
                opened++
                // Gentle stagger
                delay(400)
            }
            runOnUiThread {
                val skippedSuffix = if (skipped > 0) {
                    getString(R.string.terminal_workspace_skipped_fmt, skipped)
                } else {
                    ""
                }
                Snackbar.make(findViewById<android.view.View>(android.R.id.content), getString(R.string.terminal_workspace_opened_fmt, opened, skippedSuffix), Snackbar.LENGTH_SHORT).show()
            }
        }
    }

    private fun showDeleteWorkspaceDialog(all: List<Workspace>) {
        val labels = all.map { it.name }.toTypedArray()
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.terminal_delete_workspace_title)
            .setItems(labels) { _, which -> confirmDeleteWorkspace(all[which]) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /**
     * A saved workspace's connection list is gone for good once
     * deleted (no undo), so the single-pick list above hands off to this
     * second confirmation rather than deleting on tap. Destructive choice
     * carries the same error-color danger cue as [disconnectAllTabs].
     */
    private fun confirmDeleteWorkspace(ws: Workspace) {
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.terminal_workspace_delete_confirm_title)
            .setMessage(getString(R.string.terminal_workspace_delete_confirm_message_fmt, ws.name))
            .setPositiveButton(R.string.terminal_delete_workspace_title) { _, _ ->
                lifecycleScope.launch {
                    try {
                        withContext(Dispatchers.IO) {
                            app.database.workspaceDao().delete(ws)
                            // H6 — record the deletion so it propagates and is not resurrected.
                            TombstoneRecorder.record(app, TombstoneRecorder.WORKSPACE, ws.id)
                        }
                        runOnUiThread {
                            Snackbar.make(findViewById<android.view.View>(android.R.id.content), getString(R.string.terminal_deleted_workspace_fmt, ws.name), Snackbar.LENGTH_SHORT).show()
                        }
                    } catch (e: Exception) {
                        Logger.e("TabTerminalActivity", "Delete workspace failed", e)
                    }
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            ?.setTextColor(MaterialColors.getColor(dialog.context, androidx.appcompat.R.attr.colorError, Color.RED))
    }

    /**
     * Wave 2.8 — Minimal split view. One bottom pane per tab; the pane is its
     * own SSHTab (NOT in tabManager) anchored to the activity. Tap a pane to
     * focus; getActiveTerminalView() routes keystrokes accordingly. Closing
     * the pane disconnects its SSH session and hides the layout slot.
     *
     * What this is NOT: nested splits, horizontal split, multi-pane grids,
     * pane resize. The use case is "tail logs in the bottom while typing
     * commands in the top" on a phone — anything richer is a tablet
     * problem and not in scope yet.
     */
    private var splitTab: SSHTab? = null

    // The quick split belongs to the terminal tab that opened it. The split
    // view lives beside the pager, so hide it for every other tab.
    private var splitOwnerTabId: String? = null
    private var bottomTerminalView: TerminalView? = null
    private var bottomPaneFocused: Boolean = false
    private var splitMultiplexerObserverJob: Job? = null
    private var splitDisconnectObserverJob: Job? = null
    private var splitConnectJob: Job? = null

    /**
     * Tracks the coroutine that collects SSH non-fatal warnings for the most
     * recently connected tab. Cancelled and replaced on every new connect so
     * only one collector is alive at a time — prevents N parallel collectors
     * accumulating after N successful connects within a single Activity instance.
     */
    private var warningsJob: Job? = null

    private fun showSplitConnectionPicker() {
        if (splitTab != null || splitConnectJob?.isActive == true) {
            com.google.android.material.snackbar.Snackbar.make(findViewById(android.R.id.content), getString(R.string.terminal_already_split), com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
            return
        }
        lifecycleScope.launch {
            val recent = try {
                withContext(Dispatchers.IO) {
                    val candidates = app.database.connectionDao().getFrequentlyUsedConnectionCandidates()
                    io.github.tabssh.utils.FrequencyScore.rank(candidates, 20)
                }
            } catch (e: Exception) {
                Logger.e("TabTerminalActivity", "Recent fetch failed for split picker", e)
                emptyList()
            }
            runOnUiThread {
                if (recent.isEmpty()) {
                    Snackbar.make(findViewById<android.view.View>(android.R.id.content), getString(R.string.dashboard_no_saved_connections), Snackbar.LENGTH_SHORT).show()
                    return@runOnUiThread
                }
                val labels = recent.map { it.getDisplayName() }.toTypedArray()
                MaterialAlertDialogBuilder(this@TabTerminalActivity)
                    .setTitle(R.string.terminal_split_bottom_pane_title)
                    .setItems(labels) { _, which -> openSplitWithProfile(recent[which]) }
                    .setNegativeButton(R.string.cancel, null)
                    .show()
            }
        }
    }

    private fun openSplitWithProfile(profile: ConnectionProfile) {
        val ownerTabId = tabManager.getActiveTabSealed()?.tabId
        if (ownerTabId == null) {
            com.google.android.material.snackbar.Snackbar.make(findViewById(android.R.id.content), getString(R.string.terminal_no_active_tab), com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
            return
        }
        splitOwnerTabId = ownerTabId
        val pane = findViewById<View>(R.id.split_bottom_pane)
        val term = findViewById<TerminalView>(R.id.split_bottom_terminal)
        findViewById<TextView>(R.id.split_bottom_host_label).text = profile.getDisplayName()
        findViewById<View>(R.id.split_bottom_focus_button).setOnClickListener {
            setBottomPaneFocused(!bottomPaneFocused)
        }
        findViewById<View>(R.id.split_bottom_close_button).setOnClickListener {
            closeSplitPane()
        }
        bottomTerminalView = term
        syncSplitPaneForActiveTab()

        splitConnectJob = lifecycleScope.launch {
            val ssh = try {
                if (profile.protocol.equals("telnet", ignoreCase = true)) {
                    null
                } else {
                    app.sshSessionManager.connectToServer(profile)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e("TabTerminalActivity", "Failed to open split host ${profile.getDisplayName()}", e)
                runOnUiThread {
                    pane.visibility = View.GONE
                    bottomTerminalView = null
                    setBottomPaneFocused(false, announce = false)
                    com.google.android.material.snackbar.Snackbar.make(findViewById(android.R.id.content), getString(R.string.terminal_split_failed_ssh_fmt, profile.username, profile.host, profile.port), com.google.android.material.snackbar.Snackbar.LENGTH_LONG).show()
                }
                return@launch
            }
            if (ssh != null) app.recordConnection(profile.id)
            // Telnet branch (separate path)
            if (profile.protocol.equals("telnet", ignoreCase = true)) {
                val telnet = TelnetConnection(profile.host, profile.port.takeIf { it > 0 } ?: 23, app.networkDetector)
                val newTab = SSHTab(
                    profile,
                    TermuxBridge(
                        transcriptRows = app.preferencesManager.getTranscriptRows(),
                        cursorStyle = app.preferencesManager.getCursorStyleInt()
                    ),
                    ConnectionSettingsResolver.defaults(app.preferencesManager),
                    { app.preferencesManager.getGestureMultiplexerType() },
                    app.applicationScope
                )
                term.attachTerminalEmulator(newTab.termuxBridge)
                try {
                    delay(150)
                    if (newTab.connect(telnet)) {
                        splitTab = newTab
                        observeSplitDisconnect(newTab)
                        runOnUiThread {
                            setBottomPaneFocused(true)
                            Snackbar.make(findViewById<android.view.View>(android.R.id.content), getString(R.string.terminal_split_telnet_ready), Snackbar.LENGTH_SHORT).show()
                        }
                    } else {
                        try {
                            newTab.disconnect()
                        } catch (swallowed: Exception) {
                            io.github.tabssh.utils.logging.Logger.d("TabTerminalActivity", "Ignored ${swallowed.javaClass.simpleName}: ${swallowed.message}", swallowed)
                        }
                        runOnUiThread {
                            pane.visibility = View.GONE
                            bottomTerminalView = null
                            setBottomPaneFocused(false, announce = false)
                            com.google.android.material.snackbar.Snackbar.make(findViewById(android.R.id.content), getString(R.string.terminal_split_failed_telnet_fmt, profile.host, profile.port.takeIf { it > 0 } ?: 23), com.google.android.material.snackbar.Snackbar.LENGTH_LONG).show()
                        }
                    }
                } catch (e: CancellationException) {
                    // Coroutine cancelled mid-attach (activity destroyed while waiting):
                    // disconnect the partial tab so the TelnetConnection socket is closed
                    // and the pane is not left visible with a stale bridge.
                    try {
                        newTab.disconnect()
                    } catch (swallowed: Exception) {
                        io.github.tabssh.utils.logging.Logger.d("TabTerminalActivity", "Ignored ${swallowed.javaClass.simpleName}: ${swallowed.message}", swallowed)
                    }
                    runOnUiThread {
                        pane.visibility = View.GONE
                        bottomTerminalView = null
                        setBottomPaneFocused(false, announce = false)
                    }
                    throw e
                } catch (e: Exception) {
                    Logger.e("TabTerminalActivity", "Split telnet failed for ${profile.getDisplayName()}", e)
                    try {
                        newTab.disconnect()
                    } catch (swallowed: Exception) {
                        io.github.tabssh.utils.logging.Logger.d("TabTerminalActivity", "Ignored ${swallowed.javaClass.simpleName}: ${swallowed.message}", swallowed)
                    }
                    runOnUiThread {
                        pane.visibility = View.GONE
                        bottomTerminalView = null
                        setBottomPaneFocused(false, announce = false)
                        com.google.android.material.snackbar.Snackbar.make(findViewById(android.R.id.content), getString(R.string.terminal_split_failed_telnet_fmt, profile.host, profile.port.takeIf { it > 0 } ?: 23), com.google.android.material.snackbar.Snackbar.LENGTH_LONG).show()
                    }
                }
                return@launch
            }
            if (ssh == null) {
                runOnUiThread {
                    pane.visibility = View.GONE
                    bottomTerminalView = null
                    setBottomPaneFocused(false, announce = false)
                    com.google.android.material.snackbar.Snackbar.make(findViewById(android.R.id.content), getString(R.string.terminal_split_failed_ssh_fmt, profile.username, profile.host, profile.port), com.google.android.material.snackbar.Snackbar.LENGTH_LONG).show()
                }
                return@launch
            }
            val newTab = SSHTab(
                profile,
                TermuxBridge(
                    transcriptRows = app.preferencesManager.getTranscriptRows(),
                    cursorStyle = app.preferencesManager.getCursorStyleInt()
                ),
                ConnectionSettingsResolver.defaults(app.preferencesManager),
                { app.preferencesManager.getGestureMultiplexerType() },
                app.applicationScope
            )
            term.attachTerminalEmulator(newTab.termuxBridge)
            try {
                delay(150)
                if (attachPaneSession(newTab, ssh, profile)) {
                    splitTab = newTab
                    observeSplitDisconnect(newTab)
                    observeSplitMultiplexer(newTab)
                    runOnUiThread {
                        setBottomPaneFocused(true)
                        Snackbar.make(findViewById<android.view.View>(android.R.id.content), getString(R.string.terminal_split_display_fmt, profile.getDisplayName()), Snackbar.LENGTH_SHORT).show()
                    }
                } else {
                    try {
                        newTab.disconnect()
                    } catch (swallowed: Exception) {
                        io.github.tabssh.utils.logging.Logger.d("TabTerminalActivity", "Ignored ${swallowed.javaClass.simpleName}: ${swallowed.message}", swallowed)
                    }
                    runOnUiThread {
                        pane.visibility = View.GONE
                        bottomTerminalView = null
                        setBottomPaneFocused(false, announce = false)
                        com.google.android.material.snackbar.Snackbar.make(findViewById(android.R.id.content), getString(R.string.terminal_split_failed_ssh_fmt, profile.username, profile.host, profile.port), com.google.android.material.snackbar.Snackbar.LENGTH_LONG).show()
                    }
                }
            } catch (e: CancellationException) {
                // Coroutine cancelled mid-attach (activity destroyed while waiting):
                // disconnect the SSH channel and release the session from
                // sshSessionManager so the foreground-service session count stays
                // accurate and the pane is not left visible with a stale bridge.
                try {
                    newTab.disconnect()
                } catch (swallowed: Exception) {
                    io.github.tabssh.utils.logging.Logger.d("TabTerminalActivity", "Ignored ${swallowed.javaClass.simpleName}: ${swallowed.message}", swallowed)
                }
                // splitTab is never registered with tabManager, so
                // isProfileInUse() only sees the main tab strip / Panes tabs
                // here — still strictly safer than the previous unconditional
                // closeConnection, which ignored those too.
                if (!tabManager.isProfileInUse(profile.id)) {
                    try {
                        app.sshSessionManager.closeConnection(profile.id)
                    } catch (swallowed: Exception) {
                        io.github.tabssh.utils.logging.Logger.d("TabTerminalActivity", "Ignored ${swallowed.javaClass.simpleName}: ${swallowed.message}", swallowed)
                    }
                }
                runOnUiThread {
                    pane.visibility = View.GONE
                    bottomTerminalView = null
                    setBottomPaneFocused(false, announce = false)
                }
                throw e
            } catch (e: Exception) {
                Logger.e("TabTerminalActivity", "Split session failed for ${profile.getDisplayName()}", e)
                try {
                    newTab.disconnect()
                } catch (swallowed: Exception) {
                    io.github.tabssh.utils.logging.Logger.d("TabTerminalActivity", "Ignored ${swallowed.javaClass.simpleName}: ${swallowed.message}", swallowed)
                }
                if (!tabManager.isProfileInUse(profile.id)) {
                    try {
                        app.sshSessionManager.closeConnection(profile.id)
                    } catch (swallowed: Exception) {
                        io.github.tabssh.utils.logging.Logger.d("TabTerminalActivity", "Ignored ${swallowed.javaClass.simpleName}: ${swallowed.message}", swallowed)
                    }
                }
                runOnUiThread {
                    pane.visibility = View.GONE
                    bottomTerminalView = null
                    setBottomPaneFocused(false, announce = false)
                    com.google.android.material.snackbar.Snackbar.make(findViewById(android.R.id.content), getString(R.string.terminal_split_failed_ssh_fmt, profile.username, profile.host, profile.port), com.google.android.material.snackbar.Snackbar.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun closeSplitPane(showToast: Boolean = true) {
        val tab = splitTab
        splitDisconnectObserverJob?.cancel()
        splitDisconnectObserverJob = null
        if (tab == null) {
            splitConnectJob?.cancel()
            splitConnectJob = null
            bottomTerminalView = null
            splitOwnerTabId = null
            findViewById<View>(R.id.split_bottom_pane).visibility = View.GONE
            setBottomPaneFocused(false, announce = false)
            if (showToast) {
                Snackbar.make(findViewById<android.view.View>(android.R.id.content), getString(R.string.terminal_split_pane_closed), Snackbar.LENGTH_SHORT).show()
            }
            return
        }
        // Disconnect work is blocking I/O (JSch socket teardown + termux
        // bridge stream close). Run on IO so the UI thread is not blocked
        // and ANR'd while the SSH session tears down.
        val profileId = tab.profile.id
        splitMultiplexerObserverJob?.cancel()
        splitMultiplexerObserverJob = null
        app.applicationScope.launch(Dispatchers.IO) {
            try {
                tab.cleanup()
            } catch (e: Exception) {
                Logger.w("TabTerminalActivity", "Split tab cleanup: ${e.javaClass.simpleName}")
            }
            // Was unconditional — closing the split pane released the
            // shared connection even if the main tab strip (or a Panes
            // window) still had a live tab on the same host, killing it
            // out from under them. splitTab itself is never registered
            // with tabManager, so it can't ever be the reason this check
            // returns true.
            if (!tabManager.isProfileInUse(profileId)) {
                try {
                    app.sshSessionManager.closeConnection(profileId)
                } catch (swallowed: Exception) {
                    io.github.tabssh.utils.logging.Logger.d("TabTerminalActivity", "Ignored ${swallowed.javaClass.simpleName}: ${swallowed.message}", swallowed)
                }
            }
        }
        splitTab = null
        splitOwnerTabId = null
        bottomTerminalView = null
        setBottomPaneFocused(false, announce = false)
        findViewById<View>(R.id.split_bottom_pane).visibility = View.GONE
        if (showToast) {
            Snackbar.make(findViewById<android.view.View>(android.R.id.content), getString(R.string.terminal_split_pane_closed), Snackbar.LENGTH_SHORT).show()
        }
    }

    /**
     * A quick split is not registered with TabManager, so it needs its own
     * terminal lifecycle handling. A clean remote exit means the user ended
     * the shell; close the split so it does not remain as an inert window.
     * Unexpected disconnects stay visible with the close control available.
     */
    private fun observeSplitDisconnect(tab: SSHTab) {
        splitDisconnectObserverJob?.cancel()
        splitDisconnectObserverJob = lifecycleScope.launch {
            var hasBeenConnected = tab.hasEverConnected
            tab.connectionState
                .flowWithLifecycle(lifecycle, Lifecycle.State.STARTED)
                .collect { state ->
                    when (state) {
                        ConnectionState.CONNECTED -> hasBeenConnected = true

                        ConnectionState.DISCONNECTED -> {
                            if (!hasBeenConnected || splitTab !== tab) return@collect
                            val exitStatus = tab.connection?.getShellExitStatus()
                                ?: tab.termuxBridge.moshLastExitCode
                            Logger.i("TabTerminalActivity", "Quick split ${tab.tabId} disconnected (exit=$exitStatus)")
                            if (exitStatus == 0) {
                                closeSplitPane(showToast = false)
                            }
                            splitDisconnectObserverJob = null
                            cancel()
                        }

                        else -> Unit
                    }
                }
        }
    }

    private fun observeSplitMultiplexer(tab: SSHTab) {
        splitMultiplexerObserverJob?.cancel()
        splitMultiplexerObserverJob = lifecycleScope.launch {
            tab.activeMultiplexerTypeFlow
                .flowWithLifecycle(lifecycle, Lifecycle.State.STARTED)
                .collect { type ->
                    if (bottomPaneFocused) updatePrefixKeyVisual(type)
                }
        }
    }

    /**
     * Panes plan Step 3 — resolve one [ConnectableHost] pane-group member
     * into a connected [SSHTab]. Profile resolution (saved profile / cloud
     * live-IP re-fetch / ephemeral telnet / container-host endpoint) is
     * delegated to the shared [ConnectableHostResolver] so every
     * registry-backed feature resolves identically; this method keeps only
     * the pane-specific connect/SSHTab construction, mirroring
     * openSplitWithProfile's direct-SSHTab style (NO REGRESSIONS). Returns
     * null (never throws, except on cancellation) on any resolution/connect
     * failure so the caller can skip this member and keep launching the
     * rest of the group. [workingDir], if non-blank, is applied via the
     * existing `postConnectScript` auto-send pipeline (`SSHTab
     * .runPostConnectCommands()`) rather than any new write path — same
     * mechanism already used for post-connect shell commands, transport
     * agnostic (SSH/Telnet/Mosh). NO changes to SSHTab.kt itself.
     */
    // Why each member of the pane group being opened could not connect, shown to the user instead of "not found".
    private val paneMemberFailures = mutableListOf<String>()

    private fun paneFailureText(): String = paneMemberFailures.joinToString("\n")

    private suspend fun connectPaneMember(host: ConnectableHost, workingDir: String? = null): SSHTab? {
        var profile: ConnectionProfile = ConnectableHostResolver.resolveProfile(app, host)
            ?: run {
                Logger.w("TabTerminalActivity", "connectPaneMember: could not resolve ${host.sourceType} host ${host.id}")
                return null
            }

        if (!workingDir.isNullOrBlank()) {
            val cdCommand = "cd -- ${ShellCommandEscaper.quotePosixArgument(workingDir)}"
            profile = profile.copy(
                postConnectScript = listOfNotNull(profile.postConnectScript, cdCommand)
                    .joinToString("\n")
            )
        }

        return try {
            if (profile.protocol.equals("telnet", ignoreCase = true)) {
                val telnet = TelnetConnection(profile.host, profile.port.takeIf { it > 0 } ?: 23, app.networkDetector)
                val newTab = SSHTab(
                    profile,
                    TermuxBridge(
                        transcriptRows = app.preferencesManager.getTranscriptRows(),
                        cursorStyle = app.preferencesManager.getCursorStyleInt()
                    ),
                    ConnectionSettingsResolver.defaults(app.preferencesManager),
                    { app.preferencesManager.getGestureMultiplexerType() },
                    app.applicationScope
                )
                try {
                    if (newTab.connect(telnet)) {
                        newTab
                    } else {
                        withContext(Dispatchers.IO) { newTab.cleanup() }
                        null
                    }
                } catch (e: CancellationException) {
                    app.applicationScope.launch(Dispatchers.IO) { newTab.cleanup() }
                    throw e
                } catch (e: Exception) {
                    withContext(Dispatchers.IO) { newTab.cleanup() }
                    throw e
                }
            } else {
                val ssh = app.sshSessionManager.connectToServer(profile) ?: run {
                    val reason = app.sshSessionManager.getConnection(profile.id)?.detailedError?.value?.userMessage
                    paneMemberFailures += getString(
                        R.string.pane_group_member_failed_fmt,
                        profile.getDisplayName(),
                        reason ?: getString(R.string.pane_group_member_failed_unknown)
                    )
                    return null
                }
                app.recordConnection(profile.id)
                val newTab = SSHTab(
                    profile,
                    TermuxBridge(
                        transcriptRows = app.preferencesManager.getTranscriptRows(),
                        cursorStyle = app.preferencesManager.getCursorStyleInt()
                    ),
                    ConnectionSettingsResolver.defaults(app.preferencesManager),
                    { app.preferencesManager.getGestureMultiplexerType() },
                    app.applicationScope
                )
                try {
                    if (attachPaneSession(newTab, ssh, profile)) {
                        // Nothing releases sshSessionManager's pooled connection
                        // when a pane's own session dies on its own (remote exit,
                        // network drop) rather than via the tile's close button —
                        // pane windows are never registered in tabManager.tabs, so
                        // createTab's per-tab collector never runs for them.
                        observePaneDisconnect(newTab, profile.id)
                        newTab
                    } else {
                        withContext(Dispatchers.IO) { newTab.cleanup() }
                        // newTab was never registered anywhere, so it can't be
                        // the reason isProfileInUse returns true; still guard
                        // against a sibling tab/pane on the same host losing its
                        // connection out from under it.
                        if (!tabManager.isProfileInUse(profile.id)) {
                            try {
                                app.sshSessionManager.closeConnection(profile.id)
                            } catch (e: Exception) {
                                Logger.w("TabTerminalActivity", "Unowned pane connection close failed: ${e.javaClass.simpleName}")
                            }
                        }
                        null
                    }
                } catch (e: CancellationException) {
                    app.applicationScope.launch(Dispatchers.IO) { newTab.cleanup() }
                    throw e
                } catch (e: Exception) {
                    withContext(Dispatchers.IO) { newTab.cleanup() }
                    throw e
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w("TabTerminalActivity", "connectPaneMember: connect failed for ${profile.getDisplayName()}", e)
            null
        }
    }

    /**
     * Attaches [newTab] to [ssh], preferring the Mosh handoff when the
     * profile asks for it — the same decision `connectToProfile` makes for a
     * tab-strip session. Mosh is not a `protocol` value (that field is only
     * `"ssh"`/`"telnet"`); it is the separate `moshMode` field, so the
     * telnet-vs-ssh branch in [connectPaneMember] can never see it, and
     * without this a mosh profile opened in a pane would silently run over
     * plain SSH. Deliberately toast-free: a pane group connects many members
     * at once, and `reconnectPaneWindow` reports per-window progress itself.
     */
    private suspend fun attachPaneSession(
        newTab: SSHTab,
        ssh: SSHConnection,
        profile: ConnectionProfile
    ): Boolean {
        // Mosh cannot carry a RemoteCommand — mosh-server always starts a
        // login shell, so handing off would silently drop the command. Those
        // profiles stay on the SSH channel, exactly as connectToProfile does.
        val moshMode = if (!profile.remoteCommand.isNullOrBlank()) "off" else profile.moshMode
        if (moshMode == "off" || MoshNativeClient.resolveBinary(this) == null) {
            return newTab.connect(ssh)
        }
        newTab.initConnectionForMosh(ssh)
        val moshCommand = profile.advancedSettings?.let { raw ->
            try {
                org.json.JSONObject(raw).optString("moshServerCommand").takeIf { it.isNotBlank() }
            } catch (_: Exception) {
                null
            }
        }
        val handoff = MoshHandoff.bootstrap(
            ssh,
            this,
            app.uiTextResolver,
            profile.username,
            profile.host,
            commandOverride = moshCommand
        )
        if (handoff !is MoshHandoff.Result.Success) {
            val error = (handoff as? MoshHandoff.Result.Error)?.message
            Logger.w("TabTerminalActivity", "Pane mosh bootstrap failed (${profile.getDisplayName()}): $error")
            return newTab.connect(ssh)
        }
        if (newTab.connectMosh(this, handoff.info.host, handoff.info.port, handoff.info.keyBase64)) {
            Logger.i("TabTerminalActivity", "Pane window attached over mosh: ${profile.getDisplayName()}")
            return true
        }
        // mosh-client failed to start. The mosh-server just bootstrapped now
        // has no client and would linger until its network timeout — reap it
        // while the SSH session is still open, then fall back to SSH.
        Logger.w("TabTerminalActivity", "Pane mosh attach failed (${profile.getDisplayName()}); falling back to SSH")
        MoshHandoff.reapServer(ssh, handoff.info.serverPid, handoff.info.port)
        return newTab.connect(ssh)
    }

    /**
     * Mirrors [TabManager.createTab]'s connection-state collector — the
     * tab strip's [SSHTab]s get that collector automatically, but a pane
     * window's [SSHTab] never does, since pane windows are never registered
     * in `tabManager.tabs`. Without this, nothing releases the shared pooled
     * connection when a pane's session dies on its own.
     *
     * Self-cancelling: subscribing to the StateFlow replays its current
     * value, so a tab that already reached CONNECTED before this call sets
     * `hasBeenConnected` on the very first emission. The first DISCONNECTED
     * seen afterward is the teardown transition either way — remote exit or
     * a user closing the tile, which routes through `PanesTab.closeWindow`
     * -> `sshTab.cleanup()` -> `disconnect()` -> the same DISCONNECTED state
     * — so handling it once and cancelling covers both without any extra
     * wiring in PanesTab or TerminalPagerAdapter.
     *
     * [tabManager.isProfileInUse] is called with `exclude = paneTab` so this
     * window's own now-dead session is never counted as still using the
     * profile it just lost — see that function's doc comment.
     *
     * Scoped to `app.applicationScope`, not `lifecycleScope`: a Panes tab
     * can be parked ("Keep Running in Background") and outlive this
     * Activity, so a lifecycle-scoped collector would be cancelled while
     * the pane it watches is still running and the pooled connection would
     * then leak until process death.
     */
    private fun observePaneDisconnect(paneTab: SSHTab, profileId: String) {
        app.applicationScope.launch(Dispatchers.Main) {
            var hasBeenConnected = false
            paneTab.connectionState.collect { state ->
                when (state) {
                    ConnectionState.CONNECTED -> hasBeenConnected = true

                    ConnectionState.DISCONNECTED -> {
                        if (hasBeenConnected) {
                            if (!tabManager.isProfileInUse(profileId, exclude = paneTab)) {
                                app.applicationScope.launch(Dispatchers.IO) {
                                    try {
                                        app.sshSessionManager.closeConnection(profileId)
                                    } catch (swallowed: Exception) {
                                        io.github.tabssh.utils.logging.Logger.d("TabTerminalActivity", "Ignored ${swallowed.javaClass.simpleName}: ${swallowed.message}", swallowed)
                                    }
                                }
                            }
                            // Cancels this collector's own coroutine — the
                            // one-shot teardown has fired, and the StateFlow
                            // never completes on its own.
                            cancel()
                        }
                    }

                    else -> {}
                }
            }
        }
    }

    /**
     * Panes plan Step 3/4 — launch (or reattach to) a saved PaneGroup.
     * Reattach path first: if the group has a parked PanesTab (Step 4's
     * "Keep Running in Background"), reclaim it instead of dialing fresh
     * connections. Reattach-matching is keyed by PaneWindow.hostId, not
     * ConnectionProfile.id — the parked tab's existing windows are reused
     * as-is; it is not re-diffed against the group's current
     * resolvedWindows(). Window order = grid fill order = resolvedWindows()
     * order; a hostId may repeat across windows (same host, different
     * working directories) — each occurrence is dialed independently.
     */
    private fun openPaneGroup(groupId: String) {
        Logger.i("TabTerminalActivity", "openPaneGroup: requested group $groupId")
        // Only one live session per group at a time — attach to whichever
        // is already open in the strip rather than dialing a duplicate set
        // of connections (e.g. relaunching the same group twice used to
        // leave two independent sessions to the same host running side by
        // side).
        val activeIndex = tabManager.findActivePanesTabIndex(groupId)
        if (activeIndex >= 0) {
            Logger.i("TabTerminalActivity", "Panes group $groupId already open at index $activeIndex; switching to it")
            tabManager.setActiveTab(activeIndex)
            switchToTab(activeIndex)
            return
        }
        if (tabManager.hasParkedPanesTab(groupId)) {
            val reclaimed = tabManager.reclaimParkedPanesTab(groupId)
            if (reclaimed != null) {
                Logger.i("TabTerminalActivity", "Reattached parked panes tab for group $groupId")
                updateViewPagerAdapter()
                return
            }
        }
        lifecycleScope.launch {
            val group = withContext(Dispatchers.IO) { app.database.paneGroupDao().getById(groupId) }
            if (group == null) {
                Logger.w("TabTerminalActivity", "openPaneGroup: group $groupId not found")
                com.google.android.material.snackbar.Snackbar.make(findViewById(android.R.id.content), getString(R.string.terminal_connection_not_found), com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
                return@launch
            }
            val windowConfigs = group.resolvedWindows()
            val hostsById = withContext(Dispatchers.IO) {
                windowConfigs.map { it.hostId }.distinct()
                    .mapNotNull { hostId -> app.database.connectableHostDao().getById(hostId)?.let { hostId to it } }
                    .toMap()
            }
            // Log the whole launch, not just its failure branches. Previously
            // every early return above had a line and the success path had
            // none, so a group that opened and then rendered wrong produced no
            // output at all — the log was silent exactly when it was needed.
            Logger.i(
                "TabTerminalActivity",
                "openPaneGroup: group='${group.name}' windows=${windowConfigs.size} " +
                    "resolvedHosts=${hostsById.size} split=${group.splitDirection}"
            )
            if (hostsById.isEmpty()) {
                Logger.w("TabTerminalActivity", "openPaneGroup: no resolvable members for group ${group.name}")
                com.google.android.material.snackbar.Snackbar.make(findViewById(android.R.id.content), getString(R.string.terminal_connection_not_found), com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
                return@launch
            }
            val entries = mutableListOf<PaneWindow>()
            paneMemberFailures.clear()
            try {
                windowConfigs.forEachIndexed { index, windowConfig ->
                    val host = hostsById[windowConfig.hostId]
                    if (host == null) {
                        Logger.w("TabTerminalActivity", "openPaneGroup: skipping unresolvable member ${windowConfig.hostId}")
                        return@forEachIndexed
                    }
                    val sshTab = connectPaneMember(host, windowConfig.workingDir)
                    if (sshTab == null) {
                        Logger.w("TabTerminalActivity", "openPaneGroup: skipping unresolvable/failed member ${host.name}")
                    } else {
                        Logger.i("TabTerminalActivity", "openPaneGroup: window $index -> '${host.name}' connected")
                        entries.add(
                            PaneWindow(
                                hostId = host.id,
                                sshTab = sshTab,
                                customTitle = windowConfig.customTitle,
                                workingDir = windowConfig.workingDir,
                                gridPosition = index
                            )
                        )
                    }
                }
            } catch (e: CancellationException) {
                cleanupUnownedPaneEntries(entries)
                throw e
            } catch (e: Exception) {
                cleanupUnownedPaneEntries(entries)
                throw e
            }
            if (entries.isEmpty()) {
                if (paneMemberFailures.isNotEmpty()) {
                    com.google.android.material.snackbar.Snackbar.make(findViewById(android.R.id.content), paneFailureText(), com.google.android.material.snackbar.Snackbar.LENGTH_LONG).show()
                } else {
                    com.google.android.material.snackbar.Snackbar.make(findViewById(android.R.id.content), getString(R.string.terminal_connection_not_found), com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
                }
                return@launch
            }
            val created = tabManager.createPanesTab(group.id, group.name, entries, group.splitDirection)
            if (created == null) {
                Logger.w("TabTerminalActivity", "openPaneGroup: createPanesTab returned null for group $groupId")
                cleanupUnownedPaneEntries(entries)
                com.google.android.material.snackbar.Snackbar.make(findViewById(android.R.id.content), getString(R.string.virt_viewer_max_tabs), com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
                return@launch
            }
            Logger.i(
                "TabTerminalActivity",
                "openPaneGroup: tab=${created.tabId} created for group $groupId " +
                    "with ${created.currentEntries().size} window(s)"
            )
            updateViewPagerAdapter()
            // Some members opened and some did not: say which ones and why, rather than leaving a short grid unexplained.
            if (paneMemberFailures.isNotEmpty()) {
                com.google.android.material.snackbar.Snackbar.make(findViewById(android.R.id.content), paneFailureText(), com.google.android.material.snackbar.Snackbar.LENGTH_LONG).show()
            }
        }
    }

    private fun cleanupUnownedPaneEntries(entries: List<PaneWindow>) {
        app.applicationScope.launch(Dispatchers.IO) {
            entries.forEach { entry ->
                try {
                    entry.sshTab?.cleanup()
                } catch (e: Exception) {
                    Logger.w("TabTerminalActivity", "Unowned pane cleanup failed: ${e.javaClass.simpleName}")
                }
            }
        }
    }

    /**
     * Re-dial a Panes window whose session ended (the dead tile's Reconnect
     * button). The window keeps its grid slot, host and working directory —
     * only the [SSHTab] behind it is replaced — and no sibling pane is
     * touched, so reconnecting one of six panes after a group-wide `reboot`
     * is a per-tile decision the user makes as many times as they like.
     */
    private fun reconnectPaneWindow(panesTab: PanesTab, index: Int) {
        val window = panesTab.currentEntries().getOrNull(index) ?: return
        lifecycleScope.launch {
            val host = withContext(Dispatchers.IO) {
                app.database.connectableHostDao().getById(window.hostId)
            }
            if (host == null) {
                Logger.w("TabTerminalActivity", "reconnectPaneWindow: host ${window.hostId} not found")
                com.google.android.material.snackbar.Snackbar.make(findViewById(android.R.id.content), getString(R.string.terminal_connection_not_found), com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
                return@launch
            }
            Snackbar.make(findViewById<android.view.View>(android.R.id.content), getString(R.string.pane_window_reconnecting_fmt, host.name), Snackbar.LENGTH_SHORT).show()
            val newTab = connectPaneMember(host, window.workingDir)
            if (newTab == null) {
                com.google.android.material.snackbar.Snackbar.make(findViewById(android.R.id.content), getString(R.string.pane_window_reconnect_failed_fmt, host.name), com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
                return@launch
            }
            panesTab.replaceWindowSession(index, newTab)
            panesTab.setFocusedPane(index)
        }
    }

    private fun setBottomPaneFocused(focus: Boolean, announce: Boolean = true) {
        if (focus && (splitTab == null || splitOwnerTabId != tabManager.getActiveTabSealed()?.tabId)) return
        // Skip the toast (but still flip the focus flag) if we're moving
        // focus off a pane that was never focused — avoids a spurious
        // "Top pane focused" announcement on the first taps after split.
        val changed = bottomPaneFocused != focus
        bottomPaneFocused = focus
        findViewById<MaterialButton>(R.id.split_bottom_focus_button)?.setText(
            if (focus) R.string.terminal_split_focus_top else R.string.terminal_split_focus_bottom
        )
        getActiveInputView()?.requestFocus()
        updatePrefixKeyVisual(resolveActiveSshTabForPrefixKey()?.activeMultiplexerType)
        if (changed && announce) {
            val msg = if (focus) getString(R.string.terminal_bottom_pane_focused) else getString(R.string.terminal_top_pane_focused)
            Snackbar.make(findViewById<android.view.View>(android.R.id.content), msg, Snackbar.LENGTH_SHORT).show()
        }
    }

    /** Show the quick split only while its owning terminal tab is active. */
    private fun syncSplitPaneForActiveTab() {
        val pane = findViewById<View>(R.id.split_bottom_pane) ?: return
        val belongsToActiveTab = bottomTerminalView != null && splitOwnerTabId != null &&
            splitOwnerTabId == tabManager.getActiveTabSealed()?.tabId
        pane.visibility = if (belongsToActiveTab) View.VISIBLE else View.GONE
        if (!belongsToActiveTab && bottomPaneFocused) {
            setBottomPaneFocused(false, announce = false)
        }
    }

    /**
     * Issue #173 — toggle macro recording on the active tab. First tap
     * starts capture; second tap stops, prompts for a name, and saves
     * the recorded byte sequence as a Macro.
     */
    private fun toggleMacroRecording() {
        val active = tabManager.getActiveTab() ?: run {
            com.google.android.material.snackbar.Snackbar.make(findViewById(android.R.id.content), getString(R.string.terminal_no_active_tab), com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
            return
        }
        val bridge = active.termuxBridge
        if (!bridge.isRecordingMacro()) {
            bridge.startMacroRecording()
            com.google.android.material.snackbar.Snackbar.make(findViewById(android.R.id.content), getString(R.string.terminal_recording_macro), com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
            return
        }
        val bytes = bridge.stopMacroRecording()
        if (bytes.isEmpty()) {
            com.google.android.material.snackbar.Snackbar.make(findViewById(android.R.id.content), getString(R.string.terminal_no_keystrokes_recorded), com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
            return
        }
        val form = DialogFields.form(this)
        val input = DialogFields.addText(
            form,
            hint = getString(R.string.macro_name_hint)
        )
        MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.terminal_save_macro_title, bytes.size))
            .setView(form.root)
            .setPositiveButton(R.string.save) { _, _ ->
                val name = input.text.toString().trim().ifBlank { getString(R.string.terminal_macro_default_name_fmt, System.currentTimeMillis()) }
                lifecycleScope.launch {
                    try {
                        withContext(Dispatchers.IO) {
                            app.database.macroDao().insertMacro(
                                Macro.fromBytes(name, bytes)
                            )
                        }
                        Snackbar.make(findViewById<android.view.View>(android.R.id.content), getString(R.string.main_quick_connect_saved, name), Snackbar.LENGTH_SHORT).show()
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        val mapped = ThrowableMapper.map(
                            this@TabTerminalActivity,
                            "TabTerminalActivity",
                            e,
                            "Macro save failed"
                        )
                        showError(
                            getString(R.string.terminal_error_failed_save_macro_fmt, mapped.message),
                            getString(R.string.terminal_macro_error_title),
                            copyText = mapped.technicalDetail
                        )
                    }
                }
            }
            .setNegativeButton(R.string.discard, null)
            .show()
    }

    /**
     * Issue #173 — pick a saved macro and replay its bytes verbatim into
     * the active tab. Bumps usage count on replay so the picker stays
     * sorted by frequency.
     */
    private fun showMacroPicker() {
        val active = tabManager.getActiveTab() ?: run {
            com.google.android.material.snackbar.Snackbar.make(findViewById(android.R.id.content), getString(R.string.terminal_no_active_tab), com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
            return
        }
        lifecycleScope.launch {
            val macros = try {
                withContext(Dispatchers.IO) { app.database.macroDao().getAllMacrosList() }
            } catch (e: Exception) {
                Logger.e("TabTerminalActivity", "Failed to load macros", e)
                emptyList()
            }
            if (macros.isEmpty()) {
                Snackbar.make(findViewById<android.view.View>(android.R.id.content), getString(R.string.terminal_no_saved_macros), Snackbar.LENGTH_LONG).show()
                return@launch
            }
            val labels = macros.map { "${it.name} (${it.decodedSequence().size}b)" }.toTypedArray()
            MaterialAlertDialogBuilder(this@TabTerminalActivity)
                .setTitle(R.string.terminal_replay_macro_title)
                .setItems(labels) { _, which ->
                    val m = macros[which]
                    val bytes = m.decodedSequence()
                    // Replay through the bridge's TerminalOutput hook so
                    // any sibling code (broadcast input, etc.) sees it.
                    active.termuxBridge.write(bytes)
                    lifecycleScope.launch {
                        try {
                            withContext(Dispatchers.IO) { app.database.macroDao().incrementUsageCount(m.id) }
                        } catch (swallowed: Exception) {
                            io.github.tabssh.utils.logging.Logger.d("TabTerminalActivity", "Ignored ${swallowed.javaClass.simpleName}: ${swallowed.message}", swallowed)
                        }
                    }
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }
    }

    /**
     * Wave 2.X — Mosh handoff. Runs `mosh-server new` over the active SSH
     * exec channel, parses MOSH CONNECT, and shows the user a copy-able
     * `mosh -p PORT user@host` command. NOT real Mosh — see
     * [io.github.tabssh.protocols.mosh.MoshHandoff] for the rationale.
     */
    private fun showMoshHandoff() {
        val active = tabManager.getActiveTab()
        if (active == null) {
            com.google.android.material.snackbar.Snackbar.make(findViewById(android.R.id.content), getString(R.string.terminal_no_active_tab), com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
            return
        }
        val ssh = active.connection
        if (ssh == null) {
            com.google.android.material.snackbar.Snackbar.make(findViewById(android.R.id.content), getString(R.string.terminal_mosh_handoff_needs_ssh), com.google.android.material.snackbar.Snackbar.LENGTH_LONG).show()
            return
        }
        com.google.android.material.snackbar.Snackbar.make(findViewById(android.R.id.content), getString(R.string.terminal_bootstrapping_mosh_server), com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
        lifecycleScope.launch {
            val res = MoshHandoff.bootstrap(
                ssh,
                this@TabTerminalActivity,
                app.uiTextResolver,
                username = active.profile.username,
                host = active.profile.host
            )
            runOnUiThread {
                when (res) {
                    is MoshHandoff.Result.Success -> {
                        val info = res.info
                        val cmd = info.toClientCommand()
                        val termuxLauncher = TermuxMoshLauncher
                        val termuxStatus = termuxLauncher.status(this@TabTerminalActivity)
                        val builder = MaterialAlertDialogBuilder(this@TabTerminalActivity)
                            .setTitle(R.string.terminal_mosh_handoff_ready_title)
                        when (termuxStatus) {
                            is TermuxMoshLauncher.Status.Ready,
                            is TermuxMoshLauncher.Status.Unknown -> {
                                builder.setMessage(
                                    getString(
                                        R.string.terminal_mosh_termux_ready_message,
                                        info.port,
                                        TermuxMoshLauncher.TERMUX_PROPS_HINT
                                    )
                                )
                                    .setPositiveButton(R.string.terminal_open_in_termux) { _, _ ->
                                        val ok = termuxLauncher.launch(
                                            this@TabTerminalActivity,
                                            info.host,
                                            info.port,
                                            info.keyBase64,
                                            info.username
                                        )
                                        if (!ok) {
                                            com.google.android.material.snackbar.Snackbar.make(findViewById(android.R.id.content), getString(R.string.terminal_termux_refused), com.google.android.material.snackbar.Snackbar.LENGTH_LONG).show()
                                        }
                                    }
                                    .setNeutralButton(R.string.terminal_copy_command) { _, _ ->
                                        ClipboardHelper.copy(this@TabTerminalActivity, getString(R.string.terminal_clip_label_mosh_handoff), cmd, sensitive = false)
                                        Snackbar.make(findViewById<android.view.View>(android.R.id.content), getString(R.string.terminal_copied_toast), Snackbar.LENGTH_SHORT).show()
                                    }
                                    .setNegativeButton(R.string.close, null)
                            }

                            TermuxMoshLauncher.Status.MoshNotInstalled -> {
                                builder.setMessage(
                                    getString(R.string.terminal_mosh_termux_no_mosh_message, info.port, cmd)
                                )
                                    .setPositiveButton(R.string.terminal_copy_command) { _, _ ->
                                        ClipboardHelper.copy(this@TabTerminalActivity, getString(R.string.terminal_clip_label_mosh_handoff), cmd, sensitive = false)
                                        Snackbar.make(findViewById<android.view.View>(android.R.id.content), getString(R.string.terminal_copied_toast), Snackbar.LENGTH_SHORT).show()
                                    }
                                    .setNegativeButton(R.string.close, null)
                            }

                            TermuxMoshLauncher.Status.TermuxMissing -> {
                                builder.setMessage(
                                    getString(R.string.terminal_mosh_no_termux_message, info.port, cmd)
                                )
                                    .setPositiveButton(R.string.terminal_install_termux) { _, _ ->
                                        termuxLauncher.openTermuxListing(this@TabTerminalActivity)
                                    }
                                    .setNeutralButton(R.string.terminal_copy_command) { _, _ ->
                                        ClipboardHelper.copy(this@TabTerminalActivity, getString(R.string.terminal_clip_label_mosh_handoff), cmd, sensitive = false)
                                        Snackbar.make(findViewById<android.view.View>(android.R.id.content), getString(R.string.terminal_copied_toast), Snackbar.LENGTH_SHORT).show()
                                    }
                                    .setNegativeButton(R.string.close, null)
                            }
                        }
                        builder.show()
                    }

                    is MoshHandoff.Result.Error -> {
                        showError(res.message, getString(R.string.terminal_mosh_handoff_failed_title))
                    }
                }
            }
        }
    }

    private fun openPortForwarding() {
        val activeTab = tabManager.getActiveTab()
        if (activeTab == null) {
            com.google.android.material.snackbar.Snackbar.make(findViewById(android.R.id.content), getString(R.string.terminal_no_active_connection), com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
            return
        }

        val intent = Intent(this, PortForwardingActivity::class.java)
        intent.putExtra("connection_id", activeTab.profile.id)
        startActivity(intent)
    }

    private fun toggleRecording(menuItem: MenuItem? = null) {
        val activeTab = tabManager.getActiveTab() ?: return

        if (activeTab.sessionRecorder?.isRecording() == true) {
            // Stop recording
            activeTab.sessionRecorder?.stopRecording()
            menuItem?.title = getString(R.string.terminal_menu_start_recording)
            Snackbar.make(findViewById<android.view.View>(android.R.id.content), getString(R.string.terminal_recording_stopped), Snackbar.LENGTH_SHORT).show()
        } else {
            // Start recording
            if (activeTab.sessionRecorder == null) {
                activeTab.sessionRecorder = SessionRecorder(
                    this,
                    activeTab.profile.getDisplayName()
                )
            }
            activeTab.sessionRecorder?.startRecording()
            menuItem?.title = getString(R.string.terminal_stop_recording)
            Snackbar.make(findViewById<android.view.View>(android.R.id.content), getString(R.string.terminal_recording_started), Snackbar.LENGTH_SHORT).show()
        }
        updateRecordingKeyIndicator()
    }

    /**
     * True while any Record Video flow is capturing — mp4 (service running)
     * or a cast-only recording, which runs without the capture service and is
     * tracked purely by [recordingTabId].
     */
    private fun isVideoRecordingActive(): Boolean = SessionRecordingService.isRecording || recordingTabId != null

    /**
     * Pauses the mp4 capture while a tab other than the recorded one is
     * visible and resumes it when the recorded tab is swiped back —
     * MediaProjection mirrors the entire screen, so recording through a
     * swipe-away would splice the other tab's content into the session
     * video. The paired `.cast` writer taps the SSH byte stream, not the
     * screen, so it is deliberately left running across swipes.
     */
    private fun syncVideoRecordingPause(index: Int) {
        val recordedTabId = recordingTabId ?: return
        if (!SessionRecordingService.isRecording) return
        // Sent unconditionally: service intents arrive in order and both
        // handlers are idempotent, so the last swipe always wins — checking
        // the volatile isPaused here instead could act on a stale value
        // while an earlier pause/resume intent is still in flight.
        if (tabManager.getTabSealed(index)?.tabId == recordedTabId) {
            SessionRecordingService.resumeRecording(this)
        } else {
            SessionRecordingService.pauseRecording(this)
        }
    }

    /**
     * Mirror the active tab's recording state onto the custom keyboard's
     * transient STOP_RECORDING key (far right of row 0) — visible only while
     * the tab currently on screen is recording. Called after every toggle and
     * whenever the active tab changes, since recording state is per-tab.
     */
    private fun updateRecordingKeyIndicator() {
        val recording = tabManager.getActiveTab()?.sessionRecorder?.isRecording() == true
        binding.multiRowKeyboard.setRecordingIndicatorVisible(recording)
    }

    /**
     * "Record Video" entry point. Any visible tab type
     * can be mp4-recorded (full-screen capture via MediaProjection is
     * type-agnostic); the asciinema `.cast` writer is SSH-only, so only an
     * [Tab.Ssh] active tab gets the format chooser — Terminal Cast only
     * (default), Video only, or Video + Terminal Cast; any other tab type
     * skips straight to the consent dialog, mp4-only.
     */
    private fun startVideoRecordingFlow() {
        if (isVideoRecordingActive()) {
            com.google.android.material.snackbar.Snackbar.make(findViewById(android.R.id.content), getString(R.string.video_recording_already_active), com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
            return
        }
        val activeTabSealed = tabManager.getActiveTabSealed()
        if (activeTabSealed == null) {
            com.google.android.material.snackbar.Snackbar.make(findViewById(android.R.id.content), getString(R.string.terminal_no_active_connection), com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
            return
        }
        if (activeTabSealed is Tab.Ssh) {
            val options = arrayOf(
                getString(R.string.video_recording_choose_format_cast_only),
                getString(R.string.video_recording_choose_format_video_only),
                getString(R.string.video_recording_choose_format_video_and_cast)
            )
            // "Include Terminal Cast by Default" setting pre-checks the
            // "Video + Terminal Cast" option — it only sets the chooser's
            // starting selection, never bypasses the chooser itself (plan
            // Step 7). Without it, "Terminal Cast only" is the default.
            val includeCastByDefault = app.preferencesManager.isVideoRecordingIncludeCastByDefault()
            var selected = if (includeCastByDefault) 2 else 0
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.video_recording_choose_format_title)
                .setSingleChoiceItems(options, selected) { _, which -> selected = which }
                .setPositiveButton(R.string.terminal_menu_record_video) { _, _ ->
                    when (selected) {
                        // Cast-only captures the SSH byte stream, nothing on
                        // screen — no MediaProjection consent needed.
                        0 -> beginCastOnlyRecording(activeTabSealed)

                        1 -> requestScreenCaptureConsent(activeTabSealed, includeCast = false)

                        else -> requestScreenCaptureConsent(activeTabSealed, includeCast = true)
                    }
                }
                .setNegativeButton(io.github.tabssh.R.string.cancel, null)
                .show()
        } else {
            requestScreenCaptureConsent(activeTabSealed, includeCast = false)
        }
    }

    // Attach an asciinema .cast writer to the tab's SSH byte stream and track
    // it for teardown/share in stopVideoRecording()/offerShareForFinishedRecording().
    private fun startCastWriter(tab: Tab.Ssh) {
        val sshTab = tab.sshTab
        val writer = AsciinemaCastWriter(
            this,
            sshTab.profile.getDisplayName(),
            sshTab.termuxBridge.getColumns(),
            sshTab.termuxBridge.getRows()
        )
        sshTab.castWriter = writer
        writer.startRecording()
        recordingSshTabRef = sshTab
        recordingCastFilename = writer.getCurrentFilePath()
    }

    /**
     * "Terminal Cast only" — records the asciinema `.cast` with no mp4 and
     * therefore no MediaProjection consent or foreground capture service;
     * stop/share reuse the same [stopVideoRecording] path (the service stop
     * is skipped when the service never started).
     */
    private fun beginCastOnlyRecording(tab: Tab.Ssh) {
        startCastWriter(tab)

        recordingTabId = tab.tabId
        Snackbar.make(findViewById<android.view.View>(android.R.id.content), getString(R.string.video_recording_started), Snackbar.LENGTH_SHORT).show()
    }

    private fun requestScreenCaptureConsent(tab: Tab, includeCast: Boolean) {
        pendingRecordingTab = tab
        pendingRecordingIncludeCast = includeCast
        screenRecordLauncher.launch(mediaProjectionManager.createScreenCaptureIntent())
    }

    private fun beginVideoRecording(tab: Tab, resultCode: Int, resultData: Intent, includeCast: Boolean) {
        val tabTitle = tab.shortTitle()
        val filename = io.github.tabssh.utils.RecordingFileNames.create("video", tabTitle, "mp4")

        if (includeCast && tab is Tab.Ssh) {
            startCastWriter(tab)
        }

        recordingTabId = tab.tabId
        recordingVideoFilename = filename
        SessionRecordingService.startRecording(this, resultCode, resultData, tabTitle, filename)
        Snackbar.make(findViewById<android.view.View>(android.R.id.content), getString(R.string.video_recording_started), Snackbar.LENGTH_SHORT).show()
    }

    /**
     * Stops both the mp4 capture and (if active) the paired `.cast` writer.
     * [tabClosed] selects the toast wording for the auto-stop-on-close path
     * (see [TabManagerListener.onTabClosed]/[TabManagerListener.onGraphicalTabClosed]).
     */
    private fun stopVideoRecording(tabClosed: Boolean = false) {
        // Cast-only recordings never start the capture service — don't poke it.
        if (SessionRecordingService.isRecording) {
            SessionRecordingService.stopRecording(this)
        }
        recordingSshTabRef?.let { sshTab ->
            sshTab.castWriter?.stopRecording()
            sshTab.castWriter = null
        }
        recordingSshTabRef = null
        recordingTabId = null
        val message = if (tabClosed) {
            getString(R.string.video_recording_stopped_tab_closed)
        } else {
            getString(R.string.video_recording_stopped)
        }
        com.google.android.material.snackbar.Snackbar.make(findViewById(android.R.id.content), message, com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
        offerShareForFinishedRecording()
    }

    /**
     * Post-stop "Share" prompt (plan Step 6) — offers the mp4 and, if one
     * was produced, the `.cast` file as separate share targets via the OS
     * share sheet, mirroring [SFTPActivity.shareFile]'s exact
     * `ACTION_SEND` + `FileProvider`/MediaStore-Uri pattern. A short
     * `postDelayed` gives [VideoRecordingStorage.finalizePendingFile]
     * (called from the service right before its stop broadcast/return) time
     * to clear `IS_PENDING` so the MediaStore query in `shareableUriFor`
     * can find the row.
     */
    private fun offerShareForFinishedRecording() {
        val videoFilename = recordingVideoFilename
        val castFilename = recordingCastFilename
        recordingVideoFilename = null
        recordingCastFilename = null
        if (videoFilename == null && castFilename == null) return

        Handler(Looper.getMainLooper()).postDelayed({
            if (isFinishing || isDestroyed) return@postDelayed
            val actions = mutableListOf<Pair<String, () -> Unit>>()
            videoFilename?.let { name ->
                actions.add(getString(R.string.video_recording_share_video) to { RecordingActions.share(this, name, "video/mp4") })
            }
            castFilename?.let { name ->
                actions.add(getString(R.string.video_recording_share_cast) to { RecordingActions.share(this, name, "application/json") })
                actions.add(getString(R.string.video_recording_upload_cast) to { RecordingActions.uploadCast(this, name) })
            }
            if (actions.isEmpty()) return@postDelayed
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.video_recording_share_action)
                .setItems(actions.map { it.first }.toTypedArray()) { _, which ->
                    actions[which].second()
                }
                .setNegativeButton(io.github.tabssh.R.string.cancel, null)
                .show()
        }, 500L)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        // Volume key action: font_size (default) / scroll / off.
        // Migrate legacy boolean key on first run. The old key was a boolean
        // stored by SwitchPreferenceCompat; migrate only if the new key has
        // not been written yet (default returns "font_size" which is also the
        // correct migrated value for "was enabled", so false→"off" is the
        // only meaningful migration).
        val volumeAction = app.preferencesManager.getVolumeKeysAction()
        when (volumeAction) {
            "font_size" -> when (keyCode) {
                KeyEvent.KEYCODE_VOLUME_UP -> {
                    adjustFontSize(+2, persist = true)
                    return true
                }

                KeyEvent.KEYCODE_VOLUME_DOWN -> {
                    adjustFontSize(-2, persist = true)
                    return true
                }
            }

            "scroll" -> when (keyCode) {
                // Volume Up = page toward older content; Down = page toward newest.
                KeyEvent.KEYCODE_VOLUME_UP -> {
                    getActiveTerminalView()?.scrollByPage(+1)
                    return true
                }

                KeyEvent.KEYCODE_VOLUME_DOWN -> {
                    getActiveTerminalView()?.scrollByPage(-1)
                    return true
                }
            }
            // "off" → fall through; system handles the volume event.
        }

        // App-level shortcuts. Bare Ctrl+letter is reserved for the
        // remote shell (bash/vim/tmux all treat ^C / ^D / ^W / ^R / ^T
        // / ^K / ^J as critical control codes), so app commands MUST use
        // Ctrl+Shift+letter. Otherwise we hijack things like
        // ^W (unix-word-rubout) and ^R (history-search-backward) and
        // the user's typed input dies inside our app instead of going
        // to the shell — what they perceive as "the connection got
        // killed when I hit Ctrl+W".
        //
        // Tab navigation (Ctrl+TAB / Ctrl+Shift+TAB / Ctrl+1..9) is
        // kept on bare Ctrl: every browser, terminal multiplexer, and
        // IDE uses these, and remotes never bind them. Ctrl+TAB is also
        // not a printable control code so the shell wouldn't see
        // anything useful anyway.
        if (event.isCtrlPressed) {
            when (keyCode) {
                KeyEvent.KEYCODE_TAB -> {
                    if (event.isShiftPressed) {
                        tabManager.switchToPreviousTab()
                    } else {
                        tabManager.switchToNextTab()
                    }
                    return true
                }

                in KeyEvent.KEYCODE_1..KeyEvent.KEYCODE_9 -> {
                    val tabNumber = keyCode - KeyEvent.KEYCODE_0
                    tabManager.switchToTabNumber(tabNumber)
                    return true
                }

                // Font-size zoom on bare Ctrl (browser/IDE/terminal
                // convention: Ctrl+= / Ctrl+- / Ctrl+0). These are not
                // printable control codes, so the remote shell loses
                // nothing. Ctrl+1..9 above is tab switching, leaving 0
                // free for reset — exactly matching the convention.
                KeyEvent.KEYCODE_EQUALS, KeyEvent.KEYCODE_PLUS -> {
                    adjustFontSize(+2)
                    return true
                }

                KeyEvent.KEYCODE_MINUS -> {
                    adjustFontSize(-2)
                    return true
                }

                KeyEvent.KEYCODE_0 -> {
                    resetFontSize()
                    return true
                }
            }
            // App command shortcuts — REQUIRE Shift so bare Ctrl+letter
            // passes through to the terminal as the corresponding
            // control code (^T / ^W / ^K / ^J / ^R).
            if (event.isShiftPressed) {
                when (keyCode) {
                    KeyEvent.KEYCODE_T -> {
                        showConnectionSelector()
                        return true
                    }

                    KeyEvent.KEYCODE_W -> {
                        closeCurrentTab()
                        return true
                    }

                    KeyEvent.KEYCODE_K -> {
                        showCommandPalette()
                        return true
                    }

                    KeyEvent.KEYCODE_J -> {
                        showQuickSwitcher()
                        return true
                    }

                    KeyEvent.KEYCODE_R -> {
                        showHistoryPalette()
                        return true
                    }

                    KeyEvent.KEYCODE_F -> {
                        showSearchOverlay()
                        return true
                    }
                }
            }
        }

        // Let terminal view handle other keys
        val activeTerminal = getActiveTerminalView()
        return activeTerminal?.onKeyDown(keyCode, event) ?: super.onKeyDown(keyCode, event)
    }

    /**
     * Get the currently active terminal view (works in both classic and swipe modes)
     */
    private fun getActiveTerminalView(): TerminalView? {
        // Wave 2.8 — split takes precedence: if user has tapped the bottom pane
        // we route input there, regardless of which top tab is selected.
        if (bottomPaneFocused && bottomTerminalView != null) return bottomTerminalView
        return if (swipeEnabled) {
            // Get the currently visible page in ViewPager2
            val currentItem = viewPager?.currentItem ?: return null
            val holder = (viewPager?.getChildAt(0) as? RecyclerView)
                ?.findViewHolderForAdapterPosition(currentItem)
            when (holder) {
                is TerminalPagerAdapter.TerminalViewHolder -> holder.terminalView
                is TerminalPagerAdapter.PanesViewHolder -> holder.focusedTerminalView()
                else -> null
            }
        } else {
            terminalView
        }
    }

    /**
     * Get the active tab's actual input view — [TerminalView] for SSH tabs
     * and text-mode console tabs, [io.github.tabssh.ui.views.VncView] for
     * console tabs in RFB display mode, [io.github.tabssh.ui.views.SpiceView]
     * for console tabs in SPICE display mode. Classic (non-swipe) mode only
     * ever hosts SSH tabs (VNC/console tabs require swipe/ViewPager2 — see
     * onResume's classic-mode reconnect comment), so it always falls back to
     * the single [terminalView]. Used by [toggleKeyboard] so the IME attaches
     * to whichever view is actually receiving input.
     */
    private fun getActiveInputView(): View? {
        if (bottomPaneFocused && bottomTerminalView != null) return bottomTerminalView
        if (!swipeEnabled) return terminalView
        val currentItem = viewPager?.currentItem ?: return null
        val holder = (viewPager?.getChildAt(0) as? RecyclerView)
            ?.findViewHolderForAdapterPosition(currentItem)
        return when (holder) {
            is TerminalPagerAdapter.TerminalViewHolder -> holder.terminalView

            is TerminalPagerAdapter.VncViewHolder -> holder.vncView

            is TerminalPagerAdapter.ConsoleViewHolder -> when {
                !holder.isGraphicalMode -> holder.terminalView
                holder.isRfbMode -> holder.vncView
                else -> holder.spiceView
            }

            is TerminalPagerAdapter.PanesViewHolder -> holder.focusedTerminalView()

            else -> null
        }
    }

    /**
     * Get the active tab's [ConsoleTab], or null when the active tab is not
     * a console tab. Kept for call sites that specifically need console-only
     * state (e.g. multiplexer prefix key); graphical-mode gating must go
     * through [activeGraphicalDisplayMode] instead, since that also covers
     * standalone [Tab.Vnc] tabs, which this narrower helper never matches.
     */
    private fun getActiveConsoleTab(): ConsoleTab? = (tabManager.getActiveTabSealed() as? Tab.Console)?.consoleTab

    /**
     * The active tab's graphical display mode, or null when the active tab
     * has a text buffer (TerminalView) instead — either an SSH/Telnet/Mosh/
     * Panes tab, or a console tab still in TEXT mode. A standalone
     * [Tab.Vnc] tab is always RFB. Used by [showClipboardMenu],
     * [pasteFromClipboard], and [handleCustomKeyPress] to decide whether
     * input must be routed to the RFB/SPICE session instead of a
     * TerminalView — checking [Tab.Vnc] here (which [getActiveConsoleTab]
     * never matches) is the fix for standalone VNC tabs wrongly falling
     * through to "No active session" for paste/copy/custom-keyboard input.
     */
    private fun activeGraphicalDisplayMode(): ConsoleDisplayMode? {
        // The split is a text terminal layered over the active tab. When it
        // owns focus, keyboard and clipboard input must bypass graphical
        // routing for the underlying tab.
        if (bottomPaneFocused) return null
        return when (val tab = tabManager.getActiveTabSealed()) {
            is Tab.Vnc -> ConsoleDisplayMode.RFB
            is Tab.Console -> tab.consoleTab.displayMode.value.takeIf { tab.consoleTab.isGraphicalMode.value }
            else -> null
        }
    }

    /**
     * Push the bar's latched modifier down into the active graphical view, so
     * keys typed on the hardware keyboard and characters committed by the IME
     * get bracketed as well.
     *
     * [sendConsoleKeyPress] only covers the bar's own keys, and the bar has no
     * letter keys — a CTRL chord on an RFB/SPICE tab is always completed on
     * another keyboard, which reaches the view directly. Without this the
     * modifier was silently dropped and the server saw a bare keystroke.
     * Passing null disarms the view.
     */
    private fun armConsoleViewModifier(modifier: String?) {
        when (val view = getActiveInputView()) {
            is VncView -> {
                view.setPendingModifierKeysym(modifier?.let { ConsoleKeyMapper.RFB_MODIFIER_KEYSYM[it] })
                view.onModifierConsumed = { onConsoleModifierConsumed() }
            }

            is SpiceView -> {
                view.setPendingModifierScancode(modifier?.let { ConsoleKeyMapper.SPICE_MODIFIER_SCANCODE[it] })
                view.onModifierConsumed = { onConsoleModifierConsumed() }
            }
        }
    }

    /**
     * Shared consume callback for both graphical views: keep the modifier
     * armed while the bar is LOCKED, otherwise drop the latch and clear the
     * bar highlight — the same contract a TerminalView gets.
     */
    private fun onConsoleModifierConsumed() {
        if (binding.multiRowKeyboard.isModifierLocked()) {
            armConsoleViewModifier(binding.multiRowKeyboard.getCurrentModifier())
        } else {
            consolePendingModifier = null
            binding.multiRowKeyboard.clearModifier()
        }
    }

    /**
     * The multiplexer type the user picked for a graphical tab, keyed by
     * [Tab.tabId].
     *
     * A framebuffer carries pixels, not a shell, so the detection loop that
     * feeds [SSHTab.activeMultiplexerType] has nothing to probe on an RFB/
     * SPICE tab. The user picks the type once per tab instead, and PRE reuses
     * that choice for the rest of the tab's life. Tab-scoped rather than
     * persisted per connection because the guest's multiplexer is a property
     * of whatever is running inside the console session, not of the host.
     */
    private val consoleMultiplexerType = mutableMapOf<String, String>()

    /**
     * PRE on a graphical tab: send the configured prefix to the guest as a
     * real modifier + key chord.
     *
     * The terminal path sends [PrefixParser.parse]'s byte encoding straight
     * into the pty, which RFB/SPICE cannot carry — they carry keysyms and PS/2
     * scancodes respectively, so "C-b" has to travel as Control_L + 'b'
     * ([PrefixParser.parseChord]). There is also no latch here: a graphical
     * prefix is a single self-contained chord, and the command key that
     * follows it is typed on the guest's own keyboard focus, so nothing needs
     * to stay armed between taps.
     */
    private fun handleConsolePrefixKey(mode: ConsoleDisplayMode) {
        val tabId = tabManager.getActiveTabSealed()?.tabId
        if (tabId == null) {
            Logger.d("TabTerminalActivity", "PREFIX key: no active tab")
            return
        }
        val type = consoleMultiplexerType[tabId]
        if (type == null) {
            // First tap on this tab — nothing to send yet; ask which
            // multiplexer the guest is running, then send with that answer.
            showConsoleMultiplexerPickerDialog(mode)
            return
        }
        sendConsolePrefixChord(mode, type)
    }

    /**
     * Ask which multiplexer the graphical tab's guest is running and remember
     * the answer for that tab.
     *
     * [showMultiplexerPickerDialog] cannot serve this: it early-returns on
     * `tabManager.getActiveTab()` (SSH-only, always null here) and persists
     * through `tab.profile.id`, which a graphical tab has no equivalent of.
     * "Auto (detect)" is likewise omitted — there is no shell to detect
     * against. When [sendAfterPick] is set the picked prefix fires
     * immediately, so the tap that opened the picker is not swallowed.
     */
    private fun showConsoleMultiplexerPickerDialog(sendAfterPick: ConsoleDisplayMode?) {
        val tabId = tabManager.getActiveTabSealed()?.tabId ?: return
        val prefs = app.preferencesManager
        val labels = arrayOf(
            getString(R.string.terminal_pre_key_picker_tmux, prefixToShortLabel(prefs.getMultiplexerPrefix("tmux"))),
            getString(R.string.terminal_pre_key_picker_zellij, prefixToShortLabel(prefs.getMultiplexerPrefix("zellij"))),
            getString(R.string.terminal_pre_key_picker_screen, prefixToShortLabel(prefs.getMultiplexerPrefix("screen")))
        )
        val keys = arrayOf("tmux", "zellij", "screen")
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.terminal_pre_key_multiplexer_title)
            .setItems(labels) { _, which ->
                val type = keys[which]
                consoleMultiplexerType[tabId] = type
                updatePrefixKeyVisual(type)
                Logger.i("TabTerminalActivity", "PREFIX key: console multiplexer set to $type")
                sendAfterPick?.let { sendConsolePrefixChord(it, type) }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /**
     * Send [type]'s configured prefix as a modifier-down, key, modifier-up
     * chord over the active graphical view. A literal prefix (no modifier,
     * e.g. a backtick) is sent as a bare character.
     */
    private fun sendConsolePrefixChord(mode: ConsoleDisplayMode, type: String) {
        val notation = resolvePrefixBinding(null, type)
        val chord = PrefixParser.parseChord(notation)
        if (chord == null) {
            Logger.w("TabTerminalActivity", "PREFIX key: failed to parse prefix '$notation'")
            return
        }
        val inputView = getActiveInputView()
        when (mode) {
            ConsoleDisplayMode.RFB -> {
                val vncView = inputView as? VncView
                if (vncView == null) {
                    Logger.d("TabTerminalActivity", "PREFIX key: no active VncView")
                    return
                }
                val modKeysym = chord.modifier?.let { ConsoleKeyMapper.RFB_MODIFIER_KEYSYM[it] }
                if (modKeysym != null) vncView.sendKey(modKeysym, true)
                vncView.sendChar(chord.key)
                if (modKeysym != null) vncView.sendKey(modKeysym, false)
            }

            ConsoleDisplayMode.SPICE -> {
                val spiceView = inputView as? SpiceView
                if (spiceView == null) {
                    Logger.d("TabTerminalActivity", "PREFIX key: no active SpiceView")
                    return
                }
                val modScancode = chord.modifier?.let { ConsoleKeyMapper.SPICE_MODIFIER_SCANCODE[it] }
                if (modScancode != null) spiceView.sendScancode(modScancode, true)
                if (!spiceView.sendChar(chord.key)) {
                    Logger.d("TabTerminalActivity", "PREFIX key: '${chord.key}' has no scancode — dropped")
                }
                if (modScancode != null) spiceView.sendScancode(modScancode, false)
            }

            ConsoleDisplayMode.TEXT -> {
                // Unreachable — callers resolve the mode through
                // activeGraphicalDisplayMode(), which never returns TEXT.
            }
        }
        Logger.d("TabTerminalActivity", "PREFIX key: sent $type ($notation) as chord")
    }

    private fun sendConsoleKeyPress(mode: ConsoleDisplayMode, key: KeyboardKey) {
        val inputView = getActiveInputView()
        val modifier = consolePendingModifier
        // When LOCKED, keep the modifier armed for the next console key; otherwise
        // consume the one-shot modifier and clear its bar visual.
        if (!binding.multiRowKeyboard.isModifierLocked()) {
            consolePendingModifier = null
            if (modifier != null) {
                binding.multiRowKeyboard.clearModifier()
                // The view holds its own copy of the same latch for the
                // hardware-keyboard and IME paths — disarm it too, or a
                // character typed right after a bar key would be bracketed
                // with a modifier the user already spent.
                armConsoleViewModifier(null)
            }
        }

        when (mode) {
            ConsoleDisplayMode.RFB -> {
                val vncView = inputView as? VncView
                if (vncView == null) {
                    Logger.d("TabTerminalActivity", "Console key ${key.id}: no active VncView")
                    return
                }
                val modKeysym = modifier?.let { ConsoleKeyMapper.RFB_MODIFIER_KEYSYM[it] }
                val keysym = ConsoleKeyMapper.RFB_KEYSYM_BY_ID[key.id]
                if (keysym != null) {
                    if (modKeysym != null) vncView.sendKey(modKeysym, true)
                    vncView.sendKey(keysym, true)
                    vncView.sendKey(keysym, false)
                    if (modKeysym != null) vncView.sendKey(modKeysym, false)
                    return
                }
                val ch = key.keySequence.singleOrNull()
                if (ch == null) {
                    Logger.d("TabTerminalActivity", "Console key ${key.id}: no RFB mapping — dropped")
                    return
                }
                if (modKeysym != null) vncView.sendKey(modKeysym, true)
                vncView.sendChar(ch)
                if (modKeysym != null) vncView.sendKey(modKeysym, false)
            }

            ConsoleDisplayMode.SPICE -> {
                val spiceView = inputView as? SpiceView
                if (spiceView == null) {
                    Logger.d("TabTerminalActivity", "Console key ${key.id}: no active SpiceView")
                    return
                }
                val modScancode = modifier?.let { ConsoleKeyMapper.SPICE_MODIFIER_SCANCODE[it] }
                val scancode = ConsoleKeyMapper.SPICE_SCANCODE_BY_ID[key.id]
                if (scancode != null) {
                    if (modScancode != null) spiceView.sendScancode(modScancode, true)
                    spiceView.sendScancode(scancode, true)
                    spiceView.sendScancode(scancode, false)
                    if (modScancode != null) spiceView.sendScancode(modScancode, false)
                    return
                }
                val ch = key.keySequence.singleOrNull()
                if (ch == null) {
                    Logger.d("TabTerminalActivity", "Console key ${key.id}: no SPICE mapping — dropped")
                    return
                }
                if (modScancode != null) spiceView.sendScancode(modScancode, true)
                if (!spiceView.sendChar(ch)) {
                    Logger.d("TabTerminalActivity", "Console key ${key.id}: char '$ch' has no scancode — dropped")
                }
                if (modScancode != null) spiceView.sendScancode(modScancode, false)
            }

            ConsoleDisplayMode.TEXT -> {
                // Unreachable — callers only route here when isGraphicalMode is
                // true, and a console tab's displayMode never falls back to
                // TEXT once it flips graphical (see ConsoleTab).
            }
        }
    }

    /**
     * Wave 2.6 — Command palette (Ctrl+Shift+K). Lists every navigable destination
     * + tab/connection actions; fuzzy-filterable from the search box.
     */
    private fun showCommandPalette() {
        val items = mutableListOf<PaletteDialog.Item>()
        items += PaletteDialog.Item(getString(R.string.settings_title), getString(R.string.terminal_cmdpalette_settings_sub)) {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        items += PaletteDialog.Item(getString(R.string.theme_editor_title), getString(R.string.terminal_cmdpalette_theme_editor_sub)) {
            startActivity(ThemeEditorActivity.createIntent(this))
        }
        items += PaletteDialog.Item(getString(R.string.identity_ssh_keys_title), getString(R.string.terminal_cmdpalette_ssh_keys_sub)) {
            val intent = Intent(this, MainActivity::class.java)
            intent.putExtra("start_tab", io.github.tabssh.ui.adapters.MainTab.AUTH)
            intent.putExtra("start_sub_tab", io.github.tabssh.ui.adapters.AuthTab.KEYS)
            intent.flags = Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
            startActivity(intent)
        }
        items += PaletteDialog.Item(getString(R.string.nav_item_snippets), getString(R.string.terminal_cmdpalette_snippets_sub)) {
            startActivity(Intent(this, SnippetManagerActivity::class.java))
        }
        items += PaletteDialog.Item(getString(R.string.terminal_cmdpalette_port_forwarding), getString(R.string.terminal_cmdpalette_port_forwarding_sub)) {
            startActivity(Intent(this, PortForwardingActivity::class.java))
        }
        items += PaletteDialog.Item(getString(R.string.terminal_cmdpalette_find_scrollback), getString(R.string.terminal_cmdpalette_find_scrollback_sub)) {
            showSearchOverlay()
        }
        items += PaletteDialog.Item(getString(R.string.terminal_cmdpalette_close_tab), null) { closeCurrentTab() }
        items += PaletteDialog.Item(getString(R.string.terminal_cmdpalette_increase_font), getString(R.string.terminal_cmdpalette_increase_font_sub)) { adjustFontSize(+2) }
        items += PaletteDialog.Item(getString(R.string.terminal_cmdpalette_decrease_font), getString(R.string.terminal_cmdpalette_decrease_font_sub)) { adjustFontSize(-2) }
        items += PaletteDialog.Item(getString(R.string.terminal_cmdpalette_reset_font), getString(R.string.terminal_cmdpalette_reset_font_sub)) { resetFontSize() }
        items += PaletteDialog.Item(getString(R.string.terminal_cmdpalette_toggle_keyboard), null) { toggleKeyboard() }
        val barLabel = if (customKeyboardVisible) getString(R.string.terminal_cmdpalette_hide_key_bar) else getString(R.string.terminal_cmdpalette_show_key_bar)
        items += PaletteDialog.Item(barLabel, getString(R.string.terminal_cmdpalette_key_bar_sub)) {
            if (customKeyboardVisible) hideCustomKeyboardBar() else showCustomKeyboardBar()
        }
        items += PaletteDialog.Item(getString(R.string.terminal_cmdpalette_paste_clipboard), null) { pasteFromClipboard() }
        items += PaletteDialog.Item(getString(R.string.terminal_cmdpalette_copy_screen), getString(R.string.terminal_cmdpalette_copy_screen_sub)) { copyTerminalScreen() }
        items += PaletteDialog.Item(getString(R.string.terminal_cmdpalette_cluster_send), getString(R.string.terminal_cmdpalette_cluster_send_sub)) { showClusterBroadcastDialog() }
        PaletteDialog.show(this, getString(R.string.terminal_cmdpalette_title), items)
    }

    /**
     * Wave 2.6 — Quick switcher (Ctrl+Shift+J). Lists open tabs first, then recent
     * connections — pick one to switch / open.
     */
    private fun showQuickSwitcher() {
        val items = mutableListOf<PaletteDialog.Item>()
        // Open tabs. Displayed number is this SSH-only list's 1-based
        // position, but the switch itself is by tabId — switchToTabNumber()
        // indexes the unified list, which is not the same position once
        // VNC/console tabs exist.
        tabManager.getAllTabs().forEachIndexed { index, tab ->
            items += PaletteDialog.Item(
                "Tab ${index + 1}: ${tab.profile.getDisplayName()}",
                "Open · ${tab.connectionState.value}"
            ) { tabManager.switchToTabById(tab.tabId) }
        }
        // Recent connections (top 20 most-used)
        lifecycleScope.launch {
            try {
                val recent = withContext(Dispatchers.IO) {
                    val candidates = app.database.connectionDao().getFrequentlyUsedConnectionCandidates()
                    io.github.tabssh.utils.FrequencyScore.rank(candidates, 20)
                }
                runOnUiThread {
                    recent.forEach { profile ->
                        items += PaletteDialog.Item(
                            profile.getDisplayName(),
                            "Connect · ${profile.username}@${profile.host}:${profile.port}"
                        ) {
                            // forceNew=true: quick-switcher connections always open a new tab
                            // (the existing-tab section above handles switching to open tabs).
                            lifecycleScope.launch { connectToProfile(profile, forceNew = true) }
                        }
                    }
                    PaletteDialog.show(this@TabTerminalActivity, getString(R.string.terminal_quick_switcher_title), items)
                }
            } catch (e: Exception) {
                Logger.e("TabTerminalActivity", "Failed to load recent connections for switcher", e)
                runOnUiThread {
                    PaletteDialog.show(this@TabTerminalActivity, getString(R.string.terminal_quick_switcher_title), items)
                }
            }
        }
    }

    /**
     * Step the active terminal's font size. The volume keys pass [persist] = true so the new
     * size is saved as the Settings font size and every new terminal starts at it; the
     * Ctrl+= / Ctrl+- shortcuts stay session-only.
     */
    private fun adjustFontSize(delta: Int, persist: Boolean = false) {
        val view = getActiveTerminalView()
        view?.let {
            val currentSize = it.getFontSize()
            val newSize = (currentSize + delta).coerceIn(8, 32)
            it.setFontSize(newSize)

            // Session-only unless asked to persist: a persisted change becomes the
            // Settings baseline, which is also what resetFontSize() returns to.
            if (persist) app.preferencesManager.setFontSize(newSize.toFloat())
            Snackbar.make(findViewById<android.view.View>(android.R.id.content), getString(R.string.terminal_font_size_fmt, newSize), Snackbar.LENGTH_SHORT).show()

            Logger.d("TabTerminalActivity", "Font size adjusted: $currentSize → $newSize")
        }
    }

    private fun resetFontSize() {
        val view = getActiveTerminalView() ?: return
        // Reset to the user's configured baseline (Settings → Terminal →
        // Font Size), NOT a hardcoded default — 14 only applies when the
        // user never touched the slider.
        val baseline = app.preferencesManager.getFontSizeSp()
        view.setFontSize(baseline)
        Snackbar.make(findViewById<android.view.View>(android.R.id.content), getString(R.string.terminal_font_size_default_fmt, baseline), Snackbar.LENGTH_SHORT).show()
        Logger.d("TabTerminalActivity", "Font size reset to baseline: $baseline")
    }

    private fun setSystemKeyboardVisible(show: Boolean) {
        if (isFinishing || isDestroyed) return
        val inputView = getActiveInputView() ?: run {
            Logger.d("TabTerminalActivity", "setSystemKeyboardVisible($show): no active input view — no-op")
            return
        }
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        if (show) {
            inputView.requestFocus()
            imm.showSoftInputExplicitly(inputView)
        } else {
            imm.hideSoftInputFromWindow(inputView.windowToken, 0)
        }
        Logger.d("TabTerminalActivity", "System keyboard ${if (show) "shown" else "hidden"} from menu")
    }

    private fun toggleKeyboard() {
        // getActiveInputView() resolves TerminalView / VncView / SpiceView
        // depending on tab type and console display mode — VncView and
        // SpiceView both implement onCreateInputConnection so the IME
        // attaches to them exactly like it does to a TerminalView.
        val inputView = getActiveInputView() ?: run {
            // No resolvable input view (e.g. a Panes tab whose focused pane
            // hasn't finished binding yet) — log it instead of silently
            // no-oping, so a debug log actually shows why a tap on
            // "Toggle System Keyboard" appeared to do nothing.
            Logger.d("TabTerminalActivity", "toggleKeyboard: no active input view resolved — no-op")
            return
        }
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE)
            as InputMethodManager

        // Always grab focus first so the IME has a target.
        inputView.requestFocus()

        // toggleSoftInput(SHOW_IMPLICIT) silently no-ops on the first tap when
        // the framework hasn't seen us as the active input client yet (Issue
        // #39). Use WindowInsetsCompat to read actual IME visibility and
        // drive show/hide explicitly.
        val rootInsets = ViewCompat
            .getRootWindowInsets(inputView)
        val imeVisible = rootInsets?.isVisible(
            WindowInsetsCompat.Type.ime()
        ) == true

        if (imeVisible) {
            imm.hideSoftInputFromWindow(inputView.windowToken, 0)
            Logger.d("TabTerminalActivity", "IME hidden")
        } else {
            if (hasHardwareKeyboard()) {
                Logger.d("TabTerminalActivity", "IME show suppressed — hardware keyboard active")
                return
            }
            // SHOW_IMPLICIT is a no-op once the IME has been explicitly
            // Use the explicit show path because the platform may ignore an
            // implicit request after an earlier hide in this process.
            imm.showSoftInputExplicitly(inputView)
            Logger.d("TabTerminalActivity", "IME shown")
        }
    }

    /**
     * True when a physical keyboard is attached and currently exposed
     * (e.g. Bluetooth/USB keyboard connected, hardware keyboard slid out).
     * Used to auto-hide both the soft IME and the custom on-screen key bar
     * since neither is useful when the user is typing on real keys.
     */
    private fun hasHardwareKeyboard(): Boolean {
        val cfg = resources.configuration
        return cfg.keyboard != Configuration.KEYBOARD_NOKEYS &&
            cfg.hardKeyboardHidden == Configuration.HARDKEYBOARDHIDDEN_NO
    }

    /**
     * Reconcile the custom key bar's on-screen visibility with the current
     * hardware-keyboard state. When a HW keyboard is attached, hide the bar
     * regardless of the user's stored preference — the pref is preserved so
     * the bar reappears once the HW keyboard is unplugged.
     */
    private fun applyHardwareKeyboardPolicy() {
        val hw = hasHardwareKeyboard()
        val showWithHw = app.preferencesManager.getBoolean(PREF_KEY_BAR_SHOW_WITH_HW, false)
        // The auto-hide is a default, not a veto: an explicit show while a HW
        // keyboard is attached sticks. Without this a tablet that reports its
        // cover keyboard can never display the bar at all, which reads as the
        // custom keyboard being broken rather than hidden on purpose.
        val visible = customKeyboardVisible && (!hw || showWithHw)
        binding.multiRowKeyboard.visibility = if (visible) View.VISIBLE else View.GONE
        Logger.d(
            "TabTerminalActivity",
            "HW keyboard policy: hw=$hw pref=$customKeyboardVisible " +
                "showWithHw=$showWithHw visible=$visible"
        )
    }

    private fun openFileManager() {
        val activeTab = tabManager.getActiveTab()
        if (activeTab != null && activeTab.isConnected()) {
            // Open SFTP file manager
            val intent = Intent(this, SFTPActivity::class.java).apply {
                putExtra(SFTPActivity.EXTRA_CONNECTION_ID, activeTab.profile.id)
            }
            startActivity(intent)
        } else {
            showErrorSnackbar(message = getString(R.string.terminal_connect_to_server_first))
        }
    }

    /**
     * Text-operations popup attached to the 📋 keyboard key. Offers paste,
     * drag-select, and full-screen copy without cluttering the terminal bottom
     * sheet with text-only actions.
     */
    private fun showClipboardMenu() {
        // A graphical console tab (RFB/SPICE) has no text buffer to select
        // from or terminal screen to copy — those entries only make sense
        // against a TerminalView, so they're dropped from the menu entirely
        // rather than shown disabled. Paste still works everywhere: it goes
        // through the console text-input path on a graphical console tab.
        val consoleGraphical = activeGraphicalDisplayMode() != null
        val options = if (consoleGraphical) {
            arrayOf(getString(R.string.paste))
        } else {
            arrayOf(
                getString(R.string.paste),
                getString(R.string.terminal_clipboard_menu_select_text),
                getString(R.string.terminal_clipboard_menu_copy_screen)
            )
        }
        MaterialAlertDialogBuilder(this)
            .setItems(options) { _, which ->
                when (which) {
                    0 -> pasteFromClipboard()

                    1 -> {
                        getActiveTerminalView()?.armSelectionForNextDrag()
                        Snackbar.make(findViewById<android.view.View>(android.R.id.content), getString(R.string.terminal_drag_to_select_hint), Snackbar.LENGTH_LONG).show()
                    }

                    2 -> copyTerminalScreen()
                }
            }
            .show()
    }

    private fun pasteFromClipboard() {
        // Guard against the activity being torn down between the menu tap and
        // the system-service call. Accessing ClipboardManager / Toast on a
        // destroyed activity throws BadTokenException.
        if (isFinishing || isDestroyed) {
            Logger.w("TabTerminalActivity", "pasteFromClipboard: activity finishing/destroyed; ignoring")
            return
        }
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        // coerceToText() handles plain-text, HTML, and URI clipboard items; plain
        // .text only returns non-null for ClipData.newPlainText() clips, so it
        // silently drops everything else.
        val text = clipboard.primaryClip?.getItemAt(0)
            ?.coerceToText(this)?.toString()
        if (text.isNullOrEmpty()) {
            com.google.android.material.snackbar.Snackbar.make(findViewById(android.R.id.content), getString(R.string.terminal_clipboard_empty), com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
            return
        }
        if (activeGraphicalDisplayMode() != null) {
            when (val inputView = getActiveInputView()) {
                is VncView -> inputView.pasteText(text)

                is SpiceView -> inputView.pasteText(text)

                else -> {
                    Logger.w("TabTerminalActivity", "pasteFromClipboard: no active console view")
                    com.google.android.material.snackbar.Snackbar.make(findViewById(android.R.id.content), getString(R.string.terminal_no_active_session), com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
                }
            }
            return
        }
        val tv = getActiveTerminalView()
        if (tv == null) {
            Logger.w("TabTerminalActivity", "pasteFromClipboard: no active terminal view")
            com.google.android.material.snackbar.Snackbar.make(findViewById(android.R.id.content), getString(R.string.terminal_no_active_session), com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
            return
        }
        tv.pasteText(text)
    }

    private fun showConnectionSelector() {
        lifecycleScope.launch {
            // Same cache-first, background-refresh strategy as
            // PaneGroupEditDialog.show(): refreshAll() hits live cloud-provider
            // APIs, so only block on it when the registry is empty (first-ever
            // use); otherwise show whatever's cached and refresh underneath.
            var hosts = try {
                withContext(Dispatchers.IO) { ConnectableHostRegistry.pickerHosts(app.database) }
            } catch (e: Exception) {
                Logger.e("TabTerminalActivity", "Failed to load connectable hosts for picker", e)
                emptyList()
            }
            if (hosts.isEmpty()) {
                try {
                    withContext(Dispatchers.IO) { ConnectableHostRegistry.refreshAll(app.database, app) }
                    hosts = withContext(Dispatchers.IO) { ConnectableHostRegistry.pickerHosts(app.database) }
                } catch (e: Exception) {
                    Logger.e("TabTerminalActivity", "Failed to refresh connectable hosts for picker", e)
                }
            } else {
                lifecycleScope.launch(Dispatchers.IO) {
                    try {
                        ConnectableHostRegistry.refreshAll(app.database, app)
                    } catch (e: Exception) {
                        Logger.e("TabTerminalActivity", "Background connectable-host refresh failed", e)
                    }
                }
            }
            runOnUiThread {
                val labels = hosts.map { ConnectableHostLabels.pickerLabel(this@TabTerminalActivity, it) }
                    .toTypedArray()
                val items = arrayOf(getString(R.string.terminal_add_new_connection)) + labels

                MaterialAlertDialogBuilder(this@TabTerminalActivity)
                    .setTitle(R.string.terminal_open_new_tab_title)
                    .setItems(items) { _, which ->
                        if (which == 0) {
                            startActivity(Intent(this@TabTerminalActivity, ConnectionEditActivity::class.java))
                        } else {
                            val host = hosts[which - 1]
                            // forceNew=true: the user explicitly chose "Open new tab".
                            // Never reattach to an existing session from this path.
                            lifecycleScope.launch {
                                val profile = withContext(Dispatchers.IO) {
                                    ConnectableHostResolver.resolveProfile(app, host)
                                }
                                if (profile != null) {
                                    connectToProfile(profile, forceNew = true)
                                } else {
                                    showErrorSnackbar(message = getString(R.string.terminal_connection_not_found))
                                }
                            }
                        }
                    }
                    .setNegativeButton(R.string.cancel, null)
                    .show()
            }
        }
    }

    /**
     * Show snippets dialog for quick command access
     */
    private fun showSnippetsDialog() {
        lifecycleScope.launch {
            try {
                val snippets = withContext(Dispatchers.IO) { app.database.snippetDao().getSnippetsForPicker(30) }

                if (snippets.isEmpty()) {
                    // Show create snippet dialog if no snippets exist
                    com.google.android.material.snackbar.Snackbar.make(findViewById(android.R.id.content), getString(R.string.snippets_empty_picker), com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
                    showCreateSnippetDialog()
                    return@launch
                }

                // Build snippet list
                val snippetNames = snippets.map { snippet ->
                    if (snippet.hasVariables()) {
                        "${snippet.name} ${snippet.category}"
                    } else {
                        "${snippet.name} - ${snippet.category}"
                    }
                }.toTypedArray()

                runOnUiThread {
                    MaterialAlertDialogBuilder(this@TabTerminalActivity)
                        .setTitle(R.string.terminal_insert_snippet_title)
                        .setItems(snippetNames) { _, which ->
                            val snippet = snippets[which]
                            insertSnippet(snippet)
                        }
                        .setNeutralButton(R.string.activity_label_manage_snippets) { _, _ ->
                            showManageSnippetsMenu()
                        }
                        .setPositiveButton(R.string.terminal_all_snippets_title) { _, _ ->
                            showAllSnippetsDialog()
                        }
                        .setNegativeButton(R.string.cancel, null)
                        .show()
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e("TabTerminalActivity", "Failed to load snippets", e)
                showError(getString(R.string.snippet_mgr_error_load_failed), getString(R.string.status_error))
            }
        }
    }

    /**
     * Insert a snippet into the active terminal
     */
    private fun insertSnippet(snippet: Snippet) {
        lifecycleScope.launch {
            try {
                // Check if snippet has variables
                if (snippet.hasVariables()) {
                    // Show dialog to fill in variables
                    showVariablesDialog(snippet)
                } else {
                    // Insert directly
                    val terminal = getActiveTerminalView()
                    terminal?.sendText(snippet.command)

                    // Increment usage count
                    withContext(Dispatchers.IO) { app.database.snippetDao().incrementUsageCount(snippet.id) }

                    Logger.d("TabTerminalActivity", "Inserted snippet: ${snippet.name}")
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e("TabTerminalActivity", "Failed to insert snippet", e)
                showError(getString(R.string.terminal_error_failed_insert_snippet), getString(R.string.status_error))
            }
        }
    }

    /**
     * Wave 2.1 — Show dialog to fill snippet variables. Honours `{?name:default|hint}`
     * declared defaults and hints, and recalls the last value used for each
     * variable name (per snippet) from SharedPreferences so users don't retype
     * the same hostnames / paths over and over.
     */
    private fun showVariablesDialog(snippet: Snippet) {
        val specs = snippet.getVariableSpecs()
        if (specs.isEmpty()) {
            getActiveTerminalView()?.sendText(snippet.command)
            return
        }
        val recallPrefs = io.github.tabssh.storage.preferences.NamedPreferences.open(this, "snippet_var_recall")
        val inputs = mutableListOf<TextInputEditText>()

        val form = DialogFields.form(this)

        specs.forEach { spec ->
            // Pre-fill: last-used > declared default > blank.
            // For password-typed variables we never recall the prior
            // value — only the declared default is honoured (and even
            // that only because if the user wrote the default in
            // plaintext into the snippet, they've already opted in).
            val recall = if (spec.isPassword) {
                null
            } else {
                recallPrefs.getString("${snippet.id}/${spec.name}", null)
            }
            val initial = recall ?: spec.default
            // Floating label carries the variable name; the masking toggle on
            // secret fields replaces the old "(masked)" suffix in the label text.
            val helper = spec.hint ?: getString(R.string.snippet_variable_default_hint, spec.name)
            val input = if (spec.isPassword) {
                DialogFields.addSecret(
                    form,
                    hint = spec.name,
                    initial = initial,
                    helper = helper
                )
            } else {
                DialogFields.addText(
                    form,
                    hint = spec.name,
                    initial = initial,
                    helper = helper
                )
            }
            if (!initial.isNullOrEmpty()) {
                input.setSelection(input.text?.length ?: 0)
            }
            inputs.add(input)
        }

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.terminal_fill_variables_title)
            .setView(form.root)
            .setPositiveButton(R.string.terminal_insert) { _, _ ->
                val values = mutableMapOf<String, String>()
                val recallEdits = recallPrefs.edit()
                specs.forEachIndexed { i, spec ->
                    val v = inputs[i].text.toString()
                    values[spec.name] = v
                    // Never persist password-typed variable values.
                    if (v.isNotBlank() && !spec.isPassword) {
                        recallEdits.putString("${snippet.id}/${spec.name}", v)
                    }
                }
                recallEdits.apply()

                getActiveTerminalView()?.sendText(snippet.applyVariables(values))
                lifecycleScope.launch {
                    withContext(Dispatchers.IO) { app.database.snippetDao().incrementUsageCount(snippet.id) }
                }
                Logger.d("TabTerminalActivity", "Inserted snippet with variables: ${snippet.name}")
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /**
     * Show manage snippets menu
     */
    private fun showManageSnippetsMenu() {
        val options = arrayOf(
            getString(R.string.terminal_create_new_snippet),
            getString(R.string.terminal_view_all_snippets),
            getString(R.string.terminal_search_snippets_title)
        )

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.activity_label_manage_snippets)
            .setItems(options) { _, which ->
                when (which) {
                    0 -> showCreateSnippetDialog()
                    1 -> showAllSnippetsDialog()
                    2 -> showSearchSnippetsDialog()
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /**
     * Show dialog to create a new snippet
     */
    private fun showCreateSnippetDialog() {
        val dialogView = layoutInflater.inflate(R.layout.dialog_edit_snippet, null)
        val inputName = dialogView.findViewById<TextInputEditText>(R.id.edit_snippet_name)
        val inputCommand = dialogView.findViewById<TextInputEditText>(R.id.edit_snippet_command)
        val inputDescription = dialogView.findViewById<TextInputEditText>(R.id.edit_snippet_description)
        val inputCategory = dialogView.findViewById<AutoCompleteTextView>(R.id.edit_snippet_category)

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.snippet_mgr_dialog_title_create)
            .setView(dialogView)
            .setPositiveButton(R.string.container_create) { _, _ ->
                val name = inputName.text.toString().trim()
                val command = inputCommand.text.toString().trim()
                val category = inputCategory.text.toString().trim().ifBlank { getString(R.string.snippet_category_default) }

                if (name.isNotBlank() && command.isNotBlank()) {
                    lifecycleScope.launch {
                        val description = inputDescription.text.toString().trim()
                        val snippet = Snippet(name = name, command = command, description = description, category = category)
                        withContext(Dispatchers.IO) { app.database.snippetDao().insertSnippet(snippet) }
                        showToast(getString(R.string.snippet_created_fmt, name))
                        Logger.d("TabTerminalActivity", "Created snippet: $name")
                    }
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /**
     * Show all snippets dialog
     */
    private fun showAllSnippetsDialog() {
        lifecycleScope.launch {
            val allSnippets = withContext(Dispatchers.IO) { app.database.snippetDao().getSnippetsForPicker() }

            if (allSnippets.isEmpty()) {
                showToast(getString(R.string.terminal_no_snippets_yet))
                return@launch
            }

            val snippetNames = allSnippets.map { "${it.name} - ${it.category}" }.toTypedArray()

            runOnUiThread {
                MaterialAlertDialogBuilder(this@TabTerminalActivity)
                    .setTitle(R.string.terminal_all_snippets_title)
                    .setItems(snippetNames) { _, which ->
                        insertSnippet(allSnippets[which])
                    }
                    .setNegativeButton(R.string.close, null)
                    .show()
            }
        }
    }

    /**
     * Show search snippets dialog
     */
    private fun showSearchSnippetsDialog() {
        val form = DialogFields.form(this)
        val input = DialogFields.addText(
            form,
            hint = getString(R.string.search_snippets_hint)
        )

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.terminal_search_snippets_title)
            .setView(form.root)
            .setPositiveButton(R.string.terminal_search) { _, _ ->
                val query = input.text.toString().trim()
                if (query.isNotBlank()) {
                    searchAndShowSnippets(query)
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /**
     * Search and show matching snippets
     */
    private fun searchAndShowSnippets(query: String) {
        // searchSnippets returns a Room Flow that re-emits on every DB change.
        // Take the first emission (`.first()`) and bail — we want a single
        // snapshot for the dialog, not a live subscription that re-opens the
        // dialog every time the user touches another snippet table.
        lifecycleScope.launch {
            val results = try {
                app.database.snippetDao()
                    .searchSnippets(query)
                    .flowOn(Dispatchers.IO)
                    .firstOrNull() ?: emptyList()
            } catch (e: Exception) {
                Logger.e("TabTerminalActivity", "Snippet search failed", e)
                emptyList()
            }
            if (results.isEmpty()) {
                showToast(getString(R.string.terminal_no_matching_snippets))
                return@launch
            }
            if (isFinishing || isDestroyed) return@launch
            val snippetNames = results.map { "${it.name} - ${it.category}" }.toTypedArray()
            MaterialAlertDialogBuilder(this@TabTerminalActivity)
                .setTitle(R.string.terminal_search_results_title)
                .setItems(snippetNames) { _, which ->
                    insertSnippet(results[which])
                }
                .setNegativeButton(R.string.close, null)
                .show()
        }
    }

    /**
     * Close the active tab, whichever kind it is. This is the shared exit
     * point for every generic close action — the toolbar's close button,
     * the overflow menu's "Close tab", Ctrl+W, and the command palette.
     *
     * [TabManager.closeTab] only fires [TabManagerListener.onTabClosed] for
     * SSH tabs (the listener is SSH-typed), so calling it directly for a
     * Vnc/Console tab would remove the tab's data but leave the ViewPager2 /
     * TabLayout UI stale and skip the "close last tab → finish()" handling.
     * Route Vnc/Console tabs through [closeConsoleTab], which already does
     * that UI work for the console reconnect-dialog close path.
     */
    private fun closeCurrentTab() {
        // lifecycleScope cancels with the activity so teardown work is never orphaned.
        lifecycleScope.launch {
            val activeIndex = tabManager.getActiveTabIndex()
            if (activeIndex < 0) return@launch
            when (val entry = tabManager.getActiveTabSealed()) {
                is Tab.Ssh -> closeTabWithConfirmation(entry) { tabManager.closeTab(activeIndex) }
                is Tab.Vnc, is Tab.Console -> closeTabWithConfirmation(entry) { closeConsoleTab(entry.tabId) }
                is Tab.Panes -> showPanesCloseDialog(entry)
                null -> Unit
            }
        }
    }

    /**
     * Unify the tab-close confirmation across Ssh/Vnc/Console tabs
     * so closing a live session confirms the same way Panes already does
     * (see [showPanesCloseDialog]), gated on the existing "Confirm tab
     * close" preference (Settings > confirm_tab_close, default on). A tab
     * that isn't actually connected (DISCONNECTED/ERROR) has no live
     * session to lose, so it closes immediately regardless of the
     * preference.
     */
    private fun closeTabWithConfirmation(tab: Tab, onConfirmed: () -> Unit) {
        val isLive = tab.connectionState().isActive()
        if (!isLive || !app.preferencesManager.isConfirmTabClose()) {
            onConfirmed()
            return
        }
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.terminal_close_live_tab_confirm_title)
            .setMessage(R.string.terminal_close_live_tab_confirm_message)
            .setPositiveButton(R.string.terminal_close_tab) { _, _ -> onConfirmed() }
            .setNegativeButton(R.string.cancel, null)
            .show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            ?.setTextColor(MaterialColors.getColor(dialog.context, androidx.appcompat.R.attr.colorError, Color.RED))
    }

    /**
     * Panes plan Step 4 — Disconnect All (full cleanup + tab removal) vs
     * Keep Running in Background (park via TabManager.parkPanesTab; every
     * pane's SSHTab/SSHConnectionService session stays alive, the tab is
     * just removed from the strip). Mirrors [showConsoleReconnectDialog]'s
     * dialog template.
     */
    private fun showPanesCloseDialog(tab: Tab.Panes) {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.panes_close_dialog_title)
            .setMessage(R.string.panes_close_dialog_message)
            .setNegativeButton(R.string.terminal_menu_disconnect_all) { _, _ ->
                Logger.i("TabTerminalActivity", "User chose Disconnect All for panes tab ${tab.tabId}")
                // Stays a direct call: closeTab() now hands the blocking
                // JSch/stream teardown to TabManager's own IO scope, so
                // nothing here blocks Main, and the list mutation still
                // happens before this handler returns. Wrapping it in a
                // lifecycleScope coroutine would instead make it skippable
                // if the Activity finished before the coroutine started.
                tabManager.closeTabByIdSealed(tab.tabId)
            }
            .setPositiveButton(R.string.panes_keep_running_background) { _, _ ->
                Logger.i("TabTerminalActivity", "User chose Keep Running in Background for panes tab ${tab.tabId}")
                tabManager.parkPanesTab(tab.tabId)
            }
            .setNeutralButton(R.string.cancel, null)
            .show()
    }

    private fun disconnectAllTabs() {
        // Nothing to destroy with zero tabs.
        val tabCount = tabManager.getTabCount()
        if (tabCount == 0) {
            return
        }
        // Confirm with the live tab count before destroying every
        // open session; the destructive choice is the positive (right) button
        // and carries the error-color danger cue, "Cancel" sits on the left.
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.terminal_disconnect_all_confirm_title)
            .setMessage(getString(R.string.terminal_disconnect_all_confirm_message_fmt, tabCount))
            .setPositiveButton(R.string.terminal_menu_disconnect_all) { _, _ ->
                // Left on Main: closeAllTabs() only mutates the tab list and
                // fires listener callbacks (which post to Main themselves);
                // the blocking per-tab teardown it used to run inline now
                // goes to TabManager's own IO scope.
                lifecycleScope.launch {
                    tabManager.closeAllTabs()
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            ?.setTextColor(MaterialColors.getColor(dialog.context, androidx.appcompat.R.attr.colorError, Color.RED))
    }

    private fun showToast(message: String) {
        Snackbar.make(findViewById<android.view.View>(android.R.id.content), message, Snackbar.LENGTH_SHORT).show()
    }

    /**
     * Show a password prompt dialog and suspend until the user responds.
     * Returns the entered password, or null if the user cancelled.
     */
    private suspend fun promptForPassword(message: String): String? = suspendCancellableCoroutine { cont ->
        val form = DialogFields.form(this)
        // setMessage and setView both own the dialog's content area — using both
        // silently drops the message on most ROMs. Show the message as a TextView
        // inside the same form column so both the prompt and the field are visible.
        val promptLabel = TextView(this).apply {
            text = message
            setPadding(0, 0, 0, resources.getDimensionPixelSize(R.dimen.space_sm))
        }
        form.column.addView(promptLabel, 0)
        val editText = DialogFields.addSecret(
            form,
            hint = getString(R.string.password_hint)
        )
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.terminal_auth_required_title)
            .setView(form.root)
            .setPositiveButton(R.string.connect_button) { _, _ ->
                if (cont.isActive) cont.resume(editText.text.toString()) { _, _, _ -> }
            }
            .setNegativeButton(R.string.cancel) { _, _ ->
                if (cont.isActive) cont.resume(null) { _, _, _ -> }
            }
            .setCancelable(false)
            .create()
        cont.invokeOnCancellation { dialog.dismiss() }
        dialog.show()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        binding.multiRowKeyboard.notifyConfigurationChanged(newConfig)
        // A HW keyboard being connected/disconnected fires
        // onConfigurationChanged with a new `keyboard`/`hardKeyboardHidden`
        // — reconcile bar visibility so the user does not see a redundant
        // key bar while typing on real keys.
        applyHardwareKeyboardPolicy()
        // Also drop the soft IME if a HW keyboard just became active.
        if (hasHardwareKeyboard()) {
            val terminalView = getActiveTerminalView()
            if (terminalView != null) {
                val imm = getSystemService(Context.INPUT_METHOD_SERVICE)
                    as InputMethodManager
                imm.hideSoftInputFromWindow(terminalView.windowToken, 0)
            }
        }
    }

    override fun onResume() {
        super.onResume()

        // Re-apply theme so toggling accessibility_high_contrast (or any
        // theme change) in Settings takes effect when the user comes back
        // here, instead of requiring a full activity recreate.
        applyCurrentTheme()

        // Re-load keyboard layout — when the user opens
        // KeyboardCustomizationActivity from Settings and saves a new
        // layout, the terminal needs to pick it up on return. Without
        // this we'd keep showing the layout that was current when the
        // terminal activity was created.
        setupCustomKeyboard()

        // Re-apply terminal-screen prefs (Fullscreen Terminal, Show
        // Function Key Row, Line Spacing, Word Wrap). These are toggled
        // in Settings and need to take effect on return without a full
        // recreate. Was previously only in onCreate, so toggling
        // Fullscreen had no visible effect until app restart.
        applyTerminalUiPrefs()

        // Re-sync the PRE key with this connection's per-connection PRE-key
        // override — settable from the PRE long-press picker. If the user
        // disabled it while this activity was backgrounded, drop any stuck
        // [PRE] armed-latch — taps are now ignored while disabled, so a
        // stale [PRE] label could no longer be cleared by the user.
        val resumedTab = tabManager.getActiveTab()
        if (resumedTab != null && !resumedTab.isPrefixKeyEnabled && prefixArmed) {
            prefixArmed = false
            prefixArmedType = null
            getActiveTerminalView()?.let { tv ->
                tv.setPendingPrefix(null)
                tv.onPrefixConsumed = null
            }
        }
        updatePrefixKeyVisual(resumedTab?.activeMultiplexerType)

        // VNC-tab-swipe integration step 6e: reclaim any Tab.Vnc/Tab.Console
        // session parked in VncBackgroundSessionStore by onStop() below, then
        // stop VncKeepAliveService if nothing is left parked (mirrors
        // VMConsoleActivity.reattachVncHost()'s pattern).
        tabManager.reclaimBackgroundSessions()
        if (VncBackgroundSessionStore.isEmpty) {
            VncKeepAliveService.stopService(applicationContext)
        }

        // Restore active tab if needed
        val activeTab = tabManager.getActiveTab()
        if (activeTab != null) {
            if (!swipeEnabled) {
                // In classic mode, reconnect terminal view to active tab
                val terminal = activeTab.termuxBridge
                terminalView?.initialize(terminal.getRows(), terminal.getCols())
            }
            activeTab.activate()
            supportActionBar?.title = activeTab.getDisplayTitle()
        }
        // Re-focus the active tab's input view — resuming from background can
        // reclaim a parked VNC session (above) or simply return focus to the
        // window without it, either way leaving VncView/SpiceView unfocused
        // and hardware/IME key events silently dead-ending in Activity.onKeyDown()
        // until the user taps the console (same "console keyboard fix" pattern
        // as syncActiveTabUi()/onPageSelected()).
        viewPager?.post { getActiveInputView()?.requestFocus() }
    }

    override fun onPause() {
        super.onPause()

        // saveTabState() is a disk write — dispatch to IO, bound to the activity lifecycle.
        lifecycleScope.launch(Dispatchers.IO) {
            tabManager.saveTabState()
        }
    }

    override fun onStop() {
        super.onStop()

        // VNC-tab-swipe integration step 6e background-parking parity: pause
        // and park every live, connected Tab.Vnc/graphical Tab.Console
        // session into VncBackgroundSessionStore, then start
        // VncKeepAliveService so the OS doesn't reclaim the process while
        // backgrounded — the same protection SSH tabs already get
        // incidentally from SSHConnectionService.
        if (tabManager.parkBackgroundSessions()) {
            VncKeepAliveService.startService(applicationContext)
        }
    }

    override fun onDestroy() {
        super.onDestroy()

        recordingStoppedReceiver?.let {
            try {
                unregisterReceiver(it)
            } catch (swallowed: Exception) {
                io.github.tabssh.utils.logging.Logger.d("TabTerminalActivity", "Ignored ${swallowed.javaClass.simpleName}: ${swallowed.message}", swallowed)
            }
        }
        recordingStoppedReceiver = null

        // Cancel performance overlay updates
        performanceUpdateJob?.cancel()

        // Drop the listener BEFORE cleanup so we can't get a callback into
        // a half-destroyed activity, and so the anonymous-listener implicit
        // back-ref to `this` is broken (memory leak fix).
        tabManagerListener?.let { tabManager.removeListener(it) }
        tabManagerListener = null
        sessionWarningListener?.let { app.sshSessionManager.removeListener(it) }
        sessionWarningListener = null

        // Cancel the warnings collector so it doesn't outlive the Activity.
        warningsJob?.cancel()
        warningsJob = null

        // The ASK-mode multiplexer dialogs hold this window's token.
        dismissMultiplexerDialogs()

        // Clean up the split-pane tab if the user never tapped "Close split".
        // The split tab is Activity-scoped (not in the Application TabManager)
        // so it would leak an open SSH channel if we don't clean it up here.
        val stab = splitTab
        if (stab != null) {
            // Dispatch the blocking SSH/socket teardown to IO so onDestroy
            // (Main thread) does not block waiting for JSch session.disconnect()
            // and any inflight read loops. applicationScope outlives the
            // Activity so the cleanup completes even after onDestroy returns.
            val sshSessionManager = app.sshSessionManager
            val profileId = stab.profile.id
            app.applicationScope.launch(Dispatchers.IO) {
                try {
                    stab.cleanup()
                } catch (e: Exception) {
                    Logger.w("TabTerminalActivity", "Split tab cleanup in onDestroy: ${e.javaClass.simpleName}")
                }
                try {
                    sshSessionManager.closeConnection(profileId)
                } catch (swallowed: Exception) {
                    io.github.tabssh.utils.logging.Logger.d("TabTerminalActivity", "Ignored ${swallowed.javaClass.simpleName}: ${swallowed.message}", swallowed)
                }
            }
        }
        splitTab = null
        bottomTerminalView = null

        Logger.d("TabTerminalActivity", "Terminal activity destroyed")

        // Intentionally do NOT call tabManager.cleanup() here — the
        // TabManager is Application-scoped (see setupTabManager), so its
        // tabs + TermuxBridges + read loops survive this activity's
        // destruction. cleanup() would disconnect every tab across every
        // profile, defeating the back-button reattach guarantee.
        //
        // Intentionally do NOT close SSH sessions here either. The
        // foreground service owns connection lifecycle. Earlier code
        // closed every open profile's session in onDestroy so the FG
        // notification wouldn't show stale counts — but that meant
        // pressing the Android back button (or the system killing this
        // activity to reclaim memory) would tear down live connections.
        // Now each host has its own notification (see
        // SSHConnectionService), so staleness isn't an issue, and the
        // connections survive a back-out exactly as the user expects.
    }

    private fun setupCustomKeyboard() {
        // Restore the user's bar-visibility preference (default: visible).
        val barVisible = app.preferencesManager.getBoolean(PREF_KEY_BAR_VISIBLE, true)
        customKeyboardVisible = barVisible
        binding.multiRowKeyboard.visibility =
            if (barVisible) View.VISIBLE else View.GONE
        // If a hardware keyboard is already attached at startup, override the
        // stored pref visually — the pref is preserved so the bar reappears
        // when the HW keyboard is disconnected.
        applyHardwareKeyboardPolicy()

        // Wire listeners synchronously — these are cheap.
        binding.multiRowKeyboard.setOnKeyClickListener { key ->
            handleCustomKeyPress(key)
        }

        // Long-press escape hatch — PRE long-press opens the multiplexer
        // picker so the user can manually override an auto-detected (and
        // possibly wrong) type, even when detection already reported one.
        binding.multiRowKeyboard.setOnKeyLongClickListener { key ->
            if (key.id == "PREFIX") {
                // Long-press always works, even when the PRE key is disabled —
                // it is the only way to reach the Enable/Disable toggle inside
                // showMultiplexerPickerDialog() and re-enable the key.
                Logger.d("TabTerminalActivity", "PREFIX key long-press — opening multiplexer picker override")
                // A graphical tab has no SSHTab, so the SSH picker below would
                // early-return — long-press is how the user corrects the type
                // they remembered for this tab. No latch exists here to cancel.
                if (activeGraphicalDisplayMode() != null) {
                    showConsoleMultiplexerPickerDialog(null)
                    return@setOnKeyLongClickListener
                }
                // Cancel any armed latch first so a stale prefix doesn't
                // fire after the user picks a (possibly different) type —
                // mirrors the second-tap disarm path above.
                if (prefixArmed) {
                    val tab = resolveActiveSshTabForPrefixKey()
                    val type = tab?.activeMultiplexerType
                    prefixArmed = false
                    prefixArmedType = null
                    getActiveTerminalView()?.let { tv ->
                        tv.setPendingPrefix(null)
                        tv.onPrefixConsumed = null
                    }
                    updatePrefixKeyVisual(type)
                }
                showMultiplexerPickerDialog()
            }
        }

        binding.multiRowKeyboard.setOnToggleClickListener {
            toggleCustomKeyboard()
        }

        // Bridge bar modifier state into the terminal so IME letters honour
        // sticky CTL/ALT (Issue #37). Also wire the inverse — when the
        // terminal consumes a one-shot modifier, the bar UI must reset.
        binding.multiRowKeyboard.setOnModifierChangedListener { modifier ->
            val tv = getActiveTerminalView()
            if (tv != null) {
                tv.setPendingModifier(modifier)
                tv.onModifierConsumed = {
                    // When LOCKED, the bar keeps the modifier armed — the terminal
                    // just consumed its pending copy, so re-arm it for the next key.
                    // Otherwise clear the one-shot modifier and its bar visual.
                    if (binding.multiRowKeyboard.isModifierLocked()) {
                        tv.setPendingModifier(binding.multiRowKeyboard.getCurrentModifier())
                    } else {
                        binding.multiRowKeyboard.clearModifier()
                    }
                }
                return@setOnModifierChangedListener
            }
            // No TerminalView active — a graphical console tab (RFB/SPICE) is
            // showing. Latch the modifier here; sendConsoleKeyPress consumes
            // and clears it (and the bar visual) on the next non-modifier key.
            consolePendingModifier = modifier
            armConsoleViewModifier(modifier)
        }

        // Defer the expensive layout population (button creation) to after
        // onCreate returns so it does not block the main thread.
        binding.multiRowKeyboard.post {
            try {
                val rowCount = app.preferencesManager.getKeyboardRowCount()
                binding.multiRowKeyboard.setRowCount(rowCount)

                // Auto-migrate default layout when the built-in layout has been
                // updated and the user has not explicitly customised their layout.
                val storedVersion = app.preferencesManager.getKeyboardLayoutVersion()
                val isCustomized = app.preferencesManager.isKeyboardLayoutCustomized()
                if (storedVersion < MultiRowKeyboardView.CURRENT_DEFAULT_LAYOUT_VERSION && !isCustomized) {
                    Logger.i("TabTerminalActivity", "Default layout updated (v$storedVersion → v${MultiRowKeyboardView.CURRENT_DEFAULT_LAYOUT_VERSION}); clearing saved layout")
                    app.preferencesManager.setKeyboardLayoutJson(null)
                    app.preferencesManager.setKeyboardLayoutVersion(MultiRowKeyboardView.CURRENT_DEFAULT_LAYOUT_VERSION)
                }

                val layoutJson = app.preferencesManager.getKeyboardLayoutJson()
                Logger.d("TabTerminalActivity", "Custom keyboard layout JSON length=${layoutJson?.length ?: 0}, rowCount=$rowCount")
                if (layoutJson != null) {
                    try {
                        val savedLayout = KeyboardLayoutManager.parseLayoutJson(layoutJson)
                        binding.multiRowKeyboard.setLayout(savedLayout)
                        Logger.i("TabTerminalActivity", "Loaded custom keyboard layout: ${savedLayout.size} rows, ${savedLayout.sumOf { it.size }} keys")
                    } catch (e: Exception) {
                        Logger.e("TabTerminalActivity", "Failed to load keyboard layout, using defaults", e)
                        binding.multiRowKeyboard.resetToDefault()
                    }
                } else {
                    Logger.d("TabTerminalActivity", "No saved layout, using default keyboard")
                    binding.multiRowKeyboard.resetToDefault()
                }
                Logger.d("TabTerminalActivity", "Multi-row keyboard initialized with $rowCount rows")
            } catch (e: Exception) {
                Logger.w("TabTerminalActivity", "Keyboard layout load failed; using defaults: ${e.message}")
                binding.multiRowKeyboard.resetToDefault()
            }
            // Re-sync the PREFIX key visual after the keyboard is rebuilt.
            // resetToDefault() / setLayout() create fresh KeyButton instances with
            // the label "PRE"; the StateFlow won't re-emit (value unchanged since
            // the last collect), so we force an update here to restore the correct
            // label and colour state.
            val currentMuxType = tabManager.getActiveTab()?.activeMultiplexerType
            updatePrefixKeyVisual(currentMuxType)
        }
    }

    private fun handleCustomKeyPress(key: KeyboardKey) {
        Logger.d("TabTerminalActivity", "Custom key pressed: ${key.label} id=${key.id} sequence=${key.keySequence.map { it.code }}")

        // Flush any composing IME text before this key's escape sequence
        // writes to the terminal — otherwise a bar-key press can race ahead
        // of an in-flight composition and silently drop it.
        getActiveTerminalView()?.flushPendingComposing()

        // Graphical tabs (a standalone VNC tab, or a console tab in RFB/
        // SPICE mode) have no TerminalView — everything except the bar's
        // own activity-level actions (clipboard menu, terminal menu,
        // keyboard toggle, recording, multiplexer prefix — none of which
        // are terminal-text-input keys) must be sent to the graphical
        // session instead of falling through to the TerminalView path
        // below. Text-mode console tabs (activeGraphicalDisplayMode() ==
        // null) fall through unchanged, same as SSH/Telnet/Mosh/Panes tabs.
        val graphicalMode = activeGraphicalDisplayMode()
        if (graphicalMode != null && key.id !in CONSOLE_BAR_ACTION_KEY_IDS) {
            sendConsoleKeyPress(graphicalMode, key)
            return
        }

        val terminal = getActiveTerminalView()

        when (key.id) {
            "PASTE" -> {
                // Compat fallback for saved layouts that still contain the
                // legacy PASTE key — the default palette now uses CLIPBOARD.
                Logger.d("TabTerminalActivity", "Paste action (legacy key)")
                pasteFromClipboard()
            }

            "CLIPBOARD" -> {
                Logger.d("TabTerminalActivity", "Clipboard key — opening text operations menu")
                showClipboardMenu()
            }

            "MENU" -> {
                Logger.d("TabTerminalActivity", "Menu key — opening terminal bottom sheet")
                showTerminalMenu()
            }

            "TOGGLE" -> {
                Logger.d("TabTerminalActivity", "Toggle keyboard action")
                toggleCustomKeyboard()
            }

            "STOP_RECORDING" -> {
                Logger.d("TabTerminalActivity", "Stop recording key pressed")
                toggleRecording()
            }

            "PREFIX" -> {
                // Graphical tabs never reach the logic below: getActiveTab()
                // only resolves Tab.Ssh, so `tab` is null, every branch that
                // sends the prefix is guarded by getActiveTerminalView(), and
                // showMultiplexerPickerDialog() early-returns on the same
                // call — PRE was a silent no-op on RFB/SPICE while the key
                // visual still updated.
                val consoleMode = activeGraphicalDisplayMode()
                if (consoleMode != null) {
                    handleConsolePrefixKey(consoleMode)
                    return
                }
                val tab = resolveActiveSshTabForPrefixKey()
                val type = tab?.activeMultiplexerType
                if (prefixArmed) {
                    // Second tap on PRE while already armed — cancel the latch
                    // without sending anything, mirroring CTL/ALT toggle-off.
                    prefixArmed = false
                    prefixArmedType = null
                    getActiveTerminalView()?.let { tv ->
                        tv.setPendingPrefix(null)
                        tv.onPrefixConsumed = null
                    }
                    updatePrefixKeyVisual(type)
                    Logger.d("TabTerminalActivity", "PREFIX key: disarmed (second tap)")
                } else if (type == null) {
                    // No multiplexer detected yet — the 30 s periodic probe
                    // may not have caught a multiplexer the user launched
                    // after connect. Fire a one-shot fast probe (3 s cap)
                    // before falling back to the picker dialog. If the probe
                    // succeeds, activeMultiplexerTypeFlow updates and the
                    // key visual flips to the detected type automatically —
                    // the user re-taps PRE to arm the latch.
                    val activeTab = tab
                    if (activeTab != null) {
                        lifecycleScope.launch {
                            val detected = activeTab.probeMultiplexerNow(3000L)
                            if (detected == null) {
                                showMultiplexerPickerDialog()
                            } else {
                                Logger.i(
                                    "TabTerminalActivity",
                                    "PREFIX key: on-demand probe detected $detected"
                                )
                            }
                        }
                    } else {
                        showMultiplexerPickerDialog()
                    }
                } else if (tab.isPrefixKeyEnabled == false) {
                    // User disabled the PREFIX shortcut for this connection
                    // (long-press picker's "Disable PRE key" row) — tap is a
                    // no-op until re-enabled; long-press still works
                    // regardless.
                    Logger.d("TabTerminalActivity", "PREFIX key: tap ignored (disabled)")
                } else {
                    // PRE is a shortcut for physically pressing the multiplexer
                    // bind (e.g. Ctrl-B) — so tapping it must act exactly like
                    // that keypress: send the bytes to the terminal right now,
                    // not deferred until the user's next keystroke.
                    val prefixStr = resolvePrefixBinding(tab.profile, type)
                    val bytes = PrefixParser.parse(prefixStr)
                    if (bytes == null) {
                        Logger.w("TabTerminalActivity", "PREFIX key: failed to parse prefix '$prefixStr'")
                        return
                    }
                    prefixArmed = true
                    prefixArmedType = type
                    getActiveTerminalView()?.let { tv ->
                        tv.sendText(String(bytes, Charsets.ISO_8859_1))
                        // Arm only the visual-disarm latch — tmux/screen is now
                        // server-side waiting for the next keystroke regardless
                        // of anything the app does; this just clears the [PRE]
                        // button visual when that keystroke arrives.
                        tv.setPendingPrefix(bytes)
                        tv.onPrefixConsumed = {
                            prefixArmed = false
                            prefixArmedType = null
                            updatePrefixKeyVisual(resolveActiveSshTabForPrefixKey()?.activeMultiplexerType)
                        }
                    }
                    updatePrefixKeyVisual(type)
                    Logger.d("TabTerminalActivity", "PREFIX key: sent $type ($prefixStr)")
                }
            }

            else -> {
                // If the PREFIX latch is armed, the bytes were already sent to
                // the terminal at PRE-tap time — this only clears the armed
                // visual. TerminalView's consumePendingPrefix() fires
                // automatically from onKeyDown() and commitText(); we only
                // need to clear the Activity-side state here so the visual
                // deactivation happens correctly when the latch fires from a
                // custom-bar key (which bypasses those TerminalView paths).
                if (prefixArmed) {
                    val consumedType = prefixArmedType
                    prefixArmed = false
                    prefixArmedType = null
                    getActiveTerminalView()?.let { tv ->
                        // The prefix bytes were already sent at PRE-tap time —
                        // consumePendingPrefix() here only fires onPrefixConsumed
                        // to clear the visual, handling the custom-bar key path.
                        // For hardware/IME keys it was already called — this is
                        // then a no-op since the latch is already disarmed.
                        tv.consumePendingPrefix()
                        tv.onPrefixConsumed = null
                    }
                    updatePrefixKeyVisual(resolveActiveSshTabForPrefixKey()?.activeMultiplexerType)
                    if (consumedType != null) {
                        Logger.d(
                            "TabTerminalActivity",
                            "PREFIX latch: consumed for $consumedType before ${key.label}"
                        )
                    }
                }
                if (key.keySequence.isNotEmpty()) {
                    // When SFT is latched, produce the standard xterm Shift+key
                    // escape sequences for navigation and function keys. Single-char
                    // keys fall through to sendCharWithPendingModifier below which
                    // uppercases them. Shift+Arrow uses the CSI modifier-param form
                    // even in DECCKM mode — xterm does the same.
                    val shiftActive = terminal?.isPendingShift() == true
                    val seq: String = if (shiftActive) {
                        when (key.id) {
                            "UP" -> "\u001b[1;2A"
                            "DOWN" -> "\u001b[1;2B"
                            "RIGHT" -> "\u001b[1;2C"
                            "LEFT" -> "\u001b[1;2D"
                            "TAB" -> "\u001b[Z"
                            "HOME" -> "\u001b[1;2H"
                            "END" -> "\u001b[1;2F"
                            "PGUP" -> "\u001b[5;2~"
                            "PGDN" -> "\u001b[6;2~"
                            "F1" -> "\u001b[1;2P"
                            "F2" -> "\u001b[1;2Q"
                            "F3" -> "\u001b[1;2R"
                            "F4" -> "\u001b[1;2S"
                            "F5" -> "\u001b[15;2~"
                            "F6" -> "\u001b[17;2~"
                            "F7" -> "\u001b[18;2~"
                            "F8" -> "\u001b[19;2~"
                            "F9" -> "\u001b[20;2~"
                            "F10" -> "\u001b[21;2~"
                            "F11" -> "\u001b[23;2~"
                            "F12" -> "\u001b[24;2~"
                            else -> key.keySequence
                        }
                    } else if (terminal?.isApplicationCursorKeysMode() == true &&
                        (key.id == "HOME" || key.id == "END")
                    ) {
                        // HOME/END must respect DECCKM just like the arrows: the
                        // xterm-256color terminfo defines khome=\EOH / kend=\EOF
                        // (SS3), so vim/less only recognise the SS3 form when they
                        // have enabled application cursor keys (\033[?1h).
                        when (key.id) {
                            "HOME" -> "\u001bOH"
                            "END" -> "\u001bOF"
                            else -> key.keySequence
                        }
                    } else if (key.category == KeyboardKey.KeyCategory.ARROW &&
                        // ARROW keys must respect DECCKM: when application cursor key mode
                        // is active (\033[?1h), arrows use SS3 (\033OA) not CSI (\033[A).
                        terminal?.isApplicationCursorKeysMode() == true
                    ) {
                        when (key.id) {
                            "UP" -> "\u001bOA"
                            "DOWN" -> "\u001bOB"
                            "RIGHT" -> "\u001bOC"
                            "LEFT" -> "\u001bOD"
                            else -> key.keySequence
                        }
                    } else {
                        key.keySequence
                    }
                    // If the bar has CTL/ALT/SFT latched and the key is a single
                    // ASCII character (typical for symbol/letter keys), apply
                    // the modifier here so chords like CTL+/ also work from
                    // the bar even without the IME path.
                    val applied = if (seq.length == 1 &&
                        terminal != null &&
                        terminal.sendCharWithPendingModifier(seq[0])
                    ) {
                        true
                    } else {
                        false
                    }
                    if (!applied) {
                        terminal?.sendText(seq)
                    }
                } else {
                    Logger.w("TabTerminalActivity", "Key ${key.label} has empty sequence")
                }
            }
        }
    }

    private fun toggleCustomKeyboard() {
        // Toggle the system soft keyboard when user taps keyboard icon
        // This lets users show/hide the main keyboard while keeping custom bar visible
        toggleKeyboard()
    }

    private fun hideCustomKeyboardBar() {
        customKeyboardVisible = false
        binding.multiRowKeyboard.visibility = View.GONE
        app.preferencesManager.setBoolean(PREF_KEY_BAR_VISIBLE, false)
        // Hiding while a HW keyboard is attached retires any previous override:
        // the user is back to agreeing with the auto-hide default.
        if (hasHardwareKeyboard()) {
            app.preferencesManager.setBoolean(PREF_KEY_BAR_SHOW_WITH_HW, false)
        }
    }

    private fun showCustomKeyboardBar() {
        customKeyboardVisible = true
        binding.multiRowKeyboard.visibility = View.VISIBLE
        app.preferencesManager.setBoolean(PREF_KEY_BAR_VISIBLE, true)
        // Showing while a HW keyboard is attached is the explicit override that
        // applyHardwareKeyboardPolicy() honours on every later resume and config
        // change — otherwise the next policy pass would immediately re-hide it.
        if (hasHardwareKeyboard()) {
            app.preferencesManager.setBoolean(PREF_KEY_BAR_SHOW_WITH_HW, true)
        }
    }
}
