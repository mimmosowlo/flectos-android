package com.flectos.data.local

import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import com.flectos.data.local.entities.OutboxEntity
import com.flectos.di.MIGRATION_20_21
import com.flectos.di.MIGRATION_21_22
import com.flectos.di.MIGRATION_22_23
import com.flectos.di.MIGRATION_23_24
import com.flectos.di.MIGRATION_24_25
import com.flectos.di.MIGRATION_25_26
import com.google.gson.JsonParser
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/**
 * v20 -> v21 aggiunge la coda di uscita: i messaggi esistenti restano, la tabella
 * nuova nasce vuota e si comporta come la usa OutboxRepository.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OutboxMigrationTest {

    private fun riga(id: String, chat: String, evento: String) = OutboxEntity(
        messageId = id, recipientPubkey = chat, recipientEventId = evento,
        recipientEventJson = "{}", selfEventJson = null, createdAt = 1_000,
    )

    @Test fun `la versione 20 migra tenendo i messaggi, e la coda funziona`() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val filename = "outbox-migration.db"
        context.deleteDatabase(filename)
        val schema = listOf(File("app/schemas/com.flectos.data.local.AppDatabase/20.json"),
            File("schemas/com.flectos.data.local.AppDatabase/20.json")).first { it.isFile }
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
            old.execSQL("INSERT INTO messages (id,conversationId,senderPubkey,content,createdAt,isOwn) VALUES ('kept','chat','me','ciao',123,1)")
            old.version = 20
        }
        val db = Room.databaseBuilder(context, AppDatabase::class.java, filename).addMigrations(MIGRATION_20_21, MIGRATION_21_22, MIGRATION_22_23, MIGRATION_23_24, MIGRATION_24_25, MIGRATION_25_26).build()
        try {
            assertEquals("ciao", db.messageDao().findById("kept")!!.content)
            val outbox = db.outboxDao()
            assertEquals(0, outbox.all().size)

            outbox.insert(riga("m1", "alice", "e1"))
            outbox.insert(riga("m2", "alice", "e2"))
            outbox.insert(riga("m3", "bob", "e3"))
            assertEquals(listOf("m1", "m2", "m3"), outbox.observe().first().map { it.messageId })

            outbox.countAttempt("m1", "e1")
            assertEquals(1, outbox.findAll("m1").single().attempts)

            // Un relay ha accettato il gift wrap del destinatario.
            outbox.deleteByRecipientEvent("e1")
            assertEquals(0, outbox.findAll("m1").size)
            // Eliminato il messaggio prima che partisse.
            outbox.delete("m3")
            assertEquals(0, outbox.findAll("m3").size)
            // Eliminata la conversazione.
            outbox.insert(riga("m4", "alice", "e4"))
            outbox.deleteConversation("alice")
            assertEquals(0, outbox.all().size)

            // Gruppo: piu' righe per lo stesso messaggio, una per gift wrap.
            outbox.insert(riga("g-msg", "bob", "w1").copy(groupId = "g1"))
            outbox.insert(riga("g-msg", "carla", "w2").copy(groupId = "g1"))
            assertEquals(2, outbox.findAll("g-msg").size)
            // Eliminare la chat 1:1 con bob non tocca i messaggi di gruppo.
            outbox.deleteConversation("bob")
            assertEquals(2, outbox.findAll("g-msg").size)
            outbox.deleteGroup("g1")
            assertEquals(0, outbox.all().size)

            // pruneStale: via gli orfani vecchi e gli effimeri scaduti, il resto resta.
            db.messageDao().insert(com.flectos.data.local.entities.MessageEntity(
                id = "vivo", conversationId = "c", senderPubkey = "me", content = "x", createdAt = 1, isOwn = true))
            db.messageDao().insert(com.flectos.data.local.entities.MessageEntity(
                id = "scaduto", conversationId = "c", senderPubkey = "me", content = "x", createdAt = 1, isOwn = true, expiresAt = 500))
            outbox.insert(riga("vivo", "c", "e-vivo").copy(createdAt = 100))
            outbox.insert(riga("scaduto", "c", "e-scaduto").copy(createdAt = 100))
            outbox.insert(riga("orfano-vecchio", "c", "e-ov").copy(createdAt = 100))
            outbox.insert(riga("orfano-giovane", "c", "e-og").copy(createdAt = 9_999))
            outbox.pruneStale(cutoffMs = 5_000, nowSec = 1_000)
            assertEquals(setOf("vivo", "orfano-giovane"), outbox.all().map { it.messageId }.toSet())

            outbox.restartClock("vivo", 42)
            assertEquals(42, outbox.findAll("vivo").single().createdAt)
            outbox.clearAll()
            assertEquals(0, outbox.all().size)
        } finally { db.close(); context.deleteDatabase(filename) }
    }

    @Test fun `la versione 21 migra alla 22 senza perdere la coda`() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val filename = "outbox-migration-21.db"
        context.deleteDatabase(filename)
        val schema = listOf(File("app/schemas/com.flectos.data.local.AppDatabase/21.json"),
            File("schemas/com.flectos.data.local.AppDatabase/21.json")).first { it.isFile }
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
            old.execSQL("INSERT INTO outbox (messageId,recipientPubkey,recipientEventId,recipientEventJson,selfEventJson,createdAt,attempts) VALUES ('m1','alice','e1','{}','{}',1000,3)")
            old.version = 21
        }
        val db = Room.databaseBuilder(context, AppDatabase::class.java, filename).addMigrations(MIGRATION_21_22, MIGRATION_22_23, MIGRATION_23_24, MIGRATION_24_25, MIGRATION_25_26).build()
        try {
            val row = db.outboxDao().findAll("m1").single()
            assertEquals("alice", row.recipientPubkey)
            assertEquals(3, row.attempts)
            assertNull(row.groupId)
        } finally { db.close(); context.deleteDatabase(filename) }
    }
}
