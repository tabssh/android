package io.github.tabssh.cloud

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GcpRestartPollingTest {
    private val client = GcpComputeClient()

    @Test
    fun `restart polling waits through running and transitional states`() {
        assertFalse(client.isGcpStopComplete("RUNNING"))
        assertFalse(client.isGcpStopComplete("STOPPING"))
        assertFalse(client.isGcpStopComplete("PROVISIONING"))
    }

    @Test
    fun `restart polling completes after the instance has stopped`() {
        assertTrue(client.isGcpStopComplete("STOPPED"))
        assertTrue(client.isGcpStopComplete("TERMINATED"))
    }
}
