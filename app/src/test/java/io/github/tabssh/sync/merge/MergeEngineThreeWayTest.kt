package io.github.tabssh.sync.merge

import io.github.tabssh.storage.database.entities.ConnectionProfile
import io.github.tabssh.storage.database.entities.HostKeyEntry
import io.github.tabssh.sync.models.ConflictType
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Pure three-way merge tests (§9.6) — no Android dependencies.
 *
 * These exercise the behaviour the persisted base snapshot unlocks: without a
 * base every divergence silently degrades to last-write-wins (no conflict); with
 * a base, a field edited on both sides is surfaced as a conflict instead of one
 * side being lost. Before the base-snapshot layer existed the base was always
 * empty, so the `withBase_*` cases below could never have produced a conflict.
 */
class MergeEngineThreeWayTest {

    private lateinit var engine: MergeEngine

    @Before
    fun setUp() {
        engine = MergeEngine()
    }

    private fun conn(
        id: String,
        name: String = "server",
        host: String = "example.com",
        username: String = "root",
        modifiedAt: Long = 1_000L
    ) = ConnectionProfile(
        id = id,
        name = name,
        host = host,
        username = username,
        createdAt = 1_000L,
        modifiedAt = modifiedAt
    )

    @Test
    fun `empty base degrades to last-write-wins with no conflicts`() {
        val local = conn("c1", host = "local.example.com", modifiedAt = 2_000L)
        val remote = conn("c1", host = "remote.example.com", modifiedAt = 1_000L)

        val result = engine.mergeConnections(emptyMap(), listOf(local), listOf(remote))

        assertTrue(result.conflicts.isEmpty(), "empty base must not raise conflicts")
        // Newer local wins.
        assertEquals("local.example.com", result.merged.single().host)
    }

    @Test
    fun `base with divergent host edit on both sides raises a field conflict`() {
        val base = conn("c1", host = "base.example.com")
        val local = conn("c1", host = "local.example.com", modifiedAt = 2_000L)
        val remote = conn("c1", host = "remote.example.com", modifiedAt = 3_000L)

        val result = engine.mergeConnections(
            mapOf("c1" to base),
            listOf(local),
            listOf(remote)
        )

        assertEquals(1, result.conflicts.size)
        val conflict = result.conflicts.single()
        assertEquals(ConflictType.FIELD_MODIFIED_BOTH_SIDES, conflict.conflictType)
        assertEquals("host", conflict.field)
        assertEquals("base.example.com", conflict.baseValue)
    }

    @Test
    fun `base with one-sided edit merges cleanly without a conflict`() {
        val base = conn("c1", host = "base.example.com")
        // Local unchanged from base; only remote moved.
        val local = conn("c1", host = "base.example.com", modifiedAt = 1_000L)
        val remote = conn("c1", host = "remote.example.com", modifiedAt = 3_000L)

        val result = engine.mergeConnections(
            mapOf("c1" to base),
            listOf(local),
            listOf(remote)
        )

        assertTrue(result.conflicts.isEmpty(), "one-sided edit is not a conflict")
    }

    @Test
    fun `base present but row deleted locally raises deleted-modified conflict`() {
        val base = conn("c1")
        val remote = conn("c1", host = "remote.example.com", modifiedAt = 3_000L)

        // Local dropped the row; remote still has it and base knew it.
        val result = engine.mergeConnections(
            mapOf("c1" to base),
            emptyList(),
            listOf(remote)
        )

        assertEquals(1, result.conflicts.size)
        assertEquals(ConflictType.DELETED_MODIFIED, result.conflicts.single().conflictType)
    }

    @Test
    fun `identical content on both sides is not a conflict even when the base is stale`() {
        val base = conn("c1", host = "old.example.com", modifiedAt = 1_000L)
        val local = conn("c1", host = "new.example.com", modifiedAt = 2_000L)
        val remote = conn("c1", host = "new.example.com", modifiedAt = 3_000L)

        val result = engine.mergeConnections(mapOf("c1" to base), listOf(local), listOf(remote))

        assertTrue(result.conflicts.isEmpty(), "same content must never be reported as a conflict")
        assertEquals("new.example.com", result.merged.single().host)
    }

    @Test
    fun `different edits on both sides still conflict`() {
        val base = conn("c1", host = "old.example.com", modifiedAt = 1_000L)
        val local = conn("c1", host = "a.example.com", modifiedAt = 2_000L)
        val remote = conn("c1", host = "b.example.com", modifiedAt = 3_000L)

        val result = engine.mergeConnections(mapOf("c1" to base), listOf(local), listOf(remote))

        assertEquals(1, result.conflicts.size)
        assertTrue(result.conflicts.single().autoResolvable, "different timestamps leave a newest-wins decision")
    }

    @Test
    fun `bookkeeping-only difference from base is not reported as an update`() {
        val base = conn("c1", modifiedAt = 1_000L)
        val local = base.copy(lastSyncedAt = 5_000L, syncVersion = 9L, connectionCount = 4)
        val remote = base.copy(lastSyncedAt = 6_000L, syncVersion = 10L, modifiedAt = 2_000L)

        val result = engine.mergeConnections(mapOf("c1" to base), listOf(local), listOf(remote))

        assertTrue(result.updated.isEmpty(), "sync bookkeeping must not trigger a write")
    }

    @Test
    fun `remote host change from base is reported as an update`() {
        val base = conn("c1", host = "10.0.0.1")
        val remote = conn("c1", host = "10.0.0.2", modifiedAt = 2_000L)

        val result = engine.mergeConnections(mapOf("c1" to base), listOf(base), listOf(remote))

        assertEquals("10.0.0.2", result.updated.single().host)
    }

    private fun hostKey(fingerprint: String, modifiedAt: Long = 1_000L) = HostKeyEntry(
        id = "h:22",
        hostname = "h",
        port = 22,
        keyType = "ssh-ed25519",
        publicKey = "pk-$fingerprint",
        fingerprint = fingerprint,
        firstSeen = 1_000L,
        lastVerified = 1_000L,
        modifiedAt = modifiedAt
    )

    @Test
    fun `host key accepted only on this device is kept without a conflict`() {
        val base = hostKey("old")
        val local = hostKey("new", modifiedAt = 2_000L)

        val result = engine.mergeHostKeys(mapOf(base.id to base), listOf(local), listOf(base))

        assertTrue(result.conflicts.isEmpty(), "a local-only key change is not a divergence")
        assertEquals("new", result.merged.single().fingerprint)
    }

    @Test
    fun `host key changed on both devices still conflicts`() {
        val base = hostKey("old")

        val result = engine.mergeHostKeys(
            mapOf(base.id to base),
            listOf(hostKey("mine")),
            listOf(hostKey("theirs"))
        )

        assertEquals(ConflictType.FIELD_MODIFIED_BOTH_SIDES, result.conflicts.single().conflictType)
    }

    @Test
    fun `host key changed only by the peer is never adopted silently`() {
        val base = hostKey("old")

        val result = engine.mergeHostKeys(
            mapOf(base.id to base),
            listOf(base),
            listOf(hostKey("theirs", modifiedAt = 2_000L))
        )

        assertEquals(1, result.conflicts.size)
        assertEquals("old", result.merged.single().fingerprint)
    }
}
