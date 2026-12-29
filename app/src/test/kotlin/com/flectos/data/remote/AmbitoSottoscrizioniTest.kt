package com.flectos.data.remote

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * FL-43 (audit android-L03) — i sei relay di scoperta non ricevono più i
 * metadati personali.
 *
 * Il client teneva sempre connessi `DISCOVERY_RELAYS` (damus, nos.lol,
 * relay.nostr.band, primal, purplepag.es, nostr.mom) perché servono a cercare i
 * profili di chi non è ancora un contatto, e `subscribe()`/`publish()`
 * iteravano `connections.values`: TUTTI. La sottoscrizione dei gift wrap
 * (`kinds:[1059], #p:[mio pubkey]`), le liste cifrate personali, la segnalazione
 * delle chiamate, i messaggi di gruppo e ogni pubblicazione partivano quindi
 * verso sei operatori terzi **anche per chi non li ha mai scelti**.
 *
 * La politica sta in `AmbitoSottoscrizioni.kt`, in un posto solo, e il default è
 * NEGARE. Questo test fa due cose:
 *
 *  1. fissa la CLASSIFICAZIONE dei filtri veri dell'app (la tabella qui sotto
 *     copia i filtri dai punti di chiamata, con il file di provenienza): cambiare
 *     la politica è un atto deliberato, non un effetto collaterale;
 *  2. legge il SORGENTE del client per verificare che `subscribe()` e `publish()`
 *     usino davvero la politica — compresa la ri-emissione su `onOpen`, che
 *     senza filtro rimanderebbe a un relay di scoperta TUTTE le REQ personali a
 *     ogni riconnessione.
 *
 * Il gemello web non è verificato da qui (altro repository): l'audit segnala
 * android-L03 e chiede la parità, che resta da fare lato web.
 */
class AmbitoSottoscrizioniTest {

    // ── La classificazione dei filtri veri, copiati dai punti di chiamata ────

    private data class FiltroVero(val dove: String, val filter: Map<String, Any>, val atteso: Ambito)

    private val ME = "a".repeat(64)
    private val ALTRO = "b".repeat(64)

    private val filtri = listOf(
        // MessageRepository.subscribeToMessages — il gift wrap dei DM: e' LA
        // sottoscrizione che l'audit indica per nome.
        FiltroVero("MessageRepository", mapOf("kinds" to listOf(1059), "#p" to listOf(ME), "since" to 0L), Ambito.PERSONALE),
        // CallSignalingRepository — segnalazione delle chiamate (EphemeralWrap.WRAP_KIND).
        // BRIDGE: senza i relay di scoperta due peer con liste diverse non hanno
        // un relay in comune su cui agganciarsi.
        FiltroVero("CallSignalingRepository", mapOf("kinds" to listOf(21059), "#p" to listOf(ME), "since" to 0L), Ambito.BRIDGE),
        // GroupRepository — messaggi e metadati di gruppo. BRIDGE per la stessa
        // ragione: i messaggi di gruppo non sono indirizzati a un peer, e chi è su
        // relay diversi si incontra solo lì.
        FiltroVero("GroupRepository", mapOf("kinds" to listOf(1060, 39100, 39101), "#g" to listOf("g1"), "since" to 0L), Ambito.BRIDGE),
        // Le liste personali cifrate: mute (10000), rubrica (30000), soprannomi,
        // drive e backup (30078).
        FiltroVero("MuteSyncRepository", mapOf("kinds" to listOf(10000), "authors" to listOf(ME), "limit" to 1), Ambito.PERSONALE),
        FiltroVero("ContactSyncRepository", mapOf("kinds" to listOf(30000), "authors" to listOf(ME), "#d" to listOf("flectos-contacts"), "limit" to 1), Ambito.PERSONALE),
        FiltroVero("NicknameSyncRepository", mapOf("kinds" to listOf(30078), "authors" to listOf(ME), "#d" to listOf("flectos/nicknames"), "limit" to 1), Ambito.PERSONALE),
        FiltroVero("DriveRepository", mapOf("kinds" to listOf(30078), "authors" to listOf(ME), "#d" to listOf("flectos/drive"), "limit" to 1), Ambito.PERSONALE),
        FiltroVero("BackupPointerService", mapOf("kinds" to listOf(30078), "authors" to listOf(ME), "#d" to listOf("flectos/backup"), "limit" to 1), Ambito.PERSONALE),
        // I profili: la ragione per cui i relay di scoperta esistono.
        FiltroVero("ProfileRepository kind:0", mapOf("kinds" to listOf(0), "authors" to listOf(ALTRO)), Ambito.PUBBLICO),
        // NIP-65 letto e ripubblicato: metadato pubblico, serve a farsi trovare.
        FiltroVero("ProfileRepository NIP-65", mapOf("kinds" to listOf(10002), "authors" to listOf(ALTRO)), Ambito.PUBBLICO),
        // La lista dei DM-relay: il PROPRIO (per ritrovarla) e quella di un PEER
        // (per sapere dove recapitare). Entrambe pubbliche per costruzione.
        FiltroVero("InboxRepository 10050", mapOf("kinds" to listOf(10050), "authors" to listOf(ME), "limit" to 1), Ambito.PUBBLICO),
        FiltroVero("DmRelayRepository 10050", mapOf("kinds" to listOf(10050), "authors" to listOf(ALTRO)), Ambito.PUBBLICO),
    )

