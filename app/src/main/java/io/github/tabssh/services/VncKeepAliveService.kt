package io.github.tabssh.services

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import io.github.tabssh.R
import io.github.tabssh.hypervisor.vnc.VncBackgroundSessionStore
import io.github.tabssh.ui.activities.MainActivity
import io.github.tabssh.utils.NotificationHelper
import io.github.tabssh.utils.PowerLockHelper
import io.github.tabssh.utils.localized
import io.github.tabssh.utils.logging.Logger

/**
 * Foreground service that keeps the process alive while one or more VNC
 * sessions are parked in [VncBackgroundSessionStore].
 *
 * A direct-VNC [io.github.tabssh.hypervisor.console.rfb.RfbClient] is
 * Application-scoped, owned by `TabManager` for the lifetime of its tab. When
 * a tab opts into background parking, `TabTerminalActivity.onStop()` pauses
 * the client via `TabManager.parkBackgroundSessions()`, hands it to
 * [VncBackgroundSessionStore], and starts this service so the OS keeps the
 * process (and therefore the socket + reader thread) alive across activity
 * destruction, app-switch, screen-off, and Doze.
 *
 * This is deliberately leaner than [SSHConnectionService]: a parked RFB client
 * is paused (no framebuffer-update requests outstanding), so there is nothing
 * to monitor or keep alive at the protocol layer beyond preventing the OS from
 * killing the process and letting the WiFi radio sleep. We hold a single
 * partial wake lock and a WiFi lock, both managed by [PowerLockHelper], for as
 * long as any session is parked, mirroring the SSH service's lock names — but not
 * indefinitely: a periodic sweep ([idleSweepRunnable]) fully suspends any
 * session parked past [VncBackgroundSessionStore.DEFAULT_IDLE_TIMEOUT_MS] (10
 * minutes), and the service stops itself once nothing is left parked, so an
 * unattended background VNC session doesn't hold the radio/CPU awake forever.
 */
class VncKeepAliveService : Service() {

    private val powerLocks by lazy {
        PowerLockHelper(
            context = this,
            logTag = TAG,
            wakeLockTag = "TabSSH:VncSession",
            wifiLockTag = "TabSSH:VncWifi"
        )
    }
    private val sweepHandler = android.os.Handler(android.os.Looper.getMainLooper())

    /**
     * Periodically closes any parked session that has exceeded
     * [VncBackgroundSessionStore.DEFAULT_IDLE_TIMEOUT_MS], then re-schedules
     * itself. Stops the service once nothing is left parked — either every
     * session was reclaimed (activity resumed) or swept (idle timeout).
     */
    private val idleSweepRunnable = object : Runnable {
        override fun run() {
            val swept = VncBackgroundSessionStore.sweepIdle(System.currentTimeMillis())
            if (swept.isNotEmpty()) {
                Logger.i(TAG, "Idle-timeout suspended ${swept.size} VNC session(s): $swept")
            }
            if (VncBackgroundSessionStore.isEmpty) {
                Logger.d(TAG, "No parked VNC sessions remain after sweep — stopping")
                stopForegroundAndSelf()
                return
            }
            sweepHandler.postDelayed(this, IDLE_SWEEP_INTERVAL_MS)
        }
    }

    companion object {
        private const val TAG = "VncKeepAliveService"

        // Keep the service-stop delay after an idle session expires within the
        // foreground-service grace period.
        internal const val IDLE_SWEEP_INTERVAL_MS = 30_000L

        // Distinct from NOTIFICATION_ID_SERVICE (1001, SSH FG anchor) and
        // NOTIFICATION_ID_NO_NETWORK (1002). Reserved low-range id for the
        // VNC keep-alive foreground anchor.
        private const val NOTIFICATION_ID = 1003

        const val ACTION_START_SERVICE = "io.github.tabssh.VNC_START_SERVICE"
        const val ACTION_STOP_SERVICE = "io.github.tabssh.VNC_STOP_SERVICE"

        fun startService(context: Context) {
            val intent = Intent(context, VncKeepAliveService::class.java).apply {
                action = ACTION_START_SERVICE
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stopService(context: Context) {
            val intent = Intent(context, VncKeepAliveService::class.java).apply {
                action = ACTION_STOP_SERVICE
            }
            context.startService(intent)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Logger.d(TAG, "onStartCommand: ${intent?.action}")

        // Callers use startForegroundService(), which requires startForeground()
        // within ~5 s of the start request even on the paths that immediately
        // stop again — returning early without it throws
        // ForegroundServiceDidNotStartInTimeException on API 26+.
        startForeground(NOTIFICATION_ID, buildNotification())

        when (intent?.action) {
            ACTION_STOP_SERVICE -> {
                stopForegroundAndSelf()
                return START_NOT_STICKY
            }
        }

        // Nothing parked → no reason to run. Can happen if the last session
        // was reclaimed before this start request was processed.
        if (VncBackgroundSessionStore.isEmpty) {
            Logger.d(TAG, "No parked VNC sessions — stopping")
            stopForegroundAndSelf()
            return START_NOT_STICKY
        }

        powerLocks.acquireWakeLockIndefinite()
        powerLocks.acquireWifiLock()
        // Re-arm the sweep loop rather than stacking a second one: removeCallbacks
        // is a no-op if nothing is scheduled (first start), and collapses any
        // duplicate scheduled run if a new session was parked mid-interval.
        sweepHandler.removeCallbacks(idleSweepRunnable)
        sweepHandler.postDelayed(idleSweepRunnable, IDLE_SWEEP_INTERVAL_MS)
        Logger.i(TAG, "VNC keep-alive foreground service started (${VncBackgroundSessionStore.count} session(s))")

        // NOT_STICKY: if the OS kills the process the parked sessions die with
        // it — there is nothing to restore. The activity restarts the service
        // on its next background/park.
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        Logger.w(TAG, "Foreground-service time limit reached (startId=$startId, type=$fgsType); stopping")
        stopSelf()
    }

    override fun onDestroy() {
        super.onDestroy()
        Logger.d(TAG, "Service destroyed")
        sweepHandler.removeCallbacks(idleSweepRunnable)
        powerLocks.releaseWakeLock()
        powerLocks.releaseWifiLock()
    }

    /**
     * Drop the foreground notification and stop. Every stop path goes through
     * here so the notification never outlives the service.
     */
    private fun stopForegroundAndSelf() {
        // STOP_FOREGROUND_REMOVE is API 24; minSdk is 24, so no fallback needed.
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun buildNotification(): Notification {
        val tapTarget = Intent(this, MainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            tapTarget,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val count = VncBackgroundSessionStore.count
        val text = resources.getQuantityString(R.plurals.vnc_keep_alive_notification, count, count)
        val stopIntent = Intent(this, io.github.tabssh.ui.activities.ConfirmVncKeepAliveStopActivity::class.java)
        val stopPendingIntent = PendingIntent.getActivity(
            this,
            NOTIFICATION_ID,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, NotificationHelper.CHANNEL_SERVICE)
            .setContentTitle(localized(R.string.app_name))
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentIntent(pendingIntent)
            .addAction(0, localized(R.string.vnc_keep_alive_stop_action), stopPendingIntent)
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(false)
            .build()
    }
}
