package com.flectos.domain.crypto

import com.flectos.domain.model.NostrEvent
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Payload d'oro condiviso col client web.
 *
 * E' un gift wrap kind:1059 VERO, prodotto dal web e congelato: stesse chiavi,
 * stessi nonce, stesse firme. Il file e' letteralmente lo stesso —
 * `src/lib/nostr/__tests__/fixtures/giftwrap.golden.json` di la',
 * `app/src/test/resources/giftwrap-golden.json` di qua.
 *
 * Perche' e' il test piu' importante dei due alberi: web e Android parlano lo
 * stesso protocollo senza condividere una riga di codice, e finora nulla
 * verificava che dagli stessi byte ricavassero lo stesso significato. Una
 * differenza nella serializzazione canonica, nel padding o nell'ordine dei tag
 * rompe le conversazioni FRA piattaforme — dove nessun test per-piattaforma la
 * puo' vedere, e dove il sintomo per l'utente e' "il messaggio non arriva".
 *
 * Il percorso testato e' quello crittografico (Nip44 + verifica Schnorr +
 * struttura del rumor), non `Nip17.unwrapGiftWrap`: quello richiede KeyManager,
 * quindi AndroidKeyStore, e un test sul keystore non direbbe nulla di piu' sulla
 * compatibilita' fra i due client.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class GiftWrapGoldenTest {
    private val nip44 = Nip44()
    private val gson: Gson = GsonBuilder().disableHtmlEscaping().create()

    private val fixture: JsonObject =
        JsonParser.parseReader(
            javaClass.getResourceAsStream("/giftwrap-golden.json")!!.bufferedReader(),
        ).asJsonObject

    private val destinatarioSec = fixture["destinatario"].asJsonObject["sec"].asString
    private val destinatarioPub = fixture["destinatario"].asJsonObject["pub"].asString
    private val mittentePub = fixture["mittente"].asJsonObject["pub"].asString
    private val atteso = fixture["atteso"].asJsonObject
    private val wrap: NostrEvent = gson.fromJson(fixture["wrap"], NostrEvent::class.java)

    @Test
    fun ilDestinatarioRicostruisceLoStessoMessaggio() {
        val sealJson = nip44.decrypt(wrap.content, destinatarioSec, wrap.pubkey)
        val seal = gson.fromJson(sealJson, NostrEvent::class.java)
        assertEquals("il seal e' un kind:13", 13, seal.kind)

        val rumorJson = nip44.decrypt(seal.content, destinatarioSec, seal.pubkey)
        val rumor = gson.fromJson(rumorJson, NostrEvent::class.java)

        assertEquals("kind del rumor", atteso["kind"].asInt, rumor.kind)
        assertEquals("contenuto", atteso["content"].asString, rumor.content)
        assertEquals("mittente", atteso["senderPubkey"].asString, seal.pubkey)
        assertEquals("il rumor non puo' dichiarare un altro mittente", seal.pubkey, rumor.pubkey)
        assertEquals(
            "destinatario",
            atteso["recipientPubkey"].asString,
            rumor.tags.firstOrNull { it.firstOrNull() == "p" }?.getOrNull(1),
        )
    }

    @Test
    fun laSerializzazioneCanonicaCombaciaConQuellaDelWeb() {
        // Il controllo piu' severo del file: l'id del seal e' lo SHA-256 della
        // serializzazione canonica NIP-01, calcolata dal web. Se Android ordina
        // i campi, sfugge i caratteri o codifica UTF-8 anche solo di un byte in
        // modo diverso, l'id ricalcolato non combacia — ed e' il difetto che
        // renderebbe ogni evento Android irricevibile altrove, o viceversa.
        val sealJson = nip44.decrypt(wrap.content, destinatarioSec, wrap.pubkey)
        val seal = gson.fromJson(sealJson, NostrEvent::class.java)
        assertEquals("id del seal ricalcolato", seal.id, NostrEventVerifier.computeId(seal))
        assertTrue("firma del seal", NostrEventVerifier.verifyFully(seal))
        assertTrue("firma dell'involucro", NostrEventVerifier.verifyFully(wrap))
    }

    @Test
    fun ilContenutoSopravviveAUtf8EdEmoji() {
        // I punti dove due implementazioni divergono davvero: byte multipli,
        // coppie surrogate e i caratteri che il JSON deve sfuggire.
        val contenuto = atteso["content"].asString
        assertTrue(contenuto.contains("àccenti"))
        assertTrue(contenuto.contains("😀"))
        assertTrue(contenuto.contains("\"virgolette\""))
        assertTrue(contenuto.contains("\\"))
    }

    @Test
    fun involucroSenzaMittente() {
        assertEquals(1059, wrap.kind)
        assertNotEquals("la pubkey dell'involucro e' effimera", mittentePub, wrap.pubkey)
        assertEquals(
            destinatarioPub,
            wrap.tags.firstOrNull { it.firstOrNull() == "p" }?.getOrNull(1),
        )
    }

    @Test
    fun unTerzoNonLoApre() {
        var aperto = false
        try {
            nip44.decrypt(wrap.content, "33".repeat(32), wrap.pubkey)
            aperto = true
        } catch (_: Exception) {
            // Atteso.
        }
        assertTrue("un'altra chiave non deve aprire l'involucro", !aperto)
    }
}
