package com.flectos.data.local

import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import com.flectos.data.local.entities.PinnedMessageEntity
import com.flectos.di.MIGRATION_24_25
import com.flectos.di.MIGRATION_25_26
import com.google.gson.JsonParser
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PinnedMessagesMigrationTest {

    @Test
    fun `migration 24 to 25 preserves messages and creates pinned_messages table`() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val filename = "pinned-messages-migration.db"
        context.deleteDatabase(filename)
        val schema = listOf(
            File("app/schemas/com.flectos.data.local.AppDatabase/24.json"),
            File("schemas/com.flectos.data.local.AppDatabase/24.json"),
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
            old.version = 24
        }

        val db = Room.databaseBuilder(context, AppDatabase::class.java, filename)
            .addMigrations(MIGRATION_24_25, MIGRATION_25_26)
            .build()
        try {
            val preserved = db.messageDao().findById("wrap-1")
            assertNotNull(preserved)
            assertEquals("hello pinned", preserved!!.content)

            val pinDao = db.pinnedMessageDao()
            pinDao.upsert(
                PinnedMessageEntity(
                    conversationId = "chat",
                    targetId = "rumor-1",
                    pinned = true,
                    updatedAt = 200L,
                    pinnedBy = "sender",
                )
            )
            val resolved = pinDao.observeResolvedForConversation("chat").first()
            assertEquals(1, resolved.size)
            assertEquals("rumor-1", resolved[0].targetId)
            assertEquals("wrap-1", resolved[0].messageId)
            assertEquals("hello pinned", resolved[0].content)
            assertEquals(200L, resolved[0].updatedAt)
        } finally {
            db.close()
            context.deleteDatabase(filename)
        }
    }
}
