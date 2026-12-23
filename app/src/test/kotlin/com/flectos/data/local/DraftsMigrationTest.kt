package com.flectos.data.local

import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import com.flectos.data.local.entities.DraftEntity
import com.flectos.di.MIGRATION_25_26
import com.google.gson.JsonParser
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DraftsMigrationTest {

    @Test
    fun `migration 25 to 26 preserves messages and pinned_messages and creates drafts table`() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val filename = "drafts-migration.db"
        context.deleteDatabase(filename)
        val schema = listOf(
            File("app/schemas/com.flectos.data.local.AppDatabase/25.json"),
            File("schemas/com.flectos.data.local.AppDatabase/25.json"),
        ).first { it.isFile }
        val entities = JsonParser.parseString(schema.readText()).asJsonObject
            .getAsJsonObject("database")
            .getAsJsonArray("entities")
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
            old.execSQL(
                "INSERT INTO messages (id,conversationId,senderPubkey,content,createdAt,isOwn,rumorId) " +
                    "VALUES ('wrap-1','chat','sender','hello pinned',100,0,'rumor-1')",
            )
            old.execSQL(
                "INSERT INTO pinned_messages (conversationId,targetId,pinned,updatedAt,pinnedBy) " +
                    "VALUES ('chat','rumor-1',1,200,'sender')",
            )
            old.version = 25
        }

        val db = Room.databaseBuilder(context, AppDatabase::class.java, filename)
            .addMigrations(MIGRATION_25_26)
            .build()
        try {
            val preservedMsg = db.messageDao().findById("wrap-1")
            assertNotNull(preservedMsg)
            assertEquals("hello pinned", preservedMsg!!.content)

            val preservedPins = db.pinnedMessageDao().observeResolvedForConversation("chat").first()
            assertEquals(1, preservedPins.size)
            assertEquals("rumor-1", preservedPins[0].targetId)

            val draftDao = db.draftDao()
            assertNull(draftDao.get("chat"))

            draftDao.upsert(DraftEntity("chat", "bozza locale", 300L))
            draftDao.upsert(DraftEntity("group:1", "ciao gruppo", 310L))
            assertEquals("bozza locale", draftDao.get("chat"))
            assertEquals("ciao gruppo", draftDao.get("group:1"))

            draftDao.upsert(DraftEntity("chat", "bozza aggiornata", 320L))
            assertEquals("bozza aggiornata", draftDao.get("chat"))

            draftDao.delete("chat")
            assertNull(draftDao.get("chat"))
            assertEquals("ciao gruppo", draftDao.get("group:1"))

            draftDao.clearAll()
            assertNull(draftDao.get("group:1"))
        } finally {
            db.close()
            context.deleteDatabase(filename)
        }
    }
}
