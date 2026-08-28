package com.flectos.data.local

import androidx.room.*
import com.flectos.data.local.entities.MessageEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface MessageDao {

    @Query("SELECT * FROM messages WHERE conversationId = :pubkey ORDER BY createdAt ASC")
    fun getMessagesForConversation(pubkey: String): Flow<List<MessageEntity>>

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

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAll(messages: List<MessageEntity>)

    @Query("SELECT * FROM messages WHERE id = :id LIMIT 1")
    suspend fun findById(id: String): MessageEntity?

    @Query("DELETE FROM messages WHERE conversationId = :pubkey")
    suspend fun deleteConversation(pubkey: String)

    @Query("DELETE FROM messages WHERE id = :messageId")
    suspend fun deleteMessage(messageId: String)

    // NIP-40: purge dei messaggi effimeri scaduti.
    @Query("DELETE FROM messages WHERE expiresAt IS NOT NULL AND expiresAt <= :now")
    suspend fun deleteExpired(now: Long)

    @Query("SELECT * FROM messages WHERE content LIKE '%' || :query || '%' ORDER BY createdAt DESC LIMIT 50")
    suspend fun searchMessages(query: String): List<MessageEntity>

    /** Messaggi con allegato media (per indicizzarli nel Drive in /allegati). */
    @Query("SELECT * FROM messages WHERE mediaUrl IS NOT NULL ORDER BY createdAt ASC")
    suspend fun getMediaMessages(): List<MessageEntity>

    // Non letti col principio "ultimo inviato": conta i messaggi RICEVUTI dopo il
    // confine, dove il confine è il più recente tra l'ultima apertura (:lastRead) e
    // il tuo ultimo messaggio INVIATO. Inviare implica aver letto ciò che precede,
    // quindi un invio azzera i non letti anche senza aprire la chat. Coerente col
    // separatore in chat e con la versione web.
    @Query("""
        SELECT COUNT(*) FROM messages
        WHERE conversationId = :pubkey AND isOwn = 0
        AND createdAt > MAX(:lastRead, (
            SELECT COALESCE(MAX(createdAt), 0) FROM messages
            WHERE conversationId = :pubkey AND isOwn = 1
        ))
    """)
    suspend fun countUnreadFromLastSent(pubkey: String, lastRead: Long): Int

    /** Epoch (secondi) dell'ultimo messaggio INVIATO in questa conversazione, o 0 se non hai mai inviato. */
    @Query("SELECT COALESCE(MAX(createdAt), 0) FROM messages WHERE conversationId = :pubkey AND isOwn = 1")
    suspend fun getLastSentTimestamp(pubkey: String): Long

    @Query("SELECT COUNT(*) > 0 FROM messages WHERE id = :id")
    suspend fun existsById(id: String): Boolean

    @Query("SELECT * FROM messages WHERE rumorId = :rumorId LIMIT 1")
    suspend fun getMessageByRumorId(rumorId: String): MessageEntity?

    // Risposte che citano rumorId ma non hanno ancora replyToContent
    // (arrivate prima dell'originale per via dei timestamp casuali NIP-59)
    @Query("SELECT * FROM messages WHERE replyToId = :rumorId AND replyToContent IS NULL")
    suspend fun getPendingRepliesForRumorId(rumorId: String): List<MessageEntity>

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
