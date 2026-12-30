package com.flectos.data.local

import androidx.room.*
import androidx.sqlite.db.SupportSQLiteQuery
import com.flectos.data.local.entities.MessageEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface MessageDao {

    @RawQuery(observedEntities = [MessageEntity::class])
    fun observeMessageWindow(query: SupportSQLiteQuery): Flow<List<MessageEntity>>

    @Query("SELECT * FROM messages WHERE conversationId = :conversation AND (id = :wireId OR rumorId = :wireId) ORDER BY CASE WHEN id = :wireId THEN 0 ELSE 1 END, createdAt ASC, id ASC LIMIT 1")
    suspend fun findConversationMessage(conversation: String, wireId: String): MessageEntity?

    @Query("SELECT * FROM messages WHERE conversationId = :conversation AND isOwn = 0 AND createdAt > :boundary ORDER BY createdAt ASC, id ASC LIMIT 1")
    suspend fun firstUnreadMessage(conversation: String, boundary: Long): MessageEntity?

    @Query("""
        SELECT
        EXISTS(SELECT 1 FROM messages WHERE conversationId = :conversation AND (createdAt, id) < (:firstTime, :firstId)) AS hasOlder,
        EXISTS(SELECT 1 FROM messages WHERE conversationId = :conversation AND (createdAt, id) > (:lastTime, :lastId)) AS hasNewer,
        (SELECT COALESCE(MAX(createdAt), 0) FROM messages WHERE conversationId = :conversation AND isOwn = 1) AS lastSent,
        (SELECT id FROM messages WHERE conversationId = :conversation AND isOwn = 0 AND createdAt > MAX(:unreadAfter,
            (SELECT COALESCE(MAX(createdAt), 0) FROM messages WHERE conversationId = :conversation AND isOwn = 1))
            ORDER BY createdAt ASC, id ASC LIMIT 1) AS firstUnreadId,
        (SELECT COUNT(*) FROM messages WHERE conversationId = :conversation AND isOwn = 0 AND createdAt > MAX(:unreadAfter,
            (SELECT COALESCE(MAX(createdAt), 0) FROM messages WHERE conversationId = :conversation AND isOwn = 1))) AS unreadCount
    """)
    suspend fun getWindowMetadata(conversation: String, firstTime: Long, firstId: String,
        lastTime: Long, lastId: String, unreadAfter: Long): MessageWindowMetadata

    // Backup: snapshot dell'intera tabella messaggi. Solo suspend (non Flow)
    // perché il backup è un'operazione one-shot guidata da BackupRepository.
    @Query("SELECT * FROM messages ORDER BY createdAt ASC")
    suspend fun getAll(): List<MessageEntity>

    @Query("""
        SELECT * FROM messages
        WHERE groupId IS NULL
        AND id IN (
            SELECT id FROM messages
            WHERE groupId IS NULL
            GROUP BY conversationId
            HAVING createdAt = MAX(createdAt)
        )
        ORDER BY createdAt DESC
    """)
    fun getLatestMessagePerConversation(): Flow<List<MessageEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(message: MessageEntity)

    @Query("SELECT * FROM messages WHERE id = :id LIMIT 1")
    suspend fun findById(id: String): MessageEntity?

    @Query("DELETE FROM messages WHERE conversationId = :pubkey")
    suspend fun deleteConversation(pubkey: String)

    @Query("DELETE FROM messages WHERE id = :messageId")
    suspend fun deleteMessage(messageId: String)

    // NIP-40: purge dei messaggi effimeri scaduti.
    @Query("SELECT id FROM messages WHERE expiresAt IS NOT NULL AND expiresAt <= :now")
    suspend fun getExpiredIds(now: Long): List<String>

    @Query("DELETE FROM messages WHERE expiresAt IS NOT NULL AND expiresAt <= :now")
    suspend fun deleteExpired(now: Long)

    @Query(
        "SELECT * FROM messages " +
            "WHERE (content LIKE '%' || :query || '%' OR (mediaName IS NOT NULL AND mediaName LIKE '%' || :query || '%')) " +
            "AND (expiresAt IS NULL OR expiresAt > :nowSec) " +
            "ORDER BY createdAt DESC LIMIT 50"
    )
    suspend fun searchMessages(query: String, nowSec: Long = System.currentTimeMillis() / 1000L): List<MessageEntity>

    @Query(
        "SELECT * FROM messages " +
            "WHERE conversationId = :conversationId " +
            "AND (content LIKE '%' || :query || '%' OR (mediaName IS NOT NULL AND mediaName LIKE '%' || :query || '%')) " +
            "AND (expiresAt IS NULL OR expiresAt > :nowSec) " +
            "ORDER BY createdAt DESC LIMIT 100"
    )
    suspend fun searchInConversation(
        conversationId: String,
        query: String,
        nowSec: Long = System.currentTimeMillis() / 1000L,
    ): List<MessageEntity>

    /** Messaggi con allegato media non effimero (per indicizzarli nel Drive in /allegati). */
    @Query("SELECT * FROM messages WHERE mediaUrl IS NOT NULL AND expiresAt IS NULL ORDER BY createdAt ASC")
    suspend fun getMediaMessages(): List<MessageEntity>

    /**
     * Media condivisi ancora presenti in una conversazione/gruppo, dal più recente
     * al più vecchio: esclude URL vuoti, effimeri scaduti, eliminati per tutti
     * (`deleted_messages`) e nascosti localmente (`hidden_messages`).
     */
    @Query(
        "SELECT * FROM messages " +
            "WHERE conversationId = :conversationId " +
            "AND mediaUrl IS NOT NULL AND TRIM(mediaUrl) != '' " +
            "AND (expiresAt IS NULL OR expiresAt > :nowSec) " +
            "AND NOT EXISTS (" +
            "    SELECT 1 FROM deleted_messages d " +
            "    WHERE (d.rumorId = messages.rumorId OR d.rumorId = messages.id) " +
            "      AND d.deleterPubkey = messages.senderPubkey" +
            ") " +
            "AND NOT EXISTS (" +
            "    SELECT 1 FROM hidden_messages h " +
            "    WHERE h.messageId = messages.id AND h.ownerPubkey = :ownerPubkey" +
            ") " +
            "ORDER BY createdAt DESC"
    )
    suspend fun getMediaForConversation(
        conversationId: String,
        ownerPubkey: String,
        nowSec: Long = System.currentTimeMillis() / 1000L,
    ): List<MessageEntity>

    @RawQuery
    suspend fun getConversationUnreadCounts(query: SupportSQLiteQuery): List<ConversationUnreadCount>

    /** Epoch (secondi) dell'ultimo messaggio INVIATO in questa conversazione, o 0 se non hai mai inviato. */
    @Query("SELECT COALESCE(MAX(createdAt), 0) FROM messages WHERE conversationId = :pubkey AND isOwn = 1")
    suspend fun getLastSentTimestamp(pubkey: String): Long

    @Query("SELECT conversationId, MAX(createdAt) AS lastSent FROM messages WHERE groupId IS NULL AND isOwn = 1 GROUP BY conversationId")
    suspend fun getLastSentTimestamps(): List<ConversationLastSent>

    @Query("SELECT DISTINCT conversationId FROM messages WHERE groupId IS NULL AND isOwn = 1")
    fun observeConversationsWithOwnMessages(): Flow<List<String>>

    @Query("SELECT EXISTS(SELECT 1 FROM messages WHERE conversationId = :pubkey AND isOwn = 1)")
    fun observeHasOwnMessage(pubkey: String): Flow<Boolean>

    @Query("SELECT EXISTS(SELECT 1 FROM messages WHERE conversationId = :pubkey AND isOwn = 0)")
    fun observeHasIncomingMessage(pubkey: String): Flow<Boolean>

    @Query("SELECT COUNT(*) > 0 FROM messages WHERE id = :id")
    suspend fun existsById(id: String): Boolean

    @Query("SELECT * FROM messages WHERE rumorId = :rumorId LIMIT 1")
    suspend fun getMessageByRumorId(rumorId: String): MessageEntity?

    @Query("SELECT * FROM messages WHERE conversationId = :conversationId AND rumorId = :rumorId LIMIT 1")
    suspend fun getMessageByRumorIdInConversation(conversationId: String, rumorId: String): MessageEntity?

    // Risposte che citano rumorId ma non hanno ancora replyToContent
    // (arrivate prima dell'originale per via dei timestamp casuali NIP-59)
    @Query("SELECT * FROM messages WHERE conversationId = :conversationId AND replyToId = :rumorId AND replyToContent IS NULL")
    suspend fun getPendingRepliesForRumorIdInConversation(conversationId: String, rumorId: String): List<MessageEntity>

    /** Timestamp (epoch seconds) del messaggio più recente in cache, o 0 se il DB è vuoto. */
    @Query("SELECT COALESCE(MAX(createdAt), 0) FROM messages")
    suspend fun getLatestTimestamp(): Long

    /** Cancella TUTTI i messaggi. Usato dal logout per non lasciare storia sul disco. */
    @Query("DELETE FROM messages")
    suspend fun clearAll()

    // Bulk insert per il restore del backup. INSERT OR IGNORE: righe già
    // presenti (perché il wipe+restore wholesale parte da un DB vuoto) non
    // vanno sovrascritte, ma se una migrazione futura partisse da uno stato
    // non vuoto, ignorare i conflitti è comunque la cosa giusta.
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAllBackup(rows: List<MessageEntity>)
}

data class ConversationLastSent(
    val conversationId: String,
    val lastSent: Long,
)
