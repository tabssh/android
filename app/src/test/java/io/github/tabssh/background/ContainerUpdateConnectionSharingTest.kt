package io.github.tabssh.background

import io.github.tabssh.storage.database.entities.ContainerHost
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Test

/** A background update check never closes an SSH connection something else is still using. */
class ContainerUpdateConnectionSharingTest {

    @Test
    fun `hosts linked to one connection are checked one after another`() {
        val hosts = listOf(
            ContainerHost(id = 1, name = "docker", linkedConnectionId = "a"),
            ContainerHost(id = 2, name = "incus", linkedConnectionId = "a"),
            ContainerHost(id = 3, name = "other", linkedConnectionId = "b"),
            ContainerHost(id = 4, name = "custom")
        )
        val groups = ContainerUpdateCheckWorker.groupByConnection(hosts).map { group -> group.map { it.id } }
        assertEquals(listOf(listOf(1L, 2L), listOf(3L), listOf(4L)), groups)
    }

    @Test
    fun `a connection taken over by a terminal or a container screen stays open`() {
        assertTrue(ContainerUpdateCheckWorker.mayCloseOwnedConnection(monitoringOnly = true, usedBySession = false))
        assertFalse(ContainerUpdateCheckWorker.mayCloseOwnedConnection(monitoringOnly = false, usedBySession = false))
        assertFalse(ContainerUpdateCheckWorker.mayCloseOwnedConnection(monitoringOnly = true, usedBySession = true))
    }
}
