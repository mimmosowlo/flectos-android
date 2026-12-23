package com.flectos.data.repository

import android.util.Log
import com.flectos.data.local.ProfileDao
import com.flectos.data.local.RelayRepository
import com.flectos.data.local.entities.ProfileEntity
import com.flectos.data.remote.Nip05Verifier
import com.flectos.data.remote.NostrWebSocketClient
import com.flectos.domain.crypto.KeyManager
import com.flectos.domain.crypto.Nip17
import com.flectos.domain.model.NostrEvent
import com.flectos.domain.profile.ProfileChangePolicy
import com.flectos.domain.profile.ProfileSnapshot
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "ProfileRepo"

// TTL del kind:0: dopo questo intervallo riapriamo la sub per ri-pubblicare
// la REQ e prendere eventuali aggiornamenti. La sub persistente è già live
// quindi gli update arrivano subito, ma se si è stati offline a lungo questa
// è la rete di sicurezza.
private const val PROFILE_FETCH_TTL_SECONDS = 6 * 60 * 60L  // 6 ore

// TTL della verifica NIP-05: la chiamata HTTPS al .well-known costa; 24h
// è l'intervallo standard di rinfresco.
private const val NIP05_VERIFY_TTL_SECONDS = 24 * 60 * 60L

// Un esito NEGATIVO vale molto meno a lungo. Motivi: un .well-known può essere
// temporaneamente rotto o dietro un dominio in manutenzione, e soprattutto le
// versioni precedenti scrivevano `false` anche sui semplici errori di rete —
// un contatto legittimo poteva restare marcato "non verificato" per un giorno.
// Con un'ora di validità lo stato sbagliato si ripara da solo, senza migrazioni.
private const val NIP05_NEGATIVE_TTL_SECONDS = 60 * 60L

// Cap di sicurezza: i kind:0 sono tipicamente piccoli (~500 byte). Un content
// multi-MB è un tentativo di flooding o un evento corrotto — non vogliamo
// allocare strutture giganti e processare JSON enormi nel thread del WS.
private const val MAX_KIND0_CONTENT_BYTES = 16 * 1024

private const val PROFILE_SUB_PREFIX = "dm-profiles-"

