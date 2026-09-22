package com.flectos.data.local

import android.content.Context
import androidx.room.Room
import com.flectos.data.local.entities.DeletedMessageEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * FL-37: il predicato di soppressione, quello che i repository interrogano davvero
 * (`MessageRepository` all'arrivo di un messaggio, `GroupRepository` per i kind:1060
 * Tipo B).
 *
 * `DeletedMessagesTombstoneTest` verifica i FATTI registrati; questo file lega quei
 * fatti alla domanda di produzione, `isDeletedBy(rumorId, deleter)`: «esiste un
 * tombstone per QUESTO rumorId chiesto da COSTUI?». La distinzione è il cuore della
 * correzione: la vecchia `deleterOf(rumorId)` aveva UNA risposta sola, e chiunque
 * poteva riscriverla.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DeletedMessagesTombstoneQueryTest {

    private val context: Context = RuntimeEnvironment.getApplication()
    private lateinit var db: AppDatabase
    private lateinit var dao: DeletedMessageDao

    private val rumor = "3f".repeat(32)
    private val autore = "a1".repeat(32)
    private val estraneo = "b2".repeat(32)

    @Before
    fun apriDatabaseInMemoria() {
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        dao = db.deletedMessageDao()
    }

    @After
    fun chiudiDatabase() = db.close()

    @Test
    fun `l autore sopprime anche quando il kind 5 arriva prima del messaggio`() = runBlocking {
        dao.upsert(DeletedMessageEntity(rumor, autore))

        assertTrue(
            "il tombstone dell'autore deve sopprimere il messaggio che arriva dopo",
            dao.isDeletedBy(rumor, autore),
        )
    }

    @Test
    fun `il tombstone di un estraneo non risponde per l autore`() = runBlocking {
        dao.upsert(DeletedMessageEntity(rumor, estraneo))

        assertTrue("l'estraneo ha registrato il proprio fatto", dao.isDeletedBy(rumor, estraneo))
        assertFalse(
            "il fatto dell'estraneo non è il fatto dell'autore",
            dao.isDeletedBy(rumor, autore),
        )
    }

    @Test
    fun `dopo un kind 5 estraneo l autore sopprime ancora`() = runBlocking {
        dao.upsert(DeletedMessageEntity(rumor, autore))
        dao.upsert(DeletedMessageEntity(rumor, estraneo))

        assertTrue(
            "la cancellazione vera deve continuare a funzionare dopo il kind 5 di un estraneo",
            dao.isDeletedBy(rumor, autore),
        )
        assertFalse("un terzo pubkey non è soppresso", dao.isDeletedBy(rumor, "cc".repeat(32)))
    }

    @Test
    fun `un rumore su un altro rumorId non sopprime questo`() = runBlocking {
        dao.upsert(DeletedMessageEntity("9c".repeat(32), autore))

        assertFalse(
            "il tombstone è per un altro messaggio: questo non va soppresso",
            dao.isDeletedBy(rumor, autore),
        )
    }
}
