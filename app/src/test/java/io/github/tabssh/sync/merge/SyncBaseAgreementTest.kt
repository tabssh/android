package io.github.tabssh.sync.merge

import io.github.tabssh.storage.database.entities.ConnectionProfile
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Test

/** A base recorded before the upload only holds what both sides hold, so a failed upload cannot revert a change. */
class SyncBaseAgreementTest {

    private fun profile(name: String, modifiedAt: Long = 1L) = ConnectionProfile(id = "c1", name = name, host = "h", username = "u", modifiedAt = modifiedAt)

    private fun snapshot(vararg rows: ConnectionProfile, secrets: Map<String, String> = emptyMap()) = SyncBaseSnapshot(connections = rows.toList(), secretHashes = secrets)

    @Test
    fun `an unsent local edit keeps the previous base`() {
        val old = profile("old")
        val result = SyncBaseAgreement.agreed(snapshot(old), snapshot(profile("edited", 2L)), snapshot(old))
        assertEquals(listOf("old"), result.connections.map { it.name })
    }

    @Test
    fun `a row both sides hold becomes the base`() {
        val adopted = profile("adopted", 2L)
        val result = SyncBaseAgreement.agreed(snapshot(profile("old")), snapshot(adopted), snapshot(adopted))
        assertEquals(listOf("adopted"), result.connections.map { it.name })
    }

    @Test
    fun `a local row the peer never had is not recorded`() {
        val result = SyncBaseAgreement.agreed(null, snapshot(profile("new")), snapshot())
        assertTrue(result.connections.isEmpty())
    }

    @Test
    fun `an unsent local delete keeps the previous base`() {
        val old = profile("old")
        val result = SyncBaseAgreement.agreed(snapshot(old), snapshot(), snapshot(old))
        assertEquals(listOf("old"), result.connections.map { it.name })
    }

    @Test
    fun `secret hashes advance only where both sides agree`() {
        val previous = snapshot(secrets = mapOf("changed" to "a", "adopted" to "a"))
        val local = snapshot(secrets = mapOf("changed" to "b", "adopted" to "c", "unsent" to "d"))
        val remote = snapshot(secrets = mapOf("changed" to "a", "adopted" to "c"))
        val result = SyncBaseAgreement.agreed(previous, local, remote)
        assertEquals(mapOf("changed" to "a", "adopted" to "c"), result.secretHashes)
    }
}
