package com.flectos.data.repository

import com.flectos.data.remote.NostrWebSocketClient
import com.flectos.domain.model.NostrEvent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.withTimeout
import java.net.URI
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

private const val DM_RELAY_TTL_MS = 24 * 60 * 60 * 1000L

/**
 * Quanto vale un esito VUOTO. Molto meno di uno buono: un elenco vuoto significa
 * quasi sempre che la REQ è scaduta, non che il destinatario sia senza DM-relay.
 * Trattandolo come un dato valido per 24 ore, un singolo istante sfortunato faceva
 * saltare l'inbox del destinatario a OGNI invio successivo per un giorno intero —
 * e con essa il push, che per chi ha l'inbox non ha fallback (il cron lo salta di
 * proposito). È successo davvero sul client web, stesso identico difetto.
 */
private const val DM_RELAY_EMPTY_TTL_MS = 60_000L

/**
 * Attesa della REQ di discovery. Non blocca l'invio — il messaggio parte comunque
 * sui relay del mittente — quindi tagliare corto non fa guadagnare nulla, mentre
 * scadere significa perdere le notifiche del destinatario.
 */
private const val FETCH_TIMEOUT_MS = 6_000L
private const val MAX_RELAYS = 6

private data class DmRelayEntry(
    val relays: List<String>,
    val fetchedAt: Long,   // per il nostro TTL locale (24h)
    val eventCreatedAt: Long  // per non farci sovrascrivere da un 10050 più vecchio
)

/**
 * Fase 1 (piano A1 DM routing) — scoperta dei DM-relay (kind:10050 NIP-17) altrui.
 *
 * Serve a sapere DOVE recapitare un gift wrap oltre ai relay propri: senza questo,
 * un destinatario con inbox relay attiva non riceve mai il gift wrap sui relay che
 * ha dichiarato, quindi niente push né event-driven né fallback cron. Vedi
 * PIANO-android-A1-dm-routing.md.
 *
 * Cache in memoria, mai su disco: è un dato riscopribile dai relay. TTL 24h per un
 * esito buono, un minuto per uno vuoto (vedi DM_RELAY_EMPTY_TTL_MS). Alimentata
 * sia da fetch esplicite sia — punto chiave — dall'ascolto passivo di TUTTI i kind:10050
 * che transitano dal client: `seenIds` in NostrWebSocketClient scarta ogni id una volta
 * sola, quindi una nuova REQ per un 10050 già visto altrove non lo ri-emetterebbe mai.
 */
@Singleton
class DmRelayRepository @Inject constructor(
    private val wsClient: NostrWebSocketClient
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val cache = ConcurrentHashMap<String, DmRelayEntry>()

    // Una fetchDmRelays() in corso per una pubkey si risolve non appena l'ascolto
    // passivo vede il 10050 corrispondente, invece di fare polling sulla cache.
    private val waiters = ConcurrentHashMap<String, CompletableDeferred<List<String>>>()

    init {
        wsClient.events
            .filter { it.kind == 10050 }
            .onEach { event ->
                val relays = updateCache(event)
                waiters.remove(event.pubkey)?.complete(relays)
            }
            .launchIn(scope)
    }

    /**
     * Voce di cache ancora valida, o null. Un esito VUOTO scade molto prima di uno
     * buono: vedi DM_RELAY_EMPTY_TTL_MS.
     */
    private fun freshEntry(pubkeyHex: String): DmRelayEntry? {
        val entry = cache[pubkeyHex] ?: return null
        val ttl = if (entry.relays.isEmpty()) DM_RELAY_EMPTY_TTL_MS else DM_RELAY_TTL_MS
        return if (System.currentTimeMillis() - entry.fetchedAt < ttl) entry else null
    }

    /** Lettura sincrona della cache, senza mai innescare una fetch. TTL scaduto = vuota. */
    fun cachedRelaysOrEmpty(pubkeyHex: String): List<String> = freshEntry(pubkeyHex)?.relays ?: emptyList()

    /**
     * Ritorna i DM-relay di [pubkeyHex]. Cache-first; su miss emette una REQ con subId
     * casuale (MAI derivato dalla pubkey cercata: correlerebbe "chi cerco" con la
     * ricerca stessa agli occhi del relay), attende FETCH_TIMEOUT_MS, poi torna lista
     * vuota.
     * Non lancia mai eccezioni: una discovery mancata non deve far fallire l'invio.
     */
    suspend fun fetchDmRelays(pubkeyHex: String): List<String> {
        freshEntry(pubkeyHex)?.let { return it.relays }
        val deferred = waiters.getOrPut(pubkeyHex) { CompletableDeferred() }
        val subId = "dm-relay-disc-" + UUID.randomUUID().toString().take(12).replace("-", "")
        wsClient.subscribe(subId, mapOf(
            "kinds" to listOf(10050),
            "authors" to listOf(pubkeyHex)
        ))
        return try {
            withTimeout(FETCH_TIMEOUT_MS) { deferred.await() }
        } catch (e: TimeoutCancellationException) {
            waiters.remove(pubkeyHex)
            val empty = emptyList<String>()
            // Negativo memorizzato solo per DM_RELAY_EMPTY_TTL_MS: evita di rifare la
            // stessa REQ a ogni invio verso un peer senza DM-relay, ma senza
            // trasformare una scadenza in una condanna di 24 ore.
            cache[pubkeyHex] = DmRelayEntry(empty, System.currentTimeMillis(), 0L)
            empty
        } finally {
            wsClient.unsubscribe(subId)
        }
    }

    private fun updateCache(event: NostrEvent): List<String> {
        val existing = cache[event.pubkey]
        // kind:10050 è replaceable: un evento non più recente di quello già in cache
        // non deve sovrascriverla (potrebbe arrivare in ritardo da un relay lento).
        if (existing != null && event.createdAt <= existing.eventCreatedAt) return existing.relays

        val all = event.tags
            .filter { it.size >= 2 && it[0] == "relay" }
            .mapNotNull { validRelayUrl(it[1]) }
            .distinct()
        // L'inbox personale del destinatario va tenuta SEMPRE, anche oltre il cap.
        // Un inbox relay ha per costruzione il path `/<pubkey del titolare>` e chi lo
        // pubblica lo mette in coda al proprio 10050 (InboxRepository.publishDmRelayList):
        // con un `take` cieco, bastava che il destinatario avesse MAX_RELAYS relay
        // normali perché l'inbox venisse tagliata proprio a lui — niente consegna
        // sull'inbox, quindi niente push event-driven, e nemmeno il fallback via cron
        // (che salta di proposito gli utenti con inbox). Fallimento silenzioso e
        // dipendente dal NUMERO di relay altrui, quindi invisibile in test.
        val (inbox, others) = all.partition { it.endsWith("/${event.pubkey}", ignoreCase = true) }
        val relays = (inbox + others).take(maxOf(MAX_RELAYS, inbox.size))
        cache[event.pubkey] = DmRelayEntry(relays, System.currentTimeMillis(), event.createdAt)
        return relays
    }

    private fun validRelayUrl(raw: String): String? = try {
        val uri = URI(raw)
        if (uri.scheme == "wss" && !uri.host.isNullOrBlank()) raw else null
    } catch (e: Exception) {
        null
    }
}
