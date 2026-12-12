package io.github.tabssh.storage.preferences

import android.content.Context
import android.content.SharedPreferences
import androidx.preference.PreferenceManager as AndroidPreferenceManager
import io.github.tabssh.crypto.storage.SecurePasswordManager
import io.github.tabssh.utils.logging.Logger
import kotlinx.coroutines.runBlocking

/**
 * Centralized preference management for TabSSH
 * Provides type-safe access to SharedPreferences with default values
 */
class PreferenceManager(private val context: Context) {
    
    private val preferences: SharedPreferences by lazy {
        AndroidPreferenceManager.getDefaultSharedPreferences(context)
    }

    init {
        // Move every flat key to the {section}.{key} scheme before anything reads a value; the stamp makes it a no-op afterwards
        PreferenceKeyMigration.run(preferences)
        // Migrate old Integer preferences to String for ListPreference compatibility.
        // These keys are backed by ListPreference which always stores a String; any
        // slot that was previously written as an Int (via setInt / setAutoLockTimeout
        // / setClearClipboardTimeout) must be converted so that (a) getStringAsInt
        // can read them and (b) the ListPreference UI shows the correct selection.
        migrateIntToStringPreference(KEY_KEYBOARD_ROW_COUNT)
        migrateIntToStringPreference(KEY_AUTO_LOCK_TIMEOUT)
        migrateIntToStringPreference(KEY_CLEAR_CLIPBOARD_TIMEOUT)
    }

    private fun migrateIntToStringPreference(key: String) {
        try {
            // Inspect the stored type without probing getInt, which throws once the value is already
            // a String (the normal state) and logged a line per construction on every sync.
            val raw = preferences.all[key]
            if (raw is Int) {
                preferences.edit()
                    .remove(key)
                    .putString(key, raw.toString())
                    .apply()
                Logger.d("PreferenceManager", "Migrated $key from Int to String: $raw")
            }
        } catch (e: Exception) {
            Logger.e("PreferenceManager", "Failed to migrate $key", e)
        }
    }

    // Keystore-backed store for the few secrets PreferenceManager fronts
    // (see getPastebinApiKey) — persisted values are shared across instances
    private val securePasswordManager by lazy {
        SecurePasswordManager(context).also { it.initialize() }
    }

    companion object {
        /** The app-wide instance when the context belongs to the app, so hot paths do not rebuild the wrapper. */
        fun of(context: Context): PreferenceManager =
            (context.applicationContext as? io.github.tabssh.TabSSHApplication)?.preferencesManager
                ?: PreferenceManager(context.applicationContext ?: context)

        // Keystore alias + retired plaintext pref key for the Pastebin API key
        private const val ALIAS_PASTEBIN_API_KEY = "pastebin_api_key"
        const val KEY_PASTE_FALLBACK_URL = "paste.fallback_url"
        private const val LEGACY_KEY_PASTEBIN_API_KEY = "paste.pastebin_api_key"

        // General preferences
        private const val KEY_STARTUP_BEHAVIOR = "ui.startup"
        private const val KEY_AUTO_BACKUP = "backup.auto"
        private const val KEY_LANGUAGE = "ui.language"
        
        // Security preferences
        private const val KEY_PASSWORD_STORAGE_LEVEL = "security.password_storage"
        private const val KEY_REQUIRE_BIOMETRIC = "security.biometric"
        private const val KEY_AUTO_LOCK_ON_BACKGROUND = "security.autolock_background"
        private const val KEY_AUTO_LOCK_TIMEOUT = "security.autolock_timeout"
        private const val KEY_STRICT_HOST_KEY_CHECKING = "security.strict_host_key"
        private const val KEY_CLEAR_CLIPBOARD_TIMEOUT = "security.clipboard_clear"
        
        // Terminal preferences
        private const val KEY_THEME = "terminal.theme"
        private const val KEY_FONT_FAMILY = "terminal.font"
        private const val KEY_FONT_SIZE = "terminal.font_size"
        private const val KEY_LINE_SPACING = "terminal.line_spacing"
        private const val KEY_CURSOR_STYLE = "terminal.cursor_style"
        private const val KEY_CURSOR_BLINK = "terminal.cursor_blink"
        private const val KEY_SCROLLBACK_LINES = "terminal.scrollback"

        // Usable transcript-row range for the Termux emulator; the settings
        // screen enforces the same 250 floor and treats -1 as unlimited.
        private const val MIN_TRANSCRIPT_ROWS = 250
        private const val MAX_TRANSCRIPT_ROWS = 50000

        private const val KEY_REVERSE_SCROLL = "terminal.reverse_scroll"
        private const val KEY_WHEEL_LINES_PER_NOTCH = "terminal.wheel_lines_per_notch"
        private const val KEY_WORD_WRAP = "terminal.word_wrap"
        private const val KEY_COPY_ON_SELECT = "terminal.copy_on_select"
        private const val KEY_BELL_NOTIFICATION = "terminal.bell"
        private const val KEY_BELL_VIBRATE = "terminal.bell_vibrate"
        private const val KEY_BELL_VISUAL = "terminal.bell_visual"

        // Keyboard preferences
        private const val KEY_KEYBOARD_ROW_COUNT = "kbd.row_count"
        private const val KEY_KEYBOARD_LAYOUT = "kbd.layout"
        const val KEY_LAYOUT_VERSION = "kbd.layout_version"
        const val KEY_LAYOUT_CUSTOMIZED = "kbd.layout_customized"

        // UI preferences
        private const val KEY_MAX_TABS = "ui.max_tabs"
        private const val KEY_CONFIRM_TAB_CLOSE = "ui.confirm_tab_close"
        private const val KEY_FULLSCREEN_MODE = "ui.fullscreen_mode"
        private const val KEY_KEEP_SCREEN_ON = "ui.keep_screen_on"
        // Key MUST match preferences_general.xml's `<ListPreference android:key="ui.theme"/>`
        // — they share `getDefaultSharedPreferences`, so different keys means
        // SettingsActivity's writes and getAppTheme()'s reads land in
        // different slots and the saved theme is never applied on startup
        // (the visible "only has dark mode" symptom).
        private const val KEY_APP_THEME = "ui.theme"
        private const val KEY_DYNAMIC_COLORS = "ui.dynamic_colors"

        // Notification preferences
        private const val KEY_NOTIFICATIONS_ENABLED = "notif.enabled"
        private const val KEY_SHOW_CONNECTION_NOTIFICATIONS = "notif.connection"
        private const val KEY_SHOW_ERROR_NOTIFICATIONS = "notif.error"
        private const val KEY_SHOW_FILE_TRANSFER_NOTIFICATIONS = "notif.file_transfer"
        private const val KEY_NOTIFICATION_VIBRATE = "notif.vibrate"

        // Connection preferences
        // These keys MUST match the `android:key` values in
        // preferences_connection.xml — same SharedPreferences file (default),
        // mismatched names mean every "Connection settings" preference the
        // user toggles silently goes nowhere. Same root cause as the
        // app_theme bug fixed in this commit.
        private const val KEY_DEFAULT_USERNAME = "ssh.default_username"
        private const val KEY_DEFAULT_PORT = "ssh.default_port"
        private const val KEY_CONNECT_TIMEOUT = "ssh.connect_timeout"
        private const val KEY_AUTO_RECONNECT = "ssh.auto_reconnect"
        private const val KEY_COMPRESSION = "ssh.compression"
        private const val KEY_SERVER_ALIVE_INTERVAL = "ssh.server_alive_interval"
        private const val KEY_X11_FORWARDING_DEFAULT = "ssh.x11_forwarding"
        private const val KEY_AGENT_FORWARDING_DEFAULT = "ssh.agent_forwarding"
        private const val KEY_FILE_OPEN_SIZE_LIMIT_MB = "sftp.open_size_limit_mb"
        private const val KEY_SFTP_LOCAL_SAF_TREE_URI = "sftp.local_tree_uri"


        // Accessibility preferences
        private const val KEY_HIGH_CONTRAST = "a11y.high_contrast"
        private const val KEY_LARGE_TOUCH_TARGETS = "a11y.large_touch_targets"
        private const val KEY_SCREEN_READER_ENABLED = "a11y.screen_reader"

        // Multiplexer prefix preferences (per-type)
        private const val KEY_MULTIPLEXER_PREFIX_TMUX = "mux.prefix_tmux"
        private const val KEY_MULTIPLEXER_PREFIX_SCREEN = "mux.prefix_screen"
        private const val KEY_MULTIPLEXER_PREFIX_ZELLIJ = "mux.prefix_zellij"
        private const val KEY_MULTIPLEXER_PREFIX_HERDR = "mux.prefix_herdr"

        // Audit log preferences — keys MUST match preferences_audit.xml.
        // audit_log_max_size_mb / audit_log_max_age_days are EditTextPreference
        // (String-backed in SharedPreferences) so they route through
        // getStringAsInt(), same pattern as getMaxTabs()/getDefaultPort().
        private const val KEY_AUDIT_LOG_ENABLED = "audit.enabled"
        private const val KEY_AUDIT_LOG_MAX_SIZE_MB = "audit.max_size_mb"
        private const val KEY_AUDIT_LOG_MAX_AGE_DAYS = "audit.max_age_days"
        private const val KEY_AUDIT_LOG_COMMANDS = "audit.commands"
        private const val KEY_AUDIT_LOG_OUTPUT = "audit.output"

        // Sync Log retention — same String-backed EditTextPreference pattern as
        // the audit log's max-age setting above.
        private const val KEY_SYNC_LOG_MAX_AGE_DAYS = "sync.log_max_age_days"

        // Monitoring preferences — keys MUST match preferences_monitoring.xml.
        private const val KEY_MONITORING_ENABLED = "mon.enabled"
        private const val KEY_MONITORING_NOTIFY_DOWN = "mon.notify_down"
        private const val KEY_MONITORING_NOTIFY_RECOVERY = "mon.notify_recovery"
        private const val KEY_MONITORING_ALERT_COOLDOWN_MINUTES = "mon.alert_cooldown_minutes"
        private const val KEY_MONITORING_DEFAULT_CPU_THRESHOLD = "mon.default_cpu_threshold"
        private const val KEY_MONITORING_DEFAULT_MEMORY_THRESHOLD = "mon.default_memory_threshold"
        private const val KEY_MONITORING_DEFAULT_DISK_THRESHOLD = "mon.default_disk_threshold"
        private const val KEY_MONITORING_RUN_IN_BATTERY_SAVER = "mon.run_in_battery_saver"

        // Container update-check preferences — keys MUST match preferences_monitoring.xml.
        private const val KEY_CONTAINER_UPDATE_CHECK_ENABLED = "container.update_check_enabled"
        private const val KEY_CONTAINER_UPDATE_INTERVAL_HOURS = "container.update_interval_hours"
        private const val KEY_CONTAINER_UPDATE_AUTO_APPLY = "container.update_auto_apply"
        private const val KEY_RENEWAL_REMINDERS_ENABLED = "renewal.reminders"

        // Tasker preferences — keys MUST match preferences_tasker.xml.
        // tasker_command_timeout is EditTextPreference (String-backed), routed
        // through getStringAsInt(). tasker_allowed_connections is a
        // MultiSelectListPreference (String set), routed through getStringSet().
        private const val KEY_TASKER_ENABLED = "tasker.enabled"
        private const val KEY_TASKER_REQUIRE_UNLOCK = "tasker.require_unlock"
        private const val KEY_TASKER_ALLOWED_CONNECTIONS = "tasker.allowed_connections"
        private const val KEY_TASKER_INCLUDE_OUTPUT = "tasker.include_output"
        private const val KEY_TASKER_LOG_EVENTS = "tasker.log_events"
        private const val KEY_TASKER_COMMAND_TIMEOUT = "tasker.command_timeout"

        // Logging preferences — keys MUST match preferences_logging.xml.
        private const val KEY_DEBUG_LOGGING_ENABLED = "log.debug"
        private const val KEY_DEBUG_LOG_LEVEL = "log.debug_level"
        private const val KEY_LOG_KEYSTROKE_BYTES = "log.keystroke_bytes"
        private const val KEY_HOST_LOGGING_ENABLED = "log.host"
        private const val KEY_HOST_LOG_MAX_SIZE_MB = "log.host_max_size_mb"

        // Defaults
        // tmux default — C-Space (dfmgr tmux.conf: `set -g prefix C-Space`)
        const val DEFAULT_PREFIX_TMUX = "C-Space"
        // screen default — C-x (dfmgr screen defaultrc: `escape ^Xx`)
        const val DEFAULT_PREFIX_SCREEN = "C-x"
        // zellij default — C-Space (dfmgr zellij config.kdl binds Ctrl+Space to enter tmux-mode)
        const val DEFAULT_PREFIX_ZELLIJ = "C-Space"
        const val DEFAULT_PREFIX_HERDR = "C-b"
        const val DEFAULT_STARTUP_BEHAVIOR = "connections"
        const val DEFAULT_PASSWORD_STORAGE_LEVEL = "encrypted"
        const val DEFAULT_THEME = "dracula"
        const val DEFAULT_FONT_FAMILY = "hack_nerd"
        const val DEFAULT_FONT_SIZE = 14f
        const val DEFAULT_APP_THEME = "dark"
    }
    
