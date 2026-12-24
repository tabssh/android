package io.github.tabssh.sync.worker

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import io.github.tabssh.sync.SAFSyncManager
import io.github.tabssh.sync.SyncDownload
import io.github.tabssh.sync.SyncFileStatus
import io.github.tabssh.sync.data.SyncDataCollector
import io.github.tabssh.sync.merge.SyncMergeCoordinator
import io.github.tabssh.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * WorkManager worker for background sync operations using Storage Access Framework
 */
class SyncWorker(
    context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {

    companion object {
        private const val TAG = "SyncWorker"
        const val WORK_NAME = "sync_periodic"
        const val WORK_NAME_ONE_TIME = "sync_one_time"

        // The periodic and immediate one-time syncs are enqueued under
        // different unique-work names, so WorkManager can run both at once.
        // Both mutate the same SAF store, and a concurrent download→apply→
        // upload from two workers can resurrect deletes or lose writes. They
        // run in the same process, so a process-wide lock serializes the
        // actual sync body regardless of how WorkManager schedules them.
        private val syncMutex = Mutex()
    }

    override suspend fun doWork(): Result = syncMutex.withLock {
        Logger.d(TAG, "Starting background sync")

        return@withLock try {
            val syncManager = SAFSyncManager(applicationContext)

            // Check if sync is configured
            if (!syncManager.isConfigured()) {
                Logger.d(TAG, "Sync is not configured, skipping")
                return@withLock Result.success()
            }

            // Check if sync file is accessible
            val fileStatus = syncManager.checkSyncFile()
            if (fileStatus != SyncFileStatus.OK) {
                Logger.w(TAG, "Sync file not accessible: $fileStatus")
                return@withLock if (fileStatus == SyncFileStatus.FILE_NOT_FOUND || fileStatus == SyncFileStatus.ERROR) {
                    Result.retry()
                } else {
                    Result.failure()
                }
            }

            val collector = SyncDataCollector(applicationContext)

            var deferred = 0

            // H6 — two-way sync: pull the peer state and merge it locally
            // BEFORE re-uploading. Without the download+apply step the worker
            // was upload-only, so a second device's changes were never ingested
            // and its deletes were resurrected on the next union upload.
            val remote = syncManager.download()
            when (remote) {
                // The remote file exists but could not be read (IO error, wrong
                // password, corrupt payload). Uploading now would overwrite a
                // peer's data that we simply failed to read, so retry instead.
                is SyncDownload.Failed -> {
                    Logger.e(TAG, "Aborting sync, remote unreadable: ${remote.message}")
                    return@withLock Result.retry()
                }
                // Nothing on the remote yet — safe to seed it from local state.
                is SyncDownload.Empty -> Logger.d(TAG, "Remote sync file is empty, seeding from local state")
                is SyncDownload.Data -> {
                    // §9.6 three-way merge. Headless: no dialog can be shown, so
                    // resolveConflicts is null — SyncMergeCoordinator auto-resolves
                    // when enabled, otherwise keeps local and flags the divergence.
                    val outcome = SyncMergeCoordinator(applicationContext)
                        .merge(remote.payload, syncManager.getEncryptionPassword(), resolveConflicts = null)
                    deferred = outcome.deferredConflicts
                    Logger.d(TAG, "Applied remote sync state (${outcome.totalConflicts} conflict(s), ${outcome.deferredConflicts} deferred)")
                    if (outcome.deferredConflicts > 0) {
                        // Nobody is looking at the Sync screen during a background run, so ask through a notification.
                        val waiting = io.github.tabssh.storage.database.TabSSHDatabase.getDatabase(applicationContext)
                            .pendingSyncConflictDao().getCount()
                        io.github.tabssh.utils.NotificationHelper.notifySyncConflicts(applicationContext, waiting)
                    }
                }
            }

            // Collect the merged local state. collectAll runs the tombstone
            // backstop against the shadow captured at the last successful sync,
            // so deletions since then are emitted in this payload.
            val payload = collector.collectAll()

            // Upload the merged result when it differs from what the file holds.
            val success = syncManager.uploadIfChanged(payload, remote)

            if (success) {
                // The merge base takes the local state only once the remote holds it.
                if (deferred == 0) SyncMergeCoordinator(applicationContext).commitBase(syncManager.getEncryptionPassword())
                // Refresh the shadow baseline only after a successful upload so
                // the next backstop diffs against what we actually persisted.
                collector.snapshotState()
                // Purge only after a successful merge+upload — the payload just uploaded still carried every tombstone.
                collector.purgeExpiredTombstones()
                Logger.d(TAG, "Background sync completed successfully")
                Result.success()
            } else {
                Logger.e(TAG, "Background sync failed")
                Result.retry()
            }
        } catch (e: CancellationException) {
            // WorkManager cancels doWork via coroutine cancellation. Let it
            // propagate so structured concurrency tears the worker down cleanly
            // instead of masquerading the cancellation as a retryable failure.
            throw e
        } catch (e: Exception) {
            Logger.e(TAG, "Background sync error", e)
            Result.retry()
        }
    }
}
