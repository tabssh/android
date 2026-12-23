package io.github.tabssh.sync.observer

import io.github.tabssh.storage.database.TabSSHDatabase
import io.github.tabssh.storage.database.entities.ContainerAutoUpdatePolicy
import io.github.tabssh.storage.database.entities.ContainerHost
import io.github.tabssh.sync.merge.MergeEngine

/** A container host as sync sends it: the update-check clock and usage counter are per device. */
internal fun ContainerHost.forSync(): ContainerHost = copy(lastUpdateCheck = 0, connectionCount = 0)

/** An update policy as sync sends it: what a check found belongs to the device that ran it. */
internal fun ContainerAutoUpdatePolicy.forSync(): ContainerAutoUpdatePolicy = copy(lastCheckedAt = 0, lastDigestSeen = null, pendingUpdateDigest = null)

/**
 * The synced content of every table that also holds per-device stamps, for [SyncedContentGate].
 */
internal fun syncedSignatures(database: TabSSHDatabase): Map<String, suspend () -> Int> = mapOf(
    "host_keys" to {
        database.hostKeyDao().getAllHostKeysList().map { MergeEngine.syncedView(it) }.sortedBy { it.id }.hashCode()
    },
    "stored_keys" to {
        database.keyDao().getAllKeysList().map { MergeEngine.syncedView(it).copy(lastUsed = 0L) }.sortedBy { it.keyId }.hashCode()
    },
    "container_hosts" to {
        database.containerHostDao().getAllList().map { it.forSync() }.sortedBy { it.id }.hashCode()
    },
    "container_auto_update_policies" to {
        database.containerAutoUpdatePolicyDao().getAllList().map { it.forSync() }.sortedBy { it.id }.hashCode()
    }
)
