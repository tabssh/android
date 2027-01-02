package io.github.tabssh.storage.preferences

/** Maps shared sync field names to this app's current preference keys. */
object SyncPreferenceKeys {
    private val currentBySyncField = mapOf(
        "notifications_enabled" to "notif.enabled",
        "show_connection_notifications" to "notif.connection",
        "show_error_notifications" to "notif.error",
        "show_file_transfer_notifications" to "notif.file_transfer",
        "notification_vibrate" to "notif.vibrate",
        "monitoring_enabled" to "mon.enabled",
        "monitoring_notifications_enabled" to "mon.notifications_enabled",
        "monitoring_run_in_battery_saver" to "mon.run_in_battery_saver",
        "monitoring_notify_down" to "mon.notify_down",
        "monitoring_notify_recovery" to "mon.notify_recovery",
        "monitoring_alert_cooldown_minutes" to "mon.alert_cooldown_minutes",
        "monitoring_default_cpu_threshold" to "mon.default_cpu_threshold",
        "monitoring_default_memory_threshold" to "mon.default_memory_threshold",
        "monitoring_default_disk_threshold" to "mon.default_disk_threshold"
    )

    /** Returns the local key for a shared sync field, or the input when no mapping is needed. */
    fun current(syncField: String): String = currentBySyncField[syncField] ?: syncField
}
