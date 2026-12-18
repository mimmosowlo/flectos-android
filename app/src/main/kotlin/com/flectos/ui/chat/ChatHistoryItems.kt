package com.flectos.ui.chat

import com.flectos.data.local.entities.CallRecordEntity
import com.flectos.data.local.entities.MessageEntity
import java.text.DateFormat
import java.util.Date
import java.util.Locale

internal sealed interface ChatHistoryListItem {
    data class DateHeader(val date: String) : ChatHistoryListItem
    data class UnreadHeader(val count: Int) : ChatHistoryListItem
    data class MessageItem(val message: MessageEntity) : ChatHistoryListItem
    data class CallItem(val call: CallRecordEntity) : ChatHistoryListItem
}

/** Shared DM/group presentation over an already bounded SQL window, interleaved with call history. */
internal fun List<MessageEntity>.toHistoryListItems(
    unreadCount: Int = 0,
    firstUnreadId: String? = null,
    locale: Locale,
    unreadBoundary: Long? = null,
    calls: List<CallRecordEntity> = emptyList(),
    hasOlderMessages: Boolean = false,
): List<ChatHistoryListItem> {
    val formatter = DateFormat.getDateInstance(DateFormat.LONG, locale)
    val minVisibleTs = if (hasOlderMessages && isNotEmpty()) first().createdAt else Long.MIN_VALUE
    val visibleCalls = calls
        .filter { it.startedAt >= minVisibleTs }
        .sortedBy { it.startedAt }

    var lastDate = ""
    var callIdx = 0
    fun MutableList<ChatHistoryListItem>.emitDate(tsSec: Long) {
        val date = formatter.format(Date(tsSec * 1000))
        if (date != lastDate) {
            add(ChatHistoryListItem.DateHeader(date))
            lastDate = date
        }
    }

    return buildList {
        for (message in this@toHistoryListItems) {
            while (callIdx < visibleCalls.size && visibleCalls[callIdx].startedAt <= message.createdAt) {
                val c = visibleCalls[callIdx++]
                emitDate(c.startedAt)
                add(ChatHistoryListItem.CallItem(c))
            }
            emitDate(message.createdAt)
            if (unreadCount > 0 && unreadBoundary != Long.MAX_VALUE && message.id == firstUnreadId) {
                add(ChatHistoryListItem.UnreadHeader(unreadCount))
            }
            add(ChatHistoryListItem.MessageItem(message))
        }
        while (callIdx < visibleCalls.size) {
            val c = visibleCalls[callIdx++]
            emitDate(c.startedAt)
            add(ChatHistoryListItem.CallItem(c))
        }
    }
}
