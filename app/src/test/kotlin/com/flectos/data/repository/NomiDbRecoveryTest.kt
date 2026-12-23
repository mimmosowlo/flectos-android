package com.flectos.data.repository

import com.flectos.data.repository.AccountsRepository.Account
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * FL-40 (audit 2026-09-21): la "cancellazione per recupero" cancellava il solo
 * `flectos.db`, cioè il file del PRIMO account. Gli account successivi hanno un
 * file per-pubkey, quindi su un device multi-account quella schermata non toccava
 * il database che l'utente stava usando: prometteva di cancellare tutti i dati
 * locali e ne lasciava la maggior parte.
 *
 * Qui si fissa la decisione (quali file), che è la parte sbagliata del codice
 * precedente e l'unica testabile senza aprire un database SQLCipher.
 */
class NomiDbRecoveryTest {

    private fun account(pubkey: String, dbName: String) = Account(
        pubkeyHex = pubkey,
        method = "NSEC",
        addedAt = 0,
        dbName = dbName,
    )

    private val primo = "a".repeat(64)
    private val secondo = "b".repeat(64)

    @Test
    fun `device multi-account cancella il DB di OGNI account, non solo quello storico`() {
        val accounts = listOf(account(primo, "flectos.db"), account(secondo, nomeDbPerPubkey(secondo)))
        val nomi = nomiDbDaCancellare(accounts, secondo)
        assertTrue("manca il DB del secondo account (il bug)", nomi.contains(nomeDbPerPubkey(secondo)))
        assertTrue("manca il DB storico", nomi.contains("flectos.db"))
        assertEquals(2, nomi.size)
    }

    @Test
    fun `il DB storico è incluso anche se nessun account lo rivendica`() {
        val nomi = nomiDbDaCancellare(emptyList(), null)
        assertEquals(setOf("flectos.db"), nomi)
    }

    @Test
    fun `registro illeggibile ma identita attiva, si calcola il nome per-pubkey`() {
        // È il caso in cui il registro è andato perso: senza questo, il wipe
        // tornerebbe a cancellare solo il file storico.
        val nomi = nomiDbDaCancellare(emptyList(), secondo)
        assertTrue(nomi.contains(nomeDbPerPubkey(secondo)))
    }

    @Test
    fun `identita attiva presente nel registro, nessun nome duplicato`() {
        val accounts = listOf(account(secondo, nomeDbPerPubkey(secondo)))
        val nomi = nomiDbDaCancellare(accounts, secondo)
        assertEquals(setOf("flectos.db", nomeDbPerPubkey(secondo)), nomi)
    }

    @Test
    fun `il nome per-pubkey non contiene la pubkey intera (non è un identificatore in chiaro nel filesystem)`() {
        val nome = nomeDbPerPubkey(secondo)
        assertTrue(nome.startsWith("flectos-"))
        assertTrue(nome.endsWith(".db"))
        assertFalse(nome.contains(secondo))
    }
}