    private val userRelays = setOf("wss://nos.lol", "wss://relay.primal.net")
    private val extraRelays = setOf("wss://inbox.flectos.com")
    private val discovery = listOf(
        "wss://relay.damus.io",
        "wss://nos.lol",
        "wss://relay.nostr.band",
        "wss://relay.primal.net",
        "wss://purplepag.es",
        "wss://nostr.mom",
    )
    /** I relay di scoperta che l'utente NON ha scelto: quelli da cui non deve passare niente di personale. */
    private val scopertaNonUtente = discovery.filterNot { it in userRelays || it in extraRelays }

    private fun destinatari(f: Map<String, Any>) =
        relayDestinatari(ambitoDelFiltro(f), userRelays, extraRelays, discovery)

    @Test
    fun `ogni filtro vero ha l'ambito dichiarato in tabella`() {
        val sbagliati = filtri.filter { ambitoDelFiltro(it.filter) != it.atteso }
            .map { "${it.dove}: atteso ${it.atteso}, ottenuto ${ambitoDelFiltro(it.filter)}" }
        assertEquals("classificazione dei filtri cambiata senza aggiornare la tabella", emptyList<String>(), sbagliati)
    }

    @Test
    fun `nessun filtro personale raggiunge un relay di scoperta non scelto dall'utente`() {
        for (f in filtri.filter { it.atteso == Ambito.PERSONALE }) {
            val raggiunti = destinatari(f.filter)
            for (host in scopertaNonUtente) {
                assertFalse(
                    "${f.dove} manderebbe la REQ a $host, che l'utente non ha scelto",
                    host in raggiunti,
                )
            }
            // ...e i relay dell'utente e l'inbox restano: la sottoscrizione non si perde.
            assertTrue("${f.dove} non raggiunge più i relay dell'utente", raggiunti.containsAll(userRelays))
            assertTrue("${f.dove} non raggiunge più l'inbox", raggiunti.containsAll(extraRelays))
        }
    }

    @Test
    fun `i filtri pubblici raggiungono anche i relay di scoperta`() {
        for (f in filtri.filter { it.atteso == Ambito.PUBBLICO }) {
            assertTrue(
                "${f.dove} non raggiunge più i relay di scoperta: la ricerca dei profili si rompe",
                destinatari(f.filter).containsAll(discovery),
            )
        }
    }

