package com.flectos.domain.crypto

import com.flectos.R
import com.flectos.domain.model.NostrEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * FL-38 e FL-44 (audit 2026-09-21): cosa si accetta e cosa si rifiuta di una
 * risposta di signer esterno e di un evento di trasporto NIP-46.
 *
 * Test PURO JVM: nessuna API Android, nessun relay, nessun signer. La decisione
 * vive in [SignerLegame] proprio per poter essere provata cosi'.
 *
 * Il modello e' il gemello web `src/lib/nostr/nip46Legame.ts` (FL-31): i casi
 * qui sotto sono gli stessi, e devono restare d'accordo. In particolare si
 * verificano DUE cose che sembrano difetti e non lo sono: `created_at`
 * riscritto dal signer e i tag in piu'. Rifiutarli romperebbe signer veri.
 */
class SignerLegameTest {

    private val identita = "a".repeat(64)
    private val altraIdentita = "b".repeat(64)

    private fun template(
        kind: Int = 13,
        content: String = "contenuto approvato",
        tags: List<List<String>> = listOf(listOf("p", altraIdentita)),
    ) = NostrEvent(
        id = "",
        pubkey = identita,
        createdAt = 1_700_000_000L,
        kind = kind,
        tags = tags,
        content = content,
        sig = "",
    )

    /** L'evento che un signer ONESTO restituisce: stesso contenuto, id e firma suoi. */
    private fun firmato(
        richiesta: NostrEvent,
        pubkey: String = identita,
        kind: Int = richiesta.kind,
        content: String = richiesta.content,
        tags: List<List<String>> = richiesta.tags,
        createdAt: Long = richiesta.createdAt + 90L,
    ) = NostrEvent(
        id = "c".repeat(64),
        pubkey = pubkey,
        createdAt = createdAt,
        kind = kind,
        tags = tags,
        content = content,
        sig = "d".repeat(128),
    )

    // ── Cosa si accetta ─────────────────────────────────────────────────────

    @Test
    fun `la risposta corretta e accettata`() {
        val richiesta = template()
        assertEquals(EsitoLegame.Ok, legaEventoAllaRichiesta(richiesta, firmato(richiesta), identita))
    }

    @Test
    fun `created at riscritto dal signer e accettato`() {
        // Il signer lo imposta al momento della firma: e' il caso normale, non
        // un'anomalia. Confrontarlo romperebbe ogni signer vero.
        val richiesta = template()
        val risposta = firmato(richiesta, createdAt = richiesta.createdAt + 3_600L)
        assertEquals(EsitoLegame.Ok, legaEventoAllaRichiesta(richiesta, risposta, identita))
    }

    @Test
    fun `un tag in piu aggiunto dal signer e accettato`() {
        // Alcuni signer firmano con un tag proprio (`client`, `nonce`): e'
        // previsto dal protocollo. La richiesta va rispettata, non replicata.
        val richiesta = template()
        val risposta = firmato(richiesta, tags = richiesta.tags + listOf(listOf("client", "amber")))
        assertEquals(EsitoLegame.Ok, legaEventoAllaRichiesta(richiesta, risposta, identita))
    }

    @Test
    fun `una richiesta senza tag accetta una risposta con tag`() {
        val richiesta = template(tags = emptyList())
        val risposta = firmato(richiesta, tags = listOf(listOf("nonce", "x")))
        assertEquals(EsitoLegame.Ok, legaEventoAllaRichiesta(richiesta, risposta, identita))
    }

    // ── Cosa si rifiuta ─────────────────────────────────────────────────────

    @Test
    fun `un kind diverso e rifiutato`() {
        val richiesta = template(kind = 13)
        val risposta = firmato(richiesta, kind = 1)
        assertEquals(
            EsitoLegame.Rifiutato(MotivoLegame.KIND),
            legaEventoAllaRichiesta(richiesta, risposta, identita),
        )
    }

    @Test
    fun `un content diverso e rifiutato`() {
        val richiesta = template(content = "quello che ho approvato")
        val risposta = firmato(richiesta, content = "quello che ha deciso il signer")
        assertEquals(
            EsitoLegame.Rifiutato(MotivoLegame.CONTENT),
            legaEventoAllaRichiesta(richiesta, risposta, identita),
        )
    }

