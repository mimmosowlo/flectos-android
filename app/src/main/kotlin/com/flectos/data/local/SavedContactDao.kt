package com.flectos.data.local

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import com.flectos.data.local.entities.SavedContactEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface SavedContactDao {
    @Query("SELECT * FROM saved_contacts ORDER BY savedAt DESC")
    fun getAll(): Flow<List<SavedContactEntity>>

    @Query("SELECT EXISTS(SELECT 1 FROM saved_contacts WHERE pubkey = :pubkey)")
    suspend fun isSaved(pubkey: String): Boolean

    @Upsert
    suspend fun upsert(entity: SavedContactEntity)

    @Query("DELETE FROM saved_contacts WHERE pubkey = :pubkey")
    suspend fun delete(pubkey: String)

    // Backup: dump/restore wholesale.
    @Query("SELECT * FROM saved_contacts")
    suspend fun getAllForBackup(): List<SavedContactEntity>

    @Upsert
    suspend fun upsertAll(rows: List<SavedContactEntity>)

    @Query("DELETE FROM saved_contacts")
    suspend fun clearAll()
}