    fun initialize() {
        Logger.d("PreferenceManager", "Initialized with ${preferences.all.size} preferences")
    }
    
    // General preferences
    fun getStartupBehavior(): String = getString(KEY_STARTUP_BEHAVIOR, DEFAULT_STARTUP_BEHAVIOR)
    fun setStartupBehavior(value: String) = setString(KEY_STARTUP_BEHAVIOR, value)
    
    fun isAutoBackupEnabled(): Boolean = getBoolean(KEY_AUTO_BACKUP, true)
    fun setAutoBackupEnabled(enabled: Boolean) = setBoolean(KEY_AUTO_BACKUP, enabled)
    
    fun getLanguage(): String = getString(KEY_LANGUAGE, "en")
    fun setLanguage(language: String) = setString(KEY_LANGUAGE, language)
    
    // Security preferences
    fun getPasswordStorageLevel(): String = getString(KEY_PASSWORD_STORAGE_LEVEL, DEFAULT_PASSWORD_STORAGE_LEVEL)
    fun setPasswordStorageLevel(level: String) = setString(KEY_PASSWORD_STORAGE_LEVEL, level)
    
    fun isRequireBiometricForSensitive(): Boolean = getBoolean(KEY_REQUIRE_BIOMETRIC, true)
    fun setRequireBiometricForSensitive(require: Boolean) = setBoolean(KEY_REQUIRE_BIOMETRIC, require)
    
    fun isAutoLockOnBackground(): Boolean = getBoolean(KEY_AUTO_LOCK_ON_BACKGROUND, false)
    fun setAutoLockOnBackground(enabled: Boolean) = setBoolean(KEY_AUTO_LOCK_ON_BACKGROUND, enabled)

    // KEY_AUTO_LOCK_TIMEOUT is a ListPreference — it always stores a String.
    // getInt() throws ClassCastException when it finds a String in SharedPreferences.
    fun getAutoLockTimeout(): Int = getStringAsInt(KEY_AUTO_LOCK_TIMEOUT, 300)
    fun setAutoLockTimeout(timeout: Int) = setString(KEY_AUTO_LOCK_TIMEOUT, timeout.toString())

    fun isStrictHostKeyChecking(): Boolean = getBoolean(KEY_STRICT_HOST_KEY_CHECKING, true)
    fun setStrictHostKeyChecking(enabled: Boolean) = setBoolean(KEY_STRICT_HOST_KEY_CHECKING, enabled)
    
    /** Screenshot level: see [io.github.tabssh.ui.utils.ScreenshotPolicy]. */
    fun getScreenshotMode(): String = io.github.tabssh.ui.utils.ScreenshotPolicy.modeFrom(preferences)

    fun setScreenshotMode(mode: String) = setString(io.github.tabssh.ui.utils.ScreenshotPolicy.KEY_MODE, mode)

    /** Old boolean form, kept for backup and sync files written before the three levels. */
    fun isPreventScreenshots(): Boolean = getScreenshotMode() == io.github.tabssh.ui.utils.ScreenshotPolicy.MODE_DISABLED

