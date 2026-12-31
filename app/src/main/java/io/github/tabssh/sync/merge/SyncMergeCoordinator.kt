package io.github.tabssh.sync.merge

import android.content.Context
import io.github.tabssh.R
import io.github.tabssh.storage.database.TabSSHDatabase
import io.github.tabssh.storage.database.entities.PendingSyncConflictCodec
import io.github.tabssh.sync.data.ApplyResult
import io.github.tabssh.sync.data.SyncDataApplier
import io.github.tabssh.sync.data.SyncDataCollector
import io.github.tabssh.sync.log.SyncLogManager
import io.github.tabssh.sync.models.Conflict
import io.github.tabssh.sync.models.ConflictResolution
import io.github.tabssh.sync.models.SyncDataPackage
import io.github.tabssh.sync.tombstone.TombstoneRecorder
import io.github.tabssh.utils.createUiTextResolver
import io.github.tabssh.utils.uiText

/**
 * Orchestrates the full §9.6 three-way merge on top of the existing apply path.
 *
 * Every enabled user-authored collection is compared by its stable sync
 * identity against the encrypted base. `SyncDataApplier` remains responsible
 * for typed Room writes, natural-key remaps, secret handling, and tombstones.
 */
class SyncMergeCoordinator(private val context: Context) {

    private val uiTextResolver = context.createUiTextResolver()

    private val database = TabSSHDatabase.getDatabase(context)
    private val applier = SyncDataApplier(context)
    private val syncLogManager = SyncLogManager(context)
    private val resolver = ConflictResolver(context, database, syncLogManager)
    private val snapshotStore = SyncBaseSnapshotStore(context)
    private val pendingSyncConflictDao = database.pendingSyncConflictDao()

    /**
     * Result of a merge pass, for logging/telemetry by the caller.
     */
    data class MergeOutcome(
        val totalConflicts: Int,
        val deferredConflicts: Int
    )

    /**
     * Raised when a merge cannot complete safely. The caller must treat this as
     * a failed sync: nothing may be uploaded and the base snapshot must not
     * advance, otherwise the next sync would three-way merge against an
     * ancestor that never actually matched the local database.
     */
    class MergeAbortedException(message: String) : Exception(message)

    /**
     * Apply a downloaded remote package to the local DB via three-way merge.
     *
     * @param remote the decrypted remote sync package
     * @param password sync password; when null there is no persisted base, so
     *        divergent same-key rows are surfaced as first-sync conflicts.
     * @param resolveConflicts foreground hook that shows the resolution dialog
     *        and returns the user's decisions. Null in headless/WorkManager mode,
     *        where a dialog cannot be shown.
     *
     * CancellationException is intentionally never caught here — structured
     * concurrency (WorkManager cancel, activity teardown) must propagate.
     */
    suspend fun merge(
        remote: SyncDataPackage,
        password: String?,
        resolveConflicts: (suspend (List<Conflict>) -> List<ConflictResolution>)? = null
    ): MergeOutcome {
        // Stage the complete local/remote comparison before applying anything.
        val base = password?.let { snapshotStore.load(it) }
        val collector = SyncDataCollector(context)
        val localPackage = collector.collectAll()
        val enabledScopes = collector.enabledSyncScopes()
        val mergePlan = SyncEntityThreeWayMerge.plan(
            base?.entityRows.orEmpty(),
            base?.enabledScopes.orEmpty(),
            localPackage,
            remote,
            enabledScopes
        )
        val conflicts = mergePlan.conflicts

        // A deferred conflict that this merge no longer reports (the user settled it on this
        // device, or the peer caught up) is stale; showing it later would offer a choice that
        // no longer exists and could write back an outdated row.
        val stillConflicted = conflicts.map { it.entityType to it.entityId }.toSet()
        for (row in pendingSyncConflictDao.getAll()) {
            if ((row.entityType to row.entityId) !in stillConflicted) pendingSyncConflictDao.deleteById(row.id)
        }

        val safeRemote = SyncEntityThreeWayMerge.filterRemote(remote, mergePlan, enabledScopes)
        when (val apply = applier.applyAll(safeRemote, base?.secretHashes, forceSelectedRemote = true)) {
            is ApplyResult.Error -> throw MergeAbortedException(uiTextResolver.uiText(R.string.sync_error_apply, apply.message))
            is ApplyResult.Success -> Unit
        }

        // 8. Resolve any conflicts.
        var deferredConflicts = 0
        if (conflicts.isNotEmpty()) {
            when {
                // Foreground: every conflict requires a choice from the user.
                resolveConflicts != null -> {
                    val resolutions = resolveConflicts(conflicts)
                    val applied = resolver.applyResolutions(resolutions)
                    val unresolved = unresolvedConflicts(conflicts, resolutions, applied.failedConflicts)
                    val failedKeys = applied.failedConflicts.map { it.entityType to it.entityId }.toSet()
                    resolutions.filterNot { (it.conflict.entityType to it.conflict.entityId) in failedKeys }
                        .forEach { pendingSyncConflictDao.deleteByEntity(it.conflict.entityType, it.conflict.entityId) }
                    if (unresolved.isNotEmpty()) {
                        deferredConflicts = unresolved.size
                        storePending(unresolved)
                        for (conflict in unresolved) syncLogManager.recordDeferred(conflict)
                    }
                }

                // Headless sync cannot ask the user, so it preserves both sides
                // and records each conflict for the next foreground resolution.
                else -> {
                    deferredConflicts = conflicts.size
                    storePending(conflicts)
                    for (conflict in conflicts) {
                        syncLogManager.recordDeferred(conflict)
                    }
                }
            }
        }

        return MergeOutcome(totalConflicts = conflicts.size, deferredConflicts = deferredConflicts)
    }

    /**
     * Record the whole local state as the base. Call only after it was uploaded, and not for a merge that
     * deferred a conflict.
     */
    suspend fun commitBase(password: String?) {
        if (password != null) snapshotStore.save(localSnapshot(), password)
    }

    private suspend fun localSnapshot(): SyncBaseSnapshot {
        val collector = SyncDataCollector(context)
        val local = collector.collectAll()
        return SyncBaseSnapshot(
            entityRows = SyncEntityThreeWayMerge.snapshotRows(local),
            enabledScopes = collector.enabledSyncScopes(),
            secretHashes = collector.currentSecretHashes()
        )
    }

    /**
     * Persist deferred conflicts, one row per entity: a conflict deferred again by a later sync
     * replaces the earlier row instead of piling up beside it.
     */
    private suspend fun storePending(conflicts: List<Conflict>) {
        for (c in conflicts) pendingSyncConflictDao.deleteByEntity(c.entityType, c.entityId)
        pendingSyncConflictDao.insertAll(conflicts.map { PendingSyncConflictCodec.fromConflict(it) })
    }
}
