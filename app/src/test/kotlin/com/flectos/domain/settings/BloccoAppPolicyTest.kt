package com.flectos.domain.settings

import com.flectos.domain.settings.BloccoAppPolicy.Esito
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Il blocco rimandato non deve poter essere cancellato da fuori.
 *
 * La regola e' di tre righe, e sarebbe il tipo di codice che non si verifica
 * «perche' si legge». Il difetto che c'era si leggeva benissimo e nessuno lo ha
 * visto: `backgroundedAt = 0L` stava in fondo a `onStart`, fuori dall'`if`,
 * quindi azzerava il cronometro anche quando il blocco era stato SALTATO.
 */
class BloccoAppPolicyTest {

    private val soglia = 5 * 60 * 1000L

    @Test
    fun `sotto la soglia non si blocca`() {
        assertEquals(Esito.NIENTE, BloccoAppPolicy.valuta(0L, soglia, chiamataInCorso = false))
        assertEquals(Esito.NIENTE, BloccoAppPolicy.valuta(soglia, soglia, chiamataInCorso = false))
        assertEquals(
            "nemmeno con una chiamata: sotto la soglia non c'e' niente da rimandare",
            Esito.NIENTE,
            BloccoAppPolicy.valuta(soglia, soglia, chiamataInCorso = true)
        )
    }

    @Test
    fun `oltre la soglia, senza chiamata, si blocca`() {
        assertEquals(Esito.BLOCCA, BloccoAppPolicy.valuta(soglia + 1, soglia, chiamataInCorso = false))
    }

    @Test
    fun `durante una chiamata si rimanda, non si blocca`() {
        assertEquals(Esito.RIMANDA, BloccoAppPolicy.valuta(soglia * 10, soglia, chiamataInCorso = true))
    }

    /**
     * Il cuore della faccenda.
     *
     * Azzerare il cronometro su un blocco RIMANDATO significa perdere il debito:
     * bastava che l'app tornasse in primo piano mentre il telefono squillava —
     * uno stato che dura fino a 60 secondi e che chiunque possa chiamarti sa
     * produrre — e il blocco dovuto spariva per sempre, non per quei 60 secondi.
     */
    @Test
    fun `un blocco rimandato conserva il cronometro`() {
        assertFalse(
            "rimandare e' tenere il debito: azzerare qui lo cancella",
            BloccoAppPolicy.azzeraCronometro(Esito.RIMANDA)
        )
        assertTrue(BloccoAppPolicy.azzeraCronometro(Esito.BLOCCA))
        assertTrue(BloccoAppPolicy.azzeraCronometro(Esito.NIENTE))
    }

    /**
     * La sequenza completa, come la vive l'utente.
     *
     * App in sfondo dieci minuti, squillo, l'app torna in primo piano durante lo
     * squillo, la chiamata finisce, l'app torna in primo piano di nuovo. Il
     * blocco deve arrivare al secondo ritorno.
     */
    @Test
    fun `dopo la chiamata il blocco arriva comunque`() {
        var cronometro = 10 * 60 * 1000L

        val durante = BloccoAppPolicy.valuta(cronometro, soglia, chiamataInCorso = true)
        assertEquals(Esito.RIMANDA, durante)
        if (BloccoAppPolicy.azzeraCronometro(durante)) cronometro = 0L

        val dopo = BloccoAppPolicy.valuta(cronometro, soglia, chiamataInCorso = false)
        assertEquals(
            "il cronometro non e' stato azzerato, quindi il debito e' ancora li'",
            Esito.BLOCCA,
            dopo
        )
    }
}
