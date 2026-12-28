package io.github.tabssh.sync.merge

import io.github.tabssh.sync.models.Conflict
import io.github.tabssh.sync.models.ConflictResolution
import io.github.tabssh.sync.models.ConflictResolutionOption
import io.github.tabssh.sync.models.ConflictType
import kotlin.test.assertEquals
import org.junit.Test

class UnresolvedConflictsTest {

    private fun conflict(id: String) = Conflict(
        entityType = "network_route",
        entityId = id,
        conflictType = ConflictType.FIELD_MODIFIED_BOTH_SIDES
    )

    @Test
    fun `unanswered and failed choices remain pending`() {
        val first = conflict("r1")
        val second = conflict("r2")
        val third = conflict("r3")
        val resolutions = listOf(
            ConflictResolution(first, ConflictResolutionOption.KEEP_LOCAL),
            ConflictResolution(second, ConflictResolutionOption.KEEP_REMOTE)
        )

        assertEquals(
            listOf(second, third),
            unresolvedConflicts(listOf(first, second, third), resolutions, listOf(second))
        )
    }
}
