package com.flectos.data.local

import androidx.room.Room
import com.flectos.data.local.entities.MessageEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MessageWindowQueryTest {
    private lateinit var database: AppDatabase
    private lateinit var dao: MessageDao
    @Before fun setup() {
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), AppDatabase::class.java)
            .allowMainThreadQueries().build()
        dao = database.messageDao()
    }
    @After fun close() { database.close() }
    private fun message(index: Int, conversation: String = "chat") = MessageEntity(
        "m${index.toString().padStart(5, '0')}", conversation, "sender", "content-$index", (index / 17).toLong(),
        isOwn = index % 23 == 0, rumorId = "rumor-$index",
    )
    private suspend fun page(anchor: MessageWindowAnchor) = dao.observeMessageWindow(messageWindowQuery("chat", anchor)).first()

    @Test fun `hundreds of equal timestamps paginate every row exactly once in both directions`() = runBlocking {
        dao.insertAllBackup((0 until 637).map { message(it) })
        dao.insert(message(999, "other"))
        var rows = page(MessageWindowAnchor.Latest)
        val descendingPages = mutableListOf<List<MessageEntity>>()
        while (rows.isNotEmpty()) {
            assertTrue(rows.size <= MESSAGE_WINDOW_SIZE)
            descendingPages += rows
            rows = page(MessageWindowAnchor.Before(MessageCursor(rows.first())))
        }
        val all = descendingPages.reversed().flatten()
        assertEquals((0 until 637).map { message(it).id }, all.map { it.id })
        rows = page(MessageWindowAnchor.After(MessageCursor(-1, "")))
        val ascending = mutableListOf<MessageEntity>()
        while (rows.isNotEmpty()) {
            assertTrue(rows.size <= MESSAGE_WINDOW_SIZE)
            ascending += rows
            rows = page(MessageWindowAnchor.After(MessageCursor(rows.last())))
        }
        assertEquals(all, ascending)
    }

    @Test fun `reply search and first unread resolve across windows within the correct identity conversation`() = runBlocking {
        dao.insertAllBackup((0 until 1_001).map { message(it).copy(isOwn = false) })
        val found = dao.findConversationMessage("chat", "rumor-100")!!
        assertEquals("m00100", found.id)
        assertNull(dao.findConversationMessage("other", "rumor-100"))
        val rows = page(MessageWindowAnchor.Around(MessageCursor(found)))
        assertEquals(MESSAGE_WINDOW_SIZE, rows.size)
        assertEquals(found.id, rows[50].id)
        assertFalse(rows.any { it.id == "m01000" })
        val unread = dao.firstUnreadMessage("chat", 50)!!
        assertEquals(51L, unread.createdAt)
        val meta = dao.getWindowMetadata("chat", rows.first().createdAt, rows.first().id,
            rows.last().createdAt, rows.last().id, 50)
        assertTrue(meta.hasOlder && meta.hasNewer)
        assertEquals((0 until 1_001).count { message(it).createdAt > 50 }, meta.unreadCount)
        // An own message outside the displayed page still advances the unread boundary.
        dao.insert(message(990).copy(isOwn = true))
        val updated = dao.getWindowMetadata("chat", rows.first().createdAt, rows.first().id,
            rows.last().createdAt, rows.last().id, 50)
        assertEquals(message(990).createdAt, updated.lastSent)
        assertEquals((0 until 1_001).count { message(it).createdAt > message(990).createdAt }, updated.unreadCount)
    }

    @Test fun `historical lower boundary ignores live tail while latest window follows new data`() = runBlocking {
        dao.insertAllBackup((0 until 200).map { message(it) })
        val latest = page(MessageWindowAnchor.Latest)
        val frozen = MessageWindowAnchor.From(MessageCursor(latest.first()))
        dao.insert(message(999))
        assertEquals(latest.map { it.id }, page(frozen).map { it.id })
        assertEquals("m00999", page(MessageWindowAnchor.Latest).last().id)
        dao.deleteMessage(latest[40].id)
        val afterDelete = page(frozen)
        assertFalse(afterDelete.any { it.id == latest[40].id })
        assertEquals(100, afterDelete.size)
        assertEquals("m00999", afterDelete.last().id)
        dao.insert(message(150).copy(id = "m00150a", createdAt = message(150).createdAt))
        val afterBackfill = page(frozen)
        assertTrue(afterBackfill.any { it.id == "m00150a" })
        assertEquals(100, afterBackfill.size)
    }
}
