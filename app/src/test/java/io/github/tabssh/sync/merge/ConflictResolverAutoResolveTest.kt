package io.github.tabssh.sync.merge

import io.github.tabssh.storage.database.entities.ConnectionProfile
import io.github.tabssh.sync.models.SyncDataPackage
import io.github.tabssh.sync.models.SyncItemCounts
import io.github.tabssh.sync.models.SyncMetadata
import kotlin.test.assertEquals
import org.junit.Test

/** Timestamp order must not turn a divergent user row into an automatic choice. */
class ConflictResolverAutoResolveTest {

    private fun pkg(vararg connections: ConnectionProfile) = SyncDataPackage(
        connections = connections.toList(),
        metadata = SyncMetadata(
            "d",
            "device",
            "model",
            "version",
            1L,
            1L,
            formatVersion = 1,
            itemCounts = SyncItemCounts()
        )
    )

    private fun connection(host: String, modifiedAt: Long) = ConnectionProfile(
        id = "c1",
        name = "server",
        host = host,
        username = "root",
        createdAt = 1L,
        modifiedAt = modifiedAt
    )

    @Test
    fun `newer remote still becomes an explicit conflict`() {
        val baseRows = SyncEntityThreeWayMerge.snapshotRows(pkg(connection("base", 1L)))
        val plan = SyncEntityThreeWayMerge.plan(
            baseRows = baseRows,
            baseEnabledScopes = setOf("connections"),
            local = pkg(connection("local", 2L)),
            remote = pkg(connection("remote", 3L)),
            enabledScopes = setOf("connections")
        )

        assertEquals(1, plan.conflicts.size)
        assertEquals("base", (plan.conflicts.single().baseEntity as kotlinx.serialization.json.JsonObject)["host"]?.toString()?.trim('"'))
    }
}