    fun setPreventScreenshots(prevent: Boolean) = setScreenshotMode(
        if (prevent) io.github.tabssh.ui.utils.ScreenshotPolicy.MODE_DISABLED else io.github.tabssh.ui.utils.ScreenshotPolicy.MODE_LIMITED
    )
    
    // KEY_CLEAR_CLIPBOARD_TIMEOUT is a ListPreference — it always stores a String.
    // getInt() throws ClassCastException when it finds a String in SharedPreferences.
    fun getClearClipboardTimeout(): Int = getStringAsInt(KEY_CLEAR_CLIPBOARD_TIMEOUT, 0)
    fun setClearClipboardTimeout(seconds: Int) = setString(KEY_CLEAR_CLIPBOARD_TIMEOUT, seconds.toString())
    
    // Terminal preferences
    fun getTheme(): String = getString(KEY_THEME, DEFAULT_THEME)
    fun setTheme(theme: String) = setString(KEY_THEME, theme)
    
    fun getFontFamily(): String = getString(KEY_FONT_FAMILY, DEFAULT_FONT_FAMILY)
    fun setFontFamily(fontFamily: String) = setString(KEY_FONT_FAMILY, fontFamily)
    
    // SeekBarPreference stores as Int — getFloat() against an Int slot
    // would crash. Read whatever's there and coerce to Float.
    fun getFontSize(): Float {
        return when (val raw = preferences.all[KEY_FONT_SIZE]) {
            is Int -> raw.toFloat()
            is Float -> raw
            is String -> raw.toFloatOrNull() ?: DEFAULT_FONT_SIZE
            else -> DEFAULT_FONT_SIZE
        }
    }
    fun setFontSize(size: Float) = preferences.edit().putInt(KEY_FONT_SIZE, size.toInt()).apply()
    
    // The terminal_line_spacing slot is owned by a SeekBarPreference, which
    // persists an Int percent (100–200). getFloat() against that slot threw
    // ClassCastException (broke backup export); a Float multiplier written by
    // an older setLineSpacing would conversely crash the settings screen.
    // Read whatever type is there and normalize to a multiplier (values > 10
    // are percents); always write back as an Int percent.
    fun getLineSpacing(): Float {
        val multiplier = when (val raw = preferences.all[KEY_LINE_SPACING]) {
            is Int -> raw / 100f
            is Float -> if (raw > 10f) raw / 100f else raw
            is String -> raw.toFloatOrNull()?.let { if (it > 10f) it / 100f else it } ?: 1.2f
            else -> 1.2f
        }
        return multiplier.coerceIn(1.0f, 2.0f)
    }
    fun setLineSpacing(spacing: Float) = preferences.edit()
        .putInt(KEY_LINE_SPACING, (spacing.coerceIn(1.0f, 2.0f) * 100).toInt())
        .apply()
    
    // Default to I-beam
    fun getCursorStyle(): String = getString(KEY_CURSOR_STYLE, "bar")
    fun setCursorStyle(style: String) = setString(KEY_CURSOR_STYLE, style)

    /**
     * Get cursor style as Termux TerminalEmulator constant
     * 0 = BLOCK, 1 = UNDERLINE, 2 = BAR (I-beam)
     */
    fun getCursorStyleInt(): Int = when (getCursorStyle()) {
        // TERMINAL_CURSOR_STYLE_BLOCK
        "block" -> 0
        // TERMINAL_CURSOR_STYLE_UNDERLINE
        "underline" -> 1
        // TERMINAL_CURSOR_STYLE_BAR (I-beam)
        "bar" -> 2
        // Default to I-beam
        else -> 2
    }
    
    fun isCursorBlinkEnabled(): Boolean = getBoolean(KEY_CURSOR_BLINK, true)
    fun setCursorBlinkEnabled(enabled: Boolean) = setBoolean(KEY_CURSOR_BLINK, enabled)
    
    fun getScrollbackLines(): Int = getStringAsInt(KEY_SCROLLBACK_LINES, -1)
    fun setScrollbackLines(lines: Int) = setString(KEY_SCROLLBACK_LINES, lines.toString())

    /**
     * The scrollback preference expressed as Termux transcript rows, which is
     * what every terminal tab is actually built with. The stored value uses
     * -1 for "unlimited"; the Termux emulator allocates a fixed transcript, so
     * unlimited maps to the 50 000-row ceiling (rows are allocated lazily) and
     * any explicit value is clamped into the same usable range.
     */
    fun getTranscriptRows(): Int {
        val stored = getScrollbackLines()
        return if (stored <= 0) MAX_TRANSCRIPT_ROWS else stored.coerceIn(MIN_TRANSCRIPT_ROWS, MAX_TRANSCRIPT_ROWS)
    }

    /**
     * Scroll direction for the terminal scrollback gesture.
     *
     * false (default) = standard: swipe UP → see older content. Matches
     *   JuiceSSH, Termux, ConnectBot, and Android web scrolling convention.
     * true = reversed: swipe DOWN → see older content.
     *   TabSSH's original behaviour before this preference was added.
     */
    fun isReverseScrollDirection(): Boolean = getBoolean(KEY_REVERSE_SCROLL, false)
    fun setReverseScrollDirection(reversed: Boolean) = setBoolean(KEY_REVERSE_SCROLL, reversed)

    /**
     * Lines scrolled per notch on the left-edge wheel zone (the mouse-wheel-
     * notch equivalent — separate from the right-edge scrollbar and from the
     * touchpad-style content drag, both of which stay 1:1/proportional).
     * A quick flick in the zone fires exactly one notch; a sustained drag
     * fires one notch per cellHeight of travel. Stored as a String slot (same
     * reasoning as KEY_SCROLLBACK_LINES/KEY_MAX_TABS: a numeric-input
     * preference UI writes a String even with inputType="number").
     */
    fun getWheelLinesPerNotch(): Int = getStringAsInt(KEY_WHEEL_LINES_PER_NOTCH, 3).coerceIn(1, 10)
    fun setWheelLinesPerNotch(lines: Int) = setString(KEY_WHEEL_LINES_PER_NOTCH, lines.toString())

    fun isWordWrap(): Boolean = getBoolean(KEY_WORD_WRAP, true)
    fun setWordWrap(enabled: Boolean) = setBoolean(KEY_WORD_WRAP, enabled)

    fun isCopyOnSelect(): Boolean = getBoolean(KEY_COPY_ON_SELECT, true)
    fun setCopyOnSelect(enabled: Boolean) = setBoolean(KEY_COPY_ON_SELECT, enabled)

    fun isBellNotificationEnabled(): Boolean = getBoolean(KEY_BELL_NOTIFICATION, true)
    fun setBellNotificationEnabled(enabled: Boolean) = setBoolean(KEY_BELL_NOTIFICATION, enabled)

    fun isBellVibrate(): Boolean = getBoolean(KEY_BELL_VIBRATE, true)
    fun setBellVibrate(enabled: Boolean) = setBoolean(KEY_BELL_VIBRATE, enabled)

    fun isBellVisual(): Boolean = getBoolean(KEY_BELL_VISUAL, true)
    fun setBellVisual(enabled: Boolean) = setBoolean(KEY_BELL_VISUAL, enabled)

    // Keyboard preferences
    fun getKeyboardRowCount(): Int {
        // ListPreference stores a String; older builds stored an Int. getStringAsInt reads either.
        return getStringAsInt(KEY_KEYBOARD_ROW_COUNT, 3).coerceIn(1, 5)
    }
    fun setKeyboardRowCount(count: Int) {
        // ListPreference stores as String, so we must use String to avoid ClassCastException
        setString(KEY_KEYBOARD_ROW_COUNT, count.coerceIn(1, 5).toString())
    }

    fun getKeyboardLayoutVersion(): Int = getInt(KEY_LAYOUT_VERSION, 0)
    fun setKeyboardLayoutVersion(version: Int) = setInt(KEY_LAYOUT_VERSION, version)

    fun isKeyboardLayoutCustomized(): Boolean = getBoolean(KEY_LAYOUT_CUSTOMIZED, false)
    fun setKeyboardLayoutCustomized(customized: Boolean) = setBoolean(KEY_LAYOUT_CUSTOMIZED, customized)

