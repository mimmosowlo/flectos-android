package com.flectos.data.local

import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import com.flectos.di.MIGRATION_19_20
import com.flectos.di.MIGRATION_20_21
import com.flectos.di.MIGRATION_21_22
import com.flectos.di.MIGRATION_22_23
import com.flectos.di.MIGRATION_23_24
import com.flectos.di.MIGRATION_24_25
import com.flectos.di.MIGRATION_25_26
import com.google.gson.JsonParser
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MessageWindowMigrationTest {
    @Test fun `version 19 keeps messages media keys and group consent and restores canonical rows into paginated DB`() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val filename = "message-window-migration.db"
        context.deleteDatabase(filename)
        val schema = listOf(File("app/schemas/com.flectos.data.local.AppDatabase/19.json"),
            File("schemas/com.flectos.data.local.AppDatabase/19.json")).first { it.isFile }
        val entities = JsonParser.parseString(schema.readText()).asJsonObject.getAsJsonObject("database").getAsJsonArray("entities")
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
            old.execSQL("INSERT INTO messages (id,conversationId,senderPubkey,content,createdAt,isOwn,mediaKey,mediaNonce,replyToId) VALUES ('kept','chat','sender','kept-content',123,0,'secret-key','nonce','parent')")
            old.execSQL("INSERT INTO groups (groupId,name,groupType,access,myRole,createdAt,lastMessageAt,unreadCount,unconfirmed,pendingRoster) VALUES ('group','kept-group','small','closed','member',100,100,7,1,'pending')")
            old.version = 19
        }
        val db = Room.databaseBuilder(context, AppDatabase::class.java, filename).addMigrations(MIGRATION_19_20, MIGRATION_20_21, MIGRATION_21_22, MIGRATION_22_23, MIGRATION_23_24, MIGRATION_24_25, MIGRATION_25_26).build()
        try {
            val dao = db.messageDao()
            val saved = dao.getAll()
            assertEquals(1, saved.size)
            assertEquals("kept-content", saved.single().content)
            assertEquals("secret-key", saved.single().mediaKey)
            assertEquals("nonce", saved.single().mediaNonce)
            assertEquals("parent", saved.single().replyToId)
            val group = db.groupDao().getGroupById("group")!!
            assertEquals("pending", group.pendingRoster)
            assertTrue(group.unconfirmed)
            assertEquals(7, group.unreadCount)
            val sql = db.openHelper.readableDatabase
            val plan = sql.query("EXPLAIN QUERY PLAN SELECT * FROM messages WHERE conversationId='chat' AND (createdAt,id)<(999,'z') ORDER BY createdAt DESC,id DESC LIMIT 100")
                .use { cursor -> buildString { while (cursor.moveToNext()) append(cursor.getString(3)) } }
            assertTrue(plan, plan.contains("index_messages_conversationId_createdAt_id"))
            // Restore still uses the historical table rows/INSERT OR IGNORE and keeps the index.
            dao.clearAll()
            dao.insertAllBackup(saved)
            val rows = dao.observeMessageWindow(messageWindowQuery("chat", MessageWindowAnchor.Latest)).first()
            assertEquals(saved, rows)
            assertEquals(26, com.flectos.data.backup.BackupRepository.DB_VERSION)
            assertEquals(sql.version, com.flectos.data.backup.BackupRepository.DB_VERSION)
        } finally { db.close(); context.deleteDatabase(filename) }
    }
}
