package com.flectos.data.remote

import android.util.Log
import com.flectos.BuildConfig
import com.flectos.domain.crypto.NostrEventVerifier
import com.flectos.domain.model.NostrEvent
import com.google.gson.Gson
import com.google.gson.JsonParser
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import okhttp3.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedDeque
import java.util.concurrent.Semaphore
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "NostrWS"
private const val NORMAL_CLOSURE = 1000
private const val MAX_INFLIGHT_MESSAGES = 128
private const val MAX_RETRY_DELAY_MS = 32_000L
private const val INITIAL_RETRY_MS = 1_000L
// Timeout del fetch NIP-65 per il kind:0: breve di proposito. Il path primario
// resta la sub persistente sui DISCOVERY_RELAYS; questo è solo per profili su
// relay "personali" del target che NON sono nel pool. Oltre i 4s il relay è
// lento/irraggiungibile e riprovare non aiuta — il TTL 6h del profileStore
// gestirà il prossimo tentativo.
private const val NIP65_FETCH_TIMEOUT_MS = 4_000L

/**
 * FL-42 (audit 2026-09-21): tetto ai frame in ingresso, in CARATTERI, prima del
 * parse JSON.
 *
 * Un relay ostile può mandare frame enormi: il parse e le allocazioni li paghiamo
 * noi, e prima di qualunque verifica che possa dire "non mi interessa". Il tetto è
 * AMPIO di proposito — il nostro stesso inbox Durable Object accetta eventi fino a
 * 128 KB e un kind:39101 di un gruppo grande li supera — ma 512 KB chiudono la
 * porta a un frame da decine di MB.
 *
 * Limite dichiarato: il controllo è sul testo già consegnato da OkHttp, quindi NON
 * copre la memoria che il client HTTP spende per bufferizzare il frame in arrivo
 * (per quello servirebbe un reader custom). Copre il parse e le nostre
 * allocazioni, che sono la parte misurabile senza un device.
 */
internal const val MAX_FRAME_CHARS = 512 * 1024

/** Decisione pura, per i test: un frame di [caratteri] è ammesso? */
/** Messaggi in coda per un relay non connesso (A-SEC-10). */
internal const val MAX_PENDING_MESSAGES = 512

/** Eventi accettati da una lettura one-shot su un relay di terzi (A-SEC-10). */
internal const val MAX_EPHEMERAL_EVENTS = 64

internal fun frameAmmesso(caratteri: Int, massimo: Int = MAX_FRAME_CHARS): Boolean =
    caratteri <= massimo

// Riconnessione a due fasce. La prima è rapida (1,2,4…32s) e copre il caso comune:
// rete che balla, relay che si riavvia, passaggio wifi/mobile. Dopo FAST_ATTEMPTS
// fallimenti consecutivi il relay è verosimilmente giù o irraggiungibile da questa
// rete, e insistere ogni 32s per ore è solo batteria e traffico buttati — nei log di
// un dispositivo reale erano decine di tentativi a vuoto per relay in dieci minuti.
// Da lì si passa a una fascia lenta, più tollerante per i relay di discovery, che
// sono best-effort e non scelti dall'utente.
private const val FAST_RETRY_ATTEMPTS = 6
private const val SLOW_RETRY_USER_MS = 5 * 60_000L
private const val SLOW_RETRY_DISCOVERY_MS = 15 * 60_000L

// Dopo quanto tempo in background un socket che risulta aperto non e' piu' credibile.
// Con l'app in background Android congela il processo (e con lui il ping di OkHttp):
// il relay intanto chiude, ma noi lo scopriamo solo al primo ping mancato DOPO il
// ritorno, fino a un minuto in cui l'app sembra connessa e non riceve nulla. Oltre
// questa soglia, tornando in primo piano, il socket si riapre e basta. Pari al
// pingInterval: un socket vivo in quell'intervallo avrebbe dovuto rispondere a un ping.
internal const val RECYCLE_AFTER_BACKGROUND_MS = 30_000L

// Timeout dell'handshake WebSocket (upgrade HTTP 101). OkHttp usa readTimeout(0)
// sui WebSocket, quindi un server che accetta TCP ma lascia appeso l'upgrade
// potrebbe tenere `connecting = true` indefinitamente bloccando wake() e retryNow().
internal const val HANDSHAKE_TIMEOUT_MS = 20_000L

// Retry limitato con backoff esponenziale per CLOSED temporanei del relay.
internal const val CLOSED_RETRY_BASE_MS = 2_000L
internal const val CLOSED_RETRY_MAX_ATTEMPTS = 3

internal fun isRetryableClosedReason(reason: String): Boolean {
    val norm = reason.trim().lowercase()
    if (norm.isEmpty()) return true
    val permanentPrefixes = listOf(
        "auth-required",
        "too-many-subscriptions",
        "filter-too-large",
        "invalid",
        "restricted",
        "blocked",
        "unsupported",
        "pow",
        "duplicate",
    )
    return permanentPrefixes.none { norm.startsWith(it) }
}

// Quanto attendere l'esito dell'AUTH prima di mandare comunque le subscription a un
// relay che le rifiuta senza autenticazione. Generoso: con un signer esterno la firma
// può richiedere un round-trip (Amber) o passare da un bunker remoto (NIP-46).
private const val AUTH_WAIT_BEFORE_SUBS_MS = 15_000L
private const val EPHEMERAL_PUBLISH_TIMEOUT_MS = 5_000L
private const val RELAY_LOG_CAP = 300

/**
 * Riga del diario di connessione dei relay, mostrata in Impostazioni → Diagnostica.
 * Esiste perché i log di sistema (logcat) richiedono un cavo USB: senza, una
 * connessione che cade in background è indiagnosticabile. Solo in memoria, mai su
 * disco. NON contiene contenuti di messaggi né pubkey di terzi: solo URL di relay,
 * codici di chiusura ed esiti di AUTH.
 */
data class RelayLogEntry(val ts: Long, val url: String, val msg: String)

/**
 * Capacita' della coda in ingresso prima di `_events.emit()` (parita' web
 * `NostrClient._eventQueue`). Abbastanza ampia da assorbire senza alcuno scarto
 * il backfill storico (`since: 0` su piu' relay, centinaia o migliaia di
 * kind:1059 in un unico burst), ma comunque limitata per difendere la memoria
 * da un relay ostile in flood infinito.
 */
internal const val INCOMING_QUEUE_CAPACITY = 16_384

// Fix SEC-13 (rev): dedup in-memory degli event.id già visti in questa sessione.
// Il dedup elimina i duplicati cross-relay (cheap) senza perdere eventi unici.
// La protezione anti-flood resta a livello applicativo: `NostrEventVerifier`
// scarta gli eventi forgiati, `INCOMING_QUEUE_CAPACITY` limita la memoria e
// `messageDao.findById` salta DB-hit prima del decrypt.
private class SeenIdSet(private val capacity: Int = 50_000) {
    private val set = LinkedHashSet<String>()
    @Synchronized
    fun contains(id: String): Boolean = set.contains(id)
    @Synchronized
    fun mark(id: String) {
        if (!set.add(id)) return
        if (set.size > capacity) {
            val it = set.iterator()
            val toDrop = capacity / 2
            var i = 0
            while (i < toDrop && it.hasNext()) { it.next(); it.remove(); i++ }
        }
    }
    @Synchronized
    fun isDuplicate(id: String): Boolean {
        if (contains(id)) return true
        mark(id)
        return false
    }
    @Synchronized
    fun remove(id: String): Boolean = set.remove(id)
    @Synchronized
    fun reset() { set.clear() }
}

/**
 * Coda di consegna con dedup atomico e backpressure sospendente verso `_events`.
 *
 * Sostituisce il vecchio TokenBucket (50 eventi/s) + `MutableSharedFlow.tryEmit`
 * (buffer 128) che sul backfill storico (`since: 0` al primo login) scartava
 * tutte le conversazioni oltre i primi ~50 eventi per relay e avvelenava
 * `seenIds`, impedendo il recupero anche dagli altri relay e ai riavvii.
 *
 * Qui:
 * - gli eventi unici entrano nel [Channel] (capacita' [capacity]) e un singolo
 *   drainer li consegna con [deliver] sospendente (`_events.emit`): zero scarti
 *   sul backfill anche quando la decifratura NIP-44 e' piu' lenta della rete;
 * - se un relay ostile satura davvero [capacity], [submit] ritorna `false`
 *   SENZA segnare l'id in `seen`, cosi' un relay sano puo' comunque consegnarlo.
 */
internal class IncomingEventDispatcher(
    scope: CoroutineScope,
    capacity: Int = INCOMING_QUEUE_CAPACITY,
    seenCapacity: Int = 50_000,
    private val onDeliverError: (NostrEvent, Throwable) -> Unit = { _, _ -> },
    private val deliver: suspend (NostrEvent) -> Unit,
) {
    private val seen = SeenIdSet(seenCapacity)
    private val queue = Channel<NostrEvent>(capacity = capacity)

    init {
        scope.launch {
            for (event in queue) {
                try {
                    deliver(event)
                } catch (e: CancellationException) {
                    if (!currentCoroutineContext().isActive) throw e
                    onDeliverError(event, e)
                } catch (e: Exception) {
                    onDeliverError(event, e)
                }
            }
        }
    }

    @Synchronized
    fun submit(event: NostrEvent): Boolean {
        if (seen.contains(event.id)) return true
        if (!queue.trySend(event).isSuccess) return false
        seen.mark(event.id)
        return true
    }

    @Synchronized
    fun forget(eventId: String): Boolean = seen.remove(eventId)

    fun submitWithoutDedup(event: NostrEvent): Boolean =
        queue.trySend(event).isSuccess

    @Synchronized
    fun reset() {
        while (queue.tryReceive().isSuccess) { /* scarta eventi residui della sessione chiusa */ }
        seen.reset()
    }
}