    @Test
    fun `un evento firmato da un altra identita e rifiutato`() {
        // E' il caso che il canale non copre: l'evento e' ben firmato, ma da una
        // chiave che non e' la nostra. Pubblicarlo sarebbe firmare per altri.
        val richiesta = template()
        val risposta = firmato(richiesta, pubkey = altraIdentita)
        assertEquals(
            EsitoLegame.Rifiutato(MotivoLegame.PUBKEY),
            legaEventoAllaRichiesta(richiesta, risposta, identita),
        )
    }

    @Test
    fun `un tag richiesto mancante e rifiutato`() {
        val richiesta = template(
            tags = listOf(listOf("p", altraIdentita), listOf("e", "f".repeat(64))),
        )
        val risposta = firmato(richiesta, tags = listOf(listOf("p", altraIdentita)))
        assertEquals(
            EsitoLegame.Rifiutato(MotivoLegame.TAG),
            legaEventoAllaRichiesta(richiesta, risposta, identita),
        )
    }

    @Test
    fun `una pubkey attesa vuota fallisce chiuso`() {
        // Senza identita' non c'e' niente da confrontare: non si accetta nulla.
        val richiesta = template()
        val risposta = firmato(richiesta, pubkey = "")
        assertEquals(
            EsitoLegame.Rifiutato(MotivoLegame.PUBKEY),
            legaEventoAllaRichiesta(richiesta, risposta, ""),
        )
    }

    // ── Attribuzione alla richiesta in attesa ───────────────────────────────

    @Test
    fun `una risposta con un id di richiesta sconosciuto e rifiutata`() {
        assertFalse(rispostaCorrelata("id-mai-emesso", setOf("id-richiesta-1", "id-richiesta-2")))
    }

    @Test
    fun `una risposta con l id di una richiesta in attesa e accettata`() {
        assertTrue(rispostaCorrelata("id-richiesta-1", setOf("id-richiesta-1", "id-richiesta-2")))
    }

    @Test
    fun `una risposta senza id o con id vuoto e rifiutata`() {
        assertFalse(rispostaCorrelata(null, setOf("id-richiesta-1")))
        assertFalse(rispostaCorrelata("", setOf("id-richiesta-1")))
    }

    @Test
    fun `nessuna richiesta in attesa significa nessuna risposta valida`() {
        assertFalse(rispostaCorrelata("qualsiasi", emptySet()))
    }

    // ── La funzione che i percorsi reali chiamano ───────────────────────────

    @Test
    fun `firmaLegata restituisce l evento quando la risposta e quella richiesta`() {
        val richiesta = template()
        val risposta = firmato(richiesta)
        assertSame(risposta, firmaLegata(richiesta, risposta, identita))
    }

    @Test
    fun `firmaLegata lancia con la risorsa tradotta quando la risposta non combacia`() {
        val richiesta = template(kind = 13)
        val risposta = firmato(richiesta, kind = 1)
        val errore = runCatching { firmaLegata(richiesta, risposta, identita) }.exceptionOrNull()
        assertTrue("attesa SignerResponseMismatchException, trovata $errore", errore is SignerResponseMismatchException)
        errore as SignerResponseMismatchException
        assertEquals(R.string.signer_error_response_mismatch, errore.messaggio)
        assertEquals(MotivoLegame.KIND, errore.motivo)
    }

    // ── FL-44: evento di trasporto kind:24133 ───────────────────────────────

    /**
     * Vettori d'oro firmati con un'implementazione BIP-340 indipendente (non
     * quella di [NostrEventVerifier], che e' cio' che si vuole mettere alla
     * prova). Sono eventi kind:24133 veri, con tag `p` verso un client fisso:
     * se [NostrEventVerifier] calcolasse un id diverso, questo test lo direbbe
     * prima che lo dica un relay.
     */
    private val trasportoBunker = NostrEvent(
        id = "b748220d7488eaaed6f9c98c95dad11471495f823f39fd15831b9f3e7a660385",
        pubkey = "4f355bdcb7cc0af728ef3cceb9615d90684bb5b2ca5f859ab0f0b704075871aa",
        createdAt = 1_700_001_000L,
        kind = 24133,
        tags = listOf(listOf("p", "466d7fcae563e5cb09a0d1870bb580344804617879a14949cf22285f1bae3f27")),
        content = "AqX3vJ0mS2pQ8rT1uW4yZ6bC9dE0fG2hI3jK5lM7nO8=_payload-nip44-finto",
        sig = "c34b49bab7ecab9a75a8a7197952b809bfd82eaf8bbe9f51c87f4a531dc5bc16d8e877e9ff06da498108ec471351592abd27f26c54c0f6f0bf8dd4fa391fa209",
    )

