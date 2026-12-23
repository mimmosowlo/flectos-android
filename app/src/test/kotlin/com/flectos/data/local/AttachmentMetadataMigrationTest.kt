package com.flectos.data.local

import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import com.flectos.data.local.entities.MessageEntity
import com.flectos.di.MIGRATION_23_24
import com.flectos.di.MIGRATION_24_25
import com.flectos.di.MIGRATION_25_26
import com.google.gson.JsonParser
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AttachmentMetadataMigrationTest {

    @Test
    fun `migration 23 to 24 preserves existing messages and persists mediaName and mediaSize`() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val filename = "attachment-metadata-migration.db"
        context.deleteDatabase(filename)
        val schema = listOf(
            File("app/schemas/com.flectos.data.local.AppDatabase/23.json"),
            File("schemas/com.flectos.data.local.AppDatabase/23.json"),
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
                "INSERT INTO messages (id,conversationId,senderPubkey,content,createdAt,isOwn,mediaUrl,mediaType,mediaMime) " +
                    "VALUES ('legacy','chat','sender','',100,0,'https://flectos.com/blossom/a','file','application/pdf')",
            )
            old.version = 23
        }

        val db = Room.databaseBuilder(context, AppDatabase::class.java, filename)
            .addMigrations(MIGRATION_23_24, MIGRATION_24_25, MIGRATION_25_26)
            .build()
        try {
            val dao = db.messageDao()
            val legacy = dao.findById("legacy")!!
            assertEquals("application/pdf", legacy.mediaMime)
            assertNull(legacy.mediaName)
            assertNull(legacy.mediaSize)

            val generic = MessageEntity(
                id = "generic",
                conversationId = "chat",
                senderPubkey = "sender",
                content = "",
                createdAt = 200L,
                isOwn = true,
                mediaUrl = "https://flectos.com/blossom/b",
                mediaType = "file",
                mediaKey = "aa".repeat(32),
                mediaNonce = "bb".repeat(12),
                mediaHash = "cc".repeat(32),
                mediaMime = "application/x-7z-compressed",
                mediaName = "backup.7z",
                mediaSize = 2048L,
            )
            dao.insert(generic)
            val saved = dao.findById("generic")!!
            assertEquals("backup.7z", saved.mediaName)
            assertEquals(2048L, saved.mediaSize)
            assertEquals("application/x-7z-compressed", saved.mediaMime)
        } finally {
            db.close()
            context.deleteDatabase(filename)
        }
    }
}
