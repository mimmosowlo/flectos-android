package com.flectos.data.local

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import com.flectos.data.local.entities.BlockedUserEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface BlockedDao {
    @Query("SELECT * FROM blocked_users ORDER BY blockedAt DESC")
    fun getAll(): Flow<List<BlockedUserEntity>>

    @Query("SELECT EXISTS(SELECT 1 FROM blocked_users WHERE pubkey = :pubkey)")
    suspend fun isBlocked(pubkey: String): Boolean

    @Upsert
    suspend fun upsert(entity: BlockedUserEntity)

    @Query("DELETE FROM blocked_users WHERE pubkey = :pubkey")
    suspend fun delete(pubkey: String)

    // Backup: varianti suspend + bulk.
    @Query("SELECT * FROM blocked_users")
    suspend fun getAllForBackup(): List<BlockedUserEntity>

    @Upsert
    suspend fun upsertAll(rows: List<BlockedUserEntity>)

    @Query("DELETE FROM blocked_users")
    suspend fun clearAll()
}
