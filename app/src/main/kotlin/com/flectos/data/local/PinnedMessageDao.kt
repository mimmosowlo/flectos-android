package com.flectos.data.local

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import com.flectos.data.local.entities.PinnedMessageEntity
import kotlinx.coroutines.flow.Flow

data class PinnedMessageRow(
    val targetId: String,
    val messageId: String,
    val content: String,
    val mediaType: String?,
    val mediaName: String?,
    val senderPubkey: String,
    val isOwn: Boolean,
    val expiresAt: Long?,
    val updatedAt: Long,
    val pinnedBy: String,
)

@Dao
interface PinnedMessageDao {

    @Upsert
    suspend fun upsert(entry: PinnedMessageEntity)

    @Upsert
    suspend fun upsertAll(entries: List<PinnedMessageEntity>)

    @Query("SELECT * FROM pinned_messages")
    suspend fun getAll(): List<PinnedMessageEntity>

    @Query(
        "SELECT * FROM pinned_messages " +
            "WHERE conversationId = :conversationId AND targetId = :targetId LIMIT 1"
    )
    suspend fun get(conversationId: String, targetId: String): PinnedMessageEntity?

    @Query(
        "SELECT * FROM pinned_messages " +
            "WHERE conversationId = :conversationId AND pinned = 1 " +
            "ORDER BY updatedAt DESC, targetId ASC LIMIT 10"
    )
    fun observeActiveForConversation(conversationId: String): Flow<List<PinnedMessageEntity>>

    @Query(
        "SELECT p.targetId AS targetId, m.id AS messageId, m.content AS content, " +
            "m.mediaType AS mediaType, m.mediaName AS mediaName, m.senderPubkey AS senderPubkey, " +
            "m.isOwn AS isOwn, m.expiresAt AS expiresAt, p.updatedAt AS updatedAt, " +
            "p.pinnedBy AS pinnedBy " +
            "FROM pinned_messages p " +
            "INNER JOIN messages m ON m.conversationId = p.conversationId " +
            "AND (m.rumorId = p.targetId OR m.id = p.targetId) " +
            "WHERE p.conversationId = :conversationId AND p.pinned = 1 " +
            "ORDER BY p.updatedAt DESC, p.targetId ASC LIMIT 10"
    )
    fun observeResolvedForConversation(conversationId: String): Flow<List<PinnedMessageRow>>

    @Query("DELETE FROM pinned_messages WHERE conversationId = :conversationId")
    suspend fun deleteConversation(conversationId: String)
}
