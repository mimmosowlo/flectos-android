package com.flectos.data.local

import androidx.room.Room
import com.flectos.data.local.entities.MessageEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ConversationUnreadCountsTest {
    private lateinit var database: AppDatabase
    private lateinit var dao: MessageDao
    private val executed = CopyOnWriteArrayList<String>()
    @Before fun setup() {
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), AppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryCallback({ sql, _ -> executed.add(sql) }, Executor { it.run() })
            .build()
        dao = database.messageDao()
    }
    @After fun close() { database.close() }
    private suspend fun add(id: String, conversation: String, time: Long, own: Boolean) {
        dao.insert(MessageEntity(id, conversation, "sender", "enc:opaque", time, own))
    }

    @Test fun readAndSentBoundariesKeepStrictTimestampSemanticsAndIsolateConversations() = runBlocking {
        add("a1", "a", 1, false); add("a2", "a", 5, true)
        add("a3", "a", 5, false); add("a4", "a", 6, false); add("a5", "a", 7, false)
        add("b1", "b", 10, false); add("b2", "b", 11, false)
        add("c1", "quote' OR 1=1 --", 20, false)
        val counts = dao.countUnreadForConversations(mapOf("a" to 6L, "b" to 10L, "empty" to 0L, "quote' OR 1=1 --" to 0L))
        assertEquals(mapOf("a" to 1, "b" to 1, "quote' OR 1=1 --" to 1), counts)
        assertEquals(2, dao.countUnreadForConversations(mapOf("a" to 0L))["a"])
        assertTrue(dao.countUnreadForConversations(mapOf("a" to Long.MAX_VALUE)).isEmpty())
        assertTrue(dao.countUnreadForConversations(emptyMap()).isEmpty())
    }

    @Test fun hundredsOfConversationsUseBoundedBatchesInsteadOfOneQueryEach() = runBlocking {
        for (i in 0 until 450) add("m$i", "peer$i", 10, false)
        executed.clear()
        val counts = dao.countUnreadForConversations((0 until 450).associate { "peer$it" to 0L })
        assertEquals(450, counts.size)
        assertTrue(counts.values.all { it == 1 })
        assertEquals(3, executed.count { it.trimStart().startsWith("WITH boundaries") })
    }
}