    @Test
    fun `gruppi e chiamate restano raggiungibili sui relay di scoperta, ed e' l'eccezione dichiarata`() {
        // L'eccezione BRIDGE non è un dettaglio implementativo: se un giorno
        // sparisse, due peer con liste relay diverse non avrebbero più un relay in
        // comune su cui incontrarsi, e il guasto si vedrebbe solo come "a volte i
        // messaggi di gruppo non arrivano" o "la chiamata non squilla".
        for (f in filtri.filter { it.atteso == Ambito.BRIDGE }) {
            assertTrue(
                "${f.dove} non raggiunge più i relay di scoperta: peer con liste diverse non si incontrano",
                destinatari(f.filter).containsAll(discovery),
            )
            assertTrue("${f.dove} non raggiunge i relay dell'utente", destinatari(f.filter).containsAll(userRelays))
        }
        assertEquals("l'insieme BRIDGE è cambiato: è una decisione di privacy", setOf(1060, 39100, 39101, 21059), KIND_BRIDGE)
    }

    // ── Il default negativo ──────────────────────────────────────────────────

    @Test
    fun `un filtro senza kinds e' personale`() {
        assertEquals(Ambito.PERSONALE, ambitoDelFiltro(mapOf("authors" to listOf(ME))))
        assertEquals(Ambito.PERSONALE, ambitoDelFiltro(emptyMap<String, Any>()))
    }

    @Test
    fun `un filtro con kinds vuoto o non numerico e' personale`() {
        assertEquals(Ambito.PERSONALE, ambitoDelFiltro(mapOf("kinds" to emptyList<Int>())))
        assertEquals(Ambito.PERSONALE, ambitoDelFiltro(mapOf("kinds" to listOf("0"))))
    }

    @Test
    fun `un filtro misto e' personale, qualunque sia l'ordine`() {
        // Un solo kind personale in mezzo a kind pubblici basta: una REQ che
        // chiede anche i gift wrap non e' una richiesta di profili.
        assertEquals(Ambito.PERSONALE, ambitoDelFiltro(mapOf("kinds" to listOf(0, 1059))))
        assertEquals(Ambito.PERSONALE, ambitoDelFiltro(mapOf("kinds" to listOf(1059, 0))))
        // Pubblico + BRIDGE resta BRIDGE (non diventa pubblico per osmosi).
        assertEquals(Ambito.BRIDGE, ambitoDelFiltro(mapOf("kinds" to listOf(0, 1060))))
    }

    @Test
    fun `l'elenco dei kind pubblici e' esattamente quello dichiarato`() {
        // Guardia sull'elenco: allargarlo e' una decisione di privacy, non una
        // comodità. Se serve un kind pubblico nuovo, si aggiunge qui E si scrive
        // nel commento di KIND_PUBBLICI perche' e' pubblico.
        assertEquals(setOf(0, 10002, 10050), KIND_PUBBLICI)
    }

    @Test
    fun `una pubblicazione personale non va ai relay di scoperta`() {
        for (kind in listOf(1059, 10000, 30000, 30078)) {
            val raggiunti = relayDestinatari(ambitoDelKind(kind), userRelays, extraRelays, discovery)
            assertEquals("il kind $kind raggiunge relay non scelti dall'utente", userRelays + extraRelays, raggiunti)
        }
        for (kind in listOf(0, 10002, 10050)) {
            assertEquals(
                "il kind $kind deve poter raggiungere i relay di scoperta",
                userRelays + extraRelays + discovery,
                relayDestinatari(ambitoDelKind(kind), userRelays, extraRelays, discovery),
            )
        }
        // I due casi BRIDGE: restano larghi, ed è l'eccezione dichiarata.
        for (kind in listOf(1060, 39100, 39101, 21059)) {
            assertEquals(
                "il kind $kind (BRIDGE) deve restare raggiungibile fra peer diversi",
                userRelays + extraRelays + discovery,
                relayDestinatari(ambitoDelKind(kind), userRelays, extraRelays, discovery),
            )
        }
    }

    // ── Il client usa davvero la politica ────────────────────────────────────

    private fun repoRoot(): File {
        var dir = File(".").absoluteFile
        while (!File(dir, "README.md").exists()) dir = dir.parentFile ?: break
        return dir
    }

    private fun client(): String =
        File(repoRoot(), "app/src/main/kotlin/com/flectos/data/remote/NostrWebSocketClient.kt").readText()

