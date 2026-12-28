package io.github.tabssh.storage.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import io.github.tabssh.storage.database.entities.HypervisorInventorySnapshot

@Dao
interface HypervisorInventorySnapshotDao {
    @Query("SELECT * FROM hypervisor_inventory_snapshots WHERE profile_id = :profileId AND provider = :provider ORDER BY position ASC")
    suspend fun getForProfile(profileId: Long, provider: String): List<HypervisorInventorySnapshot>

    @Query("DELETE FROM hypervisor_inventory_snapshots WHERE profile_id = :profileId")
    suspend fun deleteForProfile(profileId: Long)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(snapshots: List<HypervisorInventorySnapshot>)

    @Transaction
    suspend fun replaceForProfile(profileId: Long, snapshots: List<HypervisorInventorySnapshot>) {
        deleteForProfile(profileId)
        if (snapshots.isNotEmpty()) insertAll(snapshots)
    }
}
