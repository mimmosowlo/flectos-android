package com.flectos.domain.crypto

import com.flectos.domain.model.NostrEvent
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * FL-38 e FL-44: il percorso REALE applica la verifica, non solo la funzione
 * pura.
 *
 * Due prove, per due domande diverse:
 *
 *  - FUNZIONALE: `firmaLegata` e' esattamente la funzione che i due manager
 *    chiamano dopo aver parsato i JSON (template e risposta). Qui la si invoca
 *    come la invocano loro, con gli stessi due JSON, e si verifica che accetti
 *    la risposta giusta e rifiuti quella sbagliata.
 *  - DI CABLAGGIO: i manager devono CHIAMARE quella funzione e la verifica del
 *    trasporto. Un test che importa il modulo ma non guarda il chiamante
 *    lascerebbe passare una rimozione silenziosa della chiamata: e' lo stesso
 *    motivo per cui `IdCanonicoNip46Test` legge `Nip46SignerManager.kt`.
 *
 * Test PURO JVM: nessuna API Android, nessun relay.
 */
class SignerLegamePercorsoTest {

    private val gson: Gson = GsonBuilder().disableHtmlEscaping().create()
    private val identita = "a".repeat(64)
    private val altra = "b".repeat(64)

    private fun richiestaJson(kind: Int = 13, content: String = "ciao") =
        gson.toJson(
            NostrEvent("", identita, 1_700_000_000L, kind, listOf(listOf("p", altra)), content, ""),
        )

    private fun rispostaJson(richiesta: NostrEvent, pubkey: String = identita, kind: Int = richiesta.kind) =
        gson.toJson(
            NostrEvent(
                id = "c".repeat(64),
                pubkey = pubkey,
                createdAt = richiesta.createdAt + 30L,
                kind = kind,
                tags = richiesta.tags,
                content = richiesta.content,
                sig = "d".repeat(128),
            ),
        )

    /**
     * Riproduce la chiamata del manager: parse dei due JSON (`eventJson` e la
     * stringa tornata dal signer) piu' [firmaLegata]. Restituisce la risposta
     * com'e', cioe' la stringa da pubblicare.
     */
    private fun comeIlManager(eventJson: String, risposta: String): String {
        firmaLegata(
            template = gson.fromJson(eventJson, NostrEvent::class.java),
            firmato = gson.fromJson(risposta, NostrEvent::class.java),
            pubkeyAttesa = identita,
        )
        return risposta
    }

    @Test
    fun `il percorso reale accetta la risposta che combacia con la richiesta`() {
        val richiesta = richiestaJson()
        val risposta = rispostaJson(gson.fromJson(richiesta, NostrEvent::class.java))
        assertEquals(risposta, comeIlManager(richiesta, risposta))
    }

    @Test
    fun `il percorso reale rifiuta la risposta con un altro content`() {
        val richiesta = richiestaJson(content = "approvato")
        val template = gson.fromJson(richiesta, NostrEvent::class.java)
        val risposta = rispostaJson(template).replace("\"approvato\"", "\"deciso dal signer\"")
        val errore = runCatching { comeIlManager(richiesta, risposta) }.exceptionOrNull()
        assertTrue("attesa SignerResponseMismatchException, trovata $errore", errore is SignerResponseMismatchException)
        assertEquals(
            MotivoLegame.CONTENT,
            (errore as SignerResponseMismatchException).motivo,
        )
    }

    @Test
    fun `il percorso reale rifiuta la risposta firmata da un altra chiave`() {
        val richiesta = richiestaJson()
        val template = gson.fromJson(richiesta, NostrEvent::class.java)
        val risposta = rispostaJson(template, pubkey = altra)
        val errore = runCatching { comeIlManager(richiesta, risposta) }.exceptionOrNull()
        assertTrue(errore is SignerResponseMismatchException)
        assertEquals(MotivoLegame.PUBKEY, (errore as SignerResponseMismatchException).motivo)
    }

    // ── Cablaggio dei due manager ───────────────────────────────────────────

    private fun sorgente(nome: String): String =
        listOf(
            File("app/src/main/kotlin/com/flectos/domain/crypto/$nome"),
            File("src/main/kotlin/com/flectos/domain/crypto/$nome"),
        ).firstOrNull { it.isFile }
            ?.readText()
            ?: error("$nome non trovato dalla directory di lavoro")

    @Test
    fun `Nip46SignerManager applica firmaLegata alla risposta di sign_event`() {
        val src = sorgente("Nip46SignerManager.kt")
        assertTrue(
            "sign_event non chiama firmaLegata: la risposta tornerebbe non legata",
            src.contains("firmaLegata("),
        )
        assertTrue(
            "il template e la risposta non vengono parsati per il confronto",
            src.contains("template = gson.fromJson(eventJson") && src.contains("firmato = gson.fromJson(risposta"),
        )
    }

    @Test
    fun `Nip46SignerManager verifica il trasporto prima di decifrarlo`() {
        val src = sorgente("Nip46SignerManager.kt")
        val verifica = src.indexOf("trasportoAttendibile(event, bunkerPubHex)")
        val decifra = src.indexOf("nip44.decrypt(event.content")
        assertTrue("manca la verifica del trasporto kind:24133", verifica >= 0)
        assertTrue("manca la decifratura attesa dopo la verifica", decifra >= 0)
        assertTrue(
            "la firma del trasporto va verificata PRIMA di consumarne il contenuto",
            verifica < decifra,
        )
    }

    @Test
    fun `Nip46SignerManager correla la risposta a una richiesta in attesa`() {
        val src = sorgente("Nip46SignerManager.kt")
        assertTrue(
            "la risposta non e' piu' correlata a una richiesta in attesa",
            src.contains("rispostaCorrelata("),
        )
        assertTrue(
            "l'id non e' piu' consumato in modo atomico dopo la decisione",
            src.contains("pending.remove(id)"),
        )
    }

    @Test
    fun `AmberSignerManager applica firmaLegata alla risposta di sign_event`() {
        val src = sorgente("AmberSignerManager.kt")
        assertTrue(
            "il percorso Amber non chiama firmaLegata: la risposta tornerebbe non legata",
            src.contains("firmaLegata("),
        )
        assertTrue(
            "il template e la risposta non vengono parsati per il confronto",
            src.contains("template = gson.fromJson(eventJson") && src.contains("firmato = gson.fromJson(risposta"),
        )
    }
}
