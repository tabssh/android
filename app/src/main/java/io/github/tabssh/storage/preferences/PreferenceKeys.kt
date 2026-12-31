package io.github.tabssh.storage.preferences

import android.content.SharedPreferences

/**
 * The key scheme of the settings file (AI.md PART 5, "Preferences"): `{section}.{key}`, lower-case words, `_` only
 * inside one setting's name. Releases before the scheme stored the keys under the flat names in [LEGACY_TO_CURRENT];
 * [PreferenceKeyMigration] renames them once and the older names are only read when a backup or a sync file from an
 * older release is applied.
 */
object PreferenceKeys {

    /** Every key shipped before the scheme, and the key that replaces it. */
    val LEGACY_TO_CURRENT: Map<String, String> = mapOf(
        "accessibility_high_contrast" to "a11y.high_contrast",
        "accessibility_large_touch_targets" to "a11y.large_touch_targets",
        "accessibility_screen_reader" to "a11y.screen_reader",
        "agent_forwarding_default" to "ssh.agent_forwarding",
        "app_language" to "ui.language",
        "app_lock_enabled" to "lock.enabled",
        "app_lock_pin_hash" to "lock.pin_hash",
        "app_theme" to "ui.theme",
        "asciinema_server_url" to "asciinema.server_url",
        "audit_log_commands" to "audit.commands",
        "audit_log_enabled" to "audit.enabled",
        "audit_log_max_age_days" to "audit.max_age_days",
        "audit_log_max_size_mb" to "audit.max_size_mb",
        "audit_log_output" to "audit.output",
        "auto_reconnect" to "ssh.auto_reconnect",
        "auto_record_sessions" to "rec.auto_transcript",
        "biometric_auth" to "security.biometric",
        "cluster_max_concurrent" to "cluster.max_concurrent",
        "cluster_timeout" to "cluster.timeout",
        "compression_enabled" to "ssh.compression",
        "confirm_exit" to "ui.confirm_exit",
        "connect_timeout" to "ssh.connect_timeout",
        "container_update_auto_apply" to "container.update_auto_apply",
        "container_update_check_enabled" to "container.update_check_enabled",
        "container_update_interval_hours" to "container.update_interval_hours",
        "debug_log_level" to "log.debug_level",
        "debug_logging_enabled" to "log.debug",
        "default_port" to "ssh.default_port",
        "default_route_id" to "net.default_route",
        "default_username" to "ssh.default_username",
        "detect_urls" to "terminal.detect_urls",
        "file_open_size_limit_mb" to "sftp.open_size_limit_mb",
        "general_auto_backup" to "backup.auto",
        "general_startup_behavior" to "ui.startup",
        "gesture_multiplexer_type" to "mux.type",
        "host_log_max_size_mb" to "log.host_max_size_mb",
        "host_logging_enabled" to "log.host",
        "keep_screen_on" to "ui.keep_screen_on",
        "keyboard_layout_customized" to "kbd.layout_customized",
        "keyboard_layout_json" to "kbd.layout",
        "keyboard_layout_version" to "kbd.layout_version",
        "keyboard_row_count" to "kbd.row_count",
        "log_keystroke_bytes" to "log.keystroke_bytes",
        "monitoring_alert_cooldown_minutes" to "mon.alert_cooldown_minutes",
        "monitoring_default_cpu_threshold" to "mon.default_cpu_threshold",
        "monitoring_default_disk_threshold" to "mon.default_disk_threshold",
        "monitoring_default_memory_threshold" to "mon.default_memory_threshold",
        "monitoring_enabled" to "mon.enabled",
        "monitoring_notifications_enabled" to "mon.notifications_enabled",
        "monitoring_notify_down" to "mon.notify_down",
        "monitoring_notify_recovery" to "mon.notify_recovery",
        "monitoring_run_in_battery_saver" to "mon.run_in_battery_saver",
        "multiplexer_custom_prefix_herdr" to "mux.prefix_herdr",
        "multiplexer_custom_prefix_screen" to "mux.prefix_screen",
        "multiplexer_custom_prefix_tmux" to "mux.prefix_tmux",
        "multiplexer_custom_prefix_zellij" to "mux.prefix_zellij",
        "notification_vibrate" to "notif.vibrate",
        "notifications_enabled" to "notif.enabled",
        "paste_auto_url" to "paste.auto_url",
        "paste_cairnbin_url" to "paste.cairnbin_url",
        "paste_dpaste_url" to "paste.dpaste_url",
        "paste_fallback_url" to "paste.fallback_url",
        "paste_hastebin_url" to "paste.hastebin_url",
        "paste_lenpaste_url" to "paste.lenpaste_url",
        "paste_microbin_url" to "paste.microbin_url",
        "paste_nullpointer_url" to "paste.nullpointer_url",
        "paste_pastebin_api_key" to "paste.pastebin_api_key",
        "paste_pastebin_url" to "paste.pastebin_url",
        "paste_service" to "paste.service",
        "paste_stikked_url" to "paste.stikked_url",
        "paste_termbin_url" to "paste.termbin_url",
        "perf_last_connection_id" to "ui.last_performance_connection",
        "port_knock_enabled_default" to "ssh.port_knock",
        "preferences_last_modified" to "app.last_modified",
        "renewal_reminders_enabled" to "renewal.reminders",
        "security_auto_lock_background" to "security.autolock_background",
        "security_auto_lock_timeout" to "security.autolock_timeout",
        "security_clear_clipboard_timeout" to "security.clipboard_clear",
        "security_lock_enabled" to "security.lock",
        "security_lock_timeout" to "security.lock_timeout",
        "security_password_storage_level" to "security.password_storage",
        "security_screenshot_mode" to "security.screenshots",
        "server_alive_interval" to "ssh.server_alive_interval",
        "sftp_local_saf_tree_uri" to "sftp.local_tree_uri",
        "show_bottom_nav" to "ui.bottom_nav",
        "show_connection_notifications" to "notif.connection",
        "show_error_notifications" to "notif.error",
        "show_file_transfer_notifications" to "notif.file_transfer",
        "show_performance_overlay" to "terminal.performance_overlay",
        "strict_host_key_checking" to "security.strict_host_key",
        "swipe_between_tabs" to "ui.swipe_tabs",
        "sync_certificates" to "sync.items.certificates",
        "sync_cloud_accounts" to "sync.items.cloud_accounts",
        "sync_connections" to "sync.items.connections",
        "sync_containers" to "sync.items.containers",
        "sync_dashboard" to "sync.items.dashboard",
        "sync_domains" to "sync.items.domains",
        "sync_enabled" to "sync.enabled",
        "sync_frequency" to "sync.frequency",
        "sync_groups" to "sync.items.groups",
        "sync_host_keys" to "sync.items.host_keys",
        "sync_hypervisor_accounts" to "sync.items.hypervisor_accounts",
        "sync_hypervisors" to "sync.items.hypervisors",
        "sync_identities" to "sync.items.identities",
        "sync_keys" to "sync.items.keys",
        "sync_last_time" to "sync.last_time",
        "sync_log_max_age_days" to "sync.log_max_age_days",
        "sync_macros" to "sync.items.macros",
        "sync_monitor_slots" to "sync.items.monitor_slots",
        "sync_network_routes" to "sync.items.network_routes",
        "sync_on_change" to "sync.on_change",
        "sync_pane_groups" to "sync.items.pane_groups",
        "sync_port_forwards" to "sync.items.port_forwards",
        "sync_settings" to "sync.items.settings",
        "sync_snippets" to "sync.items.snippets",
        "sync_telnet_hosts" to "sync.items.telnet_hosts",
        "sync_themes" to "sync.items.themes",
        "sync_vnc_hosts" to "sync.items.vnc_hosts",
        "sync_vnc_identities" to "sync.items.vnc_identities",
        "sync_vps_hosts" to "sync.items.vps_hosts",
        "sync_wifi_only" to "sync.wifi_only",
        "sync_workspaces" to "sync.items.workspaces",
        "tab_swipe_edge_dp" to "ui.swipe_edge_dp",
        "tasker_allowed_connections" to "tasker.allowed_connections",
        "tasker_command_timeout" to "tasker.command_timeout",
        "tasker_enabled" to "tasker.enabled",
        "tasker_include_output" to "tasker.include_output",
        "tasker_log_events" to "tasker.log_events",
        "tasker_require_unlock" to "tasker.require_unlock",
        "terminal_bell" to "terminal.bell",
        "terminal_bell_vibrate" to "terminal.bell_vibrate",
        "terminal_bell_visual" to "terminal.bell_visual",
        "terminal_copy_on_select" to "terminal.copy_on_select",
        "terminal_cursor_blink" to "terminal.cursor_blink",
        "terminal_cursor_style" to "terminal.cursor_style",
        "terminal_font" to "terminal.font",
        "terminal_font_size" to "terminal.font_size",
        "terminal_line_spacing" to "terminal.line_spacing",
        "terminal_reverse_scroll" to "terminal.reverse_scroll",
        "terminal_scrollback" to "terminal.scrollback",
        "terminal_theme" to "terminal.theme",
        "terminal_wheel_lines_per_notch" to "terminal.wheel_lines_per_notch",
        "terminal_word_wrap" to "terminal.word_wrap",
        "ui_confirm_tab_close" to "ui.confirm_tab_close",
        "ui_dynamic_colors" to "ui.dynamic_colors",
        "ui_fullscreen_mode" to "ui.fullscreen_mode",
        "ui_last_auth_sub_tab_index" to "ui.last_auth_sub_tab_index",
        "ui_last_backgrounded_at" to "ui.last_backgrounded_at",
        "ui_last_hosts_sub_tab_key" to "ui.last_hosts_sub_tab_key",
        "ui_last_infra_sub_tab_index" to "ui.last_infra_sub_tab_index",
        "ui_last_main_tab_index" to "ui.last_main_tab_index",
        "ui_max_tabs" to "ui.max_tabs",
        "video_recording_include_cast_by_default" to "rec.include_cast",
        "video_recording_quality" to "rec.video_quality",
        "volume_keys_action" to "terminal.volume_keys",
        "volume_keys_font_size" to "terminal.volume_keys_font_size",
        "x11_forwarding_default" to "ssh.x11_forwarding"
    )