    private val trasportoAltroAutore = NostrEvent(
        id = "ee6addca32167dc6149ef8b642c87d6fb07a05c74b29f412c57e1e056e3071bc",
        pubkey = "3c72addb4fdf09af94f0c94d7fe92a386a7e70cf8a1d85916386bb2535c7b1b1",
        createdAt = 1_700_001_000L,
        kind = 24133,
        tags = listOf(listOf("p", "466d7fcae563e5cb09a0d1870bb580344804617879a14949cf22285f1bae3f27")),
        content = "AqX3vJ0mS2pQ8rT1uW4yZ6bC9dE0fG2hI3jK5lM7nO8=_payload-nip44-finto",
        sig = "402d66d1ec5ed82afa1c2fd5053d98941a12d3241d5ae588e29687408ff523876b7b8765e2eb7d4042ea500a3141b69e6a5c42961dd3703a454f1caeeab8f3af",
    )

    @Test
    fun `l evento di trasporto reale firmato dal bunker e accettato`() {
        assertEquals(EsitoTrasporto.Ok, trasportoAttendibile(trasportoBunker, trasportoBunker.pubkey))
    }

    @Test
    fun `un evento di trasporto con content manomesso e rifiutato`() {
        // Id e firma restano quelli VERI: la firma sull'id dichiarato regge, e
        // infatti e' proprio la verifica sul solo id a non bastare. Ricalcolare
        // l'id dal contenuto lo smaschera.
        val manomesso = trasportoBunker.copy(content = trasportoBunker.content + "-altro")
        assertTrue("premessa: la firma sull'id dichiarato regge ancora", NostrEventVerifier.verifySignature(manomesso))
        assertEquals(
            EsitoTrasporto.Rifiutato(MotivoTrasporto.ID),
            trasportoAttendibile(manomesso, trasportoBunker.pubkey),
        )
    }

    @Test
    fun `un evento di trasporto con firma manomessa e rifiutato`() {
        val sig = trasportoBunker.sig.toCharArray()
        sig[0] = if (sig[0] == '0') '1' else '0'
        val manomesso = trasportoBunker.copy(sig = String(sig))
        assertEquals(
            EsitoTrasporto.Rifiutato(MotivoTrasporto.FIRMA),
            trasportoAttendibile(manomesso, trasportoBunker.pubkey),
        )
    }

    @Test
    fun `un evento di trasporto ben firmato da un altro autore e rifiutato`() {
        assertEquals(
            EsitoTrasporto.Rifiutato(MotivoTrasporto.AUTORE),
            trasportoAttendibile(trasportoAltroAutore, trasportoBunker.pubkey),
        )
    }

    @Test
    fun `un evento di trasporto senza firma e rifiutato`() {
        val senzaFirma = trasportoBunker.copy(sig = "")
        assertEquals(
            EsitoTrasporto.Rifiutato(MotivoTrasporto.FIRMA),
            trasportoAttendibile(senzaFirma, trasportoBunker.pubkey),
        )
    }

    @Test
    fun `durante il pairing l autore non e confrontabile ma la firma si`() {
        // Il bunker non e' ancora noto (`null`): l'autore non si puo' pretendere,
        // ma un evento non firmato o manomesso va scartato lo stesso. A legare il
        // pairing resta il secret.
        assertEquals(EsitoTrasporto.Ok, trasportoAttendibile(trasportoAltroAutore, null))
        assertEquals(
            EsitoTrasporto.Rifiutato(MotivoTrasporto.FIRMA),
            trasportoAttendibile(trasportoBunker.copy(sig = ""), null),
        )
    }
}
