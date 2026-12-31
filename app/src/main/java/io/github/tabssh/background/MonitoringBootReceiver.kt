package io.github.tabssh.background

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.github.tabssh.TabSSHApplication
import io.github.tabssh.utils.logging.Logger

/**
 * Re-registers enabled periodic workers after device boot or app update.
 *
 * ## Why this is necessary
 *
 * WorkManager persists its work queue in its own Room database and normally
 * survives device reboots on stock Android. However:
 *
 *  - Several OEM ROM layers (Samsung One UI, Xiaomi MIUI, Huawei EMUI, etc.)
 *    aggressively clear the WorkManager DB or kill pending work as part of
 *    their own battery-optimization passes.
 *  - An OS upgrade or app reinstall can wipe the WorkManager DB entirely.
 *  - [MY_PACKAGE_REPLACED] fires after an app update so the new worker
 *    version is registered even if the old work item survived.
 *
 * Each worker's unique-work policy makes these calls safe when its schedule
 * already survived the reboot.
 *
 * ## Permissions required
 *
 * `android.permission.RECEIVE_BOOT_COMPLETED` — declared in AndroidManifest.
 */
class MonitoringBootReceiver : BroadcastReceiver() {

    companion object {
        private const val TAG = "MonitoringBootReceiver"
    }

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED -> {
                val app = context.applicationContext as TabSSHApplication
                val monitoringOn = app.preferencesManager.isMonitoringEnabled()
                if (monitoringOn) {
                    Logger.i(TAG, "Rescheduling host-availability worker after ${intent.action}")
                    HostAvailabilityWorker.schedule(context)
                } else {
                    Logger.d(TAG, "monitoring_enabled=false — not rescheduling")
                }

                val renewalRemindersOn = app.preferencesManager.isRenewalRemindersEnabled()
                if (renewalRemindersOn) {
                    Logger.i(TAG, "Rescheduling renewal-reminder worker after ${intent.action}")
                    RenewalReminderWorker.schedule(context)
                } else {
                    Logger.d(TAG, "renewal_reminders_enabled=false — not rescheduling")
                }

                Logger.i(TAG, "Rescheduling container-update worker after ${intent.action}")
                ContainerUpdateCheckWorker.schedule(context)
                Logger.i(TAG, "Rechecking app-update scheduling after ${intent.action}")
                io.github.tabssh.update.AppUpdateWorker.schedule(context)
                Logger.i(TAG, "Rechecking sync scheduling after ${intent.action}")
                io.github.tabssh.sync.worker.SyncWorkScheduler(context).schedulePeriodicSync()
            }
        }
    }
}