    /** The current name of [key]: the same key when it already follows the scheme or was never renamed. */
    fun current(key: String): String = LEGACY_TO_CURRENT[key] ?: key

    /** Stamp of the last completed rename; a file without it still holds the flat names. */
    const val SCHEME_VERSION_KEY = "app.key_scheme"

    const val SCHEME_VERSION = 1
}

/**
 * The one-time move of every shipped preference key to the scheme: each value is copied to its new key with its type
 * kept, the old key is deleted, and the stamp is written last, so an interrupted run repeats safely.
 */
object PreferenceKeyMigration {

    /** Renames the keys of [prefs] when the stamp is missing; returns how many keys moved. */
    fun run(prefs: SharedPreferences): Int {
        if (prefs.getInt(PreferenceKeys.SCHEME_VERSION_KEY, 0) >= PreferenceKeys.SCHEME_VERSION) return 0
        val all = prefs.all
        val edit = prefs.edit()
        var moved = 0
        for ((old, new) in PreferenceKeys.LEGACY_TO_CURRENT) {
            if (!all.containsKey(old)) continue
            // A value the user already set under the new name wins over the flat one
            if (!all.containsKey(new)) put(edit, new, all[old])
            edit.remove(old)
            moved++
        }
        edit.putInt(PreferenceKeys.SCHEME_VERSION_KEY, PreferenceKeys.SCHEME_VERSION)
        edit.apply()
        return moved
    }

