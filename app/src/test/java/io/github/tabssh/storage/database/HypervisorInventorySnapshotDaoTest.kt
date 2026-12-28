package io.github.tabssh.storage.database

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.github.tabssh.hypervisor.HypervisorInventorySnapshotMapper
import io.github.tabssh.hypervisor.libvirt.LibvirtVm
import io.github.tabssh.hypervisor.oci.OciInstance
import io.github.tabssh.hypervisor.proxmox.ProxmoxApiClient
import io.github.tabssh.hypervisor.vmware.VMwareApiClient
import io.github.tabssh.hypervisor.xcpng.XCPngApiClient
import io.github.tabssh.storage.database.entities.HypervisorProfile
import io.github.tabssh.storage.database.entities.HypervisorType
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class HypervisorInventorySnapshotDaoTest {
    @Test
    fun providerModelsRoundTripAndPreserveInventoryOrder() {
        val proxmox = listOf(
            ProxmoxApiClient.ProxmoxVM(101, "first", "node-a", "qemu", "running", 0.5, 4, 100, 200, 10, "10.0.0.1"),
            ProxmoxApiClient.ProxmoxVM(102, "second", "node-a", "qemu", "stopped", 0.0, 2, 0, 100, 0)
        )
        val vmware = VMwareApiClient.VMwareVM("vm-3", "VM", "POWERED_ON", 2, 2048, "10.0.0.3")
        val libvirt = LibvirtVm(-1, "guest", "shut off")
        val xcpng = XCPngApiClient.XenVM("uuid-1", "guest", "Running", 4096, 2, false, "10.0.0.4")
        val oci = OciInstance("ocid-1", "guest", "RUNNING", "us-ashburn-1", "AD-1", "compartment-1", "VM.Standard", "2026-12-27T00:00:00Z", "203.0.113.1", "10.0.0.5")

        assertEquals(proxmox, HypervisorInventorySnapshotMapper.toProxmox(HypervisorInventorySnapshotMapper.fromProxmox(1, proxmox)))
        assertEquals(listOf(vmware), HypervisorInventorySnapshotMapper.toVmware(HypervisorInventorySnapshotMapper.fromVmware(1, listOf(vmware))))
        assertEquals(listOf(libvirt), HypervisorInventorySnapshotMapper.toLibvirt(HypervisorInventorySnapshotMapper.fromLibvirt(1, listOf(libvirt))))
        assertEquals(listOf(xcpng), HypervisorInventorySnapshotMapper.toXcpng(HypervisorInventorySnapshotMapper.fromXcpng(1, listOf(xcpng))))
        assertEquals(listOf(oci), HypervisorInventorySnapshotMapper.toOci(HypervisorInventorySnapshotMapper.fromOci(1, listOf(oci))))
    }

    @Test
    fun replacementAndProfileDeletionCascadeAreScopedToOwningProfile() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            TabSSHDatabase::class.java
        ).build()
        try {
            val firstId = db.hypervisorDao().insert(
                HypervisorProfile(name = "First", type = HypervisorType.PROXMOX, host = "one.test", port = 8006, username = "user")
            )
            val secondId = db.hypervisorDao().insert(
                HypervisorProfile(name = "Second", type = HypervisorType.VMWARE, host = "two.test", port = 443, username = "user")
            )
            val dao = db.hypervisorInventorySnapshotDao()
            val first = HypervisorInventorySnapshotMapper.fromLibvirt(firstId, listOf(LibvirtVm(1, "old", "running")))
            val second = HypervisorInventorySnapshotMapper.fromVmware(secondId, listOf(VMwareApiClient.VMwareVM("vm-2", "kept", "POWERED_OFF", 1, 512)))
            dao.replaceForProfile(firstId, first)
            dao.replaceForProfile(secondId, second)
            dao.replaceForProfile(firstId, HypervisorInventorySnapshotMapper.fromLibvirt(firstId, listOf(LibvirtVm(2, "new", "running"))))

            assertEquals(listOf("new"), HypervisorInventorySnapshotMapper.toLibvirt(dao.getForProfile(firstId, HypervisorInventorySnapshotMapper.LIBVIRT)).map { it.name })
            assertEquals(listOf("kept"), HypervisorInventorySnapshotMapper.toVmware(dao.getForProfile(secondId, HypervisorInventorySnapshotMapper.VMWARE)).map { it.name })

            db.hypervisorDao().deleteById(firstId)
            assertTrue(dao.getForProfile(firstId, HypervisorInventorySnapshotMapper.LIBVIRT).isEmpty())
            assertEquals(1, dao.getForProfile(secondId, HypervisorInventorySnapshotMapper.VMWARE).size)
        } finally {
            db.close()
        }
    }
}
