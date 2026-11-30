package com.flectos.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.flectos.data.local.entities.OutboxEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface OutboxDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(row: OutboxEntity)

    @Query("SELECT * FROM outbox ORDER BY createdAt")
    suspend fun all(): List<OutboxEntity>

    @Query("SELECT * FROM outbox WHERE messageId = :messageId")
    suspend fun find(messageId: String): OutboxEntity?

    @Query("SELECT * FROM outbox ORDER BY createdAt")
    fun observe(): Flow<List<OutboxEntity>>

    @Query("DELETE FROM outbox WHERE recipientEventId = :eventId")
    suspend fun deleteByRecipientEvent(eventId: String)

    @Query("DELETE FROM outbox WHERE messageId = :messageId")
    suspend fun delete(messageId: String)

    @Query("DELETE FROM outbox WHERE recipientPubkey = :pubkey")
    suspend fun deleteConversation(pubkey: String)

    @Query("UPDATE outbox SET attempts = attempts + 1 WHERE messageId = :messageId")
    suspend fun countAttempt(messageId: String)
}
