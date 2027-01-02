package io.github.tabssh.sync.merge

import io.github.tabssh.storage.database.entities.ConnectionGroup
import io.github.tabssh.storage.database.entities.ConnectionProfile
import io.github.tabssh.storage.database.entities.NetworkRoute
import io.github.tabssh.storage.database.entities.NetworkRouteType
import io.github.tabssh.storage.database.entities.SyncTombstone
import io.github.tabssh.sync.models.SyncDataPackage
import io.github.tabssh.sync.models.SyncItemCounts
import io.github.tabssh.sync.models.SyncMetadata
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Test

class SyncEntityThreeWayMergeTest {

    private fun pkg(
        connections: List<ConnectionProfile> = emptyList(),
        groups: List<ConnectionGroup> = emptyList(),
        networkRoutes: List<NetworkRoute> = emptyList(),
        tombstones: List<SyncTombstone> = emptyList()
    ) = SyncDataPackage(
        connections = connections,
        groups = groups,
        networkRoutes = networkRoutes,
        tombstones = tombstones,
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

    private fun route(name: String, modifiedAt: Long) = NetworkRoute(
        id = "r1",
        name = name,
        type = NetworkRouteType.PROXY_SOCKS5.name,
        host = "proxy.example",
        port = 1080,
        createdAt = 10L,
        modifiedAt = modifiedAt
    )

    @Test
    fun `remote group id remap does not create a false connection conflict`() {
        val localGroup = ConnectionGroup(id = "local-group", name = "servers", createdAt = 1L, modifiedAt = 1L)
        val remoteGroup = localGroup.copy(id = "remote-group", name = "renamed servers")
        val connection = ConnectionProfile(
            id = "c1",
            name = "server",
            host = "host",
            username = "root",
            groupId = "local-group",
            createdAt = 1L,
            modifiedAt = 1L
        )
        val base = SyncEntityThreeWayMerge.snapshotRows(pkg(connections = listOf(connection), groups = listOf(localGroup)))
        val plan = SyncEntityThreeWayMerge.plan(
            base,
            setOf("connections", "groups"),
            pkg(connections = listOf(connection), groups = listOf(localGroup)),
            pkg(connections = listOf(connection.copy(groupId = "remote-group")), groups = listOf(remoteGroup)),
            setOf("connections", "groups")
        )

        assertTrue(plan.conflicts.isEmpty())
        assertEquals(setOf("local-group"), plan.remoteRowsToApply["group"])
    }

    @Test
    fun `registry covers all user data package collections`() {
        assertEquals(
            setOf(
                "connections", "keys", "themes", "hostKeys", "workspaces", "snippets", "identities",
                "groups", "hypervisors", "certificates", "macros", "monitorSlots", "hypervisorAccounts",
                "vncHosts", "vncIdentities", "cloudAccounts", "preferences", "dashboardConfig",
                "namedPreferenceFiles", "portForwards", "networkRoutes", "containerHosts",
                "registryCredentials", "composeStacks", "singleContainerConfigs", "containerAutoUpdatePolicies",
                "paneGroups", "telnetHosts", "domains", "vpsHosts"
            ),
            SyncEntityThreeWayMerge.descriptors.map { it.packageField }.toSet()
        )
    }

    @Test
    fun `same content has no conflict`() {
        val row = route("proxy", 1L)
        val base = SyncEntityThreeWayMerge.snapshotRows(pkg(networkRoutes = listOf(row)))
        val plan = SyncEntityThreeWayMerge.plan(base, setOf("network_routes"), pkg(networkRoutes = listOf(row)), pkg(networkRoutes = listOf(row)), setOf("network_routes"))

        assertTrue(plan.conflicts.isEmpty())
        assertTrue(plan.remoteRowsToApply["network_route"].orEmpty().isEmpty())
    }

    @Test
    fun `different edits on both sides conflict regardless of timestamp`() {
        val base = SyncEntityThreeWayMerge.snapshotRows(pkg(networkRoutes = listOf(route("base", 1L))))
        val plan = SyncEntityThreeWayMerge.plan(
            base,
            setOf("network_routes"),
            pkg(networkRoutes = listOf(route("local", 2L))),
            pkg(networkRoutes = listOf(route("remote", 3L))),
            setOf("network_routes")
        )

        assertEquals(1, plan.conflicts.size)
        assertEquals("network_route", plan.conflicts.single().entityType)
        assertTrue(plan.remoteRowsToApply["network_route"].orEmpty().isEmpty())
    }

    @Test
    fun `one-sided remote edit is applied`() {
        val base = SyncEntityThreeWayMerge.snapshotRows(pkg(networkRoutes = listOf(route("base", 1L))))
        val plan = SyncEntityThreeWayMerge.plan(
            base,
            setOf("network_routes"),
            pkg(networkRoutes = listOf(route("base", 1L))),
            pkg(networkRoutes = listOf(route("remote", 2L))),
            setOf("network_routes")
        )

        assertTrue(plan.conflicts.isEmpty())
        assertEquals(setOf("r1"), plan.remoteRowsToApply["network_route"])
    }

    @Test
    fun `remote deletion is a conflict against a local edit`() {
        val base = SyncEntityThreeWayMerge.snapshotRows(pkg(networkRoutes = listOf(route("base", 1L))))
        val plan = SyncEntityThreeWayMerge.plan(
            base,
            setOf("network_routes"),
            pkg(networkRoutes = listOf(route("local", 2L))),
            pkg(tombstones = listOf(SyncTombstone("network_route", "r1", 3L, "remote"))),
            setOf("network_routes")
        )

        assertEquals(1, plan.conflicts.size)
        assertEquals(null, plan.conflicts.single().remoteEntity)
    }

    @Test
    fun `disabled scope does not compare or apply remote rows`() {
        val base = SyncEntityThreeWayMerge.snapshotRows(pkg(networkRoutes = listOf(route("base", 1L))))
        val plan = SyncEntityThreeWayMerge.plan(
            base,
            setOf("network_routes"),
            pkg(networkRoutes = listOf(route("local", 2L))),
            pkg(networkRoutes = listOf(route("remote", 3L))),
            emptySet()
        )

        assertTrue(plan.conflicts.isEmpty())
        assertTrue(plan.remoteRowsToApply["network_route"].orEmpty().isEmpty())
    }
}
