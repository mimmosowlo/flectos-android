package com.flectos.ui.chat

import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import com.flectos.data.local.AppDatabase
import com.flectos.data.local.entities.CallRecordEntity
import com.flectos.data.local.entities.MessageEntity
import com.flectos.di.MIGRATION_22_23
import com.flectos.di.MIGRATION_23_24
import com.flectos.di.MIGRATION_24_25
import com.flectos.di.MIGRATION_25_26
import com.flectos.domain.calls.CallSession
import com.google.gson.JsonParser
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CallHistoryTest {

    @Test
    fun `outcomeFor matches web callHistory rules`() {
        assertEquals(CallRecordEntity.OUTCOME_ANSWERED, CallRecordEntity.outcomeFor(CallSession.Direction.OUT, CallSession.EndReason.HANGUP_LOCAL, true))
        assertEquals(CallRecordEntity.OUTCOME_CANCELLED, CallRecordEntity.outcomeFor(CallSession.Direction.OUT, CallSession.EndReason.HANGUP_LOCAL, false))
        assertEquals(CallRecordEntity.OUTCOME_MISSED, CallRecordEntity.outcomeFor(CallSession.Direction.IN, CallSession.EndReason.HANGUP_REMOTE, false))
        assertEquals(CallRecordEntity.OUTCOME_DECLINED, CallRecordEntity.outcomeFor(CallSession.Direction.IN, CallSession.EndReason.REJECTED_LOCAL, false))
        assertEquals(CallRecordEntity.OUTCOME_FAILED, CallRecordEntity.outcomeFor(CallSession.Direction.OUT, CallSession.EndReason.FAILED, false))
    }

    @Test
    fun `toHistoryListItems interleaves calls chronologically and clips older calls when paginated`() {
        val m1 = MessageEntity("m1", "peer", "peer", "ciao", createdAt = 1_700_000_100L, isOwn = false)
        val m2 = MessageEntity("m2", "peer", "me", "eccomi", createdAt = 1_700_000_300L, isOwn = true)
        val oldCall = CallRecordEntity("c0", "peer", "peer", "in", "missed", "voice", 1_700_000_050L, 0L, false, true)
        val midCall = CallRecordEntity("c1", "peer", "peer", "out", "answered", "video", 1_700_000_200L, 45L, true, false)
        val newCall = CallRecordEntity("c2", "peer", "peer", "in", "answered", "voice", 1_700_000_400L, 12L, false, true)

        val full = listOf(m1, m2).toHistoryListItems(
            locale = Locale.ITALIAN,
            calls = listOf(oldCall, midCall, newCall),
            hasOlderMessages = false,
        )
        val idsFull = full.mapNotNull {
            when (it) {
                is ChatHistoryListItem.MessageItem -> it.message.id
                is ChatHistoryListItem.CallItem -> it.call.callId
                else -> null
            }
        }
        assertEquals(listOf("c0", "m1", "c1", "m2", "c2"), idsFull)

        val paged = listOf(m1, m2).toHistoryListItems(
            locale = Locale.ITALIAN,
            calls = listOf(oldCall, midCall, newCall),
            hasOlderMessages = true,
        )
        val idsPaged = paged.mapNotNull {
            when (it) {
                is ChatHistoryListItem.MessageItem -> it.message.id
                is ChatHistoryListItem.CallItem -> it.call.callId
                else -> null
            }
        }
        assertEquals(listOf("m1", "c1", "m2", "c2"), idsPaged)
    }

    @Test
    fun `version 22 migrates cleanly to 23 with calls table and in-chat search`() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val filename = "call-history-migration-22.db"
        context.deleteDatabase(filename)
        val schema = listOf(
            File("app/schemas/com.flectos.data.local.AppDatabase/22.json"),
            File("schemas/com.flectos.data.local.AppDatabase/22.json"),
        ).first { it.isFile }
        val entities = JsonParser.parseString(schema.readText()).asJsonObject
            .getAsJsonObject("database").getAsJsonArray("entities")
        val file = context.getDatabasePath(filename).apply { parentFile!!.mkdirs() }
        SQLiteDatabase.openOrCreateDatabase(file, null).use { old ->
            entities.forEach { element ->
                val e = element.asJsonObject
                val name = e.get("tableName").asString
                old.execSQL(e.get("createSql").asString.replace("\${TABLE_NAME}", name))
                e.getAsJsonArray("indices")?.forEach { index ->
                    old.execSQL(index.asJsonObject.get("createSql").asString.replace("\${TABLE_NAME}", name))
                }
            }
            old.version = 22
        }
        val db = Room.databaseBuilder(context, AppDatabase::class.java, filename)
            .addMigrations(MIGRATION_22_23, MIGRATION_23_24, MIGRATION_24_25, MIGRATION_25_26)
            .build()
        try {
            val rec = CallRecordEntity("call-1", "alice", "alice", "out", "answered", "voice", 1_700_000_000L, 90L, true, false)
            db.callHistoryDao().upsert(rec)
            assertEquals(listOf(rec), db.callHistoryDao().observeForConversation("alice").first())
            db.callHistoryDao().deleteConversation("alice")
            assertEquals(emptyList<CallRecordEntity>(), db.callHistoryDao().observeForConversation("alice").first())

            db.messageDao().insert(MessageEntity("m-a", "alice", "alice", "riunione domani", 100L, false))
            db.messageDao().insert(MessageEntity("m-b", "bob", "bob", "riunione altro", 200L, false))
            val found = db.messageDao().searchInConversation("alice", "riunione", nowSec = 300L)
            assertEquals(listOf("m-a"), found.map { it.id })
        } finally {
            db.close()
            context.deleteDatabase(filename)
        }
    }
}
