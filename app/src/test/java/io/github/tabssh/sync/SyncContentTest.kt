package io.github.tabssh.sync

import io.github.tabssh.storage.database.entities.ConnectionProfile
import io.github.tabssh.sync.models.SyncDataPackage
import io.github.tabssh.sync.models.SyncItemCounts
import io.github.tabssh.sync.models.SyncMetadata
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A run that changed nothing must not upload the file again. */
class SyncContentTest {
    private val first = ConnectionProfile(id = "a", name = "a", host = "a.example", username = "u")
    private val second = ConnectionProfile(id = "b", name = "b", host = "b.example", username = "u")

    private fun payload(
        connections: List<ConnectionProfile>,
        version: Long,
        secrets: Map<String, String> = emptyMap()
    ) = SyncDataPackage(
        connections = connections,
        secrets = secrets,
        metadata = SyncMetadata(
            "d",
            "n",
            "m",
            "1",
            version,
            version,
            formatVersion = 1,
            itemCounts = SyncItemCounts()
        )
    )

    @Test
    fun metadataAndRowOrderAreNotContent() {
        assertTrue(sameSyncContent(payload(listOf(first, second), 1), payload(listOf(second, first), 2)))
    }

    @Test
    fun changedRowOrSecretIsContent() {
        val base = payload(listOf(first), 1)
        assertFalse(sameSyncContent(base, payload(listOf(first.copy(name = "x")), 1)))
        assertFalse(sameSyncContent(base, payload(listOf(first), 1, mapOf("conn_pw_a" to "p"))))
    }

    @Test
    fun aRowStampedInTheSameMillisecondStillMatches() {
        // A default of "now" must not vanish from one side of the comparison
        repeat(2_000) {
            val row = ConnectionProfile(id = "a", name = "a", host = "a.example", username = "u")
            assertTrue(sameSyncContent(payload(listOf(row), 1), payload(listOf(row.copy()), 2)))
        }
    }
}
