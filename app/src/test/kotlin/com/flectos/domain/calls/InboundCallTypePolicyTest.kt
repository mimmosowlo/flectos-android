package com.flectos.domain.calls

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * FL-05: la fotocamera di chi aveva spento le videochiamate.
 *
 * Il `call-type` di un 25050 lo sceglie chi chiama, e la sessione lo rileggeva
 * dal segnale: un peer che scriveva "video" accendeva la fotocamera di chi aveva
 * detto di no, mentre la UI annunciava una chiamata vocale. Qui si fissa la
 * regola che rimette l'impostazione al comando, su entrambi i lati: il caso del
 * guasto, e il caso buono che il rimedio non deve rompere.
 *
 * Test PURO JVM: la policy non tocca Android, la persistenza sta altrove.
 */
class InboundCallTypePolicyTest {

    private fun tipo(peer: NipAC.CallType?, video: Boolean) =
        InboundCallTypePolicy.effectiveIncomingType(peer, video)

    // ── Il caso del guasto ───────────────────────────────────────────────────

    @Test
    fun `video dal peer con l'impostazione spenta diventa voce`() {
        // E' esattamente FL-05: prima del rimedio il tipo effettivo restava
        // VIDEO e openMedia apriva la fotocamera. L'impostazione deve vincere
        // sul tipo dichiarato dal peer.
        assertEquals(NipAC.CallType.VOICE, tipo(NipAC.CallType.VIDEO, video = false))
    }

    // ── Il caso buono non si tocca ───────────────────────────────────────────

    @Test
    fun `video dal peer con l'impostazione accesa resta video`() {
        // Chi accetta le videochiamate deve continuare a vedere la propria
        // fotocamera accendersi: il rimedio non deve spegnere un caso legittimo.
        assertEquals(NipAC.CallType.VIDEO, tipo(NipAC.CallType.VIDEO, video = true))
    }

    @Test
    fun `voce dal peer resta voce anche con le videochiamate accese`() {
        // L'impostazione ABILITA il video, non lo impone: chi chiama a voce non
        // deve trovarsi una fotocamera accesa.
        assertEquals(NipAC.CallType.VOICE, tipo(NipAC.CallType.VOICE, video = true))
    }

    @Test
    fun `tipo assente nel segnale vale voce`() {
        // Il tag call-type e' opzionale: un 25050 senza tag non e' una
        // videochiamata, e non deve poter accendere niente.
        assertEquals(NipAC.CallType.VOICE, tipo(null, video = true))
        assertEquals(NipAC.CallType.VOICE, tipo(null, video = false))
    }

    // ── Regressione: due soli ingressi, nessuna scorciatoia ──────────────────

    @Test
    fun `il tipo effettivo dipende solo dal peer e dall'impostazione`() {
        // Il tipo effettivo e' una funzione dei DUE soli ingressi. Se qualcuno
        // tornasse a leggere `signal.callType` dentro la sessione, o a fidarsi
        // del tipo di sessione senza riapplicare il filtro, questa tabella di
        // verita' smetterebbe di descrivere il comportamento: il tipo dichiarato
        // dal peer non e' l'unico ingresso, e l'impostazione non e' scavalcabile.
        val casi: List<Triple<NipAC.CallType?, Boolean, NipAC.CallType>> = listOf(
            Triple(NipAC.CallType.VIDEO, true, NipAC.CallType.VIDEO),
            Triple(NipAC.CallType.VIDEO, false, NipAC.CallType.VOICE),
            Triple(NipAC.CallType.VOICE, true, NipAC.CallType.VOICE),
            Triple(NipAC.CallType.VOICE, false, NipAC.CallType.VOICE),
            Triple(null, true, NipAC.CallType.VOICE),
            Triple(null, false, NipAC.CallType.VOICE),
        )
        for ((peer, video, atteso) in casi) {
            assertEquals("peer=$peer video=$video", atteso, tipo(peer, video))
        }
    }

    @Test
    fun `nessun valore dell'enum sfugge alla regola`() {
        // Se l'enum crescesse, il caso nuovo deve comunque dare VOICE finche'
        // non e' VIDEO con l'impostazione accesa: e' la sola combinazione che
        // puo' accendere la fotocamera.
        for (peer in NipAC.CallType.entries) {
            for (video in listOf(true, false)) {
                val atteso =
                    if (peer == NipAC.CallType.VIDEO && video) NipAC.CallType.VIDEO
                    else NipAC.CallType.VOICE
                assertEquals("peer=$peer video=$video", atteso, tipo(peer, video))
            }
        }
    }
}