    fun getKeyboardLayoutJson(): String? {
        val json = getString(KEY_KEYBOARD_LAYOUT, "")
        return if (json.isEmpty()) null else json
    }
    fun setKeyboardLayoutJson(json: String?) {
        if (json != null) {
            setString(KEY_KEYBOARD_LAYOUT, json)
        } else {
            preferences.edit().remove(KEY_KEYBOARD_LAYOUT).apply()
        }
    }

    /**
     * Get keyboard layout as list of lists of KeyboardKey
     * Parses JSON array of key IDs: [["ESC","TAB"],["UP","DOWN"]]
     */
    fun getKeyboardLayout(): List<List<io.github.tabssh.ui.keyboard.KeyboardKey>> {
        val json = getKeyboardLayoutJson() ?: return emptyList()
        return try {
            io.github.tabssh.ui.keyboard.KeyboardLayoutManager.parseLayoutJson(json)
        } catch (e: Exception) {
            Logger.e("PreferenceManager", "Failed to parse keyboard layout", e)
            emptyList()
        }
    }

    /**
     * Set keyboard layout from list of lists of KeyboardKey
     * Saves as JSON array of key IDs: [["ESC","TAB"],["UP","DOWN"]]
     */
    fun setKeyboardLayout(layout: List<List<io.github.tabssh.ui.keyboard.KeyboardKey>>) {
        try {
            // Use KeyboardLayoutManager format (key IDs only) for compatibility
            val json = io.github.tabssh.ui.keyboard.KeyboardLayoutManager.layoutToJson(layout)
            setKeyboardLayoutJson(json)
            Logger.d("PreferenceManager", "Saved keyboard layout: ${layout.size} rows")
        } catch (e: Exception) {
            Logger.e("PreferenceManager", "Failed to save keyboard layout", e)
        }
    }

    // Notification preferences
    fun areNotificationsEnabled(): Boolean = getBoolean(KEY_NOTIFICATIONS_ENABLED, true)
    fun setNotificationsEnabled(enabled: Boolean) = setBoolean(KEY_NOTIFICATIONS_ENABLED, enabled)

    fun showConnectionNotifications(): Boolean =
        areNotificationsEnabled() && getBoolean(KEY_SHOW_CONNECTION_NOTIFICATIONS, true)

    fun showErrorNotifications(): Boolean =
        areNotificationsEnabled() && getBoolean(KEY_SHOW_ERROR_NOTIFICATIONS, true)

    fun showFileTransferNotifications(): Boolean =
        areNotificationsEnabled() && getBoolean(KEY_SHOW_FILE_TRANSFER_NOTIFICATIONS, true)

    fun isNotificationVibrateEnabled(): Boolean =
        areNotificationsEnabled() && getBoolean(KEY_NOTIFICATION_VIBRATE, true)

    // UI preferences.
    // max_tabs is exposed in Settings as an EditTextPreference with
    // inputType="number", which stores the value as a String (the
    // androidx Preference layer doesn't auto-convert). Reading via
    // getInt() against a String slot blows up with ClassCastException
    // — surfaced by SyncDataCollector's first call after upgrade.
    // Route through getStringAsInt(), same shape as getDefaultPort /
    // getConnectTimeout.
    fun getMaxTabs(): Int = getStringAsInt(KEY_MAX_TABS, 20)
    fun setMaxTabs(maxTabs: Int) = setString(KEY_MAX_TABS, maxTabs.toString())
    
    fun isConfirmTabClose(): Boolean = getBoolean(KEY_CONFIRM_TAB_CLOSE, true)
    fun setConfirmTabClose(confirm: Boolean) = setBoolean(KEY_CONFIRM_TAB_CLOSE, confirm)
    
    fun isFullscreenMode(): Boolean = getBoolean(KEY_FULLSCREEN_MODE, false)
    fun setFullscreenMode(fullscreen: Boolean) = setBoolean(KEY_FULLSCREEN_MODE, fullscreen)
    
    fun isKeepScreenOn(): Boolean = getBoolean(KEY_KEEP_SCREEN_ON, false)
    fun setKeepScreenOn(keepOn: Boolean) = setBoolean(KEY_KEEP_SCREEN_ON, keepOn)
    
    fun getAppTheme(): String = getString(KEY_APP_THEME, DEFAULT_APP_THEME)
    fun setAppTheme(theme: String) = setString(KEY_APP_THEME, theme)
    
    fun isDynamicColors(): Boolean = getBoolean(KEY_DYNAMIC_COLORS, true)
    fun setDynamicColors(enabled: Boolean) = setBoolean(KEY_DYNAMIC_COLORS, enabled)
    
    // Connection preferences. EditTextPreference stores values as String
    // even when `inputType="number"` — getInt() against a String slot will
    // throw ClassCastException — so we read as String and parse, falling
    // back to the default on parse error.
    fun getDefaultUsername(): String = getString(KEY_DEFAULT_USERNAME, "root")
    fun setDefaultUsername(username: String) = setString(KEY_DEFAULT_USERNAME, username)

    fun getDefaultPort(): Int = getStringAsInt(KEY_DEFAULT_PORT, 22)
    fun setDefaultPort(port: Int) = setString(KEY_DEFAULT_PORT, port.toString())

    fun getConnectTimeout(): Int = getStringAsInt(KEY_CONNECT_TIMEOUT, 15)
    fun setConnectTimeout(timeout: Int) = setString(KEY_CONNECT_TIMEOUT, timeout.toString())

    /** Public so callers outside this class can read int prefs that may be
     *  stored as String (EditTextPreference) or Int (SeekBarPreference)
     *  without crashing. */
    fun getStringAsInt(key: String, default: Int): Int {
        return try {
            val raw = preferences.all[key]
            when (raw) {
                is Int -> raw
                is String -> raw.toIntOrNull() ?: default
                else -> default
            }
        } catch (e: Exception) {
            default
        }
    }
    
    fun isAutoReconnect(): Boolean = getBoolean(KEY_AUTO_RECONNECT, true)
    fun setAutoReconnect(enabled: Boolean) = setBoolean(KEY_AUTO_RECONNECT, enabled)
    
    fun isCompressionEnabled(): Boolean = getBoolean(KEY_COMPRESSION, true)
    fun setCompressionEnabled(enabled: Boolean) = setBoolean(KEY_COMPRESSION, enabled)

    /**
     * Global server-alive interval in milliseconds.
     * Per-host `ConnectionProfile.serverAliveInterval` takes precedence when non-null.
     * Default 60 s — matches the value previously hardcoded in SSHConnection.
     */
    fun getServerAliveIntervalMs(): Long =
        (getStringAsInt(KEY_SERVER_ALIVE_INTERVAL, 60).coerceAtLeast(5)) * 1_000L

    fun getServerAliveIntervalSec(): Int = getStringAsInt(KEY_SERVER_ALIVE_INTERVAL, 60).coerceAtLeast(5)
    fun setServerAliveIntervalSec(seconds: Int) = setString(KEY_SERVER_ALIVE_INTERVAL, seconds.toString())

    // file:// "Open" round trip — size threshold above which RemoteFileOpener
    // prompts before downloading (see FileOpenPolicy.exceedsSizeGate).
    fun getFileOpenSizeLimitMb(): Int =
        getStringAsInt(KEY_FILE_OPEN_SIZE_LIMIT_MB, io.github.tabssh.utils.FileOpenPolicy.DEFAULT_SIZE_LIMIT_MB)
    fun setFileOpenSizeLimitMb(mb: Int) = setString(KEY_FILE_OPEN_SIZE_LIMIT_MB, mb.toString())

    // SFTP local browser — persisted Storage Access Framework tree URI, used
    // once the user grants a folder via ACTION_OPEN_DOCUMENT_TREE so local
    // files are still listable on scoped-storage Android 11+ devices.
    fun getSftpLocalSafTreeUri(): String? = getString(KEY_SFTP_LOCAL_SAF_TREE_URI, "").ifEmpty { null }
    fun setSftpLocalSafTreeUri(uri: String) = setString(KEY_SFTP_LOCAL_SAF_TREE_URI, uri)
    fun clearSftpLocalSafTreeUri() = remove(KEY_SFTP_LOCAL_SAF_TREE_URI)

    fun isX11ForwardingDefault(): Boolean = getBoolean(KEY_X11_FORWARDING_DEFAULT, false)
    fun setX11ForwardingDefault(enabled: Boolean) = setBoolean(KEY_X11_FORWARDING_DEFAULT, enabled)

