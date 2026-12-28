package io.github.tabssh.sync.models

import kotlin.test.assertEquals
import org.junit.Test

/** Conflict options are independent of local and remote timestamps. */
class ConflictPreselectionTest {

    @Test
    fun `newer side does not reduce conflict to a timestamp winner`() {
        val conflict = Conflict(
            entityType = "network_route",
            entityId = "r1",
            conflictType = ConflictType.FIELD_MODIFIED_BOTH_SIDES,
            localTimestamp = 1_000L,
            remoteTimestamp = 2_000L
        )

        assertEquals(
            listOf(ConflictResolutionOption.KEEP_LOCAL, ConflictResolutionOption.KEEP_REMOTE),
            conflict.getResolutionOptions()
        )
    }
}
