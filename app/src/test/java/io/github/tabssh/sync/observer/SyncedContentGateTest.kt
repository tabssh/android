package io.github.tabssh.sync.observer

import kotlin.test.assertEquals
import kotlinx.coroutines.runBlocking
import org.junit.Test

/** A write that leaves the synced content as it was does not start a sync. */
class SyncedContentGateTest {

    private var content = 1
    private val gate = SyncedContentGate(mapOf("stored_keys" to suspend { content }))

    @Test
    fun `a usage stamp is ignored and a real change is not`() = runBlocking {
        gate.prime()

        assertEquals(emptySet(), gate.changed(setOf("stored_keys")))
        content = 2
        assertEquals(setOf("stored_keys"), gate.changed(setOf("stored_keys")))
        assertEquals(emptySet(), gate.changed(setOf("stored_keys")))
    }

    @Test
    fun `tables without stamps always count`() = runBlocking {
        gate.prime()

        assertEquals(setOf("connections"), gate.changed(setOf("stored_keys", "connections")))
    }
}
