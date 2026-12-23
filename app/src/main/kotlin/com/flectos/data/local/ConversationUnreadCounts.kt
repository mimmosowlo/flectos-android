package com.flectos.data.local

import androidx.sqlite.db.SimpleSQLiteQuery

data class ConversationUnreadCount(val conversationId: String, val unreadCount: Int)

/** Last-read values live outside Room. Bind bounded batches instead of one
 * round trip per conversation; 400 parameters stay below older SQLite limits.
 * Only metadata is read, never the encrypted message content.
 */
internal suspend fun MessageDao.countUnreadForConversations(lastRead: Map<String, Long>): Map<String, Int> {
    val counts = mutableMapOf<String, Int>()
    for (batch in lastRead.entries.chunked(200)) {
        val values = batch.joinToString(",") { "(?,?)" }
        val args = batch.flatMap { listOf<Any>(it.key, it.value) }.toTypedArray()
        val query = SimpleSQLiteQuery(
            """
            WITH boundaries(conversationId,lastRead) AS (VALUES $values),
            sent AS (
                SELECT m.conversationId, MAX(m.createdAt) AS lastSent
                FROM messages m JOIN boundaries b ON b.conversationId=m.conversationId
                WHERE m.isOwn=1 GROUP BY m.conversationId
            )
            SELECT m.conversationId, COUNT(*) AS unreadCount
            FROM boundaries b JOIN messages m ON m.conversationId=b.conversationId
            LEFT JOIN sent s ON s.conversationId=m.conversationId
            WHERE m.isOwn=0 AND m.createdAt > MAX(b.lastRead,COALESCE(s.lastSent,0))
            GROUP BY m.conversationId
            """.trimIndent(), args,
        )
        for (row in getConversationUnreadCounts(query)) counts[row.conversationId] = row.unreadCount
    }
    return counts
}
