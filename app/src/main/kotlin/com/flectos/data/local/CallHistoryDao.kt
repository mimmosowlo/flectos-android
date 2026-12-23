package com.flectos.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.flectos.data.local.entities.CallRecordEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface CallHistoryDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(record: CallRecordEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(records: List<CallRecordEntity>)

    @Query("SELECT * FROM calls ORDER BY startedAt DESC")
    suspend fun getAll(): List<CallRecordEntity>

    @Query("SELECT * FROM calls ORDER BY startedAt DESC")
    fun observeAll(): Flow<List<CallRecordEntity>>

    @Query("SELECT * FROM calls WHERE callId = :callId LIMIT 1")
    suspend fun getById(callId: String): CallRecordEntity?

    @Query("SELECT * FROM calls WHERE conversationId = :conversationId ORDER BY startedAt ASC")
    fun observeForConversation(conversationId: String): Flow<List<CallRecordEntity>>

    @Query("DELETE FROM calls WHERE conversationId = :conversationId")
    suspend fun deleteConversation(conversationId: String)

    @Query("DELETE FROM calls WHERE conversationId = :conversationId AND startedAt <= :maxStartedAt")
    suspend fun deleteOlderThan(conversationId: String, maxStartedAt: Long): Int

    @Query("DELETE FROM calls")
    suspend fun deleteAll()
}
