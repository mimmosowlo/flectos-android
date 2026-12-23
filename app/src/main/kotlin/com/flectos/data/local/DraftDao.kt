package com.flectos.data.local

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import com.flectos.data.local.entities.DraftEntity

@Dao
interface DraftDao {
    @Query("SELECT text FROM drafts WHERE conversationId = :conversationId LIMIT 1")
    suspend fun get(conversationId: String): String?

    @Query("SELECT * FROM drafts")
    fun observeAll(): kotlinx.coroutines.flow.Flow<List<DraftEntity>>

    @Upsert
    suspend fun upsert(entry: DraftEntity)

    @Query("DELETE FROM drafts WHERE conversationId = :conversationId")
    suspend fun delete(conversationId: String)

    @Query("DELETE FROM drafts")
    suspend fun clearAll()
}
