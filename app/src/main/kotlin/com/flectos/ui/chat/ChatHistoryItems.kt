package com.flectos.ui.chat

import com.flectos.data.local.entities.MessageEntity
import java.text.DateFormat
import java.util.Date
import java.util.Locale

internal sealed interface ChatHistoryListItem {
    data class DateHeader(val date: String) : ChatHistoryListItem
    data class UnreadHeader(val count: Int) : ChatHistoryListItem
    data class MessageItem(val message: MessageEntity) : ChatHistoryListItem
}

/** Shared DM/group presentation over an already bounded SQL window. */
internal fun List<MessageEntity>.toHistoryListItems(
    unreadCount: Int = 0,
    firstUnreadId: String? = null,
    locale: Locale,
    unreadBoundary: Long? = null,
): List<ChatHistoryListItem> {
    val formatter = DateFormat.getDateInstance(DateFormat.LONG, locale)
    var lastDate = ""
    return buildList {
        for (message in this@toHistoryListItems) {
            val date = formatter.format(Date(message.createdAt * 1000))
            if (date != lastDate) {
                add(ChatHistoryListItem.DateHeader(date))
                lastDate = date
            }
            if (unreadCount > 0 && unreadBoundary != Long.MAX_VALUE && message.id == firstUnreadId) {
                add(ChatHistoryListItem.UnreadHeader(unreadCount))
            }
            add(ChatHistoryListItem.MessageItem(message))
        }
    }
}
