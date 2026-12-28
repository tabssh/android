package io.github.tabssh.storage.database.entities

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import io.github.tabssh.ssh.auth.AuthType
import kotlinx.serialization.Serializable

/**
 * Identity entity - Reusable credential set
 * Allows users to create named identities with username and authentication method
 * that can be shared across multiple connections
 *
 * Example: "work-admin" identity with username "admin" and specific SSH key
 * can be used for 20 different servers
 */
@Entity(
    tableName = "identities",
    indices = [
        Index("key_id"),
        Index("name")
    ]
)
@Serializable
data class Identity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String = java.util.UUID.randomUUID().toString(),

    @ColumnInfo(name = "name")
    val name: String,

    @ColumnInfo(name = "username")
    val username: String,

    @ColumnInfo(name = "auth_type")
    val authType: AuthType,

    @ColumnInfo(name = "key_id")
    val keyId: String? = null,

    /**
     * Compatibility-only column for databases and sync/backup payloads from
     * pre-Keystore versions. Runtime authentication never reads this value.
     * Startup/import migration moves any legacy value to
     * `SecurePasswordManager` under `identity_{id}` and clears this column.
     * New rows always keep it empty; retain the column for minSdk 24 schema
     * compatibility.
     */
    @ColumnInfo(name = "password")
    val password: String? = "",

    @ColumnInfo(name = "description")
    val description: String? = null,

    @ColumnInfo(name = "created_at")
    val createdAt: Long = System.currentTimeMillis(),

    @ColumnInfo(name = "modified_at")
    val modifiedAt: Long = System.currentTimeMillis(),

    // Sync metadata fields
    @ColumnInfo(name = "last_synced_at")
    val lastSyncedAt: Long? = null,

    @ColumnInfo(name = "sync_version")
    val syncVersion: Int = 1,

    @ColumnInfo(name = "sync_device_id")
    val syncDeviceId: String? = null
) {
    /**
     * Get display name with username
     */
    fun getDisplayName(): String = "$name ($username)"
}
