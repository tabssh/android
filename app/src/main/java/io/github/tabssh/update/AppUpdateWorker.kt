package io.github.tabssh.update

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkRequest
import androidx.work.WorkerParameters
import io.github.tabssh.BuildConfig
import io.github.tabssh.network.SharedHttpClient
import io.github.tabssh.storage.preferences.NamedPreferences
import io.github.tabssh.storage.preferences.PreferenceManager
import io.github.tabssh.utils.NotificationHelper
import io.github.tabssh.utils.logging.Logger
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request

/**
 * Tells the user when a newer build exists on the installed build's own channel (devel follows devel, beta follows
 * beta, stable follows the version tags). It only notifies: the notification opens the release page, the app never
 * downloads or installs anything. The F-Droid flavor never runs it, because the F-Droid client delivers its updates.
 */
class AppUpdateWorker(
    private val appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        if (!isCheckAllowed() || !PreferenceManager.of(appContext).isAppUpdateCheckEnabled()) return Result.success()
        val releases = try {
            fetchReleases()
        } catch (e: IOException) {
            Logger.w(TAG, "Update check failed: ${e.message}")
            return Result.retry()
        } catch (e: org.json.JSONException) {
            Logger.w(TAG, "Update check got an unreadable answer: ${e.message}")
            return Result.success()
        }
        val update = UpdateDecision.newerThanInstalled(BuildConfig.VERSION_NAME, BuildConfig.BUILD_EPOCH, releases)
        val state = NamedPreferences.open(appContext, STATE_FILE)
        if (update == null) {
            NotificationHelper.cancelAppUpdate(appContext)
            return Result.success()
        }
        // One notification per version: the same newer build never re-alerts on the next run
        if (state.getString(KEY_NOTIFIED, null) != update.version) {
            NotificationHelper.notifyAppUpdate(appContext, update.version, update.url)
            state.edit().putString(KEY_NOTIFIED, update.version).apply()
        }
        return Result.success()
    }

    private suspend fun fetchReleases(): List<PublishedRelease> = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(RELEASES_URL)
            .header("Accept", "application/vnd.github+json")
            .build()
        SharedHttpClient.client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            UpdateDecision.parseReleases(response.body?.string() ?: throw IOException("empty body"))
        }
    }

    companion object {
        private const val TAG = "AppUpdateWorker"
        const val WORK_NAME = "app_update_check"
        private const val STATE_FILE = "app_update_state"
        private const val KEY_NOTIFIED = "notified_version"
        private const val RELEASES_URL = "https://api.github.com/repos/tabssh/android/releases?per_page=30"
        private const val INTERVAL_HOURS = 24L
        private const val FDROID_BUILD_TYPE = "fdroid"

        /** False in the F-Droid flavor, whose updates come from the F-Droid client. */
        fun isCheckAllowed(): Boolean = BuildConfig.BUILD_TYPE != FDROID_BUILD_TYPE

        /** Register the daily check, or cancel it when it is off or not allowed in this flavor. */
        fun schedule(context: Context) {
            val work = WorkManager.getInstance(context)
            if (!isCheckAllowed() || !PreferenceManager.of(context).isAppUpdateCheckEnabled()) {
                work.cancelUniqueWork(WORK_NAME)
                NotificationHelper.cancelAppUpdate(context)
                return
            }
            val request = PeriodicWorkRequestBuilder<AppUpdateWorker>(INTERVAL_HOURS, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, WorkRequest.MIN_BACKOFF_MILLIS, TimeUnit.MILLISECONDS)
                .build()
            work.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, request)
        }
    }
}
