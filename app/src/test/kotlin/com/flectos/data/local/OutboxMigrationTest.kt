package com.flectos.data.local

import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import com.flectos.data.local.entities.OutboxEntity
import com.flectos.di.MIGRATION_20_21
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
        val db = Room.databaseBuilder(context, AppDatabase::class.java, filename).addMigrations(MIGRATION_20_21).build()
        try {
            assertEquals("ciao", db.messageDao().findById("kept")!!.content)
            val outbox = db.outboxDao()
            assertEquals(0, outbox.all().size)

            outbox.insert(riga("m1", "alice", "e1"))
            outbox.insert(riga("m2", "alice", "e2"))
            outbox.insert(riga("m3", "bob", "e3"))
            assertEquals(listOf("m1", "m2", "m3"), outbox.observe().first().map { it.messageId })

            outbox.countAttempt("m1")
            assertEquals(1, outbox.find("m1")!!.attempts)

            // Un relay ha accettato il gift wrap del destinatario.
            outbox.deleteByRecipientEvent("e1")
            assertNull(outbox.find("m1"))
            // Eliminato il messaggio prima che partisse.
            outbox.delete("m3")
            assertNull(outbox.find("m3"))
            // Eliminata la conversazione.
            outbox.insert(riga("m4", "alice", "e4"))
            outbox.deleteConversation("alice")
            assertEquals(0, outbox.all().size)
        } finally { db.close(); context.deleteDatabase(filename) }
    }
}