    @Test
    fun `publish non manda piu' tutto a tutte le connessioni`() {
        val sorgente = client()
        assertTrue(
            "publish non calcola l'ambito dal kind",
            sorgente.contains("val ambito = ambitoDelKind(event.kind)"),
        )
        assertTrue(
            "publish non filtra i relay per ambito",
            Regex("""val targets = connections\.filterKeys \{ it in destinatari""").containsMatchIn(sorgente),
        )
        assertFalse(
            "publish e' tornato a iterare tutte le connessioni",
            Regex("""val targets = if \(skipOwnInbox\) connections\.filterKeys""").containsMatchIn(sorgente),
        )
    }

    @Test
    fun `subscribe filtra i relay per ambito e la ri-emissione usa lo stesso filtro`() {
        val sorgente = client()
        assertTrue(
            "subscribe non costruisce la sottoscrizione con il suo ambito",
            sorgente.contains("val sub = Sottoscrizione(filter)"),
        )
        assertTrue(
            "subscribe non filtra i relay per ambito",
            Regex("""val targets = connections\.filterKeys \{ it in destinatari \}""").containsMatchIn(sorgente),
        )
        assertFalse(
            "subscribe e' tornato a mandare la REQ a tutte le connessioni",
            Regex("""val msg = gson\.toJson\(listOf\("REQ", subscriptionId, filter\)\)[\s\S]{0,400}?connections\.values\.forEach""").containsMatchIn(sorgente),
        )
        // La ri-emissione su onOpen passa da `sottoscrizioniPerRelay(url)`: senza,
        // ogni riconnessione di un relay di scoperta rimanderebbe anche le REQ
        // personali — un fix che si disfa da solo al primo drop di rete.
        assertTrue(
            "la ri-emissione delle sottoscrizioni non e' filtrata per relay",
            sorgente.contains("getActiveSubscriptions = { sottoscrizioniPerRelay(url) }"),
        )
    }

    @Test
    fun `la nota in Impostazioni dice all'utente cosa fanno i relay di scoperta`() {
        val schermata = File(repoRoot(), "app/src/main/kotlin/com/flectos/ui/settings/SettingsCategoryScreens.kt").readText()
        assertTrue(
            "la sezione Relay non spiega piu' a cosa servono i relay di scoperta",
            schermata.contains("R.string.settings_relays_discovery_note"),
        )
        for (lingua in listOf("values", "values-it")) {
            val xml = File(repoRoot(), "app/src/main/res/$lingua/strings.xml").readText()
            assertTrue("manca settings_relays_discovery_note in $lingua", xml.contains("settings_relays_discovery_note"))
        }
    }

    @Test
    fun `relay di scoperta ignorano AUTH e CLOSED auth-required e unsubscribe filtra inbox PRIV-06`() {
        val sorgente = client()
        val handleAuthStart = sorgente.indexOf("private suspend fun handleAuth(challenge: String)")
        val handleAuthBody = sorgente.substring(handleAuthStart, sorgente.indexOf("private fun handleClosed(", handleAuthStart))
        val guardIdx = handleAuthBody.indexOf("if (!isUserRelay(url))")
        val challengeIdx = handleAuthBody.indexOf("onAuthChallenge(")
        assertTrue("handleAuth deve scartare subito i relay di scoperta", guardIdx in 0 until challengeIdx)

        assertTrue(
            "handleClosed non limita authRequiredForReads ai soli user relay",
            sorgente.contains("reason.startsWith(\"auth-required\", ignoreCase = true) && isUserRelay(url)"),
        )
        assertTrue(
            "onOpen non limita authRequiredForReads ai soli user relay",
            sorgente.contains("if (authRequiredForReads && isUserRelay(url))"),
        )
        val unsubStart = sorgente.indexOf("fun unsubscribe(subscriptionId: String)")
        val unsubBody = sorgente.substring(unsubStart, sorgente.indexOf("private fun addRelay(", unsubStart))
        assertTrue(
            "unsubscribe deve filtrare i CLOSE verso extraRelays con sottoscrizioneAmmessaPerInbox",
            unsubBody.contains("url !in extraRelays || sottoscrizioneAmmessaPerInbox(removed.filter)"),
        )
    }
}
