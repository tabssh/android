package io.github.tabssh.storage.database.entities

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index

/** Per-device provider-observed inventory, excluded from backup and sync. */
@Entity(
    tableName = "hypervisor_inventory_snapshots",
    primaryKeys = ["profile_id", "resource_id"],
    foreignKeys = [
        ForeignKey(
            entity = HypervisorProfile::class,
            parentColumns = ["id"],
            childColumns = ["profile_id"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index(value = ["profile_id"])]
)
data class HypervisorInventorySnapshot(
    @ColumnInfo(name = "profile_id") val profileId: Long,
    @ColumnInfo(name = "provider") val provider: String,
    @ColumnInfo(name = "resource_id") val resourceId: String,
    @ColumnInfo(name = "position") val position: Int,
    @ColumnInfo(name = "payload_json") val payloadJson: String,
    @ColumnInfo(name = "updated_at") val updatedAt: Long
)
