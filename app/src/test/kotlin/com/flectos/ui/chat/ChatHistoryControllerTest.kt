package com.flectos.ui.chat

import androidx.room.Room
import com.flectos.data.local.AppDatabase
import com.flectos.data.local.MessageDao
import com.flectos.data.local.entities.MessageEntity
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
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
class ChatHistoryControllerTest {
    private lateinit var db: AppDatabase
    private lateinit var dao: MessageDao
    private lateinit var scope: CoroutineScope
    private lateinit var pager: ChatHistoryController
    @Before fun prepare() = runBlocking {
        db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), AppDatabase::class.java)
            .allowMainThreadQueries().build()
        dao = db.messageDao()
        dao.insertAllBackup((0 until 1_001).map { message(it) })
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        pager = ChatHistoryController(dao, scope)
    }
    @After fun close() { scope.cancel(); db.close() }
    private fun message(i: Int) = MessageEntity("m${i.toString().padStart(5, '0')}", "chat", "sender", "text-$i",
        (i / 17).toLong(), false, rumorId = "wire-$i")
    private suspend fun ready(after: Long = -1, id: String = "chat") = withTimeout(10_000) {
        pager.state.first { !it.loading && it.conversation == id && it.generation > after }
    }

    @Test fun `navigation replaces bounded pages and reply resolves a wire id outside the current page`() = runBlocking {
        pager.open("chat")
        var page = ready()
        assertEquals(100, page.messages.size)
        assertEquals("m01000", page.messages.last().id)
        pager.older(); page = ready(page.generation)
        assertEquals("m00900", page.messages.last().id)
        assertEquals(HistoryLanding.END, page.landing)
        pager.older(); page = ready(page.generation)
        assertEquals("m00800", page.messages.last().id)
        pager.newer(); page = ready(page.generation)
        assertEquals("m00801", page.messages.first().id)
        assertEquals(HistoryLanding.START, page.landing)
        pager.jump("wire-50"); page = ready(page.generation)
        assertEquals("m00050", page.targetId)
        assertEquals(HistoryLanding.TARGET, page.landing)
        assertEquals(100, page.messages.size)
        assertFalse(page.followingLatest)
        val oldGeneration = page.generation
        pager.jump("missing")
        withTimeout(10_000) { pager.missing.first { it } }
        assertEquals(oldGeneration, pager.state.value.generation)
    }

    @Test fun `never opened conversation lands on first unread beyond the zero boundary`() = runBlocking {
        pager.open("chat", boundary = 0)
        val page = ready()
        assertEquals("m00017", page.targetId)
        assertEquals(984, page.unreadCount)
        assertEquals("m00000", page.messages.first().id)
        assertTrue(page.messages.size <= 100)
        assertFalse(page.followingLatest)
    }

    @Test fun `first unread is centered and global unread count survives paging and self copy`() = runBlocking {
        pager.open("chat", boundary = 20)
        var page = ready()
        assertEquals("m00357", page.targetId)
        assertEquals(100, page.messages.size)
        assertEquals(644, page.unreadCount)
        pager.older(); page = ready(page.generation)
        assertEquals(644, page.unreadCount)
        dao.insert(message(999).copy(isOwn = true))
        val advanced = withTimeout(10_000) { pager.state.first { !it.loading && it.lastSent == 58L } }
        assertEquals(0, advanced.unreadCount)
    }

    @Test fun `live tail follows until reading history and group changes never keep another conversation page`() = runBlocking {
        pager.open("chat")
        var page = ready()
        dao.insert(message(1_100))
        page = withTimeout(10_000) { pager.state.first { !it.loading && it.messages.lastOrNull()?.id == "m01100" } }
        pager.pauseFollowing(); page = ready(page.generation)
        val frozen = page.messages
        assertEquals(HistoryLanding.KEEP, page.landing)
        dao.insert(message(1_200))
        page = withTimeout(10_000) { pager.state.first { !it.loading && it.hasNewer } }
        assertEquals(frozen, page.messages)
        pager.latest(); page = ready(page.generation)
        assertEquals("m01200", page.messages.last().id)
        dao.insert(message(2_000).copy(conversationId = "group", groupId = "group"))
        pager.open("group", target = "wire-50") // wire-50 belongs to the DM only.
        page = ready(page.generation, "group")
        assertEquals(listOf("m02000"), page.messages.map { it.id })
        assertNull(page.targetId)
        assertTrue(pager.missing.value)
        pager.close()
        withTimeout(10_000) { pager.state.first { it.conversation == null } }
        assertTrue(pager.state.value.messages.isEmpty())
    }

    @Test fun `continuous scrolling shifts the window by half a page and keeps the visible messages`() = runBlocking {
        pager.open("chat")
        var page = ready()
        val firstBefore = page.messages.first().id
        pager.extendOlder(); page = ready(page.generation)
        // Finestra centrata sul primo messaggio di prima: meta' vecchi, meta' gia' a schermo.
        assertEquals(HistoryLanding.KEEP, page.landing)
        assertEquals(100, page.messages.size)
        assertTrue(page.messages.any { it.id == firstBefore })
        assertEquals(firstBefore, page.messages[50].id)
        assertFalse(page.followingLatest)
        val lastBefore = page.messages.last().id
        pager.extendNewer(); page = ready(page.generation)
        assertEquals(HistoryLanding.KEEP, page.landing)
        assertEquals(lastBefore, page.messages[50].id)
    }

    @Test fun `at the end of the last window following resumes without a landing`() = runBlocking {
        pager.open("chat")
        var page = ready()
        pager.extendOlder(); page = ready(page.generation)
        pager.resumeFollowing() // c'e' ancora altro sotto: non deve fare nulla
        delay(200)
        assertEquals(page.generation, pager.state.value.generation)
        while (page.hasNewer) { pager.extendNewer(); page = ready(page.generation) }
        assertFalse(page.followingLatest)
        pager.resumeFollowing(); page = ready(page.generation)
        assertTrue(page.followingLatest)
        assertEquals(HistoryLanding.KEEP, page.landing)
        assertEquals("m01000", page.messages.last().id)
    }

    @Test fun `extending past the edges does nothing`() = runBlocking {
        pager.open("chat")
        val page = ready()
        pager.extendNewer() // gia' sugli ultimi
        delay(200)
        assertEquals(page.generation, pager.state.value.generation)
    }
}