enum class RelayStatus { CONNECTING, CONNECTED, ERROR }

/**
 * Relay di discovery sempre connessi, indipendentemente dai relay utente.
 *
 * `purplepag.es` è un aggregatore specializzato in kind:0 (e kind:3/10002):
 * tenuto qui per allinearsi al fix profili del web — copre i profili che
 * i big-relay generici non hanno (verificato lato web: copertura kind:0
 * salita di ~30% dopo l'aggiunta). Per gli altri kind non risponde,
 * quindi nessun rumore aggiuntivo sulle sub di gift wrap.
 *
 * `relay.nostr.band` sta QUI ma non più in RelayRepository.DEFAULT_RELAYS, e la
 * differenza è voluta: indicizza mezza rete, quindi come fonte di kind:0 rende;
 * come relay DM dell'utente dava solo errori AUTH e timeout. Il sito lo ha tolto
 * anche dai PROFILE_RELAYS perché falliva dal browser (WS error nativo nei log) —
 * un limite del browser, non del relay, quindi su OkHttp lo teniamo.
 *
 * `nostr.mom` aggiunto per parità col web (fix profili 2026-08): aggregatore
 * kind:0 con operatore indipendente da damus/primal, così l'outage di un
 * operatore non abbatte più slot insieme. Quando purplepag.es è giù (come il
 * 2026-08-27) resta comunque una fonte kind:0 eterogenea.
 */
private val DISCOVERY_RELAYS = listOf(
    "wss://relay.damus.io",
    "wss://nos.lol",
    "wss://relay.nostr.band",
    "wss://relay.primal.net",
    "wss://purplepag.es",
    "wss://nostr.mom"
)

