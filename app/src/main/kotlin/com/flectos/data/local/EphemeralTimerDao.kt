package com.flectos.data.local

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import com.flectos.data.local.entities.EphemeralTimerEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface EphemeralTimerDao {
    @Query("SELECT * FROM ephemeral_timers WHERE peerPubkey = :peer LIMIT 1")
    fun observe(peer: String): Flow<EphemeralTimerEntity?>

    @Query("SELECT * FROM ephemeral_timers WHERE peerPubkey = :peer LIMIT 1")
    suspend fun get(peer: String): EphemeralTimerEntity?

    @Upsert
    suspend fun upsert(entity: EphemeralTimerEntity)

    // Backup: dump/restore wholesale.
    @Query("SELECT * FROM ephemeral_timers")
    suspend fun getAll(): List<EphemeralTimerEntity>

    @Upsert
    suspend fun upsertAll(rows: List<EphemeralTimerEntity>)

    @Query("DELETE FROM ephemeral_timers")
    suspend fun clearAll()
}