    fun isAgentForwardingDefault(): Boolean = getBoolean(KEY_AGENT_FORWARDING_DEFAULT, false)
    fun setAgentForwardingDefault(enabled: Boolean) = setBoolean(KEY_AGENT_FORWARDING_DEFAULT, enabled)
    
    // Multiplexer prefix preferences (per-type)
    fun getMultiplexerPrefix(type: String): String {
        val (key, default) = when (type) {
            "screen" -> KEY_MULTIPLEXER_PREFIX_SCREEN to DEFAULT_PREFIX_SCREEN
            "zellij" -> KEY_MULTIPLEXER_PREFIX_ZELLIJ to DEFAULT_PREFIX_ZELLIJ
            "herdr" -> KEY_MULTIPLEXER_PREFIX_HERDR to DEFAULT_PREFIX_HERDR
            else -> KEY_MULTIPLEXER_PREFIX_TMUX to DEFAULT_PREFIX_TMUX
        }
        // A blank custom prefix means "use the default"
        return getString(key, default).trim().ifEmpty { default }
    }

    fun setMultiplexerPrefix(type: String, prefix: String) {
        when (type) {
            "tmux" -> setString(KEY_MULTIPLEXER_PREFIX_TMUX, prefix)
            "screen" -> setString(KEY_MULTIPLEXER_PREFIX_SCREEN, prefix)
            "zellij" -> setString(KEY_MULTIPLEXER_PREFIX_ZELLIJ, prefix)
            "herdr" -> setString(KEY_MULTIPLEXER_PREFIX_HERDR, prefix)
        }
    }

    // Accessibility preferences
    fun isHighContrastMode(): Boolean = getBoolean(KEY_HIGH_CONTRAST, false)
    fun setHighContrastMode(enabled: Boolean) = setBoolean(KEY_HIGH_CONTRAST, enabled)
    
    fun isLargeTouchTargets(): Boolean = getBoolean(KEY_LARGE_TOUCH_TARGETS, false)
    fun setLargeTouchTargets(enabled: Boolean) = setBoolean(KEY_LARGE_TOUCH_TARGETS, enabled)

    fun isScreenReaderEnabled(): Boolean = getBoolean(KEY_SCREEN_READER_ENABLED, false)
    fun setScreenReaderEnabled(enabled: Boolean) = setBoolean(KEY_SCREEN_READER_ENABLED, enabled)

    // Helper methods
    fun getString(key: String, defaultValue: String): String {
        return preferences.getString(key, defaultValue) ?: defaultValue
    }

    fun setString(key: String, value: String) {
        preferences.edit().putString(key, value).apply()
    }

    fun remove(key: String) {
        preferences.edit().remove(key).apply()
    }

    fun getBoolean(key: String, defaultValue: Boolean): Boolean {
        return preferences.getBoolean(key, defaultValue)
    }

    fun setBoolean(key: String, value: Boolean) {
        preferences.edit().putBoolean(key, value).apply()
    }

    fun getInt(key: String, defaultValue: Int): Int {
        return preferences.getInt(key, defaultValue)
    }

    fun setInt(key: String, value: Int) {
        preferences.edit().putInt(key, value).apply()
    }

    internal fun getLong(key: String, defaultValue: Long): Long {
        return preferences.getLong(key, defaultValue)
    }

    fun getStringSet(key: String, defaultValue: Set<String> = emptySet()): Set<String> {
        return preferences.getStringSet(key, defaultValue) ?: defaultValue
    }

    /**
     * Clear all preferences (factory reset)
     */
    fun clearAll() {
        preferences.edit().clear().apply()
        Logger.i("PreferenceManager", "All preferences cleared")
    }
    
    // Additional missing methods from compilation errors
    fun setAutoBackup(enabled: Boolean) = setBoolean(KEY_AUTO_BACKUP, enabled)

    fun setCursorBlink(enabled: Boolean) = setBoolean(KEY_CURSOR_BLINK, enabled)

    /**
     * Routing & Forwarding — the global default NetworkRoute id applied to any
     * connection whose own `route_id` is null (inherit). Empty = no default
     * (connect directly). The sentinel NetworkRoute.DIRECT can also be stored
     * to make "direct" the explicit global default.
     */
    fun getDefaultRouteId(): String? = getString("net.default_route", "").takeIf { it.isNotBlank() }
    fun setDefaultRouteId(routeId: String?) = setString("net.default_route", routeId ?: "")

    // Sync preferences
    fun isSyncEnabled(): Boolean = getBoolean("sync.enabled", false)
    fun setSyncEnabled(enabled: Boolean) = setBoolean("sync.enabled", enabled)

    fun getSyncFrequency(): String = getString("sync.frequency", "1h")
    fun setSyncFrequency(frequency: String) = setString("sync.frequency", frequency)


    fun getLastSyncTime(): Long = preferences.getLong("sync.last_time", 0)
    fun setLastSyncTime(timestamp: Long) = preferences.edit().putLong("sync.last_time", timestamp).apply()

    fun isSyncWifiOnly(): Boolean = getBoolean("sync.wifi_only", false)
    fun setSyncWifiOnly(wifiOnly: Boolean) = setBoolean("sync.wifi_only", wifiOnly)

    fun isSyncConnectionsEnabled(): Boolean = getBoolean("sync.items.connections", true)
    fun setSyncConnectionsEnabled(enabled: Boolean) = setBoolean("sync.items.connections", enabled)

    fun isSyncKeysEnabled(): Boolean = getBoolean("sync.items.keys", true)
    fun setSyncKeysEnabled(enabled: Boolean) = setBoolean("sync.items.keys", enabled)

    fun isSyncIdentitiesEnabled(): Boolean = getBoolean("sync.items.identities", true)
    fun setSyncIdentitiesEnabled(enabled: Boolean) = setBoolean("sync.items.identities", enabled)

    fun isSyncSnippetsEnabled(): Boolean = getBoolean("sync.items.snippets", true)
    fun setSyncSnippetsEnabled(enabled: Boolean) = setBoolean("sync.items.snippets", enabled)

    fun isSyncSettingsEnabled(): Boolean = getBoolean("sync.items.settings", true)
    fun setSyncSettingsEnabled(enabled: Boolean) = setBoolean("sync.items.settings", enabled)

    fun isSyncThemesEnabled(): Boolean = getBoolean("sync.items.themes", true)
    fun setSyncThemesEnabled(enabled: Boolean) = setBoolean("sync.items.themes", enabled)

    fun isSyncHostKeysEnabled(): Boolean = getBoolean("sync.items.host_keys", true)
    fun setSyncHostKeysEnabled(enabled: Boolean) = setBoolean("sync.items.host_keys", enabled)

    fun isSyncGroupsEnabled(): Boolean = getBoolean("sync.items.groups", true)
    fun setSyncGroupsEnabled(enabled: Boolean) = setBoolean("sync.items.groups", enabled)

    fun isSyncWorkspacesEnabled(): Boolean = getBoolean("sync.items.workspaces", true)
    fun setSyncWorkspacesEnabled(enabled: Boolean) = setBoolean("sync.items.workspaces", enabled)

    fun isSyncMacrosEnabled(): Boolean = getBoolean("sync.items.macros", true)
    fun setSyncMacrosEnabled(enabled: Boolean) = setBoolean("sync.items.macros", enabled)

    fun isSyncMonitorSlotsEnabled(): Boolean = getBoolean("sync.items.monitor_slots", true)
    fun setSyncMonitorSlotsEnabled(enabled: Boolean) = setBoolean("sync.items.monitor_slots", enabled)

    fun isSyncHypervisorsEnabled(): Boolean = getBoolean("sync.items.hypervisors", true)
    fun setSyncHypervisorsEnabled(enabled: Boolean) = setBoolean("sync.items.hypervisors", enabled)

    fun isSyncHypervisorAccountsEnabled(): Boolean = getBoolean("sync.items.hypervisor_accounts", true)
    fun setSyncHypervisorAccountsEnabled(enabled: Boolean) = setBoolean("sync.items.hypervisor_accounts", enabled)

