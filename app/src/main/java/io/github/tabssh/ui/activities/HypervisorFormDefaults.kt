package io.github.tabssh.ui.activities

import io.github.tabssh.storage.database.entities.HypervisorType

/**
 * What the hypervisor form fills in when its type changes: the type's own port, and which ports count as a
 * default the form may replace (a port the user typed is never replaced).
 */
internal object HypervisorFormDefaults {

    /** The port the type's API or SSH service listens on. */
    fun portFor(type: HypervisorType): String? = when (type) {
        HypervisorType.PROXMOX -> "8006"
        HypervisorType.XCPNG, HypervisorType.VMWARE -> "443"
        HypervisorType.LIBVIRT -> "22"
        else -> null
    }

    /**
     * The port to write when the type spinner reports [position] while the form showed [shownPosition], or null to keep
     * [current]. A spinner also reports the selection a saved profile or a restored form put there; that is not a type
     * change, so the profile's own port stays even when it equals another type's default.
     */
    fun portAfterSelection(shownPosition: Int, position: Int, type: HypervisorType, current: String): String? = portFor(type)?.takeIf { position != shownPosition && replacesPort(current) }

    private val defaultPorts: Set<String> = HypervisorType.values().mapNotNull { portFor(it) }.toSet()

    /** True when [current] is empty or is some type's default, so a type change may put the new type's port there. */
    fun replacesPort(current: String): Boolean = current.isEmpty() || current in defaultPorts
}
