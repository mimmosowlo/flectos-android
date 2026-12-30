package com.flectos.domain.drive

import com.flectos.data.remote.BlossomUploadException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * La regola dell'attesa fra due tentativi dello stesso chunk.
 *
 * Gemella di `attesaPrimaDiRitentare` sul web, e provata per gli stessi motivi:
 * è la differenza fra un file da 1,55 GB che si riprende e uno che riparte da
 * zero, e sbagliare un caso qui non produce un errore di compilazione ma un
 * caricamento che fallisce dopo mezz'ora.
 */
class BlossomRetryPolicyTest {

    @Test
    fun `un 5xx si ritenta con attesa che raddoppia`() {
        assertEquals(1_500L, BlossomRetryPolicy.attesaMs(500, null, 1))
        assertEquals(3_000L, BlossomRetryPolicy.attesaMs(503, null, 2))
        assertEquals(6_000L, BlossomRetryPolicy.attesaMs(500, null, 3))
    }

    @Test
    fun `la rete caduta e' il caso piu' ritentabile`() {
        // status null = la richiesta non e' nemmeno partita (DNS, timeout, assenza
        // di rete): stesso trattamento di un 5xx.
        assertEquals(1_500L, BlossomRetryPolicy.attesaMs(null, null, 1))
    }

    @Test
    fun `dopo il numero massimo di tentativi si rinuncia`() {
        assertNull(BlossomRetryPolicy.attesaMs(500, null, BlossomRetryPolicy.TENTATIVI_MAX))
        assertNull(BlossomRetryPolicy.attesaMs(429, 5, BlossomRetryPolicy.TENTATIVI_MAX))
    }

    @Test
    fun `un 429 si aspetta esattamente quanto chiede il server`() {
        assertEquals(45_000L, BlossomRetryPolicy.attesaMs(429, 45, 1))
        assertEquals(1_000L, BlossomRetryPolicy.attesaMs(429, 1, 1))
    }

    @Test
    fun `un 429 senza Retry-After non diventa mai zero`() {
        // Riprovare subito e' la cosa peggiore: il server ha appena detto che non
        // e' il momento.
        assertEquals(BlossomRetryPolicy.RETRY_AFTER_DEFAULT_SEC * 1000, BlossomRetryPolicy.attesaMs(429, null, 1))
        assertEquals(1_000L, BlossomRetryPolicy.attesaMs(429, 0, 1))
    }

    @Test
    fun `un'attesa troppo lunga non si fa in linea`() {
        // Un'ora di barra ferma e' peggio di un errore: si esce, e l'utente
        // riprende quando vuole (i chunk gia' caricati restano validi).
        assertNull(BlossomRetryPolicy.attesaMs(429, 3600, 1))
        assertEquals(60_000L, BlossomRetryPolicy.attesaMs(429, 60, 1))
    }

    @Test
    fun `i guasti nel merito non si ritentano`() {
        // Quota esaurita e file troppo grande: ripetere la stessa richiesta
        // darebbe lo stesso esito bruciando centinaia di MB.
        assertNull(BlossomRetryPolicy.attesaMs(402, null, 1))
        assertNull(BlossomRetryPolicy.attesaMs(413, null, 1))
        assertNull(BlossomRetryPolicy.attesaMs(401, null, 1))
        assertNull(BlossomRetryPolicy.attesaMs(400, null, 1))
    }

    @Test
    fun `l'attesa cresce ma resta sotto il tetto`() {
        // Entro TENTATIVI_MAX il valore più alto è 6s. Il tetto di 15s esiste
        // perché questa è anche il posto in cui si cambia il numero di tentativi,
        // e un cambio distratto non deve far crescere l'attesa senza fine: senza
        // il tetto, il tentativo 10 chiederebbe 12 minuti di barra ferma.
        assertEquals(1_500L, BlossomRetryPolicy.attesaMs(500, null, 1))
        assertEquals(3_000L, BlossomRetryPolicy.attesaMs(500, null, 2))
        assertEquals(6_000L, BlossomRetryPolicy.attesaMs(500, null, 3))
        assertTrue(BlossomRetryPolicy.BACKOFF_MAX_MS >= 6_000L)
    }

    @Test
    fun `dalla causa si legge lo stato`() {
        assertEquals(1_500L, BlossomRetryPolicy.attesaMs(BlossomUploadException("giu'", 503), 1))
        assertEquals(45_000L, BlossomRetryPolicy.attesaMs(BlossomUploadException("rate", 429, 45), 1))
        assertEquals(1_500L, BlossomRetryPolicy.attesaMs(BlossomUploadException("rete", null), 1))
    }

    @Test
    fun `un errore che non e' di Blossom non si ritenta`() {
        // Cifratura, stream chiuso, bug: non e' transitorio, e ritentarlo
        // nasconderebbe il difetto dietro tre attese.
        assertNull(BlossomRetryPolicy.attesaMs(IllegalStateException("chiave assente"), 1))
        assertNull(BlossomRetryPolicy.attesaMs(RuntimeException("boom"), 1))
    }

    @Test
    fun `Retry-After enorme non fa overflow Long`() {
        assertNull(BlossomRetryPolicy.attesaMs(429, Long.MAX_VALUE, 1))
        assertNull(BlossomRetryPolicy.attesaMs(429, Long.MAX_VALUE / 1000L + 1L, 1))
    }
}