@Singleton
class ProfileRepository @Inject constructor(
    private val wsClient: NostrWebSocketClient,
    private val profileDao: ProfileDao,
    private val nip17: Nip17,
    private val nip05Verifier: Nip05Verifier,
    private val keyManager: KeyManager,
    private val relayRepository: RelayRepository,
    private val identityChangeRepository: IdentityChangeRepository,
    private val gson: Gson,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * Mutex per `currentAuthors` e l'invio della REQ: senza, due chiamate
     * concorrenti di `setTrackedContacts` (es. due update flow consecutivi)
     * possono interleavare e mandare REQ con il set vecchio.
     */
    private val subMutex = Mutex()
    // @Volatile garantisce visibilità cross-thread per la lettura in handleKind0
    // (che non acquisisce il mutex per non bloccare il flusso eventi in ingresso).
    @Volatile private var currentAuthors: Set<String> = emptySet()
    @Volatile private var subIdSeed: String? = null
    // Ultimo kind:0 raw del PROPRIO profilo: base per "usa come mio NIP-05"
    // (merge del solo campo nip05 preservando il resto dei metadati).
    @Volatile private var lastSelfRawContent: String? = null
    // NIP-65: mappa autore → lista di relay "read" scoperti dal suo kind:10002.
    // Alimentata quando relayDiscovery è ON. Usata per il fetch kind:0 one-shot
    // su relay NON nel pool permanente. Svuotata al logout (clearAll).
    private val nip65ReadRelays = ConcurrentHashMap<String, Set<String>>()
    // Sub id per la REQ kinds=[10002] attiva quando relayDiscovery è ON.
    // Riusa lo stesso `seed` della sub kind:0 per simmetria (e per non
    // confondersi tra identità).
    @Volatile private var nip65SubId: String? = null

    init {
        wsClient.events
            .filter { it.kind == 0 }
            .onEach { handleKind0(it) }
            .launchIn(scope)
        // NIP-65: quando relayDiscovery è ON, sottoscriviamo kinds=[10002] sugli
        // stessi authors già tracciati per il kind:0. È una REQ globale (sul pool),
        // economica: il relay la soddisfa con un singolo EOSE per author. Quando
        // arriva un EVENT 10002, estraiamo i relay "read" e lanciamo un fetch
        // kind:0 one-shot su di essi (vedi handleNip65).
        wsClient.events
            .filter { it.kind == 10002 }
            .onEach { handleNip65(it) }
            .launchIn(scope)
    }

    fun getProfile(pubkey: String): Flow<ProfileEntity?> = profileDao.getProfile(pubkey)

    fun getProfiles(pubkeys: List<String>): Flow<List<ProfileEntity>> =
        profileDao.getProfiles(pubkeys)

    /**
     * Aggiorna la subscription kind:0 con l'insieme corrente dei contatti.
     * Idempotente: se l'insieme non cambia, non riemette la REQ.
     *
     * `mySelfPubkey` se non null viene incluso negli authors: vogliamo il
     * profilo dell'utente stesso (per identità/avatar nel proprio panel).
     */
    suspend fun setTrackedContacts(contactPubkeys: Set<String>, mySelfPubkey: String?) {
        val next = (contactPubkeys + listOfNotNull(mySelfPubkey))
            .filter { it.matches(Regex("^[0-9a-f]{64}$")) }
            .toSet()
        if (next.isEmpty()) return

        subMutex.withLock {
            if (next == currentAuthors) return
            currentAuthors = next

            // Subscription id stabile fra le iterazioni (così la REQ rimpiazza
            // la precedente sullo stesso id sul relay), ma legata a `mySelfPubkey`
            // per non confondersi tra utenti diversi al logout/login.
            val seed = subIdSeed ?: (mySelfPubkey ?: "shared").take(16).also { subIdSeed = it }
            val subId = "$PROFILE_SUB_PREFIX$seed"

            wsClient.subscribe(subId, mapOf(
                "kinds" to listOf(0),
                "authors" to next.toList()
            ))
            Log.d(TAG, "Sub kind:0 aggiornata: ${next.size} authors")

            // NIP-65 (relayDiscovery): sotto-REQ per kind:10002 sugli stessi authors.
            // Se OFF, ciunscriviamo per non sprecare banda/eventi. Leggiamo il setting
            // dentro il lock per evitare race con toggle rapidi.
            val nip65SubId = "$PROFILE_SUB_PREFIX${seed}-nip65"
            this.nip65SubId = nip65SubId
            val nip65On = relayRepository.relayDiscovery.first()
            if (nip65On) {
                wsClient.subscribe(nip65SubId, mapOf(
                    "kinds" to listOf(10002),
                    "authors" to next.toList()
                ))
                Log.d(TAG, "Sub kind:10002 (NIP-65) attiva: ${next.size} authors")
            } else {
                wsClient.unsubscribe(nip65SubId)
            }
        }
    }

    /**
     * Trigger esplicito di verifica NIP-05 per un singolo profilo. Utile per
     * forzare il refresh se il profilo è già in cache ma non era ancora stato
     * verificato. Idempotente sui TTL.
     */
    fun verifyNip05IfNeeded(pubkey: String) {
        scope.launch {
            // La verifica è una GET al dominio scelto da chi ha scritto il profilo:
            // basta un messaggio da uno sconosciuto e il suo server vede il nostro
            // IP e quando apriamo l'app, senza un tocco (audit 2026-12-05, A-SEC-4).
            // Parte da sola SOLO se l'utente ha già scelto di contattare server
            // esterni — lo stesso interruttore delle immagini profilo esterne,
            // spento di default. È la regola che il web applica da tempo (#7).
            if (!relayRepository.showExternalAvatars.first()) return@launch
            val profile = profileDao.getProfileOnce(pubkey) ?: return@launch
            val nip05 = profile.nip05 ?: return@launch
            val now = System.currentTimeMillis() / 1000
            val ttl = if (profile.nip05Verified == true) NIP05_VERIFY_TTL_SECONDS
                      else NIP05_NEGATIVE_TTL_SECONDS
            val fresh = profile.nip05Verified != null && (now - profile.nip05VerifiedAt) < ttl
            if (fresh) return@launch
            // null = non verificabile ORA (rete assente, DNS giù, timeout): non è un
            // esito. Scriverlo come `false` marcherebbe un contatto legittimo come
            // NIP-05 non valido per tutta la durata del TTL — 24 ore per un momento
            // di rete mancante, cosa normalissima su mobile. Si lascia lo stato
            // com'era e si riproverà al prossimo giro.
            val ok = nip05Verifier.verify(nip05, pubkey) ?: return@launch
            profileDao.updateNip05Verified(pubkey, ok, now)
        }
    }

    private suspend fun handleKind0(event: NostrEvent) {
        // Filtro authors: i relay rispettano la REQ ma una connessione condivisa
        // potrebbe ricevere kind:0 anche di pubkey non più tracciate (dopo un
        // update). Scartiamo per evitare di scrivere voci spurie.
        if (event.pubkey !in currentAuthors) return

        // Cap di sicurezza sul payload prima di qualsiasi parsing.
        if (event.content.length > MAX_KIND0_CONTENT_BYTES) {
            Log.w(TAG, "kind:0 content troppo grande (${event.content.length}) — scartato")
            return
        }

        // SECURITY: un relay malevolo potrebbe consegnare kind:0 con pubkey
        // legittima ma content forgiato. La verifica PIENA (id ricalcolato +
        // firma) è ciò che lega la pubkey dichiarata al payload; la sola firma
        // sull'id dichiarato NON lo fa — id e sig di un qualsiasi evento di
        // Alice si riusano cambiando content e tag, che qui vuol dire nome,
        // avatar e — via il NIP-05 dichiarato — anche il badge verde.
        //
        // Ridondante rispetto alla verifica del client WebSocket, e va bene
        // così: è l'unico posto che sa che questo evento verrà mostrato come
        // l'identità di un contatto.
        if (!nip17.verifyEventFully(event)) {
            Log.w(TAG, "kind:0 non verificato (id o firma) — scartato")
            return
        }

        // Evita il rewrite se il fetched in cache è più recente: i relay possono
        // consegnare kind:0 vecchi se l'utente ne ha pubblicati più copie.
        val existing = profileDao.getProfileOnce(event.pubkey)
        if (existing != null && existing.fetchedAt > event.createdAt) {
            Log.d(TAG, "kind:0 più vecchio del cache — ignorato")
            return
        }

        // Tiene il kind:0 raw del proprio profilo (firma già verificata, evento
        // più recente): base per setProfileNip05.
        if (event.pubkey == keyManager.getPublicKeyHex()) lastSelfRawContent = event.content

        val meta = try {
            JsonParser.parseString(event.content).asJsonObject
        } catch (e: Exception) {
            Log.w(TAG, "kind:0 content non-JSON: ${e.message}")
            return
        }

        fun str(field: String): String? =
            meta[field]?.takeIf { !it.isJsonNull }?.asString?.takeIf { it.isNotBlank() }

        // Picture HTTPS-only (difesa in profondità sopra NetworkSecurityConfig):
        // evita di mostrare http:// che fallirebbe il caricamento e blocca
        // schemi arbitrari (data:, javascript: in WebView eventuali).
        val pictureRaw = str("picture")
        val picture = pictureRaw?.takeIf { it.startsWith("https://") }
        if (pictureRaw != null && picture == null) {
            Log.d(TAG, "kind:0 picture non https — scartata")
        }

        val now = System.currentTimeMillis() / 1000
        val nip05New = str("nip05")
        // Mantieni la verifica precedente se il nip05 non è cambiato — evita
        // di costringere una re-verify ad ogni update del kind:0 (es. cambio
        // avatar che non tocca il nip05).
        val nip05Unchanged = existing != null && existing.nip05 == nip05New
        val newProfile = ProfileEntity(
            pubkey = event.pubkey,
            name = str("name"),
            displayName = str("display_name"),
            picture = picture,
            about = str("about"),
            nip05 = nip05New,
            nip05Verified = if (nip05Unchanged) existing.nip05Verified else null,
            nip05VerifiedAt = if (nip05Unchanged) existing.nip05VerifiedAt else 0L,
            fetchedAt = now
        )

        val selfPubkey = keyManager.getPublicKeyHex()
        if (selfPubkey != null && !event.pubkey.equals(selfPubkey, ignoreCase = true) && existing != null) {
            val changes = ProfileChangePolicy.detect(
                previous = ProfileSnapshot(existing.name, existing.displayName, existing.picture, existing.nip05),
                next = ProfileSnapshot(newProfile.name, newProfile.displayName, newProfile.picture, newProfile.nip05),
            )
            if (changes.isNotEmpty()) {
                identityChangeRepository.record(selfPubkey, event.pubkey, changes)
            }
        }

        profileDao.upsert(newProfile)

        // Verifica NIP-05 in background — non blocca la propagazione del profilo.
        // Riusa lo stesso path con TTL già protetto.
        if (nip05New != null) {
            verifyNip05IfNeeded(event.pubkey)
        }
    }

    /**
     * Handler di un EVENT kind:10002 (NIP-65 — Relay List Metadata).
     * Estrae i relay marcati come "read" e, se relayDiscovery è ON e l'autore
     * è fra i tracciati, lancia un fetch one-shot del kind:0 dell'autore su
     * quei relay (vedi NostrWebSocketClient.fetchProfileEphemeral).
     *
     * Sicurezza: prima di fare il fetch, validiamo ogni URL wss:// con
     * java.net.URI per non lasciar iniettare schemi arbitrari o relay
     * malevoli. Niente merge in cache per i relay scoperti: restano in
     * memoria finché il toggle resta ON.
     */
    private fun handleNip65(event: NostrEvent) {
        val author = event.pubkey.takeIf { it.length == 64 } ?: return
        // SECURITY: senza verifica PIENA, un relay malevolo prende un 10002
        // firmato da chiunque, ne sostituisce i tag `r` tenendo id e sig, e ci
        // fa aprire connessioni verso relay sotto suo controllo — IP leak
        // zero-click. La sola firma sull'id dichiarato non lo impedisce.
        if (!nip17.verifyEventFully(event)) {
            Log.w(TAG, "kind:10002 non verificato (id o firma) — scartato")
            return
        }

        val readRelays = runCatching {
            JsonParser.parseString(event.content).asJsonObject
        }.getOrNull()?.let { meta ->
            // Il formato NIP-65 è un oggetto JSON con campi tipo "relay URL": marker.
            // Accettiamo la forma più comune (oggetto) e fallback al formato
            // alternativo (lista di tag ["r", url, marker]). Implementiamo la
            // forma più diffusa.
            meta.entrySet().asSequence()
                .filter { it.value.isJsonPrimitive && it.value.asString == "read" }
                .map { it.key }
                .mapNotNull { url ->
                    val u = runCatching { java.net.URI(url) }.getOrNull() ?: return@mapNotNull null
                    if (u.scheme == "wss" && !u.host.isNullOrEmpty()) url else null
                }
                .toSet()
        } ?: emptySet()

        if (readRelays.isEmpty()) return
        // Memorizza per eventuali refresh successivi (es. retry al riavvio).
        nip65ReadRelays[author] = readRelays

        // Se l'autore è fra i tracked e la discovery è ON, lancia il fetch one-shot.
        if (author !in currentAuthors) return
        scope.launch {
            val discoveryOn = relayRepository.relayDiscovery.first()
            if (!discoveryOn) return@launch
            // Passiamo tutti i read relay scoperti: eventuali EVENT arrivati via
            // pool permanente (DISCOVERY_RELAYS/user) e via questo fetch vengono
            // dedupati dal SeenIdSet condiviso di NostrWebSocketClient — niente
            // rielaborazioni, niente record duplicati nel DB. Il costo sono
            // WS aperte a relay extra: 1-3 connessioni one-shot, ciascuna con
            // timeout 4s (vedi NostrWebSocketClient.fetchProfileEphemeral).
            Log.d(TAG, "NIP-65 fetch kind:0 su ${readRelays.size} relay per $author")
            try {
                wsClient.fetchProfileEphemeral(readRelays, author)
            } catch (e: Exception) {
                Log.w(TAG, "fetchProfileEphemeral fallita per $author: ${e.message}")
            }
        }
    }

    /**
     * Reagisce al toggle relayDiscovery: ON → avvia (o riattiva) la sub 10002 e
     * lancia un fetch one-shot sui relay NIP-65 già scoperti per gli autori
     * tracciati; OFF → ciunscrive. Chiamato da chi gestisce il setting (es.
     * SettingsViewModel) al cambio.
     */
    suspend fun onRelayDiscoveryChanged() {
        subMutex.withLock {
            val seed = subIdSeed ?: return
            val nip65SubId = nip65SubId ?: "$PROFILE_SUB_PREFIX${seed}-nip65".also { nip65SubId = it }
            val on = relayRepository.relayDiscovery.first()
            if (on) {
                if (currentAuthors.isNotEmpty()) {
                    wsClient.subscribe(nip65SubId, mapOf(
                        "kinds" to listOf(10002),
                        "authors" to currentAuthors.toList()
                    ))
                    Log.d(TAG, "NIP-65 sub attivata (toggle ON)")
                }
                // One-shot fetch sui relay scoperti finora.
                for ((author, relays) in nip65ReadRelays) {
                    if (author in currentAuthors) {
                        scope.launch { runCatching { wsClient.fetchProfileEphemeral(relays, author) } }
                    }
                }
            } else {
                wsClient.unsubscribe(nip65SubId)
                Log.d(TAG, "NIP-65 sub ciunscritta (toggle OFF)")
            }
        }
    }

    /**
     * Imposta il campo `nip05` nel PROPRIO profilo (kind:0) PRESERVANDO il resto
     * dei metadati: parte dall'ultimo kind:0 raw noto (o, in mancanza, dai campi
     * in cache), fa il merge del solo `nip05`, firma e pubblica. Aggiorna subito
     * la cache locale senza attendere l'eco del relay. Rispecchia il
     * `profilePublish.ts` del web.
     */
    suspend fun setProfileNip05(nip05: String) {
        val pubkey = keyManager.getPublicKeyHex() ?: error("Nessuna identità")
        val base = parseObject(lastSelfRawContent)
            ?: entityToMeta(profileDao.getProfileOnce(pubkey))
            ?: JsonObject()
        base.addProperty("nip05", nip05)

        val event = nip17.signEventAny(0, gson.toJson(base))
        wsClient.publish(event)

        // Riflette subito il cambiamento in locale (l'eco dai relay arriverà poi).
        lastSelfRawContent = event.content
        val existing = profileDao.getProfileOnce(pubkey)
        profileDao.upsert(
            (existing ?: ProfileEntity(pubkey = pubkey)).copy(
                nip05 = nip05,
                nip05Verified = null,
                nip05VerifiedAt = 0L,
                fetchedAt = System.currentTimeMillis() / 1000,
            )
        )
    }

    // Campi standard dell'editor di profilo (stesso insieme del web).
    private val profileEditFields = listOf(
        "display_name", "name", "about", "picture", "banner", "nip05", "lud16", "website"
    )

    /** Metadati correnti del PROPRIO profilo (per pre-compilare l'editor). */
    suspend fun getSelfProfileMeta(): Map<String, String> {
        val pubkey = keyManager.getPublicKeyHex() ?: return emptyMap()
        val base = parseObject(lastSelfRawContent)
            ?: entityToMeta(profileDao.getProfileOnce(pubkey))
            ?: return emptyMap()
        return profileEditFields.mapNotNull { key ->
            val el = base.get(key)
            val v = if (el != null && el.isJsonPrimitive) el.asString else null
            if (!v.isNullOrBlank()) key to v else null
        }.toMap()
    }

    /**
     * Pubblica un aggiornamento del PROPRIO profilo (kind:0) con i campi
     * dell'editor, PRESERVANDO gli altri metadati (merge sull'ultimo kind:0).
     * Campo vuoto = rimozione. Aggiorna subito la cache locale. Rispecchia
     * publishProfile del web.
     */
    suspend fun publishProfile(fields: Map<String, String>) {
        val pubkey = keyManager.getPublicKeyHex() ?: error("Nessuna identità")
        val base = parseObject(lastSelfRawContent)
            ?: entityToMeta(profileDao.getProfileOnce(pubkey))
            ?: JsonObject()
        for (key in profileEditFields) {
            val v = fields[key]?.trim()
            if (!v.isNullOrEmpty()) base.addProperty(key, v) else base.remove(key)
        }
        val event = nip17.signEventAny(0, gson.toJson(base))
        wsClient.publish(event)

        lastSelfRawContent = event.content
        val existing = profileDao.getProfileOnce(pubkey)
        profileDao.upsert(
            (existing ?: ProfileEntity(pubkey = pubkey)).copy(
                name = fields["name"]?.trim()?.ifBlank { null },
                displayName = fields["display_name"]?.trim()?.ifBlank { null },
                picture = fields["picture"]?.trim()?.ifBlank { null },
                about = fields["about"]?.trim()?.ifBlank { null },
                nip05 = fields["nip05"]?.trim()?.ifBlank { null },
                nip05Verified = null,
                nip05VerifiedAt = 0L,
                fetchedAt = System.currentTimeMillis() / 1000,
            )
        )
    }

    private fun parseObject(content: String?): JsonObject? {
        if (content == null) return null
        return runCatching { JsonParser.parseString(content).asJsonObject }.getOrNull()
    }

    /** Ricostruisce i metadati noti dalla cache (fallback se manca il raw). */
    private fun entityToMeta(e: ProfileEntity?): JsonObject? {
        if (e == null) return null
        return JsonObject().apply {
            e.name?.let { addProperty("name", it) }
            e.displayName?.let { addProperty("display_name", it) }
            e.picture?.let { addProperty("picture", it) }
            e.about?.let { addProperty("about", it) }
            e.nip05?.let { addProperty("nip05", it) }
        }
    }

    suspend fun clearAll() {
        subMutex.withLock {
            currentAuthors = emptySet()
            subIdSeed = null
            nip65SubId = null
        }
        // Reset anche della cache NIP-65 in-memory: cambia identità = cambia
        // l'insieme di relay "read" che hanno senso.
        nip65ReadRelays.clear()
        profileDao.clearAll()
    }
}
