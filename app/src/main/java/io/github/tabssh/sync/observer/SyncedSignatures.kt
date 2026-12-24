package io.github.tabssh.sync.observer

import io.github.tabssh.storage.database.TabSSHDatabase
import io.github.tabssh.storage.database.entities.ConnectionProfile
import io.github.tabssh.storage.database.entities.ContainerAutoUpdatePolicy
import io.github.tabssh.storage.database.entities.ContainerHost
import io.github.tabssh.storage.database.entities.MonitorSlot
import io.github.tabssh.sync.merge.MergeEngine
import kotlinx.coroutines.flow.first

/** A container host as sync sends it: the update-check clock and usage counter are per device. */
internal fun ContainerHost.forSync(): ContainerHost = copy(lastUpdateCheck = 0, connectionCount = 0)

/** An update policy as sync sends it: what a check found belongs to the device that ran it. */
internal fun ContainerAutoUpdatePolicy.forSync(): ContainerAutoUpdatePolicy = copy(
    lastCheckedAt = 0,
    lastDigestSeen = null,
    pendingUpdateDigest = null,
    composeProject = null
)

/** A monitor slot as sync sends it: what this device observed (up or down, check times) is its own. */
internal fun MonitorSlot.forSync(): MonitorSlot = copy(
    lastCheckedAt = 0,
    lastSeenUp = 0,
    lastNotifiedDownAt = 0,
    lastNotifiedUpAt = 0,
    isCurrentlyDown = false,
    consecutiveFailures = 0
)

/** A connection without its usage stamps: a connect writes them, and they travel with the periodic sync. */
private fun ConnectionProfile.withoutUsage(): ConnectionProfile = copy(connectionCount = 0, lastConnected = 0)

/**
 * The synced content of every table that also holds per-device stamps, for [SyncedContentGate].
 */
internal fun syncedSignatures(database: TabSSHDatabase): Map<String, suspend () -> Int> = mapOf(
    "connections" to {
        database.connectionDao().getAllConnectionsList().map { it.withoutUsage() }.sortedBy { it.id }.hashCode()
    },
    "vnc_hosts" to {
        database.vncHostDao().getAllHostsList().map { it.copy(connectionCount = 0, lastConnected = 0) }.sortedBy { it.id }.hashCode()
    },
    "hypervisors" to {
        database.hypervisorDao().getAllList().map { it.copy(connectionCount = 0, lastConnected = 0) }.sortedBy { it.id }.hashCode()
    },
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
    },
    "monitor_slots" to {
        database.monitorSlotDao().getAllSlots().first().map { it.forSync() }.sortedBy { it.id }.hashCode()
    }
)
