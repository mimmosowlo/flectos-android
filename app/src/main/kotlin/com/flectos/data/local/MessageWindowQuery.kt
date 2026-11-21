package com.flectos.data.local

import androidx.sqlite.db.SimpleSQLiteQuery
import com.flectos.data.local.entities.MessageEntity

internal const val MESSAGE_WINDOW_SIZE = 100
internal data class MessageCursor(val time: Long, val id: String) {
    constructor(message: MessageEntity) : this(message.createdAt, message.id)
}
internal sealed interface MessageWindowAnchor {
    data object Latest : MessageWindowAnchor
    data class Before(val cursor: MessageCursor) : MessageWindowAnchor
    data class After(val cursor: MessageCursor) : MessageWindowAnchor
    data class From(val cursor: MessageCursor) : MessageWindowAnchor
    data class Around(val cursor: MessageCursor) : MessageWindowAnchor
}

data class MessageWindowMetadata(val hasOlder: Boolean, val hasNewer: Boolean, val lastSent: Long, val unreadCount: Int, val firstUnreadId: String?)

/** Bounded seek queries; every tie uses the same SQLite timestamp/id ordering. */
internal fun messageWindowQuery(conversation: String, anchor: MessageWindowAnchor): SimpleSQLiteQuery {
    val select = "SELECT * FROM messages WHERE conversationId = ?"
    val ascending = " ORDER BY createdAt ASC, id ASC LIMIT ?"
    val descending = " ORDER BY createdAt DESC, id DESC LIMIT ?"
    val args = mutableListOf<Any>(conversation)
    val inner = when (anchor) {
        MessageWindowAnchor.Latest -> select + descending.also { args += MESSAGE_WINDOW_SIZE }
        is MessageWindowAnchor.Before -> {
            args.addAll(listOf(anchor.cursor.time, anchor.cursor.id, MESSAGE_WINDOW_SIZE))
            "$select AND (createdAt, id) < (?, ?)" + descending
        }
        is MessageWindowAnchor.After -> {
            args.addAll(listOf(anchor.cursor.time, anchor.cursor.id, MESSAGE_WINDOW_SIZE))
            "$select AND (createdAt, id) > (?, ?)" + ascending
        }
        is MessageWindowAnchor.From -> {
            args.addAll(listOf(anchor.cursor.time, anchor.cursor.id, MESSAGE_WINDOW_SIZE))
            "$select AND (createdAt, id) >= (?, ?)" + ascending
        }
        is MessageWindowAnchor.Around -> {
            args.addAll(listOf(anchor.cursor.time, anchor.cursor.id, MESSAGE_WINDOW_SIZE / 2,
                conversation, anchor.cursor.time, anchor.cursor.id, MESSAGE_WINDOW_SIZE / 2))
            "SELECT * FROM ($select AND (createdAt, id) < (?, ?)$descending) UNION ALL " +
                "SELECT * FROM ($select AND (createdAt, id) >= (?, ?)$ascending)"
        }
    }
    return SimpleSQLiteQuery("SELECT * FROM ($inner) ORDER BY createdAt ASC, id ASC", args.toTypedArray())
}
