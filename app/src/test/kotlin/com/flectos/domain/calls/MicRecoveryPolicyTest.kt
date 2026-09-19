package com.flectos.domain.calls

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * La regola della ripresa del microfono.
 *
 * Il guasto: a schermo spento, o quando un'altra app prende il dispositivo, la
 * registrazione di libwebrtc cade e il sender spedisce silenzio — l'altra persona
 * non sente più niente e nulla, nell'app, se ne accorge. Il rimedio è riavviare
 * la registrazione, e la differenza fra un rimedio e un peggioramento sta tutta
 * in QUESTA politica: senza limiti, riprovare all'infinito terrebbe il telefono
 * in un ciclo di apertura del microfono.
 */
class MicRecoveryPolicyTest {

    private val t0 = 1_000_000L

    private fun decidi(ora: Long, stato: MicRecoveryPolicy.Stato, attiva: Boolean = true, mutato: Boolean = false) =
        MicRecoveryPolicy.decidi(attiva, mutato, ora, stato)

    @Test
    fun `il primo segnale fa ripartire la registrazione`() {
        val d = decidi(t0, MicRecoveryPolicy.Stato())
        assertTrue(d.riparti)
        assertEquals(1, d.nuovoStato.tentativi)
    }

    @Test
    fun `due tentativi ravvicinati non si sovrappongono`() {
        val primo = decidi(t0, MicRecoveryPolicy.Stato())
        // Un secondo dopo: la registrazione non ha ancora avuto il tempo di
        // partire, e un secondo stop/start lascerebbe il dispositivo in uno stato
        // peggiore di prima.
        assertFalse(decidi(t0 + 1_000, primo.nuovoStato).riparti)
        assertTrue(decidi(t0 + MicRecoveryPolicy.INTERVALLO_MIN_MS, primo.nuovoStato).riparti)
    }

    @Test
    fun `la raffica si ferma dopo il numero massimo di tentativi`() {
        var stato = MicRecoveryPolicy.Stato()
        var ora = t0
        repeat(MicRecoveryPolicy.RAFFICA_MAX) {
            val d = decidi(ora, stato)
            assertTrue(d.riparti)
            stato = d.nuovoStato
            ora += MicRecoveryPolicy.INTERVALLO_MIN_MS
        }
        // Quarto tentativo: la raffica è esaurita. Il dispositivo è occupato da
        // qualcun altro, e insistere non lo libera.
        assertFalse(decidi(ora, stato).riparti)
    }

    @Test
    fun `dopo la pausa si apre una raffica nuova`() {
        var stato = MicRecoveryPolicy.Stato()
        var ora = t0
        repeat(MicRecoveryPolicy.RAFFICA_MAX) {
            stato = decidi(ora, stato).nuovoStato
            ora += MicRecoveryPolicy.INTERVALLO_MIN_MS
        }
        assertFalse(decidi(ora, stato).riparti)
        // Trenta secondi dopo la probabilità che il microfono si sia liberato è
        // cambiata: si riprova, con il contatore azzerato.
        val dopo = decidi(t0 + MicRecoveryPolicy.PAUSA_FRA_RAFFICHE_MS, stato)
        assertTrue(dopo.riparti)
        assertEquals(1, dopo.nuovoStato.tentativi)
    }

    @Test
    fun `un microfono volutamente muto non si riavvia`() {
        // Riprendere la registrazione di chi si è zittito lo farebbe sentire:
        // sarebbe il pulsante del muto che smette di funzionare proprio quando
        // serve.
        val d = decidi(t0, MicRecoveryPolicy.Stato(), mutato = true)
        assertFalse(d.riparti)
        assertEquals(MicRecoveryPolicy.Stato(), d.nuovoStato)
    }

    @Test
    fun `a chiamata conclusa non si riavvia niente`() {
        val d = decidi(t0, MicRecoveryPolicy.Stato(tentativi = 1, da = t0), attiva = false)
        assertFalse(d.riparti)
        assertEquals(MicRecoveryPolicy.Stato(), d.nuovoStato)
    }

    @Test
    fun `togliere il muto non consuma la raffica`() {
        // Le cadute segnalate mentre era muto non contano: al primo segnale utile
        // si deve riprovare subito, con la raffica piena.
        val muto = decidi(t0, MicRecoveryPolicy.Stato(), mutato = true)
        val dopo = decidi(t0 + 1_000, muto.nuovoStato)
        assertTrue(dopo.riparti)
        assertEquals(1, dopo.nuovoStato.tentativi)
    }
}
