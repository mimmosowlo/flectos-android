package com.flectos.data.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * FL-42 (audit 2026-09-21): un relay ostile può mandare frame enormi e far pagare
 * il parse JSON prima che qualunque verifica possa scartarli. Qui si fissa il
 * confine: sotto il tetto passa, sopra no, e il tetto è quello che il codice dice
 * di essere (se qualcuno lo abbassa per sbaglio a un valore che taglia i messaggi
 * veri, questo test lo urla).
 */
class NostrWebSocketFrameTest {

    @Test
    fun `un frame normale passa`() {
        assertTrue(frameAmmesso(0))
        assertTrue(frameAmmesso(2_000))
        // Un gift wrap al tetto del nostro inbox (128 KB) deve passare: il tetto
        // dei frame non deve tagliare i messaggi legittimi.
        assertTrue(frameAmmesso(128 * 1024))
    }

    @Test
    fun `il confine e esattamente il tetto, non uno di meno`() {
        assertTrue(frameAmmesso(MAX_FRAME_CHARS))
        assertFalse(frameAmmesso(MAX_FRAME_CHARS + 1))
    }

    @Test
    fun `il tetto resta ampio abbastanza per un 39101 di gruppo grande`() {
        // Un elenco membri con ~2000 pubkey (64 hex + ruolo + virgole) sta in
        // ~150 KB: se il tetto scendesse sotto, i gruppi grandi smetterebbero di
        // sincronizzare. Qui il test difende il valore, non solo la funzione.
        assertEquals(512 * 1024, MAX_FRAME_CHARS)
        assertTrue(frameAmmesso(200_000))
    }

    @Test
    fun `un frame da decine di MB viene rifiutato`() {
        assertFalse(frameAmmesso(64 * 1024 * 1024))
    }
}
