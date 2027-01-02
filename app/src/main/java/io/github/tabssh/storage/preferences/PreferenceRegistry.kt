package io.github.tabssh.storage.preferences

import io.github.tabssh.BuildConfig
import io.github.tabssh.ui.utils.ScreenshotPolicy
import io.github.tabssh.utils.FileOpenPolicy
import io.github.tabssh.utils.paste.PasteServices

/**
 * The one place a preference key's type and default are written (AI.md PART 5, "Preferences"). The type of a value
 * is its Kotlin class: Boolean, Int, Long, String, or Set of String; a null value means "no default". The typed
 * getters of [PreferenceManager] and [WrapperPreferenceDataStore] both read from here, the preference XML carries no
 * default, and `PreferenceDefaultsTest` asserts this map against the IDEA.md `### Preferences` table.
 *
 * A key that a screen edits as text (EditTextPreference, ListPreference) is stored as a String even where the value
 * is a number; its entry here still carries the type the IDEA.md table lists.
 */
internal object PreferenceRegistry {

    val defaults: Map<String, Any?> = mapOf(
        "a11y.high_contrast" to false,
        "a11y.large_touch_targets" to false,
        "a11y.screen_reader" to false,
        "app.last_modified" to 0L,
        "app.spec_version" to BuildConfig.TABSSH_SPEC_VERSION,
        "asciinema.server_url" to "https://asciinema.org",
        "audit.commands" to true,
        "audit.enabled" to false,
        "audit.max_age_days" to 30,
        "audit.max_size_mb" to 100,
        "audit.output" to false,
        "cluster.max_concurrent" to 10,
        "cluster.timeout" to 60000L,
        "container.update_auto_apply" to false,
        "container.update_check_enabled" to true,
        "container.update_interval_hours" to "12",
        PreferenceManager.KEY_KEYBOARD_BAR_SHOW_WITH_HARDWARE to false,
        PreferenceManager.KEY_KEYBOARD_BAR_VISIBLE to true,
        "kbd.layout_customized" to false,
        "kbd.layout_version" to 0,
        "kbd.layout" to "",
        "kbd.row_count" to "3",
        "lock.enabled" to false,
        "lock.pin_hash" to "",
        "log.debug_level" to "debug",
        "log.debug" to BuildConfig.DEBUG_LOG,
        "log.host_max_size_mb" to 1,
        "log.host" to false,
        "log.keystroke_bytes" to false,
        "mon.alert_cooldown_minutes" to 60,
        "mon.default_cpu_threshold" to 85,
        "mon.default_disk_threshold" to 80,
        "mon.default_memory_threshold" to 90,
        "mon.enabled" to true,
        "mon.notifications_enabled" to true,
        "mon.notify_down" to true,
        "mon.notify_recovery" to true,
        "mon.run_in_battery_saver" to false,
        "mux.prefix_herdr" to PreferenceManager.DEFAULT_PREFIX_HERDR,
        "mux.prefix_screen" to PreferenceManager.DEFAULT_PREFIX_SCREEN,
        "mux.prefix_tmux" to PreferenceManager.DEFAULT_PREFIX_TMUX,
        "mux.prefix_zellij" to PreferenceManager.DEFAULT_PREFIX_ZELLIJ,
        "mux.type" to "tmux",
        "net.default_route" to "",
        "notif.connection" to true,
        "notif.enabled" to true,
        "notif.permission_requested" to false,
        "notif.error" to true,
        "notif.file_transfer" to true,
        "notif.vibrate" to true,
        "pairing.camera_permission_requested" to false,
        "paste.auto_url" to PasteServices.defaultUrl(PasteServices.AUTO),
        "paste.cairnbin_url" to PasteServices.defaultUrl(PasteServices.CAIRNBIN),
        "paste.dpaste_url" to PasteServices.defaultUrl(PasteServices.DPASTE),
        "paste.fallback_url" to PasteServices.defaultUrl(PasteServices.CAIRNBIN),
        "paste.hastebin_url" to PasteServices.defaultUrl(PasteServices.HASTEBIN),
        "paste.lenpaste_url" to PasteServices.defaultUrl(PasteServices.LENPASTE),
        "paste.microbin_url" to PasteServices.defaultUrl(PasteServices.MICROBIN),
        "paste.nullpointer_url" to PasteServices.defaultUrl(PasteServices.NULLPOINTER),
        "paste.pastebin_api_key" to "",
        "paste.pastebin_url" to PasteServices.defaultUrl(PasteServices.PASTEBIN),
        "paste.service" to "auto",
        "paste.stikked_url" to PasteServices.defaultUrl(PasteServices.STIKKED),
        "paste.termbin_url" to PasteServices.defaultUrl(PasteServices.TERMBIN),
        "rec.auto_transcript" to false,
        "rec.include_cast" to false,
        "rec.video_quality" to "medium",
        "renewal.reminders" to true,
        "security.autolock_background" to false,
        "security.autolock_timeout" to 300,
        "security.biometric" to false,
        "security.clipboard_clear" to 0,
        "security.lock_timeout" to "300",
        "security.lock" to false,
        "security.password_storage" to "encrypted",
        "security.screenshots" to ScreenshotPolicy.MODE_LIMITED,
        "security.strict_host_key" to true,
        "sftp.local_tree_uri" to "",
        "sftp.legacy_permission_requested" to false,
        "sftp.open_size_limit_mb" to FileOpenPolicy.DEFAULT_SIZE_LIMIT_MB,
        "ssh.agent_forwarding" to false,
        "ssh.auto_reconnect" to true,
        "ssh.compression" to true,
        "ssh.connect_timeout" to 15,
        "ssh.default_port" to 22,
        "ssh.default_username" to "root",
        "ssh.port_knock" to false,
        "ssh.server_alive_interval" to 60,
        "ssh.x11_forwarding" to false,
        PreferenceManager.KEY_SYNC_ENABLED to false,
        "sync.frequency" to "1h",
        "sync.items.certificates" to true,
        "sync.items.cloud_accounts" to true,
        "sync.items.connections" to true,
        "sync.items.containers" to true,
        "sync.items.dashboard" to false,
        "sync.items.domains" to true,
        "sync.items.groups" to true,
        "sync.items.host_keys" to true,
        "sync.items.hypervisor_accounts" to true,
        "sync.items.hypervisors" to true,
        "sync.items.identities" to true,
        "sync.items.keys" to true,
        "sync.items.macros" to true,
        "sync.items.monitor_slots" to true,
        "sync.items.network_routes" to true,
        "sync.items.pane_groups" to true,
        "sync.items.port_forwards" to true,
        "sync.items.settings" to true,
        "sync.items.snippets" to true,
        "sync.items.telnet_hosts" to true,
        "sync.items.themes" to true,
        "sync.items.vnc_hosts" to true,
        "sync.items.vnc_identities" to true,
        "sync.items.vps_hosts" to true,
        "sync.items.workspaces" to true,
        "sync.last_time" to 0L,
        "sync.log_max_age_days" to 30,
        "sync.on_change" to true,
        "sync.wifi_only" to false,
        "tasker.allowed_connections" to emptySet<String>(),
        "tasker.command_timeout" to 30000,
        "tasker.enabled" to false,
        "tasker.include_output" to false,
        "tasker.log_events" to true,
        "tasker.require_unlock" to false,
        "terminal.bell_vibrate" to true,
        "terminal.bell_visual" to true,
        "terminal.bell" to true,
        "terminal.copy_on_select" to true,
        "terminal.cursor_blink" to true,
        "terminal.cursor_style" to "bar",
        "terminal.detect_urls" to true,
        "terminal.font_size" to 14,
        "terminal.font" to "hack_nerd",
        "terminal.line_spacing" to 120,
        "terminal.performance_overlay" to false,
        "terminal.reverse_scroll" to false,
        "terminal.scrollback" to -1,
        "terminal.theme" to "dracula",
        "terminal.volume_keys" to "font_size",
        "terminal.wheel_lines_per_notch" to 3,
        "terminal.word_wrap" to true,
        "ui.bottom_nav" to false,
        "ui.confirm_exit" to false,
        "ui.confirm_tab_close" to true,
        "ui.dynamic_colors" to false,
        "ui.fullscreen_mode" to false,
        "ui.keep_screen_on" to false,
        "ui.language" to "en",
        "ui.last_auth_sub_tab_index" to 0,
        "ui.last_backgrounded_at" to 0L,
        "ui.last_hosts_sub_tab_key" to null,
        "ui.last_infra_sub_tab_index" to 0,
        "ui.last_main_tab_index" to 0,
        "ui.last_performance_connection" to null,
        "ui.max_tabs" to 20,
        "ui.startup" to "connections",
        "ui.swipe_edge_dp" to "96",
        "ui.swipe_tabs" to true,
        "ui.theme" to "dark",
        "update.check_enabled" to true
    )

    fun contains(key: String): Boolean = defaults.containsKey(key)

    /** The default as text, which is what a String-backed screen preference stores even for a number. */
    fun string(key: String): String? = when (val value = defaults[key]) {
        is String -> value
        is Number -> value.toString()
        else -> null
    }

    fun boolean(key: String): Boolean = defaults[key] as? Boolean ?: false

    fun int(key: String): Int = when (val value = defaults[key]) {
        is Int -> value
        is Long -> value.toInt()
        is String -> value.toIntOrNull() ?: 0
        else -> 0
    }

    fun long(key: String): Long = when (val value = defaults[key]) {
        is Long -> value
        is Int -> value.toLong()
        is String -> value.toLongOrNull() ?: 0L
        else -> 0L
    }

    fun stringSet(key: String): Set<String> = (defaults[key] as? Set<*>)?.filterIsInstance<String>()?.toSet() ?: emptySet()
}
