package com.flectos.domain.calls

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * F-20: un contatto poteva far squillare il telefono all'infinito.
 *
 * Il rischio nel correggerlo è l'opposto del problema: un limite troppo stretto
 * zittisce chi ha davvero bisogno di essere richiamato. Questi test fissano
 * entrambi i lati — che l'insistenza venga fermata, e che l'uso normale non
 * incontri mai il limite.
 *
 * Gli stessi casi sono fissati nella suite web (`ringBudget.test.ts`): le due
 * piattaforme devono comportarsi allo stesso modo, altrimenti la stessa persona
 * verrebbe zittita sul telefono e non sul browser.
 *
 * Test PURO JVM: la policy non tocca Android, la persistenza sta altrove.
 */
class RingBudgetPolicyTest {

    private val T0 = 1_700_000_000_000L

    /** Consuma [n] squilli a partire da [base], restituendo lo stato finale. */
    private fun consuma(n: Int, base: Long = T0, iniziale: StatoSquilli = StatoSquilli()): StatoSquilli {
        var s = iniziale
        for (i in 0 until n) s = RingBudgetPolicy.decidi(s, base + i * 1000L).nuovoStato
        return s
    }

    // ── Uso normale: il limite non si incontra ───────────────────────────────

    @Test
    fun `i primi squilli passano tutti`() {
        var s = StatoSquilli()
        for (i in 0 until RingBudgetPolicy.MAX_SQUILLI) {
            val d = RingBudgetPolicy.decidi(s, T0 + i * 1000L)
            assertTrue("squillo ${i + 1} negato", d.consenti)
            s = d.nuovoStato
        }
    }

    @Test
    fun `passata la finestra si riparte puliti`() {
        val s = consuma(RingBudgetPolicy.MAX_SQUILLI)
        val esaurito = RingBudgetPolicy.decidi(s, T0 + 6000)
        assertFalse(esaurito.consenti)

        val dopo = T0 + RingBudgetPolicy.SILENZIO_BASE_MS + RingBudgetPolicy.FINESTRA_MS + 10_000
        assertTrue(RingBudgetPolicy.decidi(esaurito.nuovoStato, dopo).consenti)
    }

    // ── Insistenza: il limite scatta ─────────────────────────────────────────

    @Test
    fun `oltre il budget non si squilla piu`() {
        val s = consuma(RingBudgetPolicy.MAX_SQUILLI)
        assertFalse(RingBudgetPolicy.decidi(s, T0 + 6000).consenti)
    }

    @Test
    fun `il silenzio raddoppia a ogni esaurimento`() {
        val primo = RingBudgetPolicy.decidi(consuma(RingBudgetPolicy.MAX_SQUILLI), T0 + 6000)
        val durataPrima = primo.nuovoStato.silenzioFinoA - (T0 + 6000)
        assertEquals(RingBudgetPolicy.SILENZIO_BASE_MS, durataPrima)

        // Passato il primo silenzio, si esaurisce di nuovo.
        val t1 = primo.nuovoStato.silenzioFinoA + RingBudgetPolicy.FINESTRA_MS + 10_000
        val dopoRicarica = consuma(RingBudgetPolicy.MAX_SQUILLI, t1, primo.nuovoStato)
        val secondo = RingBudgetPolicy.decidi(dopoRicarica, t1 + 6000)
        val durataSeconda = secondo.nuovoStato.silenzioFinoA - (t1 + 6000)

        assertTrue("il secondo silenzio deve essere piu' lungo", durataSeconda > durataPrima)
        assertEquals(RingBudgetPolicy.SILENZIO_BASE_MS * 2, durataSeconda)
    }

    @Test
    fun `il silenzio non supera mai il tetto`() {
        // Molti esaurimenti di fila: senza il tetto lo shift sfonderebbe.
        var s = StatoSquilli(emptyList(), 0, 30)
        val d = RingBudgetPolicy.decidi(consuma(RingBudgetPolicy.MAX_SQUILLI, T0, s), T0 + 6000)
        val durata = d.nuovoStato.silenzioFinoA - (T0 + 6000)
        assertTrue("durata $durata oltre il tetto", durata <= RingBudgetPolicy.SILENZIO_MAX_MS)
        assertTrue("durata non positiva: overflow?", durata > 0)
    }

    @Test
    fun `durante il silenzio lo stato non cambia`() {
        // Se ogni tentativo prolungasse il silenzio, chi continua a provare
        // resterebbe bloccato per sempre — anche dopo che il motivo e' passato.
        val esaurito = RingBudgetPolicy.decidi(consuma(RingBudgetPolicy.MAX_SQUILLI), T0 + 6000).nuovoStato
        val durante = RingBudgetPolicy.decidi(esaurito, T0 + 7000)
        assertFalse(durante.consenti)
        assertEquals(esaurito, durante.nuovoStato)
    }

    // ── Parita' con il web ───────────────────────────────────────────────────

    @Test
    fun `stessi parametri della suite web`() {
        // Se divergessero, la stessa persona verrebbe zittita sul telefono e non
        // sul browser (o viceversa), e nessuno capirebbe perche'.
        assertEquals(5, RingBudgetPolicy.MAX_SQUILLI)
        assertEquals(15L * 60 * 1000, RingBudgetPolicy.FINESTRA_MS)
        assertEquals(15L * 60 * 1000, RingBudgetPolicy.SILENZIO_BASE_MS)
        assertEquals(6L * 60 * 60 * 1000, RingBudgetPolicy.SILENZIO_MAX_MS)
    }
}
