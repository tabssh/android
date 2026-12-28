package io.github.tabssh.storage.database

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.github.tabssh.cloud.CloudInstanceState
import io.github.tabssh.cloud.toCloudInstanceState
import io.github.tabssh.cloud.toSnapshot
import io.github.tabssh.storage.database.entities.CloudAccount
import io.github.tabssh.storage.database.entities.CloudInstanceSnapshot
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class CloudInstanceSnapshotDaoTest {
    @Test
    fun malformedOptionalMetadataDoesNotBlockTheCachedInstance() {
        val snapshot = CloudInstanceSnapshot(
            accountId = "account-1",
            instanceId = "instance-1",
            name = "Test VM",
            publicIp = null,
            privateIp = "10.0.0.1",
            status = "running",
            rawStatus = "RUNNING",
            region = "us-central1",
            metadataJson = "not-json",
            updatedAt = 1L,
            position = 0
        )

        val state = snapshot.toCloudInstanceState()
        assertEquals("instance-1", state.id)
        assertEquals("running", state.status)
        assertTrue(state.metadata.isEmpty())
    }

    @Test
    fun replacementIsAtomicAndAccountDeletionCascadesCacheRows() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            TabSSHDatabase::class.java
        ).build()
        try {
            val account = CloudAccount(id = "account-1", name = "Test", provider = "gcp")
            db.cloudAccountDao().upsert(account)
            val dao = db.cloudInstanceSnapshotDao()
            val first = CloudInstanceState(
                id = "instance-1",
                name = "Old VM",
                ip = "203.0.113.7",
                privateIp = "10.0.0.7",
                status = "running",
                rawStatus = "RUNNING",
                region = "us-central1",
                metadata = mapOf("zone" to "us-central1-a")
            )
            val second = first.copy(id = "instance-2", name = "A second VM")
            dao.replaceForAccount(
                account.id,
                listOf(first.toSnapshot(account.id, 1L, 0), second.toSnapshot(account.id, 1L, 1))
            )
            assertEquals(listOf("instance-1", "instance-2"), dao.getForAccount(account.id).map { it.instanceId })

            dao.replaceForAccount(account.id, listOf(second.toSnapshot(account.id, 2L, 0)))
            val persisted = dao.getForAccount(account.id)
            assertEquals(listOf("instance-2"), persisted.map { it.instanceId })
            assertEquals(second, persisted.single().toCloudInstanceState())
            assertEquals(2L, persisted.single().updatedAt)

            db.cloudAccountDao().delete(account)
            assertTrue(dao.getForAccount(account.id).isEmpty())
        } finally {
            db.close()
        }
    }
}
