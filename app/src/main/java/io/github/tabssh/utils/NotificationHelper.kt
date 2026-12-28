package io.github.tabssh.utils

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import io.github.tabssh.R
import io.github.tabssh.sftp.CancelTransferReceiver
import io.github.tabssh.storage.preferences.PreferenceManager
import io.github.tabssh.ui.activities.MainActivity
import io.github.tabssh.utils.localized
import io.github.tabssh.utils.localizedQuantity
import io.github.tabssh.utils.logging.Logger

/**
 * Notification Helper
 * Manages all app notifications with proper channels for Android 8+.
 *
 * Channel layout:
 * ┌─ ssh_service_v2       — FG service anchor / placeholder (low, silent)
 * ├─ ssh_silent_v3        — per-tab SSH session status (low, silent)
 * ├─ ssh_alerts_v3        — per-host SSH events (high, audible, per-profile gated)
 * ├─ file_transfer_v2     — SFTP progress (low, silent)
 * ├─ errors_v2            — connection errors / auth failures (high, audible)
 * ├─ host_monitoring_v1   — host down/recovery alerts (high, audible)
 * └─ host_metrics_v1      — CPU/mem/disk threshold breaches (default, silent)
 *
 * Notification group keys:
 * - GROUP_SSH_SESSIONS   — groups all per-tab SSH session notifications
 * - GROUP_MONITORING     — groups all monitoring (down/recovery/metric) alerts
 */
object NotificationHelper {

    // ── Notification IDs ──────────────────────────────────────────────────────

    const val NOTIFICATION_ID_SERVICE = 1001
    const val NOTIFICATION_ID_NO_NETWORK = 1002
    const val NOTIFICATION_ID_FGS_BLOCKED = 1003
    const val NOTIFICATION_ID_FILE_TRANSFER = 3001
    const val NOTIFICATION_ID_ERROR = 4001

    // Group summary IDs — must be outside the per-tab (10_000–99_999) and
    // monitoring (200_000–289_999) ranges so they never collide.
    private const val NOTIFICATION_ID_SSH_GROUP = 1000
    private const val NOTIFICATION_ID_MONITORING_GROUP = 199_999
    private const val NOTIFICATION_ID_CONTAINER_UPDATES_AVAILABLE = 299_998
    private const val NOTIFICATION_ID_SYNC_CONFLICTS = 299_997
    private const val NOTIFICATION_ID_CONTAINER_UPDATES_APPLIED = 299_999
    private const val NOTIFICATION_ID_RENEWAL_REMINDERS_GROUP = 399_999

    // Per-tab notifications occupy a dedicated id range. The id is
    // derived from `SSHTab.tabId.hashCode()` so it's stable for the
    // lifetime of any given tab (and so update/cancel can target the
    // right notification without a separate lookup table). Keyed by tab
    // — not profile — so N tabs to the same host get N notifications.
    // Keeps the value positive and outside the constant ids above.
    fun perTabNotificationId(tabId: String): Int = 10_000 + ((tabId.hashCode().toLong() and 0x7FFFFFFFL) % 90_000).toInt()

    // ── Notification group keys ───────────────────────────────────────────────

    // Android notification grouping: child notifications carry setGroup(key);
    // one summary notification carries setGroup(key) + setGroupSummary(true).
    // The OS collapses children under the summary in the notification shade
    // when there are 4+ children (behaviour varies by launcher).
    private const val GROUP_SSH_SESSIONS = "tabssh_ssh_sessions"
    private const val GROUP_MONITORING = "tabssh_monitoring"
    private const val GROUP_RENEWAL_REMINDERS = "tabssh_renewal_reminders"

    // ── Notification channel IDs ──────────────────────────────────────────────

    // Channels are bumped to _v2/_v3 after prior releases to force
    // Android to apply new channel defaults (cached on first creation).

    // Exposed so SSHConnectionService can reference it for its placeholder
    // notification without creating a duplicate private channel.
    internal const val CHANNEL_SERVICE = "ssh_service_v2"

    private const val CHANNEL_FILE_TRANSFER = "file_transfer_v2"
    private const val CHANNEL_ERROR = "errors_v2"

    // Per-tab status (persistent, silent). Default channel for the
    // ongoing per-session notification — never beeps or vibrates.
    private const val CHANNEL_SSH_SILENT = "ssh_silent_v3"

    // Per-host alert (one-shot, audible). Used only when the connection
    // profile's notif_sound_mode / notif_vibrate_mode allow it. The
    // posted notification carries setTimeoutAfter so the OS auto-clears
    // it after a brief window.
    private const val CHANNEL_SSH_ALERTS = "ssh_alerts_v3"

    // Background host monitoring — down/recovery alerts.
    internal const val CHANNEL_HOST_MONITORING = "host_monitoring_v1"

    // Background host metric threshold alerts (CPU/mem/disk).
    internal const val CHANNEL_HOST_METRICS = "host_metrics_v1"

    // Container image update notifications (update available / update applied).
    // The id keeps its `docker_` prefix deliberately: a NotificationChannel id is immutable once
    // registered, and changing it would delete the channel and discard the user's per-channel
    // sound, importance and badge settings. Only the user-visible name and description are reworded.
    internal const val CHANNEL_CONTAINER_UPDATES = "docker_updates_v1"
    internal const val CHANNEL_SYNC_CONFLICTS = "sync_conflicts_v1"

    // Domain/VPS renewal reminders — fired by RenewalReminderWorker when a
    // tracked domain expiration or VPS renewal date falls within its
    // configured reminderDaysBefore window. Same posture as
    // CHANNEL_CONTAINER_UPDATES: background-worker-driven, informational,
    // never an interruption.
    internal const val CHANNEL_RENEWAL_REMINDERS = "renewal_reminders_v1"

    // A newer build exists on the installed build's own release channel; opens the release page
    internal const val CHANNEL_APP_UPDATES = "app_updates_v1"
    private const val APP_UPDATE_NOTIFICATION_ID = 7301

    // Session video recording — the foreground-service anchor while a
    // MediaProjection-backed mp4 (+ optional asciinema .cast) capture is
    // active. Shows elapsed time and a Stop action.
    internal const val CHANNEL_SESSION_RECORDING = "session_recording_v1"

