package io.github.tabssh.sync.models

import kotlin.test.assertEquals
import org.junit.Test

class ConflictEntityIdentityTest {

    @Test
    fun `same id in different entity types stays independently conflicted`() {
        val conflicts = listOf(
            Conflict("connection", "same", ConflictType.FIELD_MODIFIED_BOTH_SIDES),
            Conflict("key", "same", ConflictType.FIELD_MODIFIED_BOTH_SIDES)
        )

        assertEquals(
            mapOf("connection" to setOf("same"), "key" to setOf("same")),
            conflictedIdsByEntityType(conflicts)
        )
    }
}
