package io.github.tabssh.storage.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import io.github.tabssh.storage.database.entities.CloudInstanceSnapshot

@Dao
interface CloudInstanceSnapshotDao {
    @Query("SELECT * FROM cloud_instance_snapshots WHERE account_id = :accountId ORDER BY position ASC")
    suspend fun getForAccount(accountId: String): List<CloudInstanceSnapshot>

    @Query("DELETE FROM cloud_instance_snapshots WHERE account_id = :accountId")
    suspend fun deleteForAccount(accountId: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(snapshots: List<CloudInstanceSnapshot>)

    @Transaction
    suspend fun replaceForAccount(accountId: String, snapshots: List<CloudInstanceSnapshot>) {
        deleteForAccount(accountId)
        if (snapshots.isNotEmpty()) insertAll(snapshots)
    }
}