    /**
     * Create all notification channels (Android 8+)
     */
    fun createNotificationChannels(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

            // ── Session Service ───────────────────────────────────────────────────
            // Transient foreground-service anchor. Posted as a silent placeholder
            // ("Starting SSH session…") before the first real per-tab notification
            // is live. Swapped out immediately on first connect; users rarely see
            // this beyond the first half-second of a new connection.
            // Importance LOW: must not surface as a heads-up banner or make noise.
            val serviceChannel = NotificationChannel(
                CHANNEL_SERVICE,
                context.localized(R.string.notif_channel_session_service),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = context.localized(R.string.notif_channel_session_service_desc)
                setShowBadge(false)
                enableVibration(false)
                setSound(null, null)
            }

            // ── File Transfers ────────────────────────────────────────────────────
            // Progress and completion notifications for SFTP uploads and downloads.
            // Ongoing while transfer is in flight; auto-cleared on completion.
            // Importance LOW: progress updates should not interrupt the user.
            val fileTransferChannel = NotificationChannel(
                CHANNEL_FILE_TRANSFER,
                context.localized(R.string.notif_channel_transfers),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = context.localized(R.string.notif_channel_transfers_desc)
                setShowBadge(false)
                enableVibration(false)
                setSound(null, null)
            }

            // ── Connection Errors ─────────────────────────────────────────────────
            // Fired when a connection attempt fails (auth error, network timeout,
            // host key mismatch, etc.). High importance so the user is not left
            // wondering why their session never opened.
            // Importance HIGH: these are actionable failures that need attention.
            val errorChannel = NotificationChannel(
                CHANNEL_ERROR,
                context.localized(R.string.notif_channel_errors),
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = context.localized(R.string.notif_channel_errors_desc)
                setShowBadge(true)
                enableVibration(true)
            }

            // ── Active Sessions ───────────────────────────────────────────────────
            // Persistent per-tab status row ("Connected to host:port-ssh") for
            // every active terminal session. Always present while a session is live;
            // auto-cleared 30 s after disconnect. Never beeps or vibrates — the user
            // controls the foreground service through this notification, not the other
            // way around. Monitoring-only connections (dashboard / HostDetail) are
            // intentionally excluded and will never appear here.
            // Importance LOW: status rows must never interrupt the user.
            val sshSilent = NotificationChannel(
                CHANNEL_SSH_SILENT,
                context.localized(R.string.notif_channel_sessions),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = context.localized(R.string.notif_channel_sessions_desc)
                setShowBadge(false)
                enableVibration(false)
                setSound(null, null)
            }

            // ── Session Alerts ────────────────────────────────────────────────────
            // One-shot audible/vibrating alert for terminal session events (connect,
            // disconnect, unexpected drop). Only fires when the per-connection
            // notif_sound_mode / notif_vibrate_mode setting allows it — defaults to
            // NEVER so most users won't hear anything from this channel.
            // Auto-cleared after 30 s so it doesn't accumulate in the shade.
            // Importance HIGH: the user explicitly opted in, so the alert must be
            // able to beep and vibrate.
            val sshAlerts = NotificationChannel(
                CHANNEL_SSH_ALERTS,
                context.localized(R.string.notif_channel_session_alerts),
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = context.localized(R.string.notif_channel_session_alerts_desc)
                setShowBadge(true)
                enableVibration(true)
            }

            // ── Host Monitoring Alerts ────────────────────────────────────────────
            // Down and recovery alerts for hosts configured in the Multi-host
            // Dashboard. Fires when: a host fails its TCP probe for the first time
            // (notifyHostDown), repeatedly fails after the cooldown window
            // (notifyHostStillDown), or recovers (notifyHostRecovered).
            // Only fires when MonitorSlot.alertOnDown / alertOnRecovery is true.
            // Importance HIGH: an outage alert should surface immediately.
            val hostMonitoring = NotificationChannel(
                CHANNEL_HOST_MONITORING,
                context.localized(R.string.notif_channel_host_monitoring),
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = context.localized(R.string.notif_channel_host_monitoring_desc)
                setShowBadge(true)
                enableVibration(true)
            }

            // ── Performance Alerts ────────────────────────────────────────────────
            // Threshold-breach alerts for CPU, memory, disk, and load average.
            // Fires only when MonitorSlot.enablePerformanceChecks is true AND a live
            // SSH session is already open (no new connections from background).
            // Quieter than the down/recovery channel — sustained high resource usage
            // is worth knowing about but is not the same urgency as a full outage.
            // Importance DEFAULT: shows in the shade but does not interrupt.
            val hostMetrics = NotificationChannel(
                CHANNEL_HOST_METRICS,
                context.localized(R.string.notif_channel_performance),
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = context.localized(R.string.notif_channel_performance_desc)
                setShowBadge(true)
                enableVibration(false)
                setSound(null, null)
            }

            // ── Container Update Alerts ──────────────────────────────────────────────
            // Fired by ContainerUpdateCheckWorker when a registry digest check finds
            // a newer image for a container with an enabled auto-update policy,
            // and when an unattended pull-and-recreate completes (or fails).
            // Importance DEFAULT: worth surfacing, but never an interruption.
            val containerUpdates = NotificationChannel(
                CHANNEL_CONTAINER_UPDATES,
                context.localized(R.string.notif_channel_containers),
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = context.localized(R.string.notif_channel_containers_desc)
                setShowBadge(true)
                enableVibration(false)
                setSound(null, null)
            }

            // A background sync that finds the same item changed on two devices cannot choose for
            // the user, so it asks through this channel. Importance DEFAULT: needs a decision, not urgent.
            val syncConflicts = NotificationChannel(
                CHANNEL_SYNC_CONFLICTS,
                context.localized(R.string.notif_channel_sync_conflicts),
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = context.localized(R.string.notif_channel_sync_conflicts_desc)
                setShowBadge(true)
            }

            // ── Renewal Reminder Alerts ──────────────────────────────────────────────
            // Fired by RenewalReminderWorker when a tracked domain's expiration date
            // or a tracked VPS host's renewal date falls within its configured
            // reminderDaysBefore window. Purely local-DB-driven — not tied to any
            // live session. Importance DEFAULT: worth surfacing, but never an
            // interruption (mirrors CHANNEL_CONTAINER_UPDATES, not the HIGH-importance
            // outage-alert channels).
            val renewalReminders = NotificationChannel(
                CHANNEL_RENEWAL_REMINDERS,
                context.localized(R.string.notif_channel_renewals),
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = context.localized(R.string.notif_channel_renewals_desc)
                setShowBadge(true)
                enableVibration(false)
                setSound(null, null)
            }

            // ── App Updates ───────────────────────────────────────────────────────
            // One informational alert when a newer build exists on this build's channel.
            // Importance DEFAULT, same posture as the container update alerts.
            val appUpdates = NotificationChannel(
                CHANNEL_APP_UPDATES,
                context.localized(R.string.notif_channel_app_updates),
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = context.localized(R.string.notif_channel_app_updates_desc)
                setShowBadge(true)
                enableVibration(false)
                setSound(null, null)
            }

            // ── Session Recording ─────────────────────────────────────────────────
            // Foreground-service anchor while a video (mp4) and/or asciinema (.cast)
            // session recording is in progress. Shows elapsed time + a Stop action.
            // Importance LOW: this is a status/control surface, not an interruption —
            // the recording itself was already an explicit, in-context user action.
            val sessionRecording = NotificationChannel(
                CHANNEL_SESSION_RECORDING,
                context.localized(R.string.notif_channel_recording),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = context.localized(R.string.notif_channel_recording_desc)
                setShowBadge(false)
                enableVibration(false)
                setSound(null, null)
            }

            // Remove the legacy ssh_connection_v2 channel that was registered in an
            // earlier release but never posted to. Its role is covered by
            // ssh_silent_v3 (status) and ssh_alerts_v3 (events). Deleting it removes
            // the dead entry from Android Settings → App notifications.
            notificationManager.deleteNotificationChannel("ssh_connection_v2")

            notificationManager.createNotificationChannels(
                listOf(
                    serviceChannel,
                    fileTransferChannel,
                    errorChannel,
                    sshSilent,
                    sshAlerts,
                    hostMonitoring,
                    hostMetrics,
                    containerUpdates,
                    syncConflicts,
                    renewalReminders,
                    appUpdates,
                    sessionRecording
                )
            )

            Logger.d("NotificationHelper", "Registered 11 notification channels: Session Service, Active Sessions, Session Alerts, File Transfers, Connection Errors, Host Monitoring Alerts, Performance Alerts, Container Update Alerts, Renewal Reminders, App Updates, Session Recording")
        }
    }

    /**
     * Build the persistent per-tab status notification for one SSH tab.
     * Always lives on [CHANNEL_SSH_SILENT]. Caller is responsible for
     * posting (so the SSHConnectionService can use the same Notification
     * object as the foreground anchor via startForeground).
     *
     * Keyed by [tabId] — not by profile — so four tabs (even four tabs to
     * the same host) produce four independent shade entries, each with its
     * own tap-to-navigate and Disconnect action.
     *
     * All SSH session notifications carry [GROUP_SSH_SESSIONS] so Android
     * can collapse them under the group summary notification.
     *
     * Content schema:
     *   - state CONNECTED, tab title set:  "{displayName}" / "{tabTitle} ({protocol})"
     *   - state CONNECTED, no tab title:   "{displayName}" / "{protocol}"
     *   - state CONNECTING:                "{displayName}" / "Connecting…"
     *   - state ERROR:                     "{displayName}" / "Connection error"
     *   - state DISCONNECTED:              "{displayName}" / "Disconnected[ (error)]"
     *
     * Tapping the notification jumps to that exact tab (EXTRA_TAB_ID →
     * TabTerminalActivity.handleIntent switches the pager). CONNECTED
     * notifications also include a "Disconnect" action that launches
     * [ConfirmDisconnectActivity] for a user-confirmed close of that tab.
     */
    fun buildTabStatusNotification(
        context: Context,
        profile: io.github.tabssh.storage.database.entities.ConnectionProfile,
        tabId: String,
        state: io.github.tabssh.ssh.connection.ConnectionState,
        terminalTitle: String?,
        cleanExit: Boolean = true
    ): Notification {
        // Determine the connection type label for the port suffix.
        // Mosh takes precedence over the protocol column (a mosh connection
        // is still SSH underneath but presents as "mosh" to the user).
        val protocol = when {
            profile.moshMode == "on" -> "mosh"
            profile.protocol.equals("telnet", ignoreCase = true) -> "telnet"
            else -> "ssh"
        }
        val title = terminalTitle?.takeIf { it.isNotBlank() }
        // Use the user-facing connection name so the notification reads
        // "Connected to prod server" instead of "Connected to 1.2.3.4:22".
        // getDisplayName() returns `name` if set, otherwise username@host:port.
        val displayName = profile.getDisplayName()
        val (contentTitle, contentText) = when (state) {
            io.github.tabssh.ssh.connection.ConnectionState.CONNECTED ->
                // Show the shell title (OSC 0/2) when available so the user
                // sees e.g. "prod server — bash" after a title-setting shell.
                displayName to (if (title != null) "$title ($protocol)" else protocol)

            io.github.tabssh.ssh.connection.ConnectionState.CONNECTING ->
                displayName to context.localized(R.string.notif_status_connecting)

            io.github.tabssh.ssh.connection.ConnectionState.ERROR ->
                displayName to context.localized(R.string.notif_status_error)

            io.github.tabssh.ssh.connection.ConnectionState.DISCONNECTED ->
                displayName to context.localized(
                    if (cleanExit) R.string.notif_status_disconnected else R.string.notif_status_disconnected_error
                )

            else ->
                displayName to protocol
        }

        val tapTarget = Intent(context, io.github.tabssh.ui.activities.TabTerminalActivity::class.java)
            .apply {
                // EXTRA_TAB_ID makes handleIntent() switch straight to this
                // tab; profile id + auto_connect=false remain as the fallback
                // path if the tab no longer exists when the user taps.
                putExtra(io.github.tabssh.ui.activities.TabTerminalActivity.EXTRA_TAB_ID, tabId)
                putExtra(io.github.tabssh.ui.activities.TabTerminalActivity.EXTRA_CONNECTION_PROFILE_ID, profile.id)
                putExtra(io.github.tabssh.ui.activities.TabTerminalActivity.EXTRA_AUTO_CONNECT, false)
                addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
        // Request code keyed by tabId so each tab's tap intent stays a
        // distinct cached PendingIntent (profile-keyed codes would make
        // same-host tabs overwrite each other's extras).
        val pendingIntent = PendingIntent.getActivity(
            context,
            tabId.hashCode(),
            tapTarget,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val icon = when (state) {
            io.github.tabssh.ssh.connection.ConnectionState.CONNECTED -> R.drawable.ic_connected
            io.github.tabssh.ssh.connection.ConnectionState.CONNECTING -> R.drawable.ic_notification
            io.github.tabssh.ssh.connection.ConnectionState.ERROR -> R.drawable.ic_error
            io.github.tabssh.ssh.connection.ConnectionState.DISCONNECTED -> R.drawable.ic_disconnect
            else -> R.drawable.ic_notification
        }

        val builder = NotificationCompat.Builder(context, CHANNEL_SSH_SILENT)
            .setContentTitle(contentTitle)
            .setContentText(contentText)
            .setSmallIcon(icon)
            .setContentIntent(pendingIntent)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(false)
            // All SSH session notifications share one Android notification group
            // so they collapse together under the group summary.
            .setGroup(GROUP_SSH_SESSIONS)
            .setOngoing(
                state == io.github.tabssh.ssh.connection.ConnectionState.CONNECTED ||
                    state == io.github.tabssh.ssh.connection.ConnectionState.CONNECTING
            )

        // A connected session can disconnect; a connecting session can be cancelled.
        if (state == io.github.tabssh.ssh.connection.ConnectionState.CONNECTED ||
            state == io.github.tabssh.ssh.connection.ConnectionState.CONNECTING
        ) {
            val disconnectPi = buildDisconnectPendingIntent(context, tabId)
            builder.addAction(
                NotificationCompat.Action.Builder(
                    R.drawable.ic_disconnect,
                    context.localized(
                        if (state == io.github.tabssh.ssh.connection.ConnectionState.CONNECTING) {
                            R.string.cancel
                        } else {
                            R.string.notif_action_disconnect
                        }
                    ),
                    disconnectPi
                ).build()
            )
        }

        // For DISCONNECTED, auto-clear after 30s so the user doesn't have
        // to swipe a stale "Disconnected from …" row.
        if (state == io.github.tabssh.ssh.connection.ConnectionState.DISCONNECTED) {
            builder.setTimeoutAfter(30_000L)
            builder.setAutoCancel(true)
        }

        // Safety-net for CONNECTED / CONNECTING: if the service is killed
        // by the OOM killer without running onDestroy(), these ongoing
        // notifications would otherwise linger in the shade forever.
        // The SSHConnectionService heartbeat (every 30s) resets this clock
        // via nm.notify(), so the timeout only fires if the service is
        // actually gone. 20 minutes is ~40 missed heartbeats — ample margin
        // while still not forcing users to manually dismiss stale entries.
        if (state == io.github.tabssh.ssh.connection.ConnectionState.CONNECTED ||
            state == io.github.tabssh.ssh.connection.ConnectionState.CONNECTING
        ) {
            builder.setTimeoutAfter(20 * 60 * 1000L)
        }

        return builder.build()
    }

    /**
     * Build the persistent per-tab status notification for one graphical
     * (VNC or hypervisor-console) tab — the VNC counterpart of
     * [buildTabStatusNotification]. Graphical tabs have no
     * ConnectionProfile, so identity comes from the tab's display title
     * and a protocol label ("vnc" or "spice").
     *
     * Same channel ([CHANNEL_SSH_SILENT] — "Active Sessions"), group,
     * id scheme, tap-to-navigate, Disconnect action (via
     * [ConfirmDisconnectActivity], which resolves graphical tabs too),
     * and timeout safety nets as the SSH variant, so the shade treats
     * every live session uniformly.
     */
    fun buildGraphicalTabStatusNotification(
        context: Context,
        tabId: String,
        displayTitle: String,
        protocolLabel: String,
        state: io.github.tabssh.ssh.connection.ConnectionState
    ): Notification {
        val (contentTitle, contentText) = when (state) {
            io.github.tabssh.ssh.connection.ConnectionState.CONNECTED ->
                displayTitle to protocolLabel

            io.github.tabssh.ssh.connection.ConnectionState.CONNECTING ->
                displayTitle to context.localized(R.string.notif_status_connecting)

            io.github.tabssh.ssh.connection.ConnectionState.ERROR ->
                displayTitle to context.localized(R.string.notif_status_error)

            io.github.tabssh.ssh.connection.ConnectionState.DISCONNECTED ->
                displayTitle to context.localized(R.string.notif_status_disconnected)

            else ->
                displayTitle to protocolLabel
        }

        val tapTarget = Intent(context, io.github.tabssh.ui.activities.TabTerminalActivity::class.java)
            .apply {
                putExtra(io.github.tabssh.ui.activities.TabTerminalActivity.EXTRA_TAB_ID, tabId)
                putExtra(io.github.tabssh.ui.activities.TabTerminalActivity.EXTRA_AUTO_CONNECT, false)
                addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
        val pendingIntent = PendingIntent.getActivity(
            context,
            tabId.hashCode(),
            tapTarget,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val icon = when (state) {
            io.github.tabssh.ssh.connection.ConnectionState.CONNECTED -> R.drawable.ic_connected
            io.github.tabssh.ssh.connection.ConnectionState.ERROR -> R.drawable.ic_error
            io.github.tabssh.ssh.connection.ConnectionState.DISCONNECTED -> R.drawable.ic_disconnect
            else -> R.drawable.ic_notification
        }

        val builder = NotificationCompat.Builder(context, CHANNEL_SSH_SILENT)
            .setContentTitle(contentTitle)
            .setContentText(contentText)
            .setSmallIcon(icon)
            .setContentIntent(pendingIntent)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(false)
            .setGroup(GROUP_SSH_SESSIONS)
            .setOngoing(
                state == io.github.tabssh.ssh.connection.ConnectionState.CONNECTED ||
                    state == io.github.tabssh.ssh.connection.ConnectionState.CONNECTING
            )

        if (state == io.github.tabssh.ssh.connection.ConnectionState.CONNECTED ||
            state == io.github.tabssh.ssh.connection.ConnectionState.CONNECTING
        ) {
            builder.addAction(
                NotificationCompat.Action.Builder(
                    R.drawable.ic_disconnect,
                    context.localized(
                        if (state == io.github.tabssh.ssh.connection.ConnectionState.CONNECTING) {
                            R.string.cancel
                        } else {
                            R.string.notif_action_disconnect
                        }
                    ),
                    buildDisconnectPendingIntent(context, tabId)
                ).build()
            )
        }

        if (state == io.github.tabssh.ssh.connection.ConnectionState.DISCONNECTED) {
            builder.setTimeoutAfter(30_000L)
            builder.setAutoCancel(true)
        }

        // Same OOM-kill safety net as the SSH variant — the service
        // heartbeat re-posts every 30s, resetting this clock.
        if (state == io.github.tabssh.ssh.connection.ConnectionState.CONNECTED ||
            state == io.github.tabssh.ssh.connection.ConnectionState.CONNECTING
        ) {
            builder.setTimeoutAfter(20 * 60 * 1000L)
        }

        return builder.build()
    }

    /**
     * Build the PendingIntent for the "Disconnect" notification action.
     * Launches [ConfirmDisconnectActivity] — a transparent dialog — so the
     * user confirms before the tab's connection is torn down. Tab-scoped:
     * disconnecting one of several tabs to the same host closes only that
     * tab's channel (Issue #163), not its siblings.
     */
    private fun buildDisconnectPendingIntent(context: Context, tabId: String): PendingIntent {
        val intent = Intent(context, io.github.tabssh.ui.activities.ConfirmDisconnectActivity::class.java).apply {
            putExtra(io.github.tabssh.ui.activities.ConfirmDisconnectActivity.EXTRA_TAB_ID, tabId)
            // FLAG_ACTIVITY_NEW_TASK required when starting an Activity from a
            // non-Activity context (notification action fires from the OS).
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        // Use a request code distinct from the tap PendingIntent so Android
        // does not accidentally reuse the wrong cached intent.
        return PendingIntent.getActivity(
            context,
            tabId.hashCode() xor 0x1000,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun buildDisconnectAllPendingIntent(context: Context): PendingIntent {
        val intent = Intent(context, io.github.tabssh.ui.activities.ConfirmDisconnectActivity::class.java).apply {
            putExtra(io.github.tabssh.ui.activities.ConfirmDisconnectActivity.EXTRA_DISCONNECT_ALL, true)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return PendingIntent.getActivity(
            context,
            NOTIFICATION_ID_SSH_GROUP,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    /**
     * Cancel one tab's status notification (no animation, no
     * disconnect-message — just gone). Used for immediate cleanup when a
     * tab is closed or a disconnect is confirmed from the shade. Normal
     * disconnect renders the DISCONNECTED variant which auto-clears.
     */
    fun cancelTabNotification(context: Context, tabId: String) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.cancel(perTabNotificationId(tabId))
    }

    /**
     * Post (or update) the SSH session group summary notification.
     *
     * Android collapses all [GROUP_SSH_SESSIONS] child notifications under
     * this summary in the notification shade once there are multiple active
     * sessions. The summary itself shows a count and taps into MainActivity.
     *
     * Called by [SSHConnectionService] after every per-tab notification
     * render so the count stays accurate. When [connectedCount] is 0 the
     * summary is cancelled instead of posted.
     */
    fun postSshGroupSummary(context: Context, connectedCount: Int) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (connectedCount <= 0) {
            nm.cancel(NOTIFICATION_ID_SSH_GROUP)
            return
        }
        val tapIntent = Intent(context, io.github.tabssh.ui.activities.MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val pi = PendingIntent.getActivity(
            context,
            0,
            tapIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        // "active session(s)" — the count now includes graphical (VNC/
        // console) sessions, not only SSH ones.
        val summary = NotificationCompat.Builder(context, CHANNEL_SSH_SILENT)
            .setContentTitle(context.localized(R.string.app_name))
            .setContentText(
                context.localizedQuantity(R.plurals.notif_active_sessions, connectedCount, connectedCount)
            )
            .setSmallIcon(R.drawable.ic_notification)
            .setContentIntent(pi)
            .setGroup(GROUP_SSH_SESSIONS)
            .setGroupSummary(true)
            .addAction(
                R.drawable.ic_disconnect,
                context.localized(R.string.terminal_menu_disconnect_all),
                buildDisconnectAllPendingIntent(context)
            )
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(false)
            .setOngoing(true)
            // same safety-net as child notifications
            .setTimeoutAfter(20 * 60 * 1000L)
            .build()
        nm.notify(NOTIFICATION_ID_SSH_GROUP, summary)
    }

    /**
     * Per-profile alert mode. Mirrors the int values stored on
     * `ConnectionProfile.notifSoundMode` / `notifVibrateMode`.
     */
    enum class AlertMode {
        NEVER,
        ALWAYS,
        ON_ERROR;

        companion object {
            fun fromInt(v: Int): AlertMode = when (v) {
                1 -> ALWAYS
                2 -> ON_ERROR
                else -> NEVER
            }
        }
    }

    /**
     * Optionally fire an audible/vibrating alert for a host event. Stays
     * out of the user's way: posts a *separate* one-shot on the alerts
     * channel, with a short timeout so it auto-clears. The persistent
     * status notification on the silent channel is unaffected.
     *
     * `isError` controls the ON_ERROR gating — true for non-zero exit
     * status, network drop, auth failure; false for clean exit / connect.
     */
    fun maybeAlertForHost(
        context: Context,
        profile: io.github.tabssh.storage.database.entities.ConnectionProfile,
        message: String,
        isError: Boolean
    ) {
        // Global gates: error events still respect showErrorNotifications();
        // non-error connect/disconnect events respect showConnectionNotifications().
        // The master notifications_enabled toggle is folded into both helpers.
        val prefManager = PreferenceManager(context)
        if (isError) {
            if (!prefManager.showErrorNotifications()) {
                Logger.d("NotificationHelper", "Error notifications disabled, skipping alert")
                return
            }
        } else {
            if (!prefManager.showConnectionNotifications()) {
                Logger.d("NotificationHelper", "Connection notifications disabled, skipping alert")
                return
            }
        }
        val soundMode = AlertMode.fromInt(profile.notifSoundMode)
        val vibMode = AlertMode.fromInt(profile.notifVibrateMode)
        val soundOn = when (soundMode) {
            AlertMode.NEVER -> false
            AlertMode.ALWAYS -> true
            AlertMode.ON_ERROR -> isError
        }
        // Global vibrate toggle suppresses vibration across all per-profile modes;
        // the user can mute system-wide haptics here without touching each profile.
        val globalVibrateOn = prefManager.isNotificationVibrateEnabled()
        val vibOn = globalVibrateOn && when (vibMode) {
            AlertMode.NEVER -> false
            AlertMode.ALWAYS -> true
            AlertMode.ON_ERROR -> isError
        }
        if (!soundOn && !vibOn) return

        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        val tapTarget = Intent(context, io.github.tabssh.ui.activities.TabTerminalActivity::class.java)
            .apply {
                putExtra(io.github.tabssh.ui.activities.TabTerminalActivity.EXTRA_CONNECTION_PROFILE_ID, profile.id)
                addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
        val pendingIntent = PendingIntent.getActivity(
            context,
            // distinct request code from the silent variant
            profile.id.hashCode() xor 0x5A,
            tapTarget,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = NotificationCompat.Builder(context, CHANNEL_SSH_ALERTS)
            .setContentTitle(profile.getDisplayName())
            .setContentText(message)
            .setSmallIcon(if (isError) R.drawable.ic_error else R.drawable.ic_connected)
            .setContentIntent(pendingIntent)
            .setCategory(if (isError) NotificationCompat.CATEGORY_ERROR else NotificationCompat.CATEGORY_STATUS)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setTimeoutAfter(30_000L)

        // The Android channel-importance model means sound + vibration
        // come from the channel by default. We respect the user's per-
        // profile overrides by explicitly suppressing whichever wasn't
        // requested. (Channel is HIGH so both default to ON; we mute the
        // unwanted one to honour the per-profile pref.)
        if (!soundOn) builder.setSound(null)
        if (!vibOn) builder.setVibrate(longArrayOf(0))

        // Use a dedicated 500_000–589_999 range so the alert never collides
        // with any other id family: per-tab (10_000–99_999), host monitoring
        // (200_000–289_999), container updates (300_000–389_999), renewal
        // reminders (400_000–489_999), the group summaries (199_999/299_999/
        // 399_999), or the fixed service ids (1000–4001). Alerts stay
        // host-scoped (one audible ping per host event), so the id derives
        // from profile.id with the same range formula.
        val alertId = 500_000 + ((profile.id.hashCode().toLong() and 0x7FFFFFFFL) % 90_000).toInt()
        nm.notify(alertId, builder.build())
    }

    /**
     * Post a single "monitoring suspended — no network" informational notification.
     *
     * Replaces per-host "unreachable" alerts when the device has lost internet
     * connectivity so the user sees one calm status row instead of one high-
     * importance alert per monitored host. Uses [CHANNEL_SERVICE] (low importance,
     * silent) — this is informational status, not an actionable error.
     *
     * Dismissed automatically by the next successful [HostAvailabilityWorker] run
     * once internet is restored.
     */
    fun postNetworkDownNotification(context: Context) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val tapIntent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val pi = PendingIntent.getActivity(
            context,
            0,
            tapIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notif = NotificationCompat.Builder(context, CHANNEL_SERVICE)
            .setContentTitle(context.localized(R.string.notif_monitoring_suspended_title))
            .setContentText(context.localized(R.string.notif_monitoring_suspended_text))
            .setSmallIcon(R.drawable.ic_notification)
            .setContentIntent(pi)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(false)
            .setOngoing(false)
            .setAutoCancel(true)
            .build()
        nm.notify(NOTIFICATION_ID_NO_NETWORK, notif)
    }

    /**
     * Posted when API 31+ denies a foreground-service start from the
     * background (typically the boot-time port-forward auto-start without a
     * battery-optimization exemption). Sessions keep running degraded — no
     * FGS anchor keeping the process alive — so ask the user to open the
     * app, which promotes the service legally from the foreground.
     */
    fun postFgsBlockedNotification(context: Context) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val tapIntent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val pi = PendingIntent.getActivity(
            context,
            0,
            tapIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notif = NotificationCompat.Builder(context, CHANNEL_SERVICE)
            .setContentTitle(context.localized(R.string.notif_service_blocked_title))
            .setContentText(context.localized(R.string.notif_service_blocked_text))
            .setSmallIcon(R.drawable.ic_notification)
            .setContentIntent(pi)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setOngoing(false)
            .setAutoCancel(true)
            .build()
        nm.notify(NOTIFICATION_ID_FGS_BLOCKED, notif)
    }

    /**
     * Dismiss the "monitoring suspended" notification posted by
     * [postNetworkDownNotification]. Called at the start of a successful
     * [HostAvailabilityWorker] run to clear any stale entry from the previous
     * offline period.
     */
    fun cancelNetworkDownNotification(context: Context) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.cancel(NOTIFICATION_ID_NO_NETWORK)
    }

    /**
     * Show connection error notification
     */
    fun showConnectionError(context: Context, serverName: String, errorMessage: String) {
        // Check if error notifications are enabled
        val prefManager = PreferenceManager(context)
        if (!prefManager.showErrorNotifications()) {
            Logger.d("NotificationHelper", "Error notifications disabled, skipping")
            return
        }

        val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        val pendingIntent = PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_ERROR)
            .setContentTitle(context.localized(R.string.notif_connect_failed_title, serverName))
            .setContentText(errorMessage)
            .setSmallIcon(R.drawable.ic_error)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ERROR)
            .setStyle(NotificationCompat.BigTextStyle().bigText(errorMessage))
            // Auto-clear after 5 minutes — connection errors are actionable
            // in the moment but become noise once the session is retried or
            // abandoned. AutoCancel only fires on tap; the timeout handles
            // the case where the user never opens the notification.
            .setTimeoutAfter(5 * 60 * 1000L)
            .build()

        notificationManager.notify(NOTIFICATION_ID_ERROR, notification)
        Logger.d("NotificationHelper", "Showed connection error notification")
    }

    /**
     * Show file transfer progress notification
     */
    fun showFileTransferProgress(
        context: Context,
        notificationId: Int,
        fileName: String,
        bytesTransferred: Long,
        totalBytes: Long,
        isUpload: Boolean = true,
        transferId: String
    ): Notification? {
        // Check if file transfer notifications are enabled
        val prefManager = PreferenceManager(context)
        if (!prefManager.showFileTransferNotifications()) {
            Logger.d("NotificationHelper", "File transfer notifications disabled, skipping")
            return null
        }

        val progress = if (totalBytes > 0) {
            ((bytesTransferred * 100) / totalBytes).toInt().coerceIn(0, 100)
        } else {
            0
        }
        val cancelIntent = Intent(context, CancelTransferReceiver::class.java).apply {
            putExtra(CancelTransferReceiver.EXTRA_TRANSFER_ID, transferId)
            data = android.net.Uri.parse("tabssh://transfer/cancel/$transferId")
        }
        val cancelPendingIntent = PendingIntent.getBroadcast(
            context,
            notificationId,
            cancelIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_FILE_TRANSFER)
            .setContentTitle(
                context.localized(
                    if (isUpload) R.string.notif_uploading_title else R.string.notif_downloading_title,
                    fileName
                )
            )
            .setContentText(
                context.localized(
                    R.string.notification_transfer_progress_fmt,
                    progress,
                    Format.size(context.localized(), bytesTransferred),
                    Format.size(context.localized(), totalBytes)
                )
            )
            .setSmallIcon(if (isUpload) R.drawable.ic_upload else R.drawable.ic_download)
            .setProgress(100, progress, false)
            .addAction(0, context.getString(R.string.cancel), cancelPendingIntent)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setAutoCancel(false)
            .build()

        val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        notificationManager.notify(notificationId, notification)

        return notification
    }

    /**
     * Show file transfer complete notification
     */
    fun showFileTransferComplete(
        context: Context,
        notificationId: Int,
        fileName: String,
        isUpload: Boolean = true,
        success: Boolean = true
    ) {
        // Check if file transfer notifications are enabled
        val prefManager = PreferenceManager(context)
        if (!prefManager.showFileTransferNotifications()) {
            Logger.d("NotificationHelper", "File transfer notifications disabled, skipping")
            return
        }

        val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        val title = context.localized(
            when {
                isUpload && success -> R.string.notif_upload_complete
                isUpload -> R.string.notif_upload_failed
                success -> R.string.notif_download_complete
                else -> R.string.notif_download_failed
            }
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_FILE_TRANSFER)
            .setContentTitle(title)
            .setContentText(fileName)
            .setSmallIcon(if (success) R.drawable.ic_file else R.drawable.ic_error)
            .setAutoCancel(true)
            .setPriority(if (success) NotificationCompat.PRIORITY_LOW else NotificationCompat.PRIORITY_HIGH)
            .setCategory(if (success) NotificationCompat.CATEGORY_STATUS else NotificationCompat.CATEGORY_ERROR)
            .build()

        notificationManager.notify(notificationId, notification)
        Logger.d("NotificationHelper", "Showed file transfer complete notification: $fileName")
    }

    /**
     * Cancel a specific notification
     */
    fun cancelNotification(context: Context, notificationId: Int) {
        val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        notificationManager.cancel(notificationId)
    }

    // ── Host monitoring notifications ─────────────────────────────────────────

    /**
     * Post a "host is down" alert for a monitored connection.
     * Opens [MultiHostDashboardActivity] on tap.
     */
    fun notifyHostDown(
        context: Context,
        profile: io.github.tabssh.storage.database.entities.ConnectionProfile
    ) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val pi = dashboardPendingIntent(context)
        val n = NotificationCompat.Builder(context, CHANNEL_HOST_MONITORING)
            .setSmallIcon(R.drawable.ic_error)
            .setContentTitle(context.localized(R.string.notif_host_down_title, profile.getDisplayName()))
            .setContentText(context.localized(R.string.notif_host_down_text, profile.host, profile.port))
            .setContentIntent(pi)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ERROR)
            .setGroup(GROUP_MONITORING)
            .build()
        nm.notify(monitoringNotificationId(profile.id, "down"), n)
        postMonitoringGroupSummary(context, nm)
    }

    /**
     * Post a "host recovered" alert for a monitored connection.
     */
    fun notifyHostRecovered(
        context: Context,
        profile: io.github.tabssh.storage.database.entities.ConnectionProfile
    ) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        // Cancel any lingering "down" notification first.
        nm.cancel(monitoringNotificationId(profile.id, "down"))
        val pi = dashboardPendingIntent(context)
        val n = NotificationCompat.Builder(context, CHANNEL_HOST_MONITORING)
            .setSmallIcon(R.drawable.ic_connected)
            .setContentTitle(context.localized(R.string.notif_host_up_title, profile.getDisplayName()))
            .setContentText(context.localized(R.string.notif_host_up_text, profile.host, profile.port))
            .setContentIntent(pi)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setGroup(GROUP_MONITORING)
            .setTimeoutAfter(120_000L)
            .build()
        nm.notify(monitoringNotificationId(profile.id, "up"), n)
        postMonitoringGroupSummary(context, nm)
    }

    /**
     * Post a "still down" repeat alert respecting the configured cooldown.
     * Only called by [HostAvailabilityWorker] after cooldown has elapsed.
     */
    fun notifyHostStillDown(
        context: Context,
        profile: io.github.tabssh.storage.database.entities.ConnectionProfile,
        consecutiveFailures: Int
    ) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val pi = dashboardPendingIntent(context)
        val n = NotificationCompat.Builder(context, CHANNEL_HOST_MONITORING)
            .setSmallIcon(R.drawable.ic_error)
            .setContentTitle(context.localized(R.string.notif_host_still_down_title, profile.getDisplayName()))
            .setContentText(
                context.localizedQuantity(
                    R.plurals.notif_host_still_down_text,
                    consecutiveFailures,
                    profile.host,
                    profile.port,
                    consecutiveFailures
                )
            )
            .setContentIntent(pi)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ERROR)
            .setGroup(GROUP_MONITORING)
            .build()
        nm.notify(monitoringNotificationId(profile.id, "down"), n)
        postMonitoringGroupSummary(context, nm)
    }

    /**
     * Post a metric threshold breach alert (CPU/memory/disk/load).
     * Uses the quieter [CHANNEL_HOST_METRICS] channel to avoid alarm fatigue.
     */
    fun notifyMetricThreshold(
        context: Context,
        profile: io.github.tabssh.storage.database.entities.ConnectionProfile,
        metric: String,
        currentValue: String,
        threshold: String
    ) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val pi = dashboardPendingIntent(context)
        val n = NotificationCompat.Builder(context, CHANNEL_HOST_METRICS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.localized(R.string.notif_threshold_title, profile.getDisplayName(), metric))
            .setContentText(context.localized(R.string.notif_threshold_text, metric, currentValue, threshold))
            .setContentIntent(pi)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setGroup(GROUP_MONITORING)
            .setTimeoutAfter(300_000L)
            .build()
        nm.notify(monitoringNotificationId(profile.id, "metric_$metric"), n)
        postMonitoringGroupSummary(context, nm)
    }

    /** Stable notification ID for a given profile + alert type pair. */
    private fun monitoringNotificationId(profileId: String, type: String): Int {
        val base = 200_000
        return base + (((profileId + type).hashCode().toLong() and 0x7FFFFFFFL) % 90_000).toInt()
    }

    /**
     * Post (or refresh) the monitoring notification group summary.
     *
     * All monitoring alerts ([notifyHostDown], [notifyHostStillDown],
     * [notifyHostRecovered], [notifyMetricThreshold]) carry [GROUP_MONITORING]
     * and call this after posting their child. Android automatically dismisses
     * the summary when all children are dismissed — we never need to cancel it
     * manually; it is always posted alongside a new child.
     */
    private fun postMonitoringGroupSummary(context: Context, nm: NotificationManager) {
        val pi = dashboardPendingIntent(context)
        val summary = NotificationCompat.Builder(context, CHANNEL_HOST_MONITORING)
            .setContentTitle(context.localized(R.string.notif_monitoring_summary_title))
            .setContentText(context.localized(R.string.notif_monitoring_summary_text))
            .setSmallIcon(R.drawable.ic_notification)
            .setContentIntent(pi)
            .setGroup(GROUP_MONITORING)
            .setGroupSummary(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setAutoCancel(true)
            .build()
        nm.notify(NOTIFICATION_ID_MONITORING_GROUP, summary)
    }

    // ── Container update notifications ───────────────────────────────────────────

    /**
     * One notification for every pending container update across all hosts: a single alert,
     * replaced in place each cycle, that opens the Container Updates page.
     */
    fun notifyContainerUpdatesAvailable(context: Context, containers: Int, hosts: Int) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val n = NotificationCompat.Builder(context, CHANNEL_CONTAINER_UPDATES)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.localizedQuantity(R.plurals.container_updates_notification_title, containers, containers))
            .setContentText(context.localizedQuantity(R.plurals.container_updates_notification_text, hosts, hosts))
            .setContentIntent(containerUpdatesPendingIntent(context))
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .build()
        nm.notify(NOTIFICATION_ID_CONTAINER_UPDATES_AVAILABLE, n)
    }

    /** Ask the user to settle sync conflicts a background sync could not decide. */
    fun notifySyncConflicts(context: Context, count: Int) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val intent = Intent(context, io.github.tabssh.ui.activities.SyncSettingsActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val pending = PendingIntent.getActivity(
            context,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val n = NotificationCompat.Builder(context, CHANNEL_SYNC_CONFLICTS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.localizedQuantity(R.plurals.sync_conflicts_notification_title, count, count))
            .setContentText(context.localized(R.string.sync_conflicts_notification_text))
            .setContentIntent(pending)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .build()
        nm.notify(NOTIFICATION_ID_SYNC_CONFLICTS, n)
    }

    fun cancelSyncConflicts(context: Context) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.cancel(NOTIFICATION_ID_SYNC_CONFLICTS)
    }

    /**
     * Keeps the update-available notification true to the pending list between worker runs: gone
     * when nothing is pending, re-counted in place when it is still on screen. It never re-posts a
     * notification the user dismissed, and never alerts (the original post already did).
     */
    fun refreshContainerUpdatesAvailable(context: Context, containers: Int, hosts: Int) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (containers == 0) {
            nm.cancel(NOTIFICATION_ID_CONTAINER_UPDATES_AVAILABLE)
            return
        }
        val showing = nm.activeNotifications.any { it.id == NOTIFICATION_ID_CONTAINER_UPDATES_AVAILABLE }
        if (showing) notifyContainerUpdatesAvailable(context, containers, hosts)
    }

    /** Remove the update-available alert once nothing is pending any more. */
    fun cancelContainerUpdatesAvailable(context: Context) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.cancel(NOTIFICATION_ID_CONTAINER_UPDATES_AVAILABLE)
    }

    /**
     * One notification for the unattended updates of a whole check cycle: how many containers
     * were updated and how many failed, with the first failure's detail when there was one.
     */
    fun notifyContainerUpdatesApplied(context: Context, updated: Int, failed: Int, failure: String?) {
        if (updated == 0 && failed == 0) return
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val res = context.resources
        val title = when {
            failed == 0 -> res.getQuantityString(R.plurals.container_updates_applied_title, updated, updated)
            updated == 0 -> res.getQuantityString(R.plurals.container_updates_failed_title, failed, failed)
            else -> context.localized(R.string.container_updates_applied_mixed_title, updated, failed)
        }
        val n = NotificationCompat.Builder(context, CHANNEL_CONTAINER_UPDATES)
            .setSmallIcon(if (failed == 0) R.drawable.ic_connected else R.drawable.ic_error)
            .setContentTitle(title)
            .apply { failure?.let { setContentText(it) } }
            .setContentIntent(containerUpdatesPendingIntent(context))
            .setAutoCancel(true)
            .setPriority(
                if (failed == 0) NotificationCompat.PRIORITY_DEFAULT else NotificationCompat.PRIORITY_HIGH
            )
            .setCategory(
                if (failed == 0) NotificationCompat.CATEGORY_STATUS else NotificationCompat.CATEGORY_ERROR
            )
            .build()
        nm.notify(NOTIFICATION_ID_CONTAINER_UPDATES_APPLIED, n)
    }

    private fun containerUpdatesPendingIntent(context: Context): PendingIntent {
        val intent = Intent(context, io.github.tabssh.ui.activities.UpdatesOverviewActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return PendingIntent.getActivity(
            context,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    /**
     * Post a renewal-reminder alert for a tracked domain approaching its
     * expiration date. Fired by RenewalReminderWorker; deduped there against
     * [io.github.tabssh.storage.database.entities.Domain.lastReminderSentAt]
     * so this only fires once per renewal date, not once per worker run.
     */
    fun notifyDomainRenewal(context: Context, domainId: String, domainName: String, daysRemaining: Long, sshNames: List<String> = emptyList()) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val pi = trackerPendingIntent(context, isVps = false)
        val text = if (daysRemaining < 0) {
            context.localizedQuantity(R.plurals.renewal_reminder_days_overdue, (-daysRemaining).toInt(), (-daysRemaining).toInt(), domainName)
        } else if (daysRemaining == 0L) {
            context.localized(R.string.notif_domain_expires_today, domainName)
        } else {
            context.localizedQuantity(R.plurals.renewal_reminder_days_remaining, daysRemaining.toInt(), daysRemaining.toInt(), domainName)
        }
        val n = NotificationCompat.Builder(context, CHANNEL_RENEWAL_REMINDERS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.localized(R.string.notif_domain_renewal_title))
            .setContentText(withSshNames(context, text, sshNames))
            .setStyle(NotificationCompat.BigTextStyle().bigText(withSshNames(context, text, sshNames)))
            .setContentIntent(pi)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setGroup(GROUP_RENEWAL_REMINDERS)
            .build()
        nm.notify(renewalReminderNotificationId("domain", domainId), n)
        postRenewalRemindersGroupSummary(context, nm)
    }

    /** Post the one alert for a newer build; tapping it opens the release page in the browser. */
    fun notifyAppUpdate(context: Context, version: String, releaseUrl: String) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val open = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(releaseUrl))
        val pi = PendingIntent.getActivity(
            context,
            APP_UPDATE_NOTIFICATION_ID,
            open,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val text = context.localized(R.string.notif_app_update_text, version)
        val n = NotificationCompat.Builder(context, CHANNEL_APP_UPDATES)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.localized(R.string.notif_app_update_title))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(pi)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
            .build()
        nm.notify(APP_UPDATE_NOTIFICATION_ID, n)
    }

    /** Remove the update alert once the installed build is current. */
    fun cancelAppUpdate(context: Context) {
        (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(APP_UPDATE_NOTIFICATION_ID)
    }

    /**
     * Post a renewal-reminder alert for a tracked VPS host approaching its
     * renewal date. Fired by RenewalReminderWorker; deduped there against
     * [io.github.tabssh.storage.database.entities.VpsHost.lastReminderSentAt]
     * so this only fires once per renewal date, not once per worker run.
     */
    fun notifyVpsRenewal(context: Context, hostId: String, hostname: String, daysRemaining: Long, sshNames: List<String> = emptyList()) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val pi = trackerPendingIntent(context, isVps = true)
        val text = if (daysRemaining < 0) {
            context.localizedQuantity(R.plurals.renewal_reminder_days_overdue, (-daysRemaining).toInt(), (-daysRemaining).toInt(), hostname)
        } else if (daysRemaining == 0L) {
            context.localized(R.string.notif_vps_renews_today, hostname)
        } else {
            context.localizedQuantity(R.plurals.renewal_reminder_days_remaining, daysRemaining.toInt(), daysRemaining.toInt(), hostname)
        }
        val n = NotificationCompat.Builder(context, CHANNEL_RENEWAL_REMINDERS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.localized(R.string.notif_vps_renewal_title))
            .setContentText(withSshNames(context, text, sshNames))
            .setStyle(NotificationCompat.BigTextStyle().bigText(withSshNames(context, text, sshNames)))
            .setContentIntent(pi)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setGroup(GROUP_RENEWAL_REMINDERS)
            .build()
        nm.notify(renewalReminderNotificationId("vps", hostId), n)
        postRenewalRemindersGroupSummary(context, nm)
    }

    /** A reminder names the saved SSH connections that belong to the domain or VPS, so it says which servers are affected. */
    private fun withSshNames(context: Context, text: String, sshNames: List<String>): String = if (sshNames.isEmpty()) text else text + context.localized(R.string.renewal_reminder_ssh_suffix_fmt, sshNames.joinToString(", "))

    /** Stable notification ID for a given entity type + id pair. */
    private fun renewalReminderNotificationId(type: String, id: String): Int {
        val base = 400_000
        return base + ((("$type$id").hashCode().toLong() and 0x7FFFFFFFL) % 90_000).toInt()
    }

    /** Post (or refresh) the renewal reminders notification group summary. */
    private fun postRenewalRemindersGroupSummary(context: Context, nm: NotificationManager) {
        val pi = trackerPendingIntent(context, isVps = false)
        val summary = NotificationCompat.Builder(context, CHANNEL_RENEWAL_REMINDERS)
            .setContentTitle(context.localized(R.string.notif_renewal_summary_title))
            .setContentText(context.localized(R.string.notif_renewal_summary_text))
            .setSmallIcon(R.drawable.ic_notification)
            .setContentIntent(pi)
            .setGroup(GROUP_RENEWAL_REMINDERS)
            .setGroupSummary(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setAutoCancel(true)
            .build()
        nm.notify(NOTIFICATION_ID_RENEWAL_REMINDERS_GROUP, summary)
    }

    private fun trackerPendingIntent(context: Context, isVps: Boolean): PendingIntent {
        val target = if (isVps) {
            io.github.tabssh.ui.activities.VpsTrackerActivity::class.java
        } else {
            io.github.tabssh.ui.activities.DomainTrackerActivity::class.java
        }
        val intent = Intent(context, target)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return PendingIntent.getActivity(
            context,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun mainActivityPendingIntent(context: Context): PendingIntent {
        val intent = Intent(context, io.github.tabssh.ui.activities.MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return PendingIntent.getActivity(
            context,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun dashboardPendingIntent(context: Context): PendingIntent {
        val intent = Intent(context, io.github.tabssh.ui.activities.MultiHostDashboardActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return PendingIntent.getActivity(
            context,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}
