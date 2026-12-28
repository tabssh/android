package io.github.tabssh.hypervisor

import io.github.tabssh.hypervisor.libvirt.LibvirtVm
import io.github.tabssh.hypervisor.oci.OciInstance
import io.github.tabssh.hypervisor.proxmox.ProxmoxApiClient
import io.github.tabssh.hypervisor.vmware.VMwareApiClient
import io.github.tabssh.hypervisor.xcpng.XCPngApiClient
import io.github.tabssh.storage.database.entities.HypervisorInventorySnapshot
import org.json.JSONObject

/** Provider keys keep cached rows from one profile dialect out of another. */
internal object HypervisorInventorySnapshotMapper {
    const val PROXMOX = "proxmox"
    const val VMWARE = "vmware"
    const val LIBVIRT = "libvirt"
    const val XCPNG = "xcpng"
    const val OCI = "oci"

    fun fromProxmox(profileId: Long, values: List<ProxmoxApiClient.ProxmoxVM>) = values.mapIndexed { index, vm ->
        row(
            profileId,
            PROXMOX,
            "${vm.node}:${vm.vmid}",
            index,
            JSONObject().apply {
                put("vmid", vm.vmid)
                put("name", vm.name)
                put("node", vm.node)
                put("type", vm.type)
                put("status", vm.status)
                put("cpu", vm.cpu)
                put("maxcpu", vm.maxcpu)
                put("mem", vm.mem)
                put("maxmem", vm.maxmem)
                put("uptime", vm.uptime)
                putNullable("ipAddress", vm.ipAddress)
            }
        )
    }

    fun toProxmox(rows: List<HypervisorInventorySnapshot>) = rows.map { row ->
        val p = JSONObject(row.payloadJson)
        ProxmoxApiClient.ProxmoxVM(p.getInt("vmid"), p.getString("name"), p.getString("node"), p.getString("type"), p.getString("status"), p.getDouble("cpu"), p.getInt("maxcpu"), p.getLong("mem"), p.getLong("maxmem"), p.getLong("uptime"), p.optNullableString("ipAddress"))
    }

    fun fromVmware(profileId: Long, values: List<VMwareApiClient.VMwareVM>) = values.mapIndexed { index, vm ->
        row(
            profileId,
            VMWARE,
            vm.vm,
            index,
            JSONObject().apply {
                put("vm", vm.vm)
                put("name", vm.name)
                put("powerState", vm.powerState)
                put("cpuCount", vm.cpuCount)
                put("memoryMB", vm.memoryMB)
                putNullable("ipAddress", vm.ipAddress)
            }
        )
    }

    fun toVmware(rows: List<HypervisorInventorySnapshot>) = rows.map { row ->
        val p = JSONObject(row.payloadJson)
        VMwareApiClient.VMwareVM(p.getString("vm"), p.getString("name"), p.getString("powerState"), p.getInt("cpuCount"), p.getLong("memoryMB"), p.optNullableString("ipAddress"))
    }

    fun fromLibvirt(profileId: Long, values: List<LibvirtVm>) = values.mapIndexed { index, vm ->
        row(
            profileId,
            LIBVIRT,
            vm.name,
            index,
            JSONObject().apply {
                put("id", vm.id)
                put("name", vm.name)
                put("state", vm.state)
            }
        )
    }

    fun toLibvirt(rows: List<HypervisorInventorySnapshot>) = rows.map { row ->
        val p = JSONObject(row.payloadJson)
        LibvirtVm(p.getInt("id"), p.getString("name"), p.getString("state"))
    }

    fun fromXcpng(profileId: Long, values: List<XCPngApiClient.XenVM>) = values.mapIndexed { index, vm ->
        row(
            profileId,
            XCPNG,
            vm.uuid,
            index,
            JSONObject().apply {
                put("uuid", vm.uuid)
                put("name", vm.name)
                put("powerState", vm.powerState)
                put("memory", vm.memory)
                put("vcpus", vm.vcpus)
                put("isTemplate", vm.isTemplate)
                putNullable("ipAddress", vm.ipAddress)
            }
        )
    }

    fun toXcpng(rows: List<HypervisorInventorySnapshot>) = rows.map { row ->
        val p = JSONObject(row.payloadJson)
        XCPngApiClient.XenVM(p.getString("uuid"), p.getString("name"), p.getString("powerState"), p.getLong("memory"), p.getInt("vcpus"), p.getBoolean("isTemplate"), p.optNullableString("ipAddress"))
    }

    fun fromOci(profileId: Long, values: List<OciInstance>) = values.mapIndexed { index, vm ->
        row(
            profileId,
            OCI,
            vm.id,
            index,
            JSONObject().apply {
                put("id", vm.id)
                put("displayName", vm.displayName)
                put("lifecycleState", vm.lifecycleState)
                putNullable("region", vm.region)
                put("availabilityDomain", vm.availabilityDomain)
                put("compartmentId", vm.compartmentId)
                put("shape", vm.shape)
                put("timeCreated", vm.timeCreated)
                putNullable("publicIp", vm.publicIp)
                putNullable("privateIp", vm.privateIp)
            }
        )
    }

    fun toOci(rows: List<HypervisorInventorySnapshot>) = rows.map { row ->
        val p = JSONObject(row.payloadJson)
        OciInstance(p.getString("id"), p.getString("displayName"), p.getString("lifecycleState"), p.optNullableString("region"), p.getString("availabilityDomain"), p.getString("compartmentId"), p.getString("shape"), p.getString("timeCreated"), p.optNullableString("publicIp"), p.optNullableString("privateIp"))
    }

    private fun row(profileId: Long, provider: String, id: String, index: Int, payload: JSONObject) = HypervisorInventorySnapshot(profileId, provider, id, index, payload.toString(), System.currentTimeMillis())

    private fun JSONObject.putNullable(key: String, value: String?) {
        put(key, value ?: JSONObject.NULL)
    }

    private fun JSONObject.optNullableString(key: String): String? = if (isNull(key)) null else optString(key)
}
