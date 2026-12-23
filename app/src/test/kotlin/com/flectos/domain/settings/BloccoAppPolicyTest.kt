package com.flectos.domain.settings

import com.flectos.domain.calls.CallSession.State
import com.flectos.domain.settings.BloccoAppPolicy.Esito
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Blocco dell'app e chiamate (audit 2026-12-05, A-SEC-1 e decisione D2).
 *
 * Il difetto che c'era: una chiamata — squillo compreso — rimandava il blocco,
 * e il rinvio si perdeva. Bastava far squillare il telefono di qualcuno e
 * aprire Flectos per trovarla sbloccata. Ora la chiamata non tocca la decisione
 * di bloccare: compare SOPRA il blocco.
 */
class BloccoAppPolicyTest {

    private val soglia = 5 * 60 * 1000L

    @Test
    fun `sotto la soglia non si blocca`() {
        assertEquals(Esito.NIENTE, BloccoAppPolicy.valuta(0L, soglia))
        assertEquals(Esito.NIENTE, BloccoAppPolicy.valuta(soglia, soglia))
    }

    @Test
    fun `oltre la soglia si blocca`() {
        assertEquals(Esito.BLOCCA, BloccoAppPolicy.valuta(soglia + 1, soglia))
        assertEquals(Esito.BLOCCA, BloccoAppPolicy.valuta(soglia * 10, soglia))
    }

    @Test
    fun `squillo e chiamate compaiono sopra il blocco`() {
        for (s in listOf(State.INCOMING, State.OFFERING, State.CONNECTING, State.CONNECTED)) {
            assertTrue("$s deve comparire sopra il blocco", BloccoAppPolicy.mostraChiamataSopraBlocco(s))
        }
    }

    @Test
    fun `a chiamata finita sopra il blocco non resta niente`() {
        assertFalse(BloccoAppPolicy.mostraChiamataSopraBlocco(State.IDLE))
        assertFalse(BloccoAppPolicy.mostraChiamataSopraBlocco(State.ENDED))
    }

    @Test
    fun `lo schermo si accende solo per lo squillo in arrivo`() {
        assertTrue(BloccoAppPolicy.accendiSchermo(State.INCOMING))
        for (s in listOf(State.OFFERING, State.CONNECTING, State.CONNECTED, State.IDLE, State.ENDED)) {
            assertFalse("$s non deve accendere lo schermo", BloccoAppPolicy.accendiSchermo(s))
        }
    }
}
