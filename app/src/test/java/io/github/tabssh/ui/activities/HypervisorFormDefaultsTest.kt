package io.github.tabssh.ui.activities

import io.github.tabssh.storage.database.entities.HypervisorType
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Changing the hypervisor type fills in that type's port, but never replaces a port the user typed. */
class HypervisorFormDefaultsTest {

    @Test
    fun `each type has its own port`() {
        assertEquals("8006", HypervisorFormDefaults.portFor(HypervisorType.PROXMOX))
        assertEquals("443", HypervisorFormDefaults.portFor(HypervisorType.XCPNG))
        assertEquals("443", HypervisorFormDefaults.portFor(HypervisorType.VMWARE))
        assertEquals("22", HypervisorFormDefaults.portFor(HypervisorType.LIBVIRT))
        assertNull(HypervisorFormDefaults.portFor(HypervisorType.OCI))
    }

    @Test
    fun `an empty or default port is replaced when the type changes`() {
        assertTrue(HypervisorFormDefaults.replacesPort(""))
        assertTrue(HypervisorFormDefaults.replacesPort("8006"))
        assertTrue(HypervisorFormDefaults.replacesPort("443"))
        assertTrue(HypervisorFormDefaults.replacesPort("22"))
    }

    @Test
    fun `a port the user typed is kept`() {
        assertFalse(HypervisorFormDefaults.replacesPort("2222"))
        assertFalse(HypervisorFormDefaults.replacesPort("8443"))
    }

    @Test
    fun `a saved port survives the spinner showing the saved type`() {
        assertNull(HypervisorFormDefaults.portAfterSelection(0, 0, HypervisorType.PROXMOX, "443"))
    }

    @Test
    fun `changing the type replaces a default port and keeps a typed one`() {
        assertEquals("22", HypervisorFormDefaults.portAfterSelection(0, 3, HypervisorType.LIBVIRT, "8006"))
        assertNull(HypervisorFormDefaults.portAfterSelection(0, 3, HypervisorType.LIBVIRT, "2222"))
    }
}
