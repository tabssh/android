package io.github.tabssh.sync.merge

import kotlinx.serialization.json.Json
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** The base snapshot's secret hashes: stable, never the plaintext, and absent in snapshots saved before they existed. */
class SyncBaseSnapshotSecretsTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `hash is stable and differs per value`() {
        assertEquals(SecretHashes.of("token-a"), SecretHashes.of("token-a"))
        assertNotEquals(SecretHashes.of("token-a"), SecretHashes.of("token-b"))
        assertEquals(64, SecretHashes.of("token-a").length)
    }

    @Test
    fun `hash does not contain the secret`() {
        assertTrue("token-a" !in SecretHashes.of("token-a"))
    }

    @Test
    fun `a snapshot saved before secret hashes existed still loads`() {
        val old = """{"connections":[],"keys":[],"themes":[],"hostKeys":[]}"""
        assertTrue(json.decodeFromString<SyncBaseSnapshot>(old).secretHashes.isEmpty())
    }

    @Test
    fun `secret hashes survive a round trip`() {
        val snap = SyncBaseSnapshot(secretHashes = mapOf("hypervisor_1" to SecretHashes.of("x")))
        val back = json.decodeFromString<SyncBaseSnapshot>(json.encodeToString(SyncBaseSnapshot.serializer(), snap))
        assertEquals(snap.secretHashes, back.secretHashes)
    }
}
