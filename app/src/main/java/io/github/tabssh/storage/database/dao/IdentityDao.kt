package io.github.tabssh.storage.database.dao

import androidx.room.*
import io.github.tabssh.storage.database.entities.Identity
import kotlinx.coroutines.flow.Flow

/**
 * DAO for Identity entity
 * Provides database access for reusable credential identities
 */
@Dao
interface IdentityDao {

    @Query("SELECT * FROM identities ORDER BY name ASC")
    fun getAllIdentities(): Flow<List<Identity>>

    @Query("SELECT * FROM identities ORDER BY name ASC")
    suspend fun getAllIdentitiesList(): List<Identity>

    @Query("SELECT * FROM identities WHERE id = :identityId")
    suspend fun getIdentityById(identityId: String): Identity?

    @Query("SELECT * FROM identities WHERE name = :name LIMIT 1")
    suspend fun getIdentityByName(name: String): Identity?

    @Query("SELECT * FROM identities WHERE username = :username LIMIT 1")
    suspend fun getIdentityByUsername(username: String): Identity?

    /** Legacy rows are read only by the startup migration that moves passwords to Keystore. */
    @Query("SELECT * FROM identities WHERE password IS NOT NULL AND password != ''")
    suspend fun getIdentitiesWithLegacyPasswords(): List<Identity>

    /** Clear a migrated value only if it has not changed since it was read. */
    @Query("UPDATE identities SET password = '' WHERE id = :identityId AND password = :expectedPassword")
    suspend fun clearLegacyPassword(identityId: String, expectedPassword: String): Int

    /** Normalize pre-compatibility nulls without touching any non-empty secret. */
    @Query("UPDATE identities SET password = '' WHERE password IS NULL")
    suspend fun normalizeEmptyPasswords()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(identity: Identity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(identities: List<Identity>)

    @Update
    suspend fun update(identity: Identity)

    @Delete
    suspend fun delete(identity: Identity)

    @Query("DELETE FROM identities WHERE id = :identityId")
    suspend fun deleteById(identityId: String)

    @Query("DELETE FROM identities")
    suspend fun deleteAll()

    @Query("SELECT COUNT(*) FROM identities")
    suspend fun getIdentityCount(): Int

    /**
     * Clear key_id on all identities that reference the deleted key.
     * Called inside a transaction by AuthKeysFragment.deleteSshKey.
     */
    @Query("UPDATE identities SET key_id = NULL WHERE key_id = :keyId")
    suspend fun clearKeyFromIdentities(keyId: String)

    /**
     * Update sync metadata
     */
    @Query("UPDATE identities SET last_synced_at = :timestamp, sync_version = sync_version + 1, sync_device_id = :deviceId WHERE id = :identityId")
    suspend fun updateSyncMetadata(identityId: String, timestamp: Long, deviceId: String)
}
