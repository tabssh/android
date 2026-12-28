package io.github.tabssh.ui.utils

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.github.tabssh.BuildConfig
import io.github.tabssh.R
import io.github.tabssh.update.AppUpdateWorker
import io.github.tabssh.update.AvailableUpdate
import io.github.tabssh.update.ReleaseFeed
import io.github.tabssh.update.UpdateDecision
import io.github.tabssh.utils.logging.Logger
import io.github.tabssh.utils.showErrorSnackbar
import java.io.IOException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import org.json.JSONException

/**
 * The check the user starts from About. It never downloads or installs: a newer build opens in the browser.
 * The F-Droid flavor asks nothing of the release server and opens the app's F-Droid page instead.
 */
object AppUpdatePrompt {

    private const val TAG = "AppUpdatePrompt"
    private const val FDROID_PAGE = "https://f-droid.org/packages/${BuildConfig.APPLICATION_ID}/"

    fun start(activity: AppCompatActivity) {
        if (!AppUpdateWorker.isCheckAllowed()) {
            open(activity, FDROID_PAGE)
            return
        }
        val progress = MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.update_check_title)
            .setMessage(R.string.update_check_checking)
            .setNegativeButton(R.string.cancel, null)
            .create()
        val job = activity.lifecycleScope.launch(start = CoroutineStart.LAZY) {
            try {
                val update = UpdateDecision.newerThanInstalled(
                    BuildConfig.VERSION_NAME,
                    BuildConfig.BUILD_EPOCH,
                    ReleaseFeed.fetch()
                )
                if (update == null) {
                    show(activity, activity.getString(R.string.update_check_current, BuildConfig.VERSION_NAME))
                } else {
                    offer(activity, update)
                }
            } catch (e: IOException) {
                fail(activity, e)
            } catch (e: JSONException) {
                fail(activity, e)
            } finally {
                progress.dismiss()
            }
        }
        progress.setOnDismissListener { job.cancel() }
        progress.show()
        job.start()
    }

    private fun offer(activity: AppCompatActivity, update: AvailableUpdate) {
        val target = UpdateDecision.apkFor(update.assets, Build.SUPPORTED_ABIS.toList()) ?: update.url
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.update_check_title)
            .setMessage(activity.getString(R.string.update_check_available, BuildConfig.VERSION_NAME, update.version))
            .setPositiveButton(R.string.update_check_download) { _, _ -> open(activity, target) }
            .setNegativeButton(R.string.update_check_later, null)
            .show()
    }

    private fun fail(activity: AppCompatActivity, error: Exception) {
        Logger.w(TAG, "Manual update check failed", error)
        show(activity, activity.getString(R.string.update_check_failed, activity.getString(R.string.error_mapper_generic)))
    }

    private fun show(activity: AppCompatActivity, message: String) {
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.update_check_title)
            .setMessage(message)
            .setPositiveButton(R.string.ok, null)
            .show()
    }

    private fun open(activity: AppCompatActivity, url: String) {
        try {
            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: ActivityNotFoundException) {
            Logger.w(TAG, "No app opens $url: ${e.message}")
            activity.showErrorSnackbar(message = activity.getString(R.string.update_check_no_browser))
        }
    }
}
