package com.flectos.ui.chat

import com.flectos.data.local.entities.MessageEntity
import org.junit.Assert.*
import org.junit.Test
import java.util.Locale

class ChatHistoryItemsTest {
    private fun message(id: String, time: Long = 100) = MessageEntity(id, "chat", "sender", "text", time, false)

    @Test fun `unread marker uses the complete conversation total only at its actual first unread id`() {
        val messages = listOf(message("before"), message("first"), message("after"))
        val items = messages.toHistoryListItems(644, "first", Locale.US)
        assertEquals(1, items.filterIsInstance<ChatHistoryListItem.DateHeader>().size)
        val index = items.indexOf(ChatHistoryListItem.UnreadHeader(644))
        assertTrue(index >= 0)
        assertEquals("first", (items[index + 1] as ChatHistoryListItem.MessageItem).message.id)
        assertFalse(listOf(message("later-page")).toHistoryListItems(644, "first", Locale.US)
            .any { it is ChatHistoryListItem.UnreadHeader })
    }

    @Test fun `DM and group fixtures retain all media and reply rows and localize their shared date headers`() {
        val rows = listOf(message("text"), message("media").copy(content = "", mediaType = "image", mediaUrl = "https://example.test/blob", mediaKey = "encrypted"),
            message("reply", 86_500).copy(replyToId = "text", replyToContent = "quoted"))
        val dm = rows.toHistoryListItems(locale = Locale.US)
        val group = rows.map { it.copy(groupId = "group") }.toHistoryListItems(locale = Locale.ITALIAN)
        assertEquals(rows, dm.filterIsInstance<ChatHistoryListItem.MessageItem>().map { it.message })
        assertEquals(rows.map { it.id }, group.filterIsInstance<ChatHistoryListItem.MessageItem>().map { it.message.id })
        assertEquals(2, dm.filterIsInstance<ChatHistoryListItem.DateHeader>().size)
        assertNotEquals(dm.first(), group.first())
        assertFalse(group.any { it is ChatHistoryListItem.UnreadHeader })
    }

    @Test fun `never read conversation shows its first unread marker while unloaded boundary does not`() {
        val messages = listOf(message("first"), message("second"))
        val loaded = messages.toHistoryListItems(2, "first", Locale.US, unreadBoundary = 0)
        val marker = loaded.indexOf(ChatHistoryListItem.UnreadHeader(2))
        assertTrue(marker >= 0)
        assertEquals("first", (loaded[marker + 1] as ChatHistoryListItem.MessageItem).message.id)
        assertFalse(messages.toHistoryListItems(2, "first", Locale.US, unreadBoundary = Long.MAX_VALUE)
            .any { it is ChatHistoryListItem.UnreadHeader })
    }
}
