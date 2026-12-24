package io.github.tabssh.sync.observer

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.github.tabssh.storage.database.TabSSHDatabase
import io.github.tabssh.storage.database.entities.ConnectionProfile
import io.github.tabssh.storage.database.entities.ContainerAutoUpdatePolicy
import io.github.tabssh.storage.database.entities.ContainerHost
import io.github.tabssh.storage.database.entities.MonitorSlot
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** A container update scan only stamps check results, which must not start a sync. */
@RunWith(RobolectricTestRunner::class)
class SyncedSignaturesTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val database = Room.inMemoryDatabaseBuilder(context, TabSSHDatabase::class.java)
        .allowMainThreadQueries()
        .build()
    private val gate = SyncedContentGate(syncedSignatures(database))
    private val tables = setOf("container_hosts", "container_auto_update_policies")

    @After
    fun tearDown() = database.close()

    @Test
    fun checkResultsAreIgnoredAndSettingsAreNot() = runBlocking {
        val hostId = database.containerHostDao().insert(ContainerHost(name = "h"))
        val policyId = database.containerAutoUpdatePolicyDao().insert(
            ContainerAutoUpdatePolicy(containerHostId = hostId, containerNameOrStackName = "web", scope = "container")
        )
        gate.prime()

        database.containerHostDao().updateLastUpdateCheck(hostId, 1_000L)
        database.containerAutoUpdatePolicyDao().updateCheckResult(policyId, 1_000L, "sha256:a")
        database.containerAutoUpdatePolicyDao().updatePendingUpdateDigest(policyId, "sha256:a")
        assertEquals(emptySet<String>(), gate.changed(tables))

        val policy = database.containerAutoUpdatePolicyDao().getById(policyId)!!
        database.containerAutoUpdatePolicyDao().update(policy.copy(autoApplyOverride = true))
        assertEquals(setOf("container_auto_update_policies"), gate.changed(tables))
    }

    @Test
    fun hostChecksAreIgnoredAndMonitorSettingsAreNot() = runBlocking {
        val slot = MonitorSlot(id = "s", connectionId = "c")
        database.monitorSlotDao().insertOrReplace(slot)
        gate.prime()

        database.monitorSlotDao().insertOrReplace(slot.copy(lastCheckedAt = 1_000L, isCurrentlyDown = true))
        assertEquals(emptySet<String>(), gate.changed(setOf("monitor_slots")))

        database.monitorSlotDao().insertOrReplace(slot.copy(enabled = false))
        assertEquals(setOf("monitor_slots"), gate.changed(setOf("monitor_slots")))
    }

    @Test
    fun connectStampsAreIgnoredAndConnectionEditsAreNot() = runBlocking {
        val profile = ConnectionProfile(id = "c", name = "h", host = "example.com", username = "u")
        database.connectionDao().insertConnection(profile)
        gate.prime()

        database.connectionDao().updateLastConnected("c", 1_000L)
        assertEquals(emptySet<String>(), gate.changed(setOf("connections")))

        database.connectionDao().updateConnection(profile.copy(name = "renamed"))
        assertEquals(setOf("connections"), gate.changed(setOf("connections")))
    }
}