    fun isSyncVncHostsEnabled(): Boolean = getBoolean("sync.items.vnc_hosts", true)
    fun setSyncVncHostsEnabled(enabled: Boolean) = setBoolean("sync.items.vnc_hosts", enabled)

    fun isSyncVncIdentitiesEnabled(): Boolean = getBoolean("sync.items.vnc_identities", true)
    fun setSyncVncIdentitiesEnabled(enabled: Boolean) = setBoolean("sync.items.vnc_identities", enabled)

    fun isSyncCloudAccountsEnabled(): Boolean = getBoolean("sync.items.cloud_accounts", true)
    fun setSyncCloudAccountsEnabled(enabled: Boolean) = setBoolean("sync.items.cloud_accounts", enabled)

    fun isSyncCertificatesEnabled(): Boolean = getBoolean("sync.items.certificates", true)
    fun setSyncCertificatesEnabled(enabled: Boolean) = setBoolean("sync.items.certificates", enabled)

    fun isSyncPortForwardsEnabled(): Boolean = getBoolean("sync.items.port_forwards", true)
    fun setSyncPortForwardsEnabled(enabled: Boolean) = setBoolean("sync.items.port_forwards", enabled)

    fun isSyncNetworkRoutesEnabled(): Boolean = getBoolean("sync.items.network_routes", true)
    fun setSyncNetworkRoutesEnabled(enabled: Boolean) = setBoolean("sync.items.network_routes", enabled)

    fun isSyncPaneGroupsEnabled(): Boolean = getBoolean("sync.items.pane_groups", true)
    fun setSyncPaneGroupsEnabled(enabled: Boolean) = setBoolean("sync.items.pane_groups", enabled)

    fun isSyncTelnetHostsEnabled(): Boolean = getBoolean("sync.items.telnet_hosts", true)
    fun setSyncTelnetHostsEnabled(enabled: Boolean) = setBoolean("sync.items.telnet_hosts", enabled)

    fun isSyncDomainsEnabled(): Boolean = getBoolean("sync.items.domains", true)
    fun setSyncDomainsEnabled(enabled: Boolean) = setBoolean("sync.items.domains", enabled)

    fun isSyncVpsHostsEnabled(): Boolean = getBoolean("sync.items.vps_hosts", true)
    fun setSyncVpsHostsEnabled(enabled: Boolean) = setBoolean("sync.items.vps_hosts", enabled)

    // Registry credentials, compose stacks, single-container configs, and
    // container auto-update policies have no per-entity toggle — they all
    // gate on this one, matching SyncDataCollector.
    fun isSyncContainersEnabled(): Boolean = getBoolean("sync.items.containers", true)
    fun setSyncContainersEnabled(enabled: Boolean) = setBoolean("sync.items.containers", enabled)

    // Dashboard config is per-device by default — the user must explicitly opt in to sync it
    // so that each device keeps its own dashboard layout. Useful for migrating to a new device.
    fun isSyncDashboardEnabled(): Boolean = getBoolean("sync.items.dashboard", false)
    fun setSyncDashboardEnabled(enabled: Boolean) = setBoolean("sync.items.dashboard", enabled)

    fun isSyncOnChangeEnabled(): Boolean = getBoolean("sync.on_change", true)
    fun setSyncOnChangeEnabled(enabled: Boolean) = setBoolean("sync.on_change", enabled)

    fun isAutoResolveConflictsEnabled(): Boolean = getBoolean("sync.auto_resolve", true)
    fun setAutoResolveConflicts(enabled: Boolean) = setBoolean("sync.auto_resolve", enabled)

    // Note: SAF sync settings (file URI, password) are stored in SAFSyncManager's own SharedPreferences
    // The settings above are used by SyncWorkScheduler for scheduling decisions

    fun getPreferencesLastModified(): Long = preferences.getLong("app.last_modified", 0)
    fun setPreferencesLastModified(timestamp: Long = System.currentTimeMillis()) =
        preferences.edit().putLong("app.last_modified", timestamp).apply()

    // Issue reporting — paste service
    fun getPasteService(): String = getString("paste.service", io.github.tabssh.utils.paste.PasteServices.AUTO)
    fun setPasteService(service: String) = setString("paste.service", service)

    fun getPasteMicrobinUrl(): String = getString("paste.microbin_url", "https://mb.pste.us").trimEnd('/')
    fun setPasteMicrobinUrl(url: String) = setString("paste.microbin_url", url)

    fun getPasteLenpasteUrl(): String = getString("paste.lenpaste_url", "https://lp.pste.us").trimEnd('/')
    fun setPasteLenpasteUrl(url: String) = setString("paste.lenpaste_url", url)

    fun getPasteStikkedUrl(): String = getString("paste.stikked_url", "https://stikked.pste.us").trimEnd('/')
    fun setPasteStikkedUrl(url: String) = setString("paste.stikked_url", url)

    fun getPastebinUrl(): String = getString("paste.pastebin_url", "https://pastebin.com").trimEnd('/')
    fun setPastebinUrl(url: String) = setString("paste.pastebin_url", url)

    // Per-service server URL. The four original services keep their historic keys;
    // newer services use paste_<id>_url. Blank values fall back to the service default.
    private fun pasteUrlKey(serviceId: String): String = when (serviceId) {
        "microbin" -> "paste.microbin_url"
        "lenpaste" -> "paste.lenpaste_url"
        "stikked"  -> "paste.stikked_url"
        "pastebin" -> "paste.pastebin_url"
        else       -> "paste_${serviceId}_url"
    }

    fun getPasteUrl(serviceId: String): String =
        getString(pasteUrlKey(serviceId), "").trim().ifBlank {
            io.github.tabssh.utils.paste.PasteServices.defaultUrl(serviceId)
        }.trimEnd('/')

    fun setPasteUrl(serviceId: String, url: String) = setString(pasteUrlKey(serviceId), url)

    // The Pastebin API key is a secret — it lives in the Keystore-backed
    // SecurePasswordManager (alias pastebin_api_key), never plaintext prefs.
    // Signatures stay synchronous for the existing sync/backup/paste callers;
    // the underlying store/retrieve does no real suspension (Keystore AES +
    // SharedPreferences), so runBlocking here is a cheap bridge, not a stall.
    fun getPastebinApiKey(): String {
        // One-shot migration of any legacy plaintext value into the Keystore
        val legacy = getString(LEGACY_KEY_PASTEBIN_API_KEY, "")
        if (legacy.isNotEmpty()) {
            setPastebinApiKey(legacy)
            return legacy
        }
        return runBlocking {
            securePasswordManager.retrievePassword(ALIAS_PASTEBIN_API_KEY) ?: ""
        }
    }

    fun setPastebinApiKey(key: String) {
        runBlocking {
            if (key.isBlank()) {
                securePasswordManager.clearPassword(ALIAS_PASTEBIN_API_KEY)
            } else {
                securePasswordManager.storePassword(
                    ALIAS_PASTEBIN_API_KEY,
                    key,
                    SecurePasswordManager.StorageLevel.ENCRYPTED
                )
            }
            // Drop any legacy plaintext copy from the default prefs
            preferences.edit().remove(LEGACY_KEY_PASTEBIN_API_KEY).apply()
        }
    }

