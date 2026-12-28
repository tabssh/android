package io.github.tabssh.sync.models

import io.github.tabssh.storage.database.entities.PendingSyncConflictCodec
import kotlin.test.assertEquals
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Test

class PendingSyncConflictCodecTest {

    @Test
    fun `generic conflict retains base local and remote rows`() {
        val conflict = Conflict(
            entityType = "network_route",
            entityId = "r1",
            conflictType = ConflictType.FIELD_MODIFIED_BOTH_SIDES,
            localEntity = buildJsonObject { put("name", "local") },
            remoteEntity = buildJsonObject { put("name", "remote") },
            baseEntity = buildJsonObject { put("name", "base") }
        )

        val restored = PendingSyncConflictCodec.toConflict(PendingSyncConflictCodec.fromConflict(conflict))

        assertEquals(conflict.baseEntity, restored.baseEntity)
        assertEquals(conflict.localEntity, restored.localEntity)
        assertEquals(conflict.remoteEntity, restored.remoteEntity)
    }
}
