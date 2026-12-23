package com.flectos.data.local

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import com.flectos.data.local.entities.DeletedMessageEntity
import com.flectos.di.MIGRATION_17_18
import com.flectos.di.MIGRATION_18_19
import com.flectos.di.MIGRATION_19_20
import com.flectos.di.MIGRATION_20_21
import com.flectos.di.MIGRATION_21_22
import com.flectos.di.MIGRATION_22_23
import com.flectos.di.MIGRATION_23_24
import com.flectos.di.MIGRATION_24_25
import com.flectos.di.MIGRATION_25_26
import com.google.gson.JsonParser
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * FL-37: la migrazione 17 → 18, quella che porta il tombstone dalla chiave
 * `rumorId` alla chiave composta `(rumorId, deleterPubkey)`.
 *
 * Perché merita un test a sé: se la copia sbaglia, i tombstone SPARISCONO, e un
 * tombstone mancante non è un dato perso in silenzio — è un messaggio che l'autore
 * aveva eliminato e che RICOMPARE alla prima ri-consegna del gift wrap. È il modo
 * peggiore in cui questa migrazione può fallire, ed è il motivo per cui la DDL
 * nuova, la copia, il DROP e la RENAME sono verificati qui uno per uno.
 *
 * Il database v17 si costruisce a mano e si apre con la VERA `AppDatabase` più la
 * VERA migrazione: all'apertura Room esegue la migrazione E la sua validazione di
 * schema (lo stesso confronto di `TableInfo` che fa in produzione), quindi una DDL
 * divergente da quella generata per l'entity fa fallire il test con «Migration
 * didn't properly handle: deleted_messages». Non si usa `MigrationTestHelper`
 * (room-testing) perché non è una dipendenza del progetto: qui Room viene comunque
 * esercitato davvero.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DeletedMessagesMigrationTest {

    private val context: Context = RuntimeEnvironment.getApplication()
    private val nomeDb = "migrazione-tombstone-test.db"

    private val rumor = "3f".repeat(32)
    private val altroRumor = "9c".repeat(32)
    private val autore = "a1".repeat(32)
    private val estraneo = "b2".repeat(32)

    @Before
    fun pulisciPrima() {
        context.deleteDatabase(nomeDb)
    }

    @After
    fun pulisciDopo() {
        context.deleteDatabase(nomeDb)
    }

    /** La DDL della v17: la stessa che ha creato la tabella in MIGRATION_8_9. */
    private val ddlV17 =
        "CREATE TABLE IF NOT EXISTS deleted_messages " +
            "(rumorId TEXT NOT NULL PRIMARY KEY, deleterPubkey TEXT NOT NULL)"

    /**
     * Scrive su file un database nella forma v17: tutte le tabelle come le genera
     * Room alla v18 (fra 17 e 18 cambia SOLO deleted_messages) tranne
     * deleted_messages, che resta la v17, con `user_version = 17`.
     *
     * `room_master_table` non viene ricreata: senza di lei Room tratta il file come
     * un database preesistente, ne valida lo schema e scrive l'identità — che è
     * esattamente il percorso di un'installazione che aggiorna.
     */
    private fun preparaDatabaseV17(tombstone: List<Pair<String, String>>) {
        val schema = listOf(
            File("app/schemas/com.flectos.data.local.AppDatabase/18.json"),
            File("schemas/com.flectos.data.local.AppDatabase/18.json"),
        ).first { it.isFile }
        val entities = JsonParser.parseString(schema.readText()).asJsonObject
            .getAsJsonObject("database").getAsJsonArray("entities")
        val dichiarazioni = entities.flatMap { element ->
            val entity = element.asJsonObject
            val name = entity.get("tableName").asString
            if (name == "deleted_messages") emptyList() else {
                listOf(entity.get("createSql").asString.replace("\${TABLE_NAME}", name)) +
                    (entity.getAsJsonArray("indices")?.toList() ?: emptyList()).map {
                        it.asJsonObject.get("createSql").asString.replace("\${TABLE_NAME}", name)
                    }
            }
        }

        val file = context.getDatabasePath(nomeDb)
        file.parentFile?.mkdirs()
        val raw = SQLiteDatabase.openOrCreateDatabase(file, null)
        dichiarazioni.forEach { raw.execSQL(it) }
        raw.execSQL(ddlV17)
        for ((r, d) in tombstone) {
            raw.execSQL(
                "INSERT INTO deleted_messages (rumorId, deleterPubkey) VALUES (?, ?)",
                arrayOf(r, d),
            )
        }
        raw.version = 17
        raw.close()
    }

    /** Apre il file con Room e la migrazione vera, forzando migrazione + validazione. */
    private fun apriMigrato(): AppDatabase =
        Room.databaseBuilder(context, AppDatabase::class.java, nomeDb)
            .addMigrations(MIGRATION_17_18, MIGRATION_18_19, MIGRATION_19_20, MIGRATION_20_21, MIGRATION_21_22, MIGRATION_22_23, MIGRATION_23_24, MIGRATION_24_25, MIGRATION_25_26)
            .build()
            .also { it.openHelper.writableDatabase }

    @Test
    fun `la migrazione conserva tutti i tombstone esistenti`() = runBlocking {
        // "Tabella piena": molti tombstone. Nella v17 la chiave è il solo rumorId,
        // quindi due righe per lo stesso rumorId NON possono esistere — è il difetto,
        // non un caso da preparare: qui si verifica che la copia non ne perda nessuna.
        val salvati = buildList {
            add(rumor to autore)
            add(altroRumor to estraneo)
            for (i in 0 until 200) add("${i.toString(16).padStart(2, '0')}${"77".repeat(31)}" to autore)
        }
        preparaDatabaseV17(salvati)
        val db = apriMigrato()
        val letti = db.deletedMessageDao().getAll().map { it.rumorId to it.deleterPubkey }.toSet()
        db.close()

        assertEquals(
            "chi aggiorna non deve perdere nessun tombstone: un tombstone perso è un " +
                "messaggio eliminato che ricompare",
            salvati.toSet(),
            letti,
        )
    }

    @Test
    fun `la chiave primaria migrata e composta nell ordine atteso`() {
        preparaDatabaseV17(listOf(rumor to autore))
        val db = apriMigrato()
        val posizioni = HashMap<String, Int>()
        db.openHelper.writableDatabase.query("PRAGMA table_info(deleted_messages)")
            .use { cursore ->
                val colonnaNome = cursore.getColumnIndexOrThrow("name")
                val colonnaPk = cursore.getColumnIndexOrThrow("pk")
                while (cursore.moveToNext()) {
                    posizioni[cursore.getString(colonnaNome)] = cursore.getInt(colonnaPk)
                }
            }
        db.close()

        assertEquals(
            "la chiave primaria deve essere (rumorId, deleterPubkey), nello stesso " +
                "ordine che Room si aspetta",
            mapOf("rumorId" to 1, "deleterPubkey" to 2),
            posizioni,
        )
    }

    @Test
    fun `dopo la migrazione due deleter convivono sullo stesso rumorId`() = runBlocking {
        preparaDatabaseV17(listOf(rumor to autore))
        val db = apriMigrato()
        val dao = db.deletedMessageDao()
        // Il kind:5 di un estraneo, dopo l'aggiornamento: si aggiunge, non sovrascrive.
        dao.upsert(DeletedMessageEntity(rumor, estraneo))
        val letti = dao.getAll().map { it.rumorId to it.deleterPubkey }.toSet()
        val autoreSopprime = dao.isDeletedBy(rumor, autore)
        db.close()

        assertEquals(
            "il fatto dell'autore (migrato) e quello dell'estraneo devono coesistere",
            setOf(rumor to autore, rumor to estraneo),
            letti,
        )
        assertTrue(
            "dopo la migrazione la soppressione dell'autore deve continuare a valere",
            autoreSopprime,
        )
    }

    /**
     * Un cambio di versione senza migrazione registrata non è un test che si può
     * fare "di comportamento": Room fallisce solo su un database già esistente, e
     * in produzione il costo dell'errore è il crash all'avvio di OGNI utente che
     * aggiorna. Si verificano perciò le tre cose che devono muoversi insieme —
     * versione dichiarata, salto coperto dalla migrazione, migrazione passata a
     * `addMigrations` — leggendo i due sorgenti, come già fa TapjackingTest per
     * un'altra invariante che vive solo nel codice. (`@Database` ha retention
     * CLASS, quindi la versione non si legge dall'annotazione a runtime.)
     */
    @Test
    fun `la migrazione e registrata e copre il salto di versione`() {
        val appDatabase = fileDiProduzione("com/flectos/data/local/AppDatabase.kt")
        val databaseModule = fileDiProduzione("com/flectos/di/DatabaseModule.kt")
        val versione = Regex("version\\s*=\\s*(\\d+)").find(appDatabase)?.groupValues?.get(1)?.toInt()

        assertTrue("AppDatabase deve coprire almeno la migrazione v18", versione != null && versione >= 18)
        assertEquals("la migrazione deve partire dalla v17", 17, MIGRATION_17_18.startVersion)
        assertEquals("la migrazione deve arrivare alla v18", 18, MIGRATION_17_18.endVersion)
        assertTrue(
            "MIGRATION_17_18 non è passata a addMigrations: chi aggiorna crasha con " +
                "'A migration from 17 to 18 was required but not found'",
            Regex("addMigrations\\([^)]*MIGRATION_17_18").containsMatchIn(databaseModule),
        )
    }

    /** I sorgenti di produzione, letti dalla directory di lavoro dei test (`app/`). */
    private fun fileDiProduzione(rel: String): String =
        listOf(File("app/src/main/kotlin/$rel"), File("src/main/kotlin/$rel"))
            .firstOrNull { it.isFile }?.readText()
            ?: error("$rel non trovato dalla directory di lavoro")
}
