package io.github.tabssh.hypervisor.proxmox

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for the pure helpers ProxmoxApiClient uses to build request paths
 * and to render server-supplied error text. Both are trust-boundary code: the
 * node name lands in a REST path and the error text lands in a log line and a
 * dialog.
 */
class ProxmoxApiHelpersTest {

    @Test
    fun `encodePathSegment escapes path separators`() {
        assertEquals("pve%2F..%2Fnodes", ProxmoxApiClient.encodePathSegment("pve/../nodes"))
    }

    @Test
    fun `encodePathSegment escapes query and fragment introducers`() {
        assertEquals("a%3Fb%23c", ProxmoxApiClient.encodePathSegment("a?b#c"))
    }

    @Test
    fun `encodePathSegment encodes space as percent20 not plus`() {
        assertEquals("my%20node", ProxmoxApiClient.encodePathSegment("my node"))
    }

    @Test
    fun `encodePathSegment leaves an ordinary node name alone`() {
        assertEquals("pve-01", ProxmoxApiClient.encodePathSegment("pve-01"))
    }

    @Test
    fun `fullUserId appends realm only to a bare username`() {
        assertEquals("admin@pam", ProxmoxApiClient.fullUserId("admin", "pam"))
        assertEquals("admin@pve", ProxmoxApiClient.fullUserId("admin@pve", "pam"))
    }

    @Test
    fun `taskIdFromResponse accepts a UPID and rejects malformed task values`() {
        assertEquals(
            "UPID:pve:00001234:00000001:00000000:qmstart:100:root@pam:",
            ProxmoxApiClient.taskIdFromResponse(
                JSONObject("""{"data":"UPID:pve:00001234:00000001:00000000:qmstart:100:root@pam:"}""")
            )
        )
        assertNull(ProxmoxApiClient.taskIdFromResponse(JSONObject("""{"data":"not-a-task"}""")))
        assertNull(ProxmoxApiClient.taskIdFromResponse(JSONObject("{}")))
    }

    @Test
    fun `snapshot task state requires stopped with OK exit status for success`() {
        assertEquals(
            ProxmoxApiClient.SnapshotTaskState.RUNNING,
            ProxmoxApiClient.snapshotTaskState("running", null)
        )
        assertEquals(
            ProxmoxApiClient.SnapshotTaskState.SUCCEEDED,
            ProxmoxApiClient.snapshotTaskState("stopped", "OK")
        )
        assertEquals(
            ProxmoxApiClient.SnapshotTaskState.FAILED,
            ProxmoxApiClient.snapshotTaskState("stopped", "TASK ERROR: failed")
        )
        assertEquals(
            ProxmoxApiClient.SnapshotTaskState.UNKNOWN,
            ProxmoxApiClient.snapshotTaskState(null, null)
        )
    }

    @Test
    fun `sanitizeServerText replaces control characters with spaces`() {
        assertEquals(
            "first second",
            ProxmoxApiClient.sanitizeServerText("first\nsecond")
        )
    }

    @Test
    fun `sanitizeServerText collapses whitespace runs and trims`() {
        assertEquals("a b", ProxmoxApiClient.sanitizeServerText("  a \t\r\n  b  "))
    }

    @Test
    fun `sanitizeServerText truncates past the bound`() {
        val long = "x".repeat(ProxmoxApiClient.MAX_ERROR_TEXT_LEN + 50)
        val result = ProxmoxApiClient.sanitizeServerText(long)
        assertEquals(ProxmoxApiClient.MAX_ERROR_TEXT_LEN + 1, result.length)
        assertTrue(result.endsWith("…"))
    }

    @Test
    fun `sanitizeServerText maps null and empty to empty`() {
        assertEquals("", ProxmoxApiClient.sanitizeServerText(null))
        assertEquals("", ProxmoxApiClient.sanitizeServerText(""))
    }
}