    // The Cairnbin owner token authorises deleting the pastes it created, so it is a secret:
    // Keystore-backed like the Pastebin key, one alias per server URL, kept on this device only.
    private fun cairnbinTokenAlias(baseUrl: String): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(baseUrl.trim().trimEnd('/').lowercase().toByteArray())
        return "cairnbin_token_" + digest.take(8).joinToString("") { "%02x".format(it) }
    }

    fun getCairnbinToken(baseUrl: String): String? =
        runBlocking { securePasswordManager.retrievePassword(cairnbinTokenAlias(baseUrl)) }?.takeIf { it.isNotBlank() }

    fun setCairnbinToken(baseUrl: String, token: String?) {
        runBlocking {
            if (token.isNullOrBlank()) {
                securePasswordManager.clearPassword(cairnbinTokenAlias(baseUrl))
            } else {
                securePasswordManager.storePassword(
                    cairnbinTokenAlias(baseUrl),
                    token,
                    SecurePasswordManager.StorageLevel.ENCRYPTED
                )
            }
        }
    }

    // A token issued for one paste (compat delete token) is a secret like the owner token above.
    fun getPasteDeleteToken(recordId: Long): String? =
        runBlocking { securePasswordManager.retrievePassword("paste_delete_token_$recordId") }?.takeIf { it.isNotBlank() }

    fun setPasteDeleteToken(recordId: Long, token: String?) {
        runBlocking {
            if (token.isNullOrBlank()) {
                securePasswordManager.clearPassword("paste_delete_token_$recordId")
            } else {
                securePasswordManager.storePassword(
                    "paste_delete_token_$recordId",
                    token,
                    SecurePasswordManager.StorageLevel.ENCRYPTED
                )
            }
        }
    }

    // Fallback paste server (must run Cairnbin). Never saved = the built-in default, which only the
    // built-in public servers fall back to; saved blank = off; saved URL = used for every server.
    fun getPasteFallbackUrl(): String? {
        if (!preferences.contains(KEY_PASTE_FALLBACK_URL)) {
            return io.github.tabssh.utils.paste.PasteServices.defaultUrl(io.github.tabssh.utils.paste.PasteServices.CAIRNBIN)
        }
        return getString(KEY_PASTE_FALLBACK_URL, "").trim().trimEnd('/').ifBlank { null }
    }

    fun isPasteFallbackExplicit(): Boolean = preferences.contains(KEY_PASTE_FALLBACK_URL)

    // --- Audit log ---

    fun isAuditLogEnabled(): Boolean = getBoolean(KEY_AUDIT_LOG_ENABLED, false)
    fun setAuditLogEnabled(enabled: Boolean) = setBoolean(KEY_AUDIT_LOG_ENABLED, enabled)

    fun getAuditLogMaxSizeMb(): Int = getStringAsInt(KEY_AUDIT_LOG_MAX_SIZE_MB, 100)
    fun setAuditLogMaxSizeMb(sizeMb: Int) = setString(KEY_AUDIT_LOG_MAX_SIZE_MB, sizeMb.toString())

    fun getAuditLogMaxAgeDays(): Int = getStringAsInt(KEY_AUDIT_LOG_MAX_AGE_DAYS, 30)
    fun setAuditLogMaxAgeDays(days: Int) = setString(KEY_AUDIT_LOG_MAX_AGE_DAYS, days.toString())

    fun isAuditLogCommandsEnabled(): Boolean = getBoolean(KEY_AUDIT_LOG_COMMANDS, true)
    fun setAuditLogCommandsEnabled(enabled: Boolean) = setBoolean(KEY_AUDIT_LOG_COMMANDS, enabled)

    // --- Sync Log ---

    fun getSyncLogMaxAgeDays(): Int = getStringAsInt(KEY_SYNC_LOG_MAX_AGE_DAYS, 30)
    fun setSyncLogMaxAgeDays(days: Int) = setString(KEY_SYNC_LOG_MAX_AGE_DAYS, days.toString())

    fun isAuditLogOutputEnabled(): Boolean = getBoolean(KEY_AUDIT_LOG_OUTPUT, false)
    fun setAuditLogOutputEnabled(enabled: Boolean) = setBoolean(KEY_AUDIT_LOG_OUTPUT, enabled)

    // --- Monitoring ---

    fun isMonitoringEnabled(): Boolean = getBoolean(KEY_MONITORING_ENABLED, true)
    fun setMonitoringEnabled(enabled: Boolean) = setBoolean(KEY_MONITORING_ENABLED, enabled)

    fun isMonitoringNotifyDownEnabled(): Boolean = getBoolean(KEY_MONITORING_NOTIFY_DOWN, true)
    fun setMonitoringNotifyDownEnabled(enabled: Boolean) = setBoolean(KEY_MONITORING_NOTIFY_DOWN, enabled)

    fun isMonitoringNotifyRecoveryEnabled(): Boolean = getBoolean(KEY_MONITORING_NOTIFY_RECOVERY, true)
    fun setMonitoringNotifyRecoveryEnabled(enabled: Boolean) = setBoolean(KEY_MONITORING_NOTIFY_RECOVERY, enabled)

    // ListPreference backed by @array/monitoring_cooldown_values (String entries).
    fun getMonitoringAlertCooldownMinutes(): Int = getStringAsInt(KEY_MONITORING_ALERT_COOLDOWN_MINUTES, 60)
    fun setMonitoringAlertCooldownMinutes(minutes: Int) =
        setString(KEY_MONITORING_ALERT_COOLDOWN_MINUTES, minutes.toString())

    fun getMonitoringDefaultCpuThreshold(): Int = getInt(KEY_MONITORING_DEFAULT_CPU_THRESHOLD, 85)
    fun setMonitoringDefaultCpuThreshold(percent: Int) = setInt(KEY_MONITORING_DEFAULT_CPU_THRESHOLD, percent)

    fun getMonitoringDefaultMemoryThreshold(): Int = getInt(KEY_MONITORING_DEFAULT_MEMORY_THRESHOLD, 90)
    fun setMonitoringDefaultMemoryThreshold(percent: Int) = setInt(KEY_MONITORING_DEFAULT_MEMORY_THRESHOLD, percent)

    fun getMonitoringDefaultDiskThreshold(): Int = getInt(KEY_MONITORING_DEFAULT_DISK_THRESHOLD, 80)
    fun setMonitoringDefaultDiskThreshold(percent: Int) = setInt(KEY_MONITORING_DEFAULT_DISK_THRESHOLD, percent)

    fun isMonitoringRunInBatterySaverEnabled(): Boolean = getBoolean(KEY_MONITORING_RUN_IN_BATTERY_SAVER, false)
    fun setMonitoringRunInBatterySaverEnabled(enabled: Boolean) =
        setBoolean(KEY_MONITORING_RUN_IN_BATTERY_SAVER, enabled)

    // --- Container update checks ---

    fun isContainerUpdateCheckEnabled(): Boolean = getBoolean(KEY_CONTAINER_UPDATE_CHECK_ENABLED, true)
    fun setContainerUpdateCheckEnabled(enabled: Boolean) =
        setBoolean(KEY_CONTAINER_UPDATE_CHECK_ENABLED, enabled)

    // Global tier of the container update settings (per-host and per-image/stack overrides sit on top).
    // Stored as a string because the settings screen edits it through a ListPreference.
    fun getContainerUpdateIntervalHours(): Int =
        (getString(KEY_CONTAINER_UPDATE_INTERVAL_HOURS, "12").toIntOrNull() ?: 12).coerceAtLeast(1)
    fun setContainerUpdateIntervalHours(hours: Int) =
        setString(KEY_CONTAINER_UPDATE_INTERVAL_HOURS, hours.coerceAtLeast(1).toString())
    fun isContainerAutoApplyEnabled(): Boolean = getBoolean(KEY_CONTAINER_UPDATE_AUTO_APPLY, false)
    fun setContainerAutoApplyEnabled(enabled: Boolean) =
        setBoolean(KEY_CONTAINER_UPDATE_AUTO_APPLY, enabled)

    // --- Renewal reminders (Domain Tracker / VPS Tracker) ---

    fun isRenewalRemindersEnabled(): Boolean =
        areNotificationsEnabled() && getBoolean(KEY_RENEWAL_REMINDERS_ENABLED, true)
    fun setRenewalRemindersEnabled(enabled: Boolean) =
        setBoolean(KEY_RENEWAL_REMINDERS_ENABLED, enabled)

    // --- Tasker ---

    // Opt-in by default: LocaleFireReceiver is exported without a permission
    // (the Locale plugin protocol requires it), so this toggle is the outer
    // gate that keeps arbitrary apps from driving SSH sessions on a fresh install.
    fun isTaskerEnabled(): Boolean = getBoolean(KEY_TASKER_ENABLED, false)
    fun setTaskerEnabled(enabled: Boolean) = setBoolean(KEY_TASKER_ENABLED, enabled)

    fun isTaskerRequireUnlockEnabled(): Boolean = getBoolean(KEY_TASKER_REQUIRE_UNLOCK, false)
    fun setTaskerRequireUnlockEnabled(enabled: Boolean) = setBoolean(KEY_TASKER_REQUIRE_UNLOCK, enabled)

    // Empty set = all connections allowed (see preferences_tasker.xml summary).
    fun getTaskerAllowedConnections(): Set<String> = getStringSet(KEY_TASKER_ALLOWED_CONNECTIONS, emptySet())
    fun setTaskerAllowedConnections(connectionIds: Set<String>) {
        preferences.edit().putStringSet(KEY_TASKER_ALLOWED_CONNECTIONS, connectionIds).apply()
    }

    fun isTaskerLogEventsEnabled(): Boolean = getBoolean(KEY_TASKER_LOG_EVENTS, true)

    // Default OFF: COMMAND_RESULT broadcasts are readable by every installed app,
    // so terminal screen content is only included when the user opts in.
    fun isTaskerIncludeOutputEnabled(): Boolean = getBoolean(KEY_TASKER_INCLUDE_OUTPUT, false)
    fun setTaskerIncludeOutputEnabled(enabled: Boolean) = setBoolean(KEY_TASKER_INCLUDE_OUTPUT, enabled)

    fun setTaskerLogEventsEnabled(enabled: Boolean) = setBoolean(KEY_TASKER_LOG_EVENTS, enabled)

    fun getTaskerCommandTimeoutMs(): Int = getStringAsInt(KEY_TASKER_COMMAND_TIMEOUT, 30000)
    fun setTaskerCommandTimeoutMs(timeoutMs: Int) = setString(KEY_TASKER_COMMAND_TIMEOUT, timeoutMs.toString())

    // --- Logging ---

    // Default follows the build channel: on in debug and devel builds, off in production builds.
    // Whatever the user picks afterwards wins in every build.
    fun isDebugLoggingEnabled(): Boolean = getBoolean(KEY_DEBUG_LOGGING_ENABLED, io.github.tabssh.BuildConfig.DEBUG_LOG)
    fun setDebugLoggingEnabled(enabled: Boolean) = setBoolean(KEY_DEBUG_LOGGING_ENABLED, enabled)

    fun getDebugLogLevel(): String = getString(KEY_DEBUG_LOG_LEVEL, "debug")
    fun setDebugLogLevel(level: String) = setString(KEY_DEBUG_LOG_LEVEL, level)

    fun isLogKeystrokeBytesEnabled(): Boolean = getBoolean(KEY_LOG_KEYSTROKE_BYTES, false)
    fun setLogKeystrokeBytesEnabled(enabled: Boolean) = setBoolean(KEY_LOG_KEYSTROKE_BYTES, enabled)

    fun isHostLoggingEnabled(): Boolean = getBoolean(KEY_HOST_LOGGING_ENABLED, false)
    fun setHostLoggingEnabled(enabled: Boolean) = setBoolean(KEY_HOST_LOGGING_ENABLED, enabled)

    // SeekBarPreference — Int-backed natively, no String round-trip needed.
    fun getHostLogMaxSizeMb(): Int = getInt(KEY_HOST_LOG_MAX_SIZE_MB, 1)
    fun setHostLogMaxSizeMb(sizeMb: Int) = setInt(KEY_HOST_LOG_MAX_SIZE_MB, sizeMb)

    // --- Keys the settings screens own, read elsewhere in the app (one default each, listed in IDEA.md) ---

    fun getAsciinemaServerUrl(): String = getString("asciinema.server_url", "https://asciinema.org")
    fun isAutoRecordSessions(): Boolean = getBoolean("rec.auto_transcript", false)
    fun isConfirmExit(): Boolean = getBoolean("ui.confirm_exit", false)
    fun isDetectUrls(): Boolean = getBoolean("terminal.detect_urls", true)
    fun getGestureMultiplexerType(): String = getString("mux.type", "tmux")
    fun getTmuxPrefix(): String = getMultiplexerPrefix("tmux")
    fun getScreenPrefix(): String = getMultiplexerPrefix("screen")
    fun getZellijPrefix(): String = getMultiplexerPrefix("zellij")
    fun getHerdrPrefix(): String = getMultiplexerPrefix("herdr")
    fun isPortKnockEnabledDefault(): Boolean = getBoolean("ssh.port_knock", false)
    fun isSecurityLockEnabled(): Boolean = getBoolean("security.lock", false)
    fun getSecurityLockTimeoutSec(): Int = getStringAsInt("security.lock_timeout", 300)
    fun isShowBottomNav(): Boolean = getBoolean("ui.bottom_nav", false)
    fun isShowPerformanceOverlay(): Boolean = getBoolean("terminal.performance_overlay", false)
    fun isSwipeBetweenTabs(): Boolean = getBoolean("ui.swipe_tabs", true)
    fun getTabSwipeEdgeDp(): Int = getStringAsInt("ui.swipe_edge_dp", 96)
    // Older builds stored a boolean (volume_keys_font_size); the first read after the upgrade turns it into the new choice.
    fun getVolumeKeysAction(): String {
        val current = getString("terminal.volume_keys", "")
        if (current.isNotEmpty()) return current
        val migrated = if (getBoolean("terminal.volume_keys_font_size", true)) "font_size" else "off"
        if (preferences.contains("terminal.volume_keys_font_size")) setString("terminal.volume_keys", migrated)
        return migrated
    }
    fun setVolumeKeysAction(action: String) = setString("terminal.volume_keys", action)
    fun getVideoRecordingQuality(): String = getString("rec.video_quality", "medium")
    fun isVideoRecordingIncludeCastByDefault(): Boolean = getBoolean("rec.include_cast", false)
    fun getFontSizeSp(): Int = getFontSize().toInt()
    fun getLineSpacingPercent(): Int = (getLineSpacing() * 100).toInt()
    fun isMonitoringNotificationsEnabled(): Boolean = getBoolean("mon.notifications_enabled", true)

    // Paste service picker and the per-service server URLs
    fun getPasteAutoUrl(): String = getString("paste.auto_url", "https://pste.us")
    fun getPasteCairnbinUrl(): String = getString("paste.cairnbin_url", "https://cb.pste.us")
    fun getPasteDpasteUrl(): String = getString("paste.dpaste_url", "https://dpaste.org")
    fun getPasteHastebinUrl(): String = getString("paste.hastebin_url", "https://hb.pste.us")
    fun getPasteNullpointerUrl(): String = getString("paste.nullpointer_url", "https://0x0.pste.us")
    fun getPasteTermbinUrl(): String = getString("paste.termbin_url", "termbin.com:9999")

    // --- App lock (PIN) ---

    fun isAppLockEnabled(): Boolean = getBoolean("lock.enabled", false)
    fun setAppLockEnabled(enabled: Boolean) = setBoolean("lock.enabled", enabled)
    fun getAppLockPinHash(): String = getString("lock.pin_hash", "")
    fun setAppLockPinHash(hash: String) = setString("lock.pin_hash", hash)
    fun clearAppLockPinHash() = remove("lock.pin_hash")

    // --- Runtime state: the last choice the user made on a screen (never synced) ---

    fun getClusterTimeoutMs(): Long = getLong("cluster.timeout", 60000L)
    fun getClusterMaxConcurrent(): Int = getInt("cluster.max_concurrent", 10)

    fun getLastMainTab(default: Int): Int = getInt("ui.last_main_tab_index", default)
    fun setLastMainTab(index: Int) = setInt("ui.last_main_tab_index", index)
    fun getLastHostsSubTab(): String? = preferences.getString("ui.last_hosts_sub_tab_key", null)
    fun setLastHostsSubTab(key: String) = setString("ui.last_hosts_sub_tab_key", key)
    fun getLastInfraSubTab(): Int = getInt("ui.last_infra_sub_tab_index", 0)
    fun setLastInfraSubTab(index: Int) = setInt("ui.last_infra_sub_tab_index", index)
    fun getLastAuthSubTab(): Int = getInt("ui.last_auth_sub_tab_index", 0)
    fun setLastAuthSubTab(index: Int) = setInt("ui.last_auth_sub_tab_index", index)
    fun getLastPerformanceConnectionId(): String? = preferences.getString("ui.last_performance_connection", null)
    fun setLastPerformanceConnectionId(id: String?) = if (id == null) remove("ui.last_performance_connection") else setString("ui.last_performance_connection", id)
    fun getLastBackgroundedAt(): Long = getLong("ui.last_backgrounded_at", 0L)
    fun setLastBackgroundedAt(millis: Long) = preferences.edit().putLong("ui.last_backgrounded_at", millis).apply()
}