class NostrRelayConnection(
    private val url: String,
    private val okHttpClient: OkHttpClient,
    private val scope: CoroutineScope,
    private val gson: Gson,
    private val onEvent: (NostrEvent) -> Unit,
    /** Evento ARRIVATO, PRIMA del dedup di sessione (seenIds) e del rate limit.
     *  Serve alle fetch one-shot di eventi replaceable/addressable (puntatore
     *  Drive kind:30078, escrow dbkey): un replaceable È fatto per essere
     *  riletto, quindi non deve essere filtrato dal dedup che invece protegge
     *  solo la ricezione dei gift-wrap. Vedi NostrWebSocketClient.rawEvents. */
    private val onRawEvent: (NostrEvent) -> Unit = {},
    private val onAuthChallenge: suspend (challenge: String, relayUrl: String) -> NostrEvent?,
    private val getActiveSubscriptions: () -> Map<String, Map<String, Any>>,
    private val onStatusChange: (url: String, status: RelayStatus) -> Unit,
    /** Fix SEC-13 (rev): predicato di dedup condiviso tra tutte le connessioni. */
    private val isDuplicate: (id: String) -> Boolean,
    /** True se [url] è un relay configurato dall'utente (non solo un discovery). */
    private val isUserRelay: (url: String) -> Boolean,
    /** Diario di connessione leggibile dall'utente (Impostazioni → Diagnostica). */
    private val onLog: (String) -> Unit = {},
    /** Esito di una pubblicazione su QUESTO relay: (eventId, ok, motivo). */
    private val onPublishOutcome: (String, Boolean, String?) -> Unit = { _, _, _ -> },
    /** Evento ARRIVATO da QUESTO relay. */
    private val onEventSeen: (String) -> Unit = {},
    /** EOSE ricevuto per un subId (NIP-01): il relay ha finito gli storici.
     *  Callback verso NostrWebSocketClient, che possiede il flow SubEvent
     *  (la classe interna non lo vede). */
    private val onEose: (subId: String) -> Unit = {},
    /** App in primo piano: niente fascia lenta del backoff, l'utente sta guardando. */
    private val isForeground: () -> Boolean = { false },
    private val clockMs: () -> Long = { android.os.SystemClock.elapsedRealtime() },
    private val handshakeTimeoutMs: Long = HANDSHAKE_TIMEOUT_MS,
    private val closedRetryBaseMs: Long = CLOSED_RETRY_BASE_MS,
    private val maxClosedRetries: Int = CLOSED_RETRY_MAX_ATTEMPTS,
    private val requiresAuthForReads: Boolean = false,
    private val authWaitBeforeSubsMs: Long = AUTH_WAIT_BEFORE_SUBS_MS,
) {
    private var ws: WebSocket? = null
    private val inflightMessages = Semaphore(MAX_INFLIGHT_MESSAGES)
    /** Fallimenti consecutivi dall'ultima connessione riuscita. Guida il backoff. */
    @Volatile private var consecutiveFailures = 0
    /**
     * Invalida i retry già in attesa. Quando la rete torna riconnettiamo subito,
     * ma può esserci una coroutine di backoff ferma su un delay di minuti: senza
     * questo contatore, allo scadere aprirebbe un SECONDO socket sullo stesso relay.
     */
    @Volatile private var reconnectGeneration = 0
    /**
     * Questo relay ha funzionato almeno una volta da quando l'app è viva. Distingue
     * "era su e la rete è caduta" da "non ha mai risposto": al ritorno della
     * connettività solo il primo caso merita di ripartire dalla scala veloce.
     */
    @Volatile private var everConnected = false
    /**
     * True quando questo relay ha già rifiutato una REQ non autenticata
     * ("auth-required"). Serve a non rimandargli le subscription prima dell'AUTH a
     * ogni riconnessione: le rifiuterebbe di nuovo, e vanno comunque ri-emesse dopo.
     * Si impara dal relay invece di assumerlo, perché molti mandano la challenge
     * NIP-42 ma servono lo stesso le letture non autenticate.
     */
    @Volatile private var authRequiredForReads = requiresAuthForReads
    /** NIP-42 AUTH completata con OK su QUESTA socket (si azzera a ogni nuova apertura). */
    @Volatile private var authenticated = false
    /** Subscription già inviate su QUESTA connessione (evita il doppio invio). */
    @Volatile private var subsEmitted = false
    @Volatile private var intentionallyClosed = false
    // ConcurrentLinkedDeque è thread-safe: send() e onOpen() accedono da thread diversi.
    private val pendingMessages = ConcurrentLinkedDeque<String>()
    @Volatile private var isConnected = false
    /** Un handshake e' in corso: non aprirne un secondo in parallelo. */
    @Volatile private var connecting = false
    @Volatile private var connectingSinceMs = 0L
    private var handshakeTimeoutJob: Job? = null
    private val closedRetryJobs = ConcurrentHashMap<String, Job>()
    private val closedRetryAttempts = ConcurrentHashMap<String, Int>()
    /**
     * Identifica il socket CORRENTE. Ogni openSocket() lo incrementa e i callback
     * di un socket superato vengono ignorati: senza, un vecchio socket che fallisce
     * dopo una riapertura forzata metterebbe in errore (e farebbe ritentare) la
     * connessione nuova e sana.
     */
    @Volatile private var socketGen = 0

    // ConcurrentHashMap.newKeySet() è thread-safe: handleAuth e handleOk corrono
    // su coroutine che possono essere schedulati su thread diversi dell'IO pool.
    private val pendingAuthEventIds: MutableSet<String> = ConcurrentHashMap.newKeySet()

    fun connect() {
        intentionallyClosed = false
        onLog("connect()")
        onStatusChange(url, RelayStatus.CONNECTING)
        openSocket()
    }

    /**
     * Aggiorna lo stato solo finché questa connessione appartiene ancora al set.
     *
     * Dopo un disconnect() volontario il relay è stato rimosso e updateRelays ha già
     * cancellato la sua voce da _relayStatuses. Ma un socket ancora in volo continua
     * a ricevere callback: il suo onFailure reinseriva la voce, che restava rossa per
     * sempre perché intentionallyClosed impedisce ogni retry. È così che l'inbox
     * risultava "in errore" pur non essendo più nel set.
     */
    private fun setStatus(status: RelayStatus) {
        if (intentionallyClosed) return
        onStatusChange(url, status)
    }

    private fun cancelSubRetries() {
        closedRetryJobs.values.forEach { it.cancel() }
        closedRetryJobs.clear()
        closedRetryAttempts.clear()
    }

    @Synchronized
    fun disconnect() {
        intentionallyClosed = true
        socketGen++ // i callback del socket in volo non contano piu'
        handshakeTimeoutJob?.cancel()
        handshakeTimeoutJob = null
        cancelSubRetries()
        onLog("disconnect() volontario")
        // cancel(), non solo close(): close() è la chiusura garbata dell'handshake e
        // su un socket ancora in fase di connessione non ha effetto — restava vivo e
        // arrivava fino a onOpen. cancel() lo abortisce subito.
        ws?.close(NORMAL_CLOSURE, "Disconnessione volontaria")
        ws?.cancel()
        ws = null; isConnected = false; authenticated = false; connecting = false; connectingSinceMs = 0L
        // Nessun cambio di stato: una rimozione voluta non è un errore, e la voce
        // viene comunque eliminata da updateRelays/disconnectAll.
    }

    private fun requiresAuthBeforeSend(): Boolean = authRequiredForReads && isUserRelay(url)

    private fun drainPendingNonReq(socket: WebSocket?): Int {
        if (socket == null) return 0
        var sent = 0
        var queued = pendingMessages.poll()
        while (queued != null) {
            // Le REQ accodate prima dell'apertura vanno sempre scartate:
            // restano in activeSubscriptions e sono gia' state emesse qui
            // sopra (o rinviate all'AUTH OK). Evita doppie REQ iniziali.
            val isReq = queued.startsWith("[\"REQ\"")
            if (!isReq) {
                socket.send(queued)
                sent++
            }
            queued = pendingMessages.poll()
        }
        return sent
    }

    fun send(message: String) {
        val readySocket = synchronized(this) {
            if (isConnected && (!requiresAuthBeforeSend() || authenticated)) {
                ws
            } else {
                // Tetto alla coda di un relay irraggiungibile (audit 2026-12-05,
                // A-SEC-10): prima cresceva senza limite finché il relay restava giù.
                // Si perdono i più vecchi; i messaggi veri hanno comunque la loro coda
                // di uscita persistente, che li ripubblica.
                while (pendingMessages.size >= MAX_PENDING_MESSAGES) pendingMessages.pollFirst()
                pendingMessages.addLast(message)
                null
            }
        }
        readySocket?.send(message)
    }

    @Synchronized
    private fun onHandshakeTimeout(gen: Int) {
        if (intentionallyClosed || gen != socketGen || !connecting) return
        onLog("handshake timeout after ${handshakeTimeoutMs}ms -> reconnect")
        socketGen++
        ws?.cancel()
        ws = null
        handshakeTimeoutJob = null
        cancelSubRetries()
        isConnected = false
        authenticated = false
        connecting = false
        connectingSinceMs = 0L
        setStatus(RelayStatus.ERROR)
        scheduleReconnect()
    }

    @Synchronized
    private fun openSocket() {
        // Stesso lock di disconnect(): un wake()/retryNow() che arriva mentre il
        // relay viene rimosso non deve riaprirlo.
        if (intentionallyClosed) return
        val gen = ++socketGen
        handshakeTimeoutJob?.cancel()
        handshakeTimeoutJob = null
        cancelSubRetries()
        // Un socket precedente ancora in mano (zombie o handshake in volo) va chiuso:
        // da qui in poi i suoi callback non contano piu'.
        ws?.cancel()
        isConnected = false
        authenticated = false
        connecting = true
        connectingSinceMs = clockMs()
        if (handshakeTimeoutMs > 0L) {
            handshakeTimeoutJob = scope.launch {
                delay(handshakeTimeoutMs)
                onHandshakeTimeout(gen)
            }
        }
        val request = Request.Builder().url(url).build()
        ws = okHttpClient.newWebSocket(request, object : WebSocketListener() {
            private fun stale() = gen != socketGen
            override fun onOpen(webSocket: WebSocket, response: Response) {
                synchronized(this@NostrRelayConnection) {
                    if (stale()) { webSocket.cancel(); return }
                    handshakeTimeoutJob?.cancel()
                    handshakeTimeoutJob = null
                    connecting = false
                    connectingSinceMs = 0L
                    authenticated = false
                    cancelSubRetries()
                    // Il relay può essere stato rimosso mentre il socket si apriva: in tal
                    // caso non va usato, o ci ritroveremmo a mandare le nostre REQ (con la
                    // pubkey nei filtri #p) a un relay che non è più nel set dell'utente.
                    if (intentionallyClosed) {
                        onLog("APERTA ma relay già rimosso → chiudo")
                        webSocket.cancel()
                        return
                    }
                    isConnected = true
                    everConnected = true
                    if (!authRequiredForReads) consecutiveFailures = 0
                }
                Log.d(TAG, "[$url] Connesso")
                onLog("APERTA (http ${response.code})")
                setStatus(RelayStatus.CONNECTED)

                // FIX S55: ri-emetti TUTTE le subscription attive a questo relay
                // appena si connette. Copre il caso in cui subscribe() è stata
                // chiamata PRIMA che questa connessione esistesse (es. DISCOVERY_RELAYS
                // aggiunti da updateRelays dopo la registrazione della sub).
                //
                // Eccezione: i relay che sappiamo rifiutare le letture non
                // autenticate (l'inbox). Mandargliele ora significa cinque CLOSED
                // "auth-required" a ogni riconnessione, per poi ri-emetterle
                // identiche dopo l'AUTH. Qui aspettiamo direttamente l'AUTH.
                subsEmitted = false
                if (authRequiredForReads && isUserRelay(url)) {
                    onLog("subscription rimandate all'AUTH (il relay le rifiuta senza)")
                    // L'inbox emette una sola challenge AUTH all'apertura: se non
                    // arriva o non si conclude entro il timeout, ricicliamo la
                    // socket con backoff esponenziale per ottenerne una nuova.
                    scope.launch {
                        delay(authWaitBeforeSubsMs)
                        if (!authenticated && isConnected && !intentionallyClosed && gen == socketGen) {
                            recycleForAuthRetry(gen, "auth-timeout")
                        }
                    }
                } else {
                    val subs = getActiveSubscriptions()
                    subs.forEach { (subId, filter) ->
                        webSocket.send(gson.toJson(listOf("REQ", subId, filter)))
                    }
                    if (subs.isNotEmpty()) subsEmitted = true
                    drainPendingNonReq(webSocket)
                }
            }
            override fun onMessage(webSocket: WebSocket, text: String) {
                if (stale()) return
                if (!frameAmmesso(text.length)) {
                    onLog("frame ignored: ${text.length} chars (limit $MAX_FRAME_CHARS)")
                    return
                }
                if (!inflightMessages.tryAcquire()) {
                    onLog("frame dropped: backpressure ($MAX_INFLIGHT_MESSAGES in-flight)")
                    return
                }
                val job = scope.launch { handleMessage(text) }
                job.invokeOnCompletion { inflightMessages.release() }
            }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                synchronized(this@NostrRelayConnection) {
                    if (stale()) return
                    handshakeTimeoutJob?.cancel()
                    handshakeTimeoutJob = null
                    cancelSubRetries()
                    connecting = false
                    connectingSinceMs = 0L
                    isConnected = false
                    authenticated = false
                }
                // I DISCOVERY_RELAYS sono best-effort e non configurati dall'utente:
                // i loro fallimenti sono attesi e non azionabili → debug, per non
                // riempire logcat di warning ripetuti. Per i relay dell'utente resta warn.
                if (isUserRelay(url)) Log.w(TAG, "[$url] Errore: ${t.message}")
                else Log.d(TAG, "[$url] discovery relay non raggiunto (best-effort): ${t.message}")
                onLog("FALLITA: ${t::class.java.simpleName}: ${t.message} (http ${response?.code ?: "-"})")
                setStatus(RelayStatus.ERROR)
                scheduleReconnect()
            }
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                if (stale()) { webSocket.cancel(); return }
                isConnected = false
                authenticated = false
                // Il peer ha iniziato la chiusura: distingue "il relay ci ha chiuso"
                // da "il socket e' morto" (onFailure), che in logcat si confondono.
                onLog("CHIUSURA dal peer code=$code reason='${reason.take(80)}'")
                // Va completato l'handshake di chiusura: OkHttp invoca onClosed SOLO
                // se anche noi abbiamo chiuso. Senza questa chiamata la connessione
                // resta semi-aperta, onClosed non arriva, e con esso non parte il
                // scheduleReconnect: il relay resta giu' senza che nessuno ritenti.
                webSocket.close(NORMAL_CLOSURE, null)
            }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                synchronized(this@NostrRelayConnection) {
                    if (stale()) return
                    handshakeTimeoutJob?.cancel()
                    handshakeTimeoutJob = null
                    cancelSubRetries()
                    connecting = false
                    connectingSinceMs = 0L
                    isConnected = false
                    authenticated = false
                }
                Log.d(TAG, "[$url] Chiuso ($code)")
                onLog("CHIUSA code=$code reason='${reason.take(80)}' volontaria=$intentionallyClosed")
                if (!intentionallyClosed) {
                    setStatus(RelayStatus.ERROR)
                    scheduleReconnect()
                }
            }
        })
    }

    private suspend fun handleMessage(text: String) {
        // FL-42: prima del parse, non dopo. Vedi `MAX_FRAME_CHARS` per il perché
        // del valore e per il limite di questa difesa.
        if (!frameAmmesso(text.length)) {
            onLog("frame ignorato: ${text.length} caratteri (oltre $MAX_FRAME_CHARS)")
            return
        }
        try {
            val array = JsonParser.parseString(text).asJsonArray
            if (array.size() == 0) return
            when (array[0].asString) {
                "EVENT"  -> {
                    if (array.size() <= 2) return
                    val event = gson.fromJson(array[2], NostrEvent::class.java)

                    // UNICO punto di verifica in ingresso.
                    //
                    // Sta qui e non presso i singoli consumatori perché questo è
                    // il confine: da qui in poi un evento è "arrivato" e viene
                    // trattato come vero. Prima di questa riga la verifica non
                    // c'era affatto — né id ricalcolato, né firma, né controllo
                    // che la pubkey fosse un punto valido sulla curva — quindi un
                    // relay poteva prendere un evento qualsiasi firmato da Alice,
                    // tenere (id, pubkey, sig) e sostituire content, kind e tag.
                    // Bastava a falsificare nome, avatar e badge NIP-05 di un
                    // contatto, e a rimettere in circolo vecchi kind:30078
                    // (puntatore Drive, escrow) con un created_at più alto.
                    //
                    // Il costo è una verifica Schnorr per evento, a valle del
                    // token bucket (50/s) e prima di qualunque decifratura.
                    if (!NostrEventVerifier.verifyFully(event)) {
                        // Non è un errore da mostrare: chiunque può spedire
                        // spazzatura a un relay. Va però contato, perché un
                        // relay che ne manda tanta sta facendo qualcosa.
                        Log.w(TAG, "[$url] Evento scartato: id o firma non validi (${event.id.take(8)})")
                        onLog("SCARTATO evento non verificato kind=${event.kind} id=${event.id.take(8)}")
                        return
                    }

                    // PRIMA di dedup e rate limit: stream grezzo per le fetch one-shot
                    // di replaceable/addressable (puntatore Drive, escrow dbkey) che
                    // devono rileggere l'evento anche se già visto in sessione. Non
                    // tocca la ricezione messaggi (onEvent resta post-dedup).
                    onRawEvent(event)
                    // PRIMA del filtro duplicati: e' proprio il secondo arrivo dello
                    // stesso evento a rivelare un relay in piu' che l'ha consegnato.
                    onEventSeen(event.id)
                    if (isDuplicate(event.id)) {
                        // Stesso evento già consegnato in questa sessione (da un
                        // altro relay) → niente di nuovo, ma non è una perdita.
                        return
                    }
                    onEvent(event)
                }
                "AUTH"   -> if (array.size() > 1) handleAuth(array[1].asString)
                "NOTICE" -> {
                    if (array.size() <= 1) return
                    Log.d(TAG, "[$url] NOTICE: ${array[1].asString}")
                    onLog("NOTICE: ${array[1].asString.take(80)}")
                }
                // CLOSED non era gestito: un relay che rifiuta una subscription
                // (es. l'inbox senza AUTH) lo diceva, e noi lo ignoravamo in
                // silenzio. Ora finisce nel diario e, se il motivo è la mancata
                // autenticazione, ce lo ricordiamo per le prossime riconnessioni.
                "CLOSED" -> {
                    if (array.size() <= 1) return
                    val reason = if (array.size() > 2) array[2].asString else ""
                    handleClosed(array[1].asString, reason)
                }
                "EOSE"   -> {
                    if (array.size() <= 1) return
                    val subId = array[1].asString
                    closedRetryJobs.remove(subId)?.cancel()
                    closedRetryAttempts.remove(subId)
                    Log.d(TAG, "[$url] EOSE subId=$subId")
                    // Emesso sul flow SubEvent per consentire al chiamante di
                    // sapere QUANDO il relay ha finito di mandare gli storici
                    // (NIP-01). Permette di distinguere "drive mai esistito"
                    // (EOSE arrivato + 0 eventi) da "relay lento/down"
                    // (EOSE non arrivato nel timeout). Vedi DriveRepository
                    // .fetchLatestContent — chiude il limite residuo del
                    // reviewer f215b81 ("relay connesso ma lento >3.5s").
                    onEose(subId)
                }
                "OK"     -> {
                    if (array.size() <= 2) return
                    handleOk(array[1].asString, array[2].asBoolean,
                        if (array.size() > 3) array[3].asString else "")
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Parse fallito su frame relay (${e::class.java.simpleName})")
        }
    }

    @Synchronized
    private fun recycleForAuthRetry(gen: Int, reason: String) {
        if (intentionallyClosed || gen != socketGen || !isConnected || authenticated) return
        onLog("AUTH recycle ($reason) -> reconnect")
        socketGen++
        ws?.cancel()
        ws = null
        handshakeTimeoutJob?.cancel()
        handshakeTimeoutJob = null
        cancelSubRetries()
        pendingAuthEventIds.clear()
        isConnected = false
        authenticated = false
        connecting = false
        connectingSinceMs = 0L
        setStatus(RelayStatus.ERROR)
        scheduleReconnect()
    }

    private suspend fun handleAuth(challenge: String) {
        if (!isUserRelay(url)) {
            Log.d(TAG, "[$url] AUTH challenge ignorato (relay di scoperta)")
            return
        }
        val gen = socketGen
        Log.d(TAG, "[$url] AUTH challenge ricevuto: $challenge")
        onLog("AUTH challenge ricevuto, firmo…")
        val authEvent = try {
            onAuthChallenge(challenge, url)
        } catch (t: Throwable) {
            // Con signer esterno (Amber/NIP-46) la firma puo' fallire in background,
            // dove il signer non puo' mostrare UI. Va scritto nel diario: altrimenti
            // il sintomo e' solo "il relay non si autentica", senza il perche'.
            onLog("AUTH firma FALLITA: ${t::class.java.simpleName}: ${t.message}")
            null
        } ?: run {
            Log.w(TAG, "[$url] AUTH: nessun handler disponibile")
            onLog("AUTH non firmata (nessun handler o firma nulla)")
            if (authRequiredForReads) recycleForAuthRetry(gen, "sign-failed")
            return
        }
        // FIX S54: registro l'id PRIMA di inviare, per essere pronti quando arriva OK
        pendingAuthEventIds.add(authEvent.id)
        // FIX S55: l'AUTH va inviato direttamente sul socket, bypassando la coda
        // pendingMessages, perché deve precedere qualsiasi altra cosa in attesa di OK.
        ws?.send(gson.toJson(listOf("AUTH", authEvent)))
        Log.d(TAG, "[$url] AUTH inviato, id=${authEvent.id}")
    }

    private fun handleClosed(subId: String, reason: String) {
        if (reason.startsWith("auth-required", ignoreCase = true) && isUserRelay(url)) {
            authRequiredForReads = true
        }
        onLog("CLOSED sub=$subId motivo='${reason.take(80)}'")
        if (!isRetryableClosedReason(reason)) return
        if (intentionallyClosed || !isConnected) return
        if (!getActiveSubscriptions().containsKey(subId)) return
        val attempt = (closedRetryAttempts[subId] ?: 0) + 1
        if (attempt > maxClosedRetries) {
            onLog("CLOSED retry limit reached sub=$subId max=$maxClosedRetries")
            return
        }
        closedRetryAttempts[subId] = attempt
        val delayMs = closedRetryBaseMs shl (attempt - 1)
        val gen = socketGen
        closedRetryJobs.remove(subId)?.cancel()
        onLog("CLOSED retry scheduled sub=$subId attempt=$attempt/$maxClosedRetries delay=${delayMs}ms")
        closedRetryJobs[subId] = scope.launch {
            delay(delayMs)
            if (gen != socketGen || intentionallyClosed || !isConnected) return@launch
            if (authRequiredForReads && !authenticated) return@launch
            val filter = getActiveSubscriptions()[subId] ?: return@launch
            onLog("CLOSED re-REQ sub=$subId attempt=$attempt/$maxClosedRetries")
            ws?.send(gson.toJson(listOf("REQ", subId, filter)))
        }
    }

    /** Invia tutte le subscription attive su questa connessione. Ritorna quante. */
    private fun emitSubscriptions(): Int {
        val subs = getActiveSubscriptions()
        subs.forEach { (subId, filter) ->
            ws?.send(gson.toJson(listOf("REQ", subId, filter)))
        }
        if (subs.isNotEmpty()) subsEmitted = true
        return subs.size
    }

    private fun handleOk(eventId: String, success: Boolean, message: String) {
        // Prima di ogni altra cosa: e' l'unico punto in cui si sa QUALE relay ha
        // accettato o rifiutato un evento, e senza registrarlo l'informazione si perde.
        onPublishOutcome(eventId, success, message.ifBlank { null })
        if (success) {
            Log.d(TAG, "[$url] OK eventId=$eventId message=$message")
        } else {
            // Errori di pubblicazione (id mismatch, bad signature, rate limit, AUTH richiesta,
            // ecc.) sono il sintomo principale di "messaggi non arrivano". Log a WARN per
            // renderli visibili in logcat senza filtri custom.
            Log.w(TAG, "[$url] EVENT REJECTED eventId=$eventId reason=\"$message\"")
        }
        // FIX S54: re-subscribe SOLO se questo OK è la risposta all'AUTH firmato
        if (eventId in pendingAuthEventIds) {
            pendingAuthEventIds.remove(eventId)
            if (success) {
                val socket = synchronized(this@NostrRelayConnection) {
                    if (!isConnected || intentionallyClosed) return
                    authenticated = true
                    consecutiveFailures = 0
                    ws
                }
                val n = emitSubscriptions()
                val flushed = drainPendingNonReq(socket)
                if (n > 0) {
                    Log.d(TAG, "[$url] Re-subscribing $n subscription(s) post-AUTH")
                    onLog("AUTH OK → $n subscription ri-emesse")
                } else {
                    Log.w(TAG, "[$url] AUTH OK ma activeSubscriptions è vuoto — sub non ancora registrata?")
                    onLog("AUTH OK ma nessuna subscription da ri-emettere")
                }
                if (flushed > 0) onLog("AUTH OK queued=$flushed")
            } else {
                Log.w(TAG, "[$url] AUTH rifiutato dal relay: $message")
                onLog("AUTH RIFIUTATA: ${message.take(80)}")
                if (authRequiredForReads) recycleForAuthRetry(socketGen, "auth-rejected")
            }
        }
        // OK di pubblicazione normali: nessuna azione (già loggati sopra)
    }

    /**
     * Ritardo del prossimo tentativo. Fascia rapida per i primi
     * [FAST_RETRY_ATTEMPTS] fallimenti (1,2,4…32s), poi fascia lenta: un relay che
     * ha già fallito sei volte di fila non torna su nei prossimi 32 secondi, e
     * continuare a bussare costa solo batteria. I relay di discovery aspettano di
     * più: sono best-effort e l'utente non li ha scelti.
     */
    private fun nextRetryDelayMs(): Long =
        if (consecutiveFailures < FAST_RETRY_ATTEMPTS) {
            minOf(INITIAL_RETRY_MS shl consecutiveFailures, MAX_RETRY_DELAY_MS)
        } else if (isForeground()) {
            // Con l'app aperta la fascia lenta non ha senso: l'utente aspetta i
            // messaggi ADESSO, e cinque minuti tra un tentativo e l'altro sono
            // un'app che sembra rotta. La batteria si risparmia in background.
            MAX_RETRY_DELAY_MS
        } else {
            if (isUserRelay(url)) SLOW_RETRY_USER_MS else SLOW_RETRY_DISCOVERY_MS
        }

    /**
     * Riconnessione immediata su segnale esterno (rete tornata disponibile).
     * Azzera il backoff: i fallimenti precedenti erano dovuti all'assenza di rete,
     * non a un relay malmesso, quindi non devono pesare sui prossimi tentativi.
     */
    @Synchronized
    fun recoverIfStuck(nowMs: Long = clockMs()): Boolean {
        if (intentionallyClosed || !connecting) return false
        val since = connectingSinceMs
        if (since <= 0L || nowMs - since < handshakeTimeoutMs) return false
        onLog("stuck connecting ${nowMs - since}ms -> reopen")
        consecutiveFailures = 0
        reconnectGeneration++
        pendingAuthEventIds.clear()
        setStatus(RelayStatus.CONNECTING)
        try {
            openSocket()
        } catch (t: Throwable) {
            connecting = false
            connectingSinceMs = 0L
            onLog("openSocket ha lanciato: ${t::class.java.simpleName}: ${t.message}")
            setStatus(RelayStatus.ERROR)
            scheduleReconnect()
        }
        return true
    }

    /**
     * Ri-emette la REQ di una subscription attiva su questa socket senza cambiare
     * il filtro canonico salvato nel client. Su relay NIP-42 attende AUTH OK su
     * questa socket (`authenticated`), NON `!authRequiredForReads` (che resta true).
     */
    fun refreshSubscription(subId: String, filter: Map<String, Any>): Boolean {
        if (intentionallyClosed || !isConnected) return false
        if (authRequiredForReads && !authenticated) return false
        closedRetryJobs.remove(subId)?.cancel()
        closedRetryAttempts.remove(subId)
        val req = gson.toJson(listOf("REQ", subId, filter))
        val sent = ws?.send(req) == true
        if (sent) onLog("refresh REQ sub=$subId since=${filter["since"] ?: "-"}")
        return sent
    }

    @Synchronized
    fun onNetworkHandover() {
        if (intentionallyClosed) return
        if (connecting) {
            recoverIfStuck()
            return
        }
        if (everConnected) consecutiveFailures = 0
        reconnectGeneration++
        pendingAuthEventIds.clear()
        onLog("network handover -> reopen")
        setStatus(RelayStatus.CONNECTING)
        try {
            openSocket()
        } catch (t: Throwable) {
            connecting = false
            connectingSinceMs = 0L
            onLog("openSocket ha lanciato: ${t::class.java.simpleName}: ${t.message}")
            setStatus(RelayStatus.ERROR)
            scheduleReconnect()
        }
    }

    @Synchronized
    fun retryNow() {
        if (intentionallyClosed || isConnected) return
        if (connecting) {
            recoverIfStuck()
            return
        }
        // Si ritenta sempre — anche un relay mai connesso merita un tentativo, o
        // un'app aperta in aereo non si riprenderebbe più al ritorno della rete.
        // Cambia solo se il BACKOFF viene azzerato:
        //  - relay che aveva già funzionato: la rete è la causa del guasto, quindi
        //    riparte pulito dalla scala veloce;
        //  - relay mai connesso: un solo tentativo, contatore intatto. Se fallisce
        //    ancora, riprende dalla fascia lenta invece di bruciare tutta la scala
        //    a ogni sbalzo di connettività. Caso reale: un relay che il DNS della
        //    rete risolve a 0.0.0.0, irraggiungibile finché si resta su quella rete.
        if (everConnected) {
            consecutiveFailures = 0
            onLog("rete tornata → riconnessione immediata")
        } else {
            onLog("rete tornata → un tentativo (relay mai connesso, backoff invariato)")
        }
        reconnectGeneration++ // annulla i retry in attesa: qui riapriamo noi
        setStatus(RelayStatus.CONNECTING)
        try {
            openSocket()
        } catch (t: Throwable) {
            connecting = false
            connectingSinceMs = 0L
            onLog("openSocket ha lanciato: ${t::class.java.simpleName}: ${t.message}")
            setStatus(RelayStatus.ERROR)
            scheduleReconnect()
        }
    }

    /**
     * L'app torna in primo piano dopo [backgroundMs] di background.
     *
     * - relay giu': si riprova SUBITO e da capo, annullando l'attesa in corso. Senza,
     *   un relay finito in fascia lenta mentre l'app era in background restava giu'
     *   fino a cinque minuti con l'app aperta — e il timer del backoff non avanza
     *   nemmeno, mentre il telefono dorme. Qui si azzera anche per i relay mai
     *   connessi: l'utente e' davanti allo schermo, un tentativo glielo dobbiamo.
     * - socket "aperto" dopo un background lungo: riaperto, vedi
     *   [RECYCLE_AFTER_BACKGROUND_MS].
     * - handshake in corso: lo si lascia finire, col backoff azzerato.
     */
    @Synchronized
    fun wake(backgroundMs: Long) {
        if (intentionallyClosed) return
        if (connecting) {
            // Handshake gia' in volo: lo si lascia stare solo se non e' bloccato
            // oltre la soglia; se fallisce deve ripartire dalla scala veloce.
            consecutiveFailures = 0
            recoverIfStuck()
            return
        }
        if (isConnected) {
            if (backgroundMs < RECYCLE_AFTER_BACKGROUND_MS) return
            onLog("primo piano dopo ${backgroundMs / 1000}s di background → riapro il socket")
        } else {
            onLog("primo piano → riconnessione immediata")
        }
        consecutiveFailures = 0
        reconnectGeneration++ // annulla i retry in attesa: qui riapriamo noi
        pendingAuthEventIds.clear()
        setStatus(RelayStatus.CONNECTING)
        try {
            openSocket()
        } catch (t: Throwable) {
            connecting = false
            connectingSinceMs = 0L
            onLog("openSocket ha lanciato: ${t::class.java.simpleName}: ${t.message}")
            setStatus(RelayStatus.ERROR)
            scheduleReconnect()
        }
    }

    private fun scheduleReconnect() {
        if (intentionallyClosed) return
        val waited = nextRetryDelayMs()
        consecutiveFailures++
        val gen = reconnectGeneration
        scope.launch {
            delay(waited)
            // Superato da una riconnessione immediata mentre aspettavamo: fermarsi,
            // altrimenti si aprirebbe un secondo socket per lo stesso relay.
            if (gen != reconnectGeneration) {
                onLog("retry annullato (già riconnesso nel frattempo)")
                return@launch
            }
            // Ricontrollo DOPO l'attesa: `intentionallyClosed` può essere diventato
            // true nel frattempo (updateRelays ha rimosso questo relay). Senza, la
            // connessione si riapriva comunque e reinseriva la propria voce in
            // _relayStatuses — un relay fantasma, vivo e invisibile a updateRelays,
            // che restava a segnare "errore" per un URL non più nel set.
            if (intentionallyClosed) {
                onLog("retry annullato (relay rimosso durante l'attesa)")
                return@launch
            }
            // FIX S54: puliamo gli AUTH pendenti alla riconnessione
            pendingAuthEventIds.clear()
            // Il set di dedup `seenIds` è condiviso e gestito a livello
            // NostrWebSocketClient: non va resettato qui (un evento già
            // ricevuto resta noto anche se questo specifico relay rinasce).
            onLog("retry dopo ${waited}ms")
            setStatus(RelayStatus.CONNECTING)
            // Se openSocket lancia (URL non valido, esaurimento risorse, ...)
            // l'eccezione ucciderebbe QUESTA coroutine e con essa la catena di
            // retry: il relay resterebbe in errore per sempre, senza più tentativi.
            // Qui la catena viene invece riavviata.
            try {
                openSocket()
            } catch (t: Throwable) {
                connecting = false
                onLog("openSocket ha lanciato: ${t::class.java.simpleName}: ${t.message}")
                setStatus(RelayStatus.ERROR)
                scheduleReconnect()
            }
        }
    }
}

/** Relay da interrogare con un socket temporaneo: solo wss:// pubblici, esclusi quelli gia' dell'utente. */
internal fun ephemeralTargets(urls: Collection<String>, mine: Set<String>): List<String> =
    urls.filter { PublicRelayUrl.isSafePublicRelayUrl(it) && it !in mine }.distinct()

@Singleton
class NostrWebSocketClient @Inject constructor(
    @javax.inject.Named("websocket") private val okHttpClient: OkHttpClient,
    private val gson: Gson,
    private val deliveryTrace: DeliveryTraceStore
) {
    private val publicEphemeralClient: OkHttpClient by lazy {
        okHttpClient.newBuilder()
            .dns(PublicIpDns)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _events = MutableSharedFlow<NostrEvent>(extraBufferCapacity = 256)
    val events: SharedFlow<NostrEvent> = _events

    /**
     * Coda di consegna condivisa cross-relay: deduplica per `event.id` e consegna
     * su `_events` con `emit()` sospendente (zero scarti sul backfill storico).
     */
    private val incomingDispatcher = IncomingEventDispatcher(
        scope = scope,
        onDeliverError = { ev, t ->
            logRelay("dispatcher", "deliver error kind=${ev.kind} id=${ev.id.take(8)} ${t::class.java.simpleName}")
        },
    ) { event ->
        _events.emit(event)
    }

    /**
     * Stream GREZZO: tutti gli eventi in arrivo PRIMA del dedup di sessione
     * (seenIds) e del rate limit. È il pendant di [events] per le fetch one-shot
     * di eventi REPLACEABLE/ADDRESSABLE (puntatore Drive kind:30078 d=flectos/drive,
     * escrow dbkey d=flectos/dbkey): un replaceable è fatto per essere RILETTO su
     * richiesta, quindi la fetch one-shot deve vederlo anche se il suo id è già in
     * seenIds (parità col web, che legge il puntatore con un pool fresco fuori dal
     * dedup persistente). La ricezione MESSAGGI (gift-wrap) resta invece su [events],
     * dedupata cross-relay come prima (SEC-13): questo flow non la tocca.
     *
     * Il consumatore (DriveRepository.fetchLatestContent) filtra per kind+author+
     * d-tag, quindi i gift-wrap qui presenti non lo disturbano. replay=0: nessun
     * accumulo per subscriber futuri, stessa impronta di [events].
     */
    private val _rawEvents = MutableSharedFlow<NostrEvent>(extraBufferCapacity = 128)
    val rawEvents: SharedFlow<NostrEvent> = _rawEvents

    /**
     * Eventi di subscription (NIP-01): eventi veri e propri + EOSE.
     *
     * Separato da [events] (che emette solo [NostrEvent]) perché EOSE non è un
     * evento ma un segnale di "il relay ha finito di mandare gli storici per
     * questa subscription". Il chiamante che vuole EOSE-aware fetch si abbona
     * a `subEvents` e completa quando vede `Eose` per il proprio subId (o
     * timeout). Permette di distinguere "mai esistito" da "relay lento/down".
     */
    sealed interface SubEvent {
        data class Event(val event: NostrEvent) : SubEvent
        data class Eose(val subId: String, val relayUrl: String = "") : SubEvent
    }
    private val _subEvents = MutableSharedFlow<SubEvent>(extraBufferCapacity = 256)
    val subEvents: SharedFlow<SubEvent> = _subEvents.asSharedFlow()

    // ConcurrentHashMap: updateRelays/subscribe/publish sono chiamati da thread diversi
    // (UI thread, IO dispatcher) e devono vedere sempre lo stato più aggiornato.
    private val connections = ConcurrentHashMap<String, NostrRelayConnection>()
    // La sottoscrizione porta con sé il suo AMBITO (FL-43): deciso una volta, dal
    // filtro, e usato sia all'invio sia a ogni ri-emissione su onOpen. Senza,
    // un relay di scoperta che si riconnette riceverebbe di nuovo TUTTE le sub.
    private val activeSubscriptions = ConcurrentHashMap<String, Sottoscrizione>()

    /** Stato di ogni relay: url → CONNECTING / CONNECTED / ERROR */
    private val _relayStatuses = MutableStateFlow<Map<String, RelayStatus>>(emptyMap())
    val relayStatuses: StateFlow<Map<String, RelayStatus>> = _relayStatuses.asStateFlow()

    // Diario di connessione in memoria (Impostazioni → Diagnostica relay). Serve a
    // diagnosticare senza cavo USB: logcat richiede adb, e un relay che cade mentre
    // l'app è in background è altrimenti inosservabile.
    private val logBuf = ArrayDeque<RelayLogEntry>()
    private val _relayLog = MutableStateFlow<List<RelayLogEntry>>(emptyList())
    val relayLog: StateFlow<List<RelayLogEntry>> = _relayLog.asStateFlow()
    @Volatile private var logStore: RelayLogStore? = null
    private var logFlushJob: Job? = null

    fun attachLogStore(store: RelayLogStore) {
        logStore = store
        val restored = store.load()
        if (restored.isEmpty()) return
        synchronized(logBuf) {
            val current = logBuf.toList()
            logBuf.clear()
            restored.forEach { logBuf.addLast(it) }
            logBuf.addLast(RelayLogEntry(System.currentTimeMillis(), "session", "--- app started ---"))
            current.forEach { logBuf.addLast(it) }
            while (logBuf.size > RELAY_LOG_CAP) logBuf.removeFirst()
            _relayLog.value = logBuf.toList()
        }
    }

    private fun scheduleLogFlush(immediate: Boolean) {
        val store = logStore ?: return
        if (immediate) {
            logFlushJob?.cancel()
            val snapshot = synchronized(logBuf) { logBuf.toList() }
            logFlushJob = scope.launch { store.save(snapshot) }
            return
        }
        if (logFlushJob?.isActive == true) return
        logFlushJob = scope.launch {
            delay(2_000L)
            val snapshot = synchronized(logBuf) { logBuf.toList() }
            store.save(snapshot)
        }
    }

    fun logRelay(url: String, msg: String) {
        val (safeUrl, safeMsg) = redactRelayLog(url, msg)
        synchronized(logBuf) {
            logBuf.addLast(RelayLogEntry(System.currentTimeMillis(), safeUrl, safeMsg))
            while (logBuf.size > RELAY_LOG_CAP) logBuf.removeFirst()
            _relayLog.value = logBuf.toList()
        }
        val urgent = safeMsg.startsWith("CLOSED") ||
            safeMsg.startsWith("FALLITA:") ||
            safeMsg.startsWith("AUTH") ||
            safeMsg.startsWith("handshake") ||
            safeMsg.startsWith("stuck") ||
            safeMsg.startsWith("giftwrap")
        scheduleLogFlush(immediate = urgent)
    }

    var authHandler: (suspend (challenge: String, relayUrl: String) -> NostrEvent?)? = null

    // Relay configurati dall'utente (esclusi i DISCOVERY_RELAYS): usato per decidere
    // il livello di log dei fallimenti di connessione (warn utente vs debug discovery).
    @Volatile private var userRelays: Set<String> = emptySet()

    /**
     * Relay che NON vengono dalla lista dell'utente ma devono restare connessi:
     * oggi l'inbox personale. Tenuti separati apposta — più chiamanti aggiornano la
     * lista utente (ConversationViewModel all'avvio, SettingsViewModel su
     * aggiungi/rimuovi/ripristina) e passando solo quella facevano cadere l'inbox
     * appena il service l'aveva aggiunta: la connessione veniva chiusa un istante
     * dopo essere stata aperta. Con un insieme separato nessun chiamante può più
     * rimuoverla per omissione.
     */
    @Volatile private var extraRelays: Set<String> = emptySet()

    fun updateRelays(relayUrls: List<String>) {
        userRelays = relayUrls.toSet()
        applyRelaySet()
    }

    /** Aggiorna i relay "extra" (inbox). Vuoto = nessuno. */
    fun updateExtraRelays(urls: Collection<String>) {
        extraRelays = urls.toSet()
        applyRelaySet()
    }

    /**
     * Riconcilia le connessioni con il set desiderato. SINCRONIZZATA: la chiamano
     * più coroutine in parallelo (i due collector del service, ConversationViewModel
     * all'avvio, SettingsViewModel sulle modifiche). Senza lock, due esecuzioni
     * concorrenti leggevano entrambe `connections` prima che l'altra scrivesse,
     * concludevano entrambe che il relay mancava e aprivano DUE socket: il secondo
     * oggetto sovrascriveva la mappa e il primo restava orfano, invisibile a
     * updateRelays e quindi mai chiuso, a ritentare per sempre. Nel diario si vedeva
     * come righe doppie con porte sorgente diverse.
     */
    @Synchronized
    private fun applyRelaySet() {
        val allNext = userRelays + extraRelays + DISCOVERY_RELAYS
        val current = connections.keys.toSet()
        (current - allNext).forEach {
            logRelay(it, "RIMOSSO dal set relay")
            connections[it]?.disconnect()
            connections.remove(it)
            _relayStatuses.update { m -> m - it }
        }
        (allNext - current).forEach {
            logRelay(it, "AGGIUNTO al set relay")
            addRelay(it)
        }
    }

    /**
     * Riconnette subito i relay giù, azzerandone il backoff. Chiamata quando la
     * connettività torna (vedi NetworkMonitor): senza, dopo un blackout si resterebbe
     * ad aspettare la scadenza della fascia lenta — fino a 5 minuti senza ricevere
     * messaggi, pur avendo di nuovo la rete.
     */
    fun activeExtraRelays(): Set<String> = extraRelays

    fun reconnectAllNow(forceRecycleConnected: Boolean = false) {
        connections.values.forEach { if (forceRecycleConnected) it.onNetworkHandover() else it.retryNow() }
    }

    /** Dimentica un event.id nel dedup cross-relay dopo un errore transitorio di gestione. */
    fun forgetSeenEvent(eventId: String): Boolean = incomingDispatcher.forget(eventId)

    /** Riapre eventuali connessioni rimaste bloccate in CONNECTING oltre la soglia di handshake. */
    fun recoverStuckConnections(): Int = connections.values.count { it.recoverIfStuck() }

    fun hasActiveSubscription(subscriptionId: String): Boolean = activeSubscriptions.containsKey(subscriptionId)

    /**
     * Ri-invia la REQ di una subscription attiva sui relay ammessi dal suo ambito,
     * senza sovrascrivere il filtro canonico registrato in [activeSubscriptions].
     */
    fun refreshSubscription(subscriptionId: String, overrideFilter: Map<String, Any>? = null): Int {
        val sub = activeSubscriptions[subscriptionId] ?: return 0
        val filter = overrideFilter ?: sub.filter
        val destinatari = relayDestinatari(sub.ambito, userRelays, extraRelays, DISCOVERY_RELAYS)
        val inboxAllowed = sottoscrizioneAmmessaPerInbox(filter)
        return connections.entries
            .filter { it.key in destinatari && (inboxAllowed || it.key !in extraRelays) }
            .count { (_, conn) -> conn.refreshSubscription(subscriptionId, filter) }
    }

    /** App visibile: decide la fascia del backoff (vedi NostrRelayConnection). */
    @Volatile var inForeground = false
        private set

    /**
     * L'app torna in primo piano: riconnette subito i relay giu' e riapre quelli
     * rimasti "aperti" durante un background lungo (vedi [NostrRelayConnection.wake]).
     */
    fun onForeground(backgroundMs: Long) {
        inForeground = true
        connections.values.forEach { it.wake(backgroundMs) }
    }

    fun onBackground() {
        inForeground = false
    }

    /**
     * Sveglia push in background (FCM / UnifiedPush): forza il riciclo di eventuali
     * socket congelati dal sistema in Doze senza cambiare lo stato `inForeground`.
     */
    fun wakeForPush() {
        connections.values.forEach { it.wake(RECYCLE_AFTER_BACKGROUND_MS + 1L) }
    }

    fun disconnectAll() {
        connections.values.forEach { it.disconnect() }
        connections.clear()
        activeSubscriptions.clear()
        incomingDispatcher.reset()
        _relayStatuses.value = emptyMap()
        logFlushJob?.cancel()
        logStore?.clear()
    }

    /**
     * Pubblica su tutti i relay del pool.
     *
     * [skipOwnInbox] esclude la PROPRIA inbox. Va usato per gli eventi indirizzati a
     * QUALCUN ALTRO: l'inbox conserva solo i messaggi del titolare e li rifiuta
     * comunque ("restricted"), ma prima li VEDE — e un gift wrap porta il pubkey del
     * destinatario nel tag #p. Mandarglielo direbbe alla nostra stessa infrastruttura
     * chi stiamo contattando e quando, che è esattamente il metadato che l'inbox non
     * deve avere. Oltre a essere un rifiuto garantito a ogni messaggio inviato.
     */
    fun publish(event: NostrEvent, skipOwnInbox: Boolean = false) {
        val msg = gson.toJson(listOf("EVENT", event))
        // FL-43: l'ambito lo decide il KIND dell'evento (AmbitoSottoscrizioni). Un
        // profilo o una lista relay possono andare anche ai relay di scoperta — è
        // la ragione per cui esistono; un gift wrap, una lista cifrata, un evento
        // di gruppo o una segnalazione di chiamata no. Il default è `PERSONALE`.
        val ambito = ambitoDelKind(event.kind)
        val destinatari = relayDestinatari(ambito, userRelays, extraRelays, DISCOVERY_RELAYS)
        val targets = connections.filterKeys { it in destinatari && !(skipOwnInbox && it in extraRelays) }
        Log.d(TAG, "Publish kind=${event.kind} id=${event.id} ambito=$ambito su ${targets.size} relay")
        targets.values.forEach { it.send(msg) }
    }

    /**
     * Piano A1 (DM routing) — pubblica [event] anche su relay NON nella pool
     * dell'utente (es. i DM-relay del destinatario), senza aggiungerli a
     * `connections`. Farlo comprometterebbe la privacy: ogni NostrRelayConnection
     * ri-emette TUTTE le subscription attive a ogni onOpen (vedi subscribe()),
     * quindi un relay del destinatario che non controlliamo vedrebbe le nostre REQ
     * coi filtri #p sul nostro pubkey. Qui invece si apre, per ogni URL nuovo, una
     * connessione EFFIMERA di sola scrittura: un solo EVENT, nessuna REQ, nessuna
     * subscription, nessuno stato in `activeSubscriptions`/`_relayStatuses`/`_events`.
     * Best-effort: nessun retry, nessuna eccezione propagata, mai bloccante per il
     * chiamante oltre il timeout dei singoli invii in parallelo.
     */
    suspend fun publishTo(
        event: NostrEvent,
        relayUrls: Collection<String>,
        /**
         * Salta i relay già nel pool, perché una publish() precedente li ha già
         * coperti tutti. Senza, i relay in comune fra noi e il destinatario — quasi
         * sempre la maggioranza — ricevevano lo stesso gift wrap due volte e
         * rispondevano "duplicate". Nessun danno (Nostr è idempotente per event.id),
         * ma è l'evento intero rispedito a chi ce l'ha già, a ogni messaggio.
         */
        skipAlreadyInPool: Boolean = false,
    ) {
        val msg = gson.toJson(listOf("EVENT", event))
        val covered = relayDestinatari(ambitoDelKind(event.kind), userRelays, extraRelays, DISCOVERY_RELAYS)
        val targets = relayUrls
            .filter { PublicRelayUrl.isSafePublicRelayUrl(it) }
            // Un discovery nel pool non ha ricevuto publish() dei gift wrap.
            .filterNot { skipAlreadyInPool && it in covered && connections.containsKey(it) }
            .toSet()
        if (targets.isEmpty()) return
        coroutineScope {
            targets.forEach { url ->
                val existing = connections[url]
                if (existing != null) {
                    // Relay già nella nostra pool (utente o discovery): riusa la
                    // connessione esistente, nessuna connessione doppia.
                    existing.send(msg)
                } else {
                    launch {
                        publishEphemeral(url, event.id, msg)
                    }
                }
            }
        }
    }

    /** Apre, scrive, chiude. Nessuna AUTH: le scritture sui DM-relay sono aperte. */
    private suspend fun publishEphemeral(url: String, eventId: String, msg: String) {
        try {
            val done = CompletableDeferred<Unit>()
            val request = Request.Builder().url(url).build()
            val ws = publicEphemeralClient.newWebSocket(request, object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    webSocket.send(msg)
                }
                override fun onMessage(webSocket: WebSocket, text: String) {
                    try {
                        val array = JsonParser.parseString(text).asJsonArray
                        if (array[0].asString == "OK" && array[1].asString == eventId) {
                            // E' il percorso con cui si scrive sull'inbox del
                            // destinatario: senza registrarlo qui, il pannello dei
                            // dettagli non mostrerebbe proprio la riga che conta.
                            val ok = array.size() > 2 && array[2].asBoolean
                            val reason = if (array.size() > 3) array[3].asString.ifBlank { null } else null
                            deliveryTrace.recordOutcome(eventId, url, ok, reason)
                            done.complete(Unit)
                        }
                        // Qualunque altra risposta (NOTICE, "auth-required", ecc.) viene
                        // ignorata: il publisher effimero non implementa NIP-42 AUTH.
                    } catch (e: Exception) { /* ignora messaggi malformati */ }
                }
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    Log.d(TAG, "[$url] publishTo effimero: connessione fallita: ${t.message}")
                    done.complete(Unit)
                }
                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    done.complete(Unit)
                }
            })
            try {
                withTimeout(EPHEMERAL_PUBLISH_TIMEOUT_MS) { done.await() }
            } catch (e: TimeoutCancellationException) {
                Log.d(TAG, "[$url] publishTo effimero: timeout OK, chiudo comunque")
            } finally {
                ws.close(NORMAL_CLOSURE, "Publish effimero completato")
            }
        } catch (e: Exception) {
            // Un relay altrui irraggiungibile o che si comporta in modo inatteso non
            // deve mai far fallire sendMessage(): consegna aggiuntiva, best-effort.
            Log.d(TAG, "[$url] publishTo effimero fallito: ${e.message}")
        }
    }

    fun subscribe(subscriptionId: String, filter: Map<String, Any>) {
        // FL-43: l'ambito lo decide il FILTRO (AmbitoSottoscrizioni), non il punto
        // di chiamata: una REQ di gift wrap (`kinds:[1059], #p:[me]`) o di lista
        // cifrata non deve raggiungere un relay di scoperta, una di `kind:0` sì.
        val sub = Sottoscrizione(filter)
        // FIX S55: registra la sub PRIMA dell'invio. Se nessun relay è ancora
        // connesso, send() la accoda in pendingMessages e parte su onOpen; se i
        // relay vengono aggiunti dopo (updateRelays), onOpen ri-emette dalla
        // activeSubscriptions. In entrambi i casi la REQ non si perde.
        val previous = activeSubscriptions.put(subscriptionId, sub)
        // Idempotenza: rispedire una REQ con subId già attivo e filtro IDENTICO non
        // aggiunge nulla, ma costa parecchio — il relay chiude la vecchia
        // subscription e riesegue la query da capo, rimandando tutto lo storico che
        // corrisponde. Con "since": 0 sui gift wrap significa l'intera storia
        // dell'account, per ogni relay, a ogni chiamata ripetuta.
        //
        // Succedeva davvero: subscribeToMessages() viene invocata sia dal
        // NostrWebSocketService sia da ConversationViewModel all'avvio, e con la
        // ri-emissione in onOpen ogni REQ partiva fino a tre volte. Il dedup lato
        // client (seenIds) scartava gli eventi, ma solo DOPO averli scaricati.
        //
        // Se il filtro cambia si rispedisce, com'è giusto: è una sub diversa.
        if (previous?.filter == filter) {
            if (BuildConfig.DEBUG) Log.d(TAG, "Subscribe $subscriptionId già attiva e identica: non rispedita")
            return
        }
        val msg = gson.toJson(listOf("REQ", subscriptionId, filter))
        val destinatari = relayDestinatari(sub.ambito, userRelays, extraRelays, DISCOVERY_RELAYS)
        val targets = connections.filterKeys { it in destinatari }
        val inboxAllowed = sottoscrizioneAmmessaPerInbox(filter)
        val effectiveTargets = if (inboxAllowed) targets else targets.filterKeys { it !in extraRelays }
        // subId contiene i primi 16 hex della pubkey: linkable identifier in logcat.
        // In release lo omettiamo; in debug è utile per correlare REQ/EOSE.
        if (BuildConfig.DEBUG) {
            Log.d(TAG, "Subscribe subId=$subscriptionId kinds=${filter["kinds"]} ambito=${sub.ambito} su ${effectiveTargets.size} relay")
        } else {
            Log.d(TAG, "Subscribe kinds=${filter["kinds"]} su ${effectiveTargets.size} relay")
        }
        effectiveTargets.values.forEach { it.send(msg) }
    }

    /**
     * Le sottoscrizioni che QUESTO relay può ricevere (FL-43).
     *
     * È il punto in cui l'ambito diventa concreto per una connessione: la usa
     * `subscribe()` per l'invio immediato e `NostrRelayConnection.onOpen` per la
     * ri-emissione dopo una riconnessione — che senza questo filtro rimanderebbe
     * a un relay di scoperta tutte le REQ personali, una per ogni riconnessione.
     */
    private fun sottoscrizioniPerRelay(url: String): Map<String, Map<String, Any>> =
        activeSubscriptions.entries
            .filter {
                url in relayDestinatari(it.value.ambito, userRelays, extraRelays, DISCOVERY_RELAYS) &&
                    (url !in extraRelays || sottoscrizioneAmmessaPerInbox(it.value.filter))
            }
            .associate { it.key to it.value.filter }

    fun unsubscribe(subscriptionId: String) {
        val removed = activeSubscriptions.remove(subscriptionId)
        val targets = if (removed != null) {
            relayDestinatari(removed.ambito, userRelays, extraRelays, DISCOVERY_RELAYS)
                .filter { url -> url !in extraRelays || sottoscrizioneAmmessaPerInbox(removed.filter) }
        } else {
            userRelays + extraRelays
        }
        val msg = gson.toJson(listOf("CLOSE", subscriptionId))
        targets.forEach { url -> connections[url]?.send(msg) }
    }

    private fun addRelay(url: String) {
        // Difesa in profondità: sovrascrivere connections[url] lascerebbe il vecchio
        // oggetto vivo ma irraggiungibile — nessuno potrebbe più disconnetterlo e
        // continuerebbe a riconnettersi da solo. Meglio non aprirne un secondo.
        if (connections.containsKey(url)) {
            logRelay(url, "addRelay ignorato: connessione già presente")
            return
        }
        _relayStatuses.update { it + (url to RelayStatus.CONNECTING) }
        val conn = NostrRelayConnection(
            url = url,
            okHttpClient = okHttpClient,
            scope = scope,
            gson = gson,
            onEvent = { event ->
                if (!incomingDispatcher.submit(event)) {
                    Log.w(TAG, "[$url] Coda eventi piena ($INCOMING_QUEUE_CAPACITY): evento scartato (kind=${event.kind} id=${event.id.take(8)})")
                }
            },
            // Pre-dedup: alimenta rawEvents per le fetch one-shot dei replaceable.
            // Overflow non loggato: è un flusso di servizio, chi lo consuma filtra
            // per kind/d-tag; perdere un frame qui non è un dato perso (il relay lo
            // ri-serve alla REQ successiva), a differenza dei gift-wrap su events.
            onRawEvent = { event -> _rawEvents.tryEmit(event) },
            onAuthChallenge = { challenge, relayUrl ->
                if (relayUrl !in userRelays && relayUrl !in extraRelays) {
                    null
                } else {
                    authHandler?.invoke(challenge, relayUrl)
                }
            },
            getActiveSubscriptions = { sottoscrizioniPerRelay(url) },
            onStatusChange = { relayUrl, status ->
                _relayStatuses.update { it + (relayUrl to status) }
            },
            // Il dedup e' atomico con l'accodamento dentro incomingDispatcher.submit().
            isDuplicate = { false },
            // L'inbox non è nella lista utente ma i suoi fallimenti interessano
            // eccome: vanno loggati a warn come quelli dei relay configurati, non
            // declassati a rumore di discovery.
            isUserRelay = { u -> userRelays.contains(u) || extraRelays.contains(u) },
            onLog = { msg -> logRelay(url, msg) },
            onPublishOutcome = { eventId, ok, reason ->
                deliveryTrace.recordOutcome(eventId, url, ok, reason)
            },
            onEventSeen = { eventId -> deliveryTrace.recordSeen(eventId, url) },
            onEose = { subId -> _subEvents.tryEmit(SubEvent.Eose(subId, url)) },
            isForeground = { inForeground },
            requiresAuthForReads = url in extraRelays,
        )
        connections[url] = conn; conn.connect()
    }

    /**
     * Subscribe EPHEMERAL per kind:0 su relay SPECIFICI. Best-effort, one-shot:
     * usato dal path NIP-65 (relayDiscovery ON) per recuperare il kind:0 di un
     * contatto da un relay che NON è nel pool permanente. Parità con la
     * `fetchProfile` del web quando è accesa la discovery.
     *
     * Apre una WS per ogni URL, manda REQ, raccoglie EVENTs fino a EOSE o timeout
     * (`NIP65_FETCH_TIMEOUT_MS`), chiude. Gli EVENTs vengono emessi sul
     * `_events` SharedFlow come qualsiasi altro evento, quindi ProfileRepository
     * li gestisce con la stessa logica di handleKind0.
     *
     * Niente retry: la copertura primaria resta DISCOVERY_RELAYS (kind:0 aggregator
     * come purplepag.es/damus); questo è solo per profili pubblicati SOLO su
     * relay "personali" del target.
     */
    suspend fun fetchProfileEphemeral(urls: Collection<String>, pubkey: String) {
        val target = pubkey.lowercase()
        val filter = mapOf(
            "kinds" to listOf(0),
            "authors" to listOf(target),
            "limit" to 5
        )
        val subId = "nip65-prof-${target.take(8)}-${System.currentTimeMillis()}"
        val msg = gson.toJson(listOf("REQ", subId, filter))
        val cleaned = urls.filter { PublicRelayUrl.isSafePublicRelayUrl(it) }.distinct()
        if (cleaned.isEmpty()) return
        coroutineScope {
            cleaned.forEach { url ->
                launch {
                    fetchEphemeralOne(url, subId, msg) { event ->
                        // Solo il kind:0 di chi abbiamo chiesto: il relay è scelto da
                        // terzi (NIP-65) e qualunque altro evento firmato finiva nel
                        // flusso principale come se venisse dai relay dell'utente (A-SEC-10).
                        if (event.kind != 0 || !event.pubkey.equals(target, ignoreCase = true)) return@fetchEphemeralOne
                        if (!incomingDispatcher.submitWithoutDedup(event)) Log.w(TAG, "[$url] ephemeral fetch overflow")
                    }
                }
            }
        }
    }

    /**
     * Lettura one-shot di [filter] da relay FUORI dalla lista dell'utente: socket
     * temporanei, solo eventi con firma verificata, niente dedup di sessione.
     * I relay che sono gia' fra quelli dell'utente si saltano: li copre la
     * subscription normale. Ritorna cio' che e' arrivato entro EOSE o timeout.
     */
    suspend fun fetchEphemeral(urls: Collection<String>, filter: Map<String, Any>, label: String): List<NostrEvent> {
        val targets = ephemeralTargets(urls, userRelays + extraRelays)
        if (targets.isEmpty()) return emptyList()
        val subId = "$label-${System.currentTimeMillis()}"
        val msg = gson.toJson(listOf("REQ", subId, filter))
        val found = java.util.concurrent.ConcurrentLinkedQueue<NostrEvent>()
        coroutineScope {
            targets.forEach { url ->
                launch {
                    fetchEphemeralOne(url, subId, msg) { found.add(it) }
                }
            }
        }
        return found.toList()
    }

    internal suspend fun fetchEphemeralOne(url: String, subId: String, reqMsg: String, onEvent: (NostrEvent) -> Unit) {
        try {
            val eoseOrTimeout = CompletableDeferred<Unit>()
            val request = Request.Builder().url(url).build()
            var ricevuti = 0
            val ws = publicEphemeralClient.newWebSocket(request, object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    webSocket.send(reqMsg)
                }
                override fun onMessage(webSocket: WebSocket, text: String) {
                    // Stessi limiti della connessione normale: frame enormi e
                    // un numero di eventi senza fine da un relay di terzi (A-SEC-10).
                    if (!frameAmmesso(text.length)) return
                    try {
                        val array = JsonParser.parseString(text).asJsonArray
                        when (array[0].asString) {
                            "EVENT" -> {
                                // Emesso come un evento normale: ProfileRepository lo
                                // processerà via handleKind0. Bypassa il SeenIdSet
                                // (no `_isDuplicateLiveLive` qui) — è uno stream fresco.
                                val event = gson.fromJson(array[2], NostrEvent::class.java)
                                // Questo socket è una scorciatoia: non passa da
                                // NostrRelayConnection.handleMessage, quindi la
                                // verifica va ripetuta qui o non avviene affatto.
                                // Ed è il percorso più esposto di tutti: interroga
                                // relay SCOPERTI da un kind:10002, cioè scelti da
                                // qualcun altro, non configurati dall'utente.
                                if (++ricevuti > MAX_EPHEMERAL_EVENTS) {
                                    eoseOrTimeout.complete(Unit)
                                    return
                                }
                                if (!NostrEventVerifier.verifyFully(event)) {
                                    Log.w(TAG, "[$url] ephemeral fetch: evento non verificato, scartato")
                                    return
                                }
                                onEvent(event)
                            }
                            "EOSE" -> {
                                if (array[1].asString == subId) eoseOrTimeout.complete(Unit)
                            }
                            "CLOSED" -> eoseOrTimeout.complete(Unit)
                            "NOTICE" -> {} // ignora
                            else -> {}
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "[$url] ephemeral fetch parse: ${e.message}")
                    }
                }
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    Log.d(TAG, "[$url] ephemeral fetch fallita: ${t.message}")
                    eoseOrTimeout.complete(Unit)
                }
                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    eoseOrTimeout.complete(Unit)
                }
            })
            try {
                withTimeout(NIP65_FETCH_TIMEOUT_MS) { eoseOrTimeout.await() }
            } catch (e: TimeoutCancellationException) {
                Log.d(TAG, "[$url] ephemeral fetch timeout")
            } finally {
                ws.close(NORMAL_CLOSURE, "Profile fetch completato")
            }
        } catch (e: Exception) {
            // Un relay malevolo/irraggiungibile non deve far fallire gli altri.
            Log.d(TAG, "[$url] ephemeral fetch errore: ${e.message}")
        }
    }
}
