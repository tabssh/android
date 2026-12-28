package io.github.tabssh.storage.database.entities

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index

/** Per-device cache of provider-observed cloud state; never included in backup or sync. */
@Entity(
    tableName = "cloud_instance_snapshots",
    primaryKeys = ["account_id", "instance_id"],
    foreignKeys = [
        ForeignKey(
            entity = CloudAccount::class,
            parentColumns = ["id"],
            childColumns = ["account_id"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index(value = ["account_id"])]
)
data class CloudInstanceSnapshot(
    @ColumnInfo(name = "account_id") val accountId: String,
    @ColumnInfo(name = "instance_id") val instanceId: String,
    @ColumnInfo(name = "name") val name: String,
    @ColumnInfo(name = "public_ip") val publicIp: String?,
    @ColumnInfo(name = "private_ip") val privateIp: String?,
    @ColumnInfo(name = "status") val status: String,
    @ColumnInfo(name = "raw_status") val rawStatus: String,
    @ColumnInfo(name = "region") val region: String?,
    @ColumnInfo(name = "metadata_json") val metadataJson: String,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
    @ColumnInfo(name = "position") val position: Int
)