    @Suppress("UNCHECKED_CAST")
    private fun put(edit: SharedPreferences.Editor, key: String, value: Any?) {
        when (value) {
            is Boolean -> edit.putBoolean(key, value)
            is String -> edit.putString(key, value)
            is Int -> edit.putInt(key, value)
            is Long -> edit.putLong(key, value)
            is Float -> edit.putFloat(key, value)
            is Set<*> -> edit.putStringSet(key, value as Set<String>)
        }
    }
}

/**
 * Removes persisted preference values that were only copies of their current
 * defaults, leaving actual custom values stored as overrides.
 */
internal object PreferenceDefaultMigration {

    private const val VERSION_KEY = "app.preference_default_state"
    private const val VERSION = 1

    /** Returns the number of default-valued entries removed on the first run. */
    fun run(prefs: SharedPreferences): Int {
        if (prefs.getInt(VERSION_KEY, 0) >= VERSION) return 0

        val edit = prefs.edit()
        var removed = 0
        for ((key, default) in PreferenceRegistry.defaults) {
            if (prefs.contains(key) && matchesDefault(prefs.all[key], default)) {
                edit.remove(key)
                removed++
            }
        }
        edit.putInt(VERSION_KEY, VERSION).apply()
        return removed
    }

    private fun matchesDefault(stored: Any?, default: Any?): Boolean = when (default) {
        is Boolean -> stored == default
        is Int -> stored == default || (stored as? String)?.toIntOrNull() == default
        is Long -> stored == default || (stored as? Int)?.toLong() == default || (stored as? String)?.toLongOrNull() == default
        is String -> stored == default
        is Set<*> -> stored == default
        null -> stored == null
        else -> false
    }
}
