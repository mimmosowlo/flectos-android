package com.flectos.data.local

import android.content.Context
import androidx.room.Room
import com.flectos.data.local.entities.DeletedMessageEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * FL-37 (audit 2026-09-21): «Tombstones keyed on rumorId alone (resurrection)».
 *
 * Il tombstone serve a sopprimere la RI-CONSEGNA del gift wrap di un messaggio
 * eliminato "per tutti" (NIP-09 kind:5): il wrap originale resta sui relay e torna,
 * e il tombstone lo blocca all'arrivo. Con la chiave sul solo rumorId l'`@Upsert`
 * della DAO era last-writer-wins: il kind:5 di un ESTRANO per lo stesso rumorId
 * (l'id viaggia nei tag `e` di risposte e inoltri, quindi chi lo conosce può
 * inviarlo) sovrascriveva il fatto registrato dall'autore. Da lì in poi il
 * controllo "il deleter è l'autore del messaggio?" non scattava più, e il messaggio
 * che l'autore aveva eliminato RICOMPARIVA.
 *
 * Questi test parlano alla DAO come le parlano i repository: registrano il fatto
 * "rumorId eliminato da deleterPubkey" e leggono la tabella. La soppressione, in
 * produzione, è la domanda «esiste un tombstone per questo rumorId il cui deleter è
 * l'autore?» (`DeletedMessageDao.isDeletedBy`, coperta da
 * DeletedMessagesTombstoneQueryTest): qui si verifica il FATTO che quella domanda
 * legge, cioè esattamente ciò che l'`@Upsert` sovrascriveva.
 */
@RunWith(RobolectricTestRunner::class)
// SDK 34 e non il default: il targetSdk 36 chiede Java 21, questo ambiente ha il
// 17. Gli altri test Robolectric del repo fanno lo stesso.
@Config(sdk = [34])
class DeletedMessagesTombstoneTest {

    private val context: Context = RuntimeEnvironment.getApplication()
    private lateinit var db: AppDatabase
    private lateinit var dao: DeletedMessageDao

    private val rumor = "3f".repeat(32)
    private val altroRumor = "9c".repeat(32)
    private val autore = "a1".repeat(32)
    private val estraneo = "b2".repeat(32)

    @Before
    fun apriDatabaseInMemoria() {
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        dao = db.deletedMessageDao()
    }

    @After
    fun chiudiDatabase() = db.close()

    /** I fatti registrati, nella forma che interroga la soppressione. */
    private suspend fun fatti(): Set<Pair<String, String>> =
        dao.getAll().map { it.rumorId to it.deleterPubkey }.toSet()

    @Test
    fun `un tombstone estraneo non cancella quello dell autore`() = runBlocking {
        dao.upsert(DeletedMessageEntity(rumor, autore))
        // Un estraneo che conosce il rumorId manda il PROPRIO kind:5 sullo stesso
        // messaggio. Solo l'autore può eliminarlo, ma il fatto va comunque registrato
        // senza distruggere quello dell'autore.
        dao.upsert(DeletedMessageEntity(rumor, estraneo))

        val registrati = fatti()
        assertEquals(
            "i due fatti devono coesistere: il kind 5 di un estraneo non può " +
                "sovrascrivere quello dell'autore",
            setOf(rumor to autore, rumor to estraneo),
            registrati,
        )
        // Questa è la condizione di soppressione: se il fatto dell'autore non c'è
        // più, il gift wrap ri-consegnato viene salvato e il messaggio ricompare.
        assertTrue(
            "il messaggio eliminato dall'autore deve restare soppresso",
            registrati.contains(rumor to autore),
        )
    }

    @Test
    fun `un tombstone estraneo non sopprime il messaggio di un autore diverso`() = runBlocking {
        dao.upsert(DeletedMessageEntity(rumor, estraneo))

        val registrati = fatti()
        assertEquals("c'è il solo fatto dell'estraneo", setOf(rumor to estraneo), registrati)
        assertFalse(
            "nessun fatto dell'autore: il suo messaggio non va soppresso",
            registrati.contains(rumor to autore),
        )
    }

    @Test
    fun `il tombstone che arriva prima del messaggio sopprime lo stesso`() = runBlocking {
        // Il kind:5 arriva per primo: il messaggio non è ancora in tabella. Il
        // tombstone deve bastare da solo, e non dipendere da un messaggio da
        // confrontare.
        dao.upsert(DeletedMessageEntity(rumor, autore))

        assertTrue(
            "un tombstone dell'autore arrivato prima del messaggio deve sopprimerlo",
            fatti().contains(rumor to autore),
        )
    }

    @Test
    fun `il dump e il restore del backup conservano i deleter di uno stesso rumorId`() = runBlocking {
        // Il backup passa da getAll() (dump) e upsertAll() (restore): con la chiave
        // composta il round-trip deve riportare TUTTI i fatti, non uno per rumorId.
        val salvati = listOf(
            DeletedMessageEntity(rumor, autore),
            DeletedMessageEntity(rumor, estraneo),
            DeletedMessageEntity(altroRumor, autore),
        )
        dao.upsertAll(salvati)

        assertEquals(
            "il restore deve ricostruire tutti i tombstone del dump",
            salvati.map { it.rumorId to it.deleterPubkey }.toSet(),
            fatti(),
        )

        // Restore in una tabella vuota, che è il caso di un'installazione nuova.
        dao.clearAll()
        assertTrue("clearAll deve svuotare la tabella", dao.getAll().isEmpty())
        dao.upsertAll(salvati)
        assertEquals("dopo il restore i fatti sono di nuovo tre", 3, dao.getAll().size)
    }
}
