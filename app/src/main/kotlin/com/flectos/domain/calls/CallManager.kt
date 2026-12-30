package com.flectos.domain.calls

import android.util.Log
import com.flectos.data.local.BlockedDao
import com.flectos.data.local.CallHistoryDao
import com.flectos.data.local.CallSettingsRepository
import com.flectos.data.local.CallsAllowFrom
import com.flectos.data.local.SavedContactDao
import com.flectos.data.local.entities.CallRecordEntity
import com.flectos.data.repository.CallSignalingRepository
import com.flectos.data.repository.IceServersRepository
import com.flectos.domain.crypto.KeyManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.webrtc.MediaStreamTrack
import org.webrtc.VideoTrack
import javax.inject.Inject
import javax.inject.Singleton
import com.flectos.R
import com.flectos.util.ErroreUi

/**
 * Stato della chiamata in corso e instradamento dei segnali NIP-AC.
 * Gemello di `src/store/callStore.ts` sul web.
 *
 * Divisione dei ruoli:
 *   CallSignalingRepository → decifra e valida i 21059, consegna CallSignal
 *   CallManager             → filtra, decide se aprire una sessione, la instrada
 *   CallSession             → macchina a stati e WebRTC
 *
 * Nessuno stato persistito: una chiamata non sopravvive alla morte del processo,
 * e salvare con chi si sta parlando sarebbe un metadato in chiaro per nulla.
 */
@Singleton
class CallManager @Inject constructor(
    private val signaling: CallSignalingRepository,
    private val iceServers: IceServersRepository,
    private val settingsRepository: CallSettingsRepository,
    private val webrtc: WebRtcFactory,
    private val keyManager: KeyManager,
    // Lazy: ogni provider di DAO chiama DatabaseHolder.get(), che LANCIA finché
    // il database non è stato aperto. Con l'iniezione diretta l'eccezione
    // partirebbe alla costruzione di questo singleton — cioè prima dello sblocco.
    private val blockedDao: dagger.Lazy<BlockedDao>,
    private val savedContactDao: dagger.Lazy<SavedContactDao>,
    private val callHistoryDao: dagger.Lazy<CallHistoryDao>,
    private val callHistorySync: com.flectos.data.repository.CallHistorySyncRepository,
    private val ringBudget: com.flectos.data.repository.RingBudgetRepository,
) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    // Un solo comando per volta: accept, hangup e l'arrivo di un segnale possono
    // incrociarsi su thread diversi, e la sessione non è progettata per essere
    // manipolata in parallelo.
    private val mutex = Mutex()

    data class UiState(
        val status: CallSession.State = CallSession.State.IDLE,
        val peerPubkey: String? = null,
        val direction: CallSession.Direction? = null,
        val callType: NipAC.CallType? = null,
        val micMuted: Boolean = false,
        /**
         * Chi manda video ADESSO. Sostituisce il vecchio `cameraOff`, che era un
         * booleano solo e non sapeva distinguere «non mando» da «non riceve
         * nessuno»: il layout e l'uscita audio dipendono da entrambi.
         * `callType` resta accanto, ma dice soltanto come la chiamata e'
         * cominciata — e' il tag del 25050, non lo stato corrente.
         */
        val localVideo: Boolean = false,
        val remoteVideo: Boolean = false,
        /** Vero quando è attiva la fotocamera frontale (anteprima specchiata). */
        val frontCamera: Boolean = true,
        /** Il tocco sul bottone fotocamera e' in volo: il bottone si disabilita. */
        val videoBusy: Boolean = false,
        /** Il media passa (o è forzato a passare) dal TURN. */
        val relayActive: Boolean = false,
        /** Il peer ha già ricevuto un candidate col nostro indirizzo. Separato
         *  da relayActive di proposito: vedi CallSession.RelayStatus. */
        val addressExposed: Boolean = false,
        val error: ErroreUi? = null,
        /**
         * "Nascondi sempre il mio indirizzo" è acceso ma il relay non risponde:
         * la chiamata (o la risposta) è stata FERMATA prima di aprire qualunque
         * connessione, e si aspetta la scelta dell'utente. Decisione D1 del
         * 2026-12-05, gemella di `relayBlocked` in `src/store/callStore.ts`.
         */
        val relayBlocked: RelayBlocked? = null,
        /** "Rispondi" è stato toccato e si sta preparando la risposta. */
        val answering: Boolean = false,
    )

    sealed interface RelayBlocked {
        data class Out(val peerPubkey: String, val callType: NipAC.CallType) : RelayBlocked
        data object In : RelayBlocked
    }

    /**
     * Con "sempre relay" acceso, la configurazione ICE da controllare E da usare
     * per la chiamata; null se non c'è niente da controllare. Solo la scelta
     * ESPLICITA blocca: "relay verso sconosciuti" resta una protezione
     * best-effort e non ferma mai una chiamata (decisione D1).
     *
     * Va chiamata FUORI dal mutex: può aspettare la rete fino a 8 secondi, e in
     * quel tempo rifiutare, riagganciare e ricevere segnali deve funzionare.
     */
    private suspend fun iceDaVerificare(allowDirect: Boolean): CallSession.IceConfig? {
        // La rete si interroga solo se l'opzione è accesa: senza, la risposta
        // non cambierebbe niente e costerebbe una richiesta firmata.
        if (allowDirect || !settingsRepository.current().forceRelay) return null
        // Se in cache c'e' solo uno stun-only (es. rete appena tornata o piano
        // appena attivato), forza una richiesta fresca prima di bloccare.
        val force = iceServers.cachedOrNull()?.hasRelay == false
        return iceServers.resolve(force = force).toSessionIce()
    }

    private fun relayMancante(ice: CallSession.IceConfig?): Boolean =
        ice != null && RelayGatePolicy.ferma(forceRelay = true, hasRelay = ice.hasRelay, allowDirect = false)

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    // Le tracce video sono oggetti nativi, non dati: tenerle dentro UiState
    // renderebbe inaffidabile il confronto di uguaglianza che guida la
    // ricomposizione. Stanno in flussi separati.
    private val _localVideo = MutableStateFlow<VideoTrack?>(null)
    val localVideo: StateFlow<VideoTrack?> = _localVideo.asStateFlow()

    private val _remoteTrack = MutableStateFlow<MediaStreamTrack?>(null)
    val remoteTrack: StateFlow<MediaStreamTrack?> = _remoteTrack.asStateFlow()

    /** Eventi una-tantum: squillo da avviare, chiamata conclusa. Li consuma il
     *  livello che possiede suoneria e notifiche. */
    private val _events = MutableSharedFlow<Event>(extraBufferCapacity = 16)
    val events: SharedFlow<Event> = _events

    sealed interface Event {
        data class Ringing(val peerPubkey: String, val video: Boolean) : Event
        data class Ended(val info: CallSession.EndInfo, val peerPubkey: String, val direction: CallSession.Direction) : Event
    }

    @Volatile private var session: CallSession? = null

    /** Sessione a cui si sta già rispondendo: un secondo tocco non fa niente. */
    @Volatile private var inRisposta: CallSession? = null

    /**
     * Call-id per cui SIAMO NOI ad aver annunciato "risposto qui".
     *
     * L'annuncio torna indietro dai relay anche a chi l'ha spedito, e in quel
     * momento la nostra sessione è ancora INCOMING (l'annuncio parte prima di
     * aprire il microfono, di proposito): senza questo, il device che risponde
     * chiuderebbe da solo la chiamata che sta accettando.
     */
    private var announcedByUs: String? = null
    @Volatile private var startedAtSec: Long = 0L

    private val seenInnerIds = LinkedHashMap<String, Long>()
    private val concludedCalls = LinkedHashMap<String, Long>()

    private fun isDuplicateInner(id: String, nowMs: Long = System.currentTimeMillis()): Boolean {
        if (id.isEmpty()) return false
        val it = seenInnerIds.entries.iterator()
        while (it.hasNext()) {
            if (it.next().value <= nowMs) it.remove()
        }
        val exp = seenInnerIds[id]
        if (exp != null && exp > nowMs) return true
        if (seenInnerIds.size >= SEEN_INNER_MAX) {
            val oldest = seenInnerIds.entries.iterator()
            if (oldest.hasNext()) { oldest.next(); oldest.remove() }
        }
        seenInnerIds[id] = nowMs + SEEN_INNER_TTL_MS
        return false
    }

    private fun markConcluded(callId: String, nowMs: Long = System.currentTimeMillis()) = synchronized(concludedCalls) {
        val it = concludedCalls.entries.iterator()
        while (it.hasNext()) {
            if (it.next().value <= nowMs) it.remove()
        }
        if (concludedCalls.size >= CONCLUDED_MAX) {
            val oldest = concludedCalls.entries.iterator()
            if (oldest.hasNext()) { oldest.next(); oldest.remove() }
        }
        concludedCalls[callId] = nowMs + CONCLUDED_TTL_MS
    }

    private fun isConcluded(callId: String, nowMs: Long = System.currentTimeMillis()): Boolean = synchronized(concludedCalls) {
        val exp = concludedCalls[callId] ?: return@synchronized false
        if (exp <= nowMs) {
            concludedCalls.remove(callId)
            return@synchronized false
        }
        true
    }

    init {
        signaling.signals
            // Un'eccezione qui dentro terminerebbe il collettore, e
            // SupervisorJob non riavvia il figlio: da quel momento NESSUNA
            // chiamata squillerebbe più, fino al riavvio del processo. Il web
            // ha la stessa garanzia scritta nel contratto di handleWrap ("non
            // lancia mai"); qui va imposta, perché un segnale malformato o un
            // DAO che protesta non deve poter spegnere il telefono per sempre.
            .onEach { runCatching { handleSignal(it) }.onFailure { e -> Log.w(TAG, "segnale scartato: ${e.message}") } }
            .launchIn(scope)
    }

    // ── Comandi ──────────────────────────────────────────────────────────────

    suspend fun startCall(
        peerPubkey: String,
        requestedType: NipAC.CallType,
        allowDirect: Boolean = false,
    ) {
        // Senza identità non c'è pubkey con cui firmare né con cui risolvere il
        // glare: meglio non partire che partire a metà.
        val self = keyManager.getPublicKeyHex() ?: return
        if (!settingsRepository.current().callsEnabled) return
        if (mutex.withLock { session != null }) return
        val ice = iceDaVerificare(allowDirect)
        mutex.withLock { avvia(self, peerPubkey, requestedType, ice) }
    }

    /** Dentro il mutex. Ricontrolla tutto: durante l'attesa può essere arrivata
     *  una chiamata, o l'utente può aver cambiato identità. */
    private suspend fun avvia(
        self: String,
        peerPubkey: String,
        requestedType: NipAC.CallType,
        ice: CallSession.IceConfig?,
    ) {
        if (session != null || keyManager.getPublicKeyHex() != self) return
        val settings = settingsRepository.current()
        if (!settings.callsEnabled) return
        // Il pulsante video non compare se le videochiamate sono spente, ma il
        // gate sta anche qui: è lo stato delle impostazioni a decidere se la
        // fotocamera può essere richiesta, non la UI.
        val callType =
            if (requestedType == NipAC.CallType.VIDEO && settings.videoCallsEnabled) NipAC.CallType.VIDEO
            else NipAC.CallType.VOICE
        if (relayMancante(ice)) {
            Log.i(TAG, "sempre relay acceso e relay assente: chiamata fermata")
            _state.value = UiState(relayBlocked = RelayBlocked.Out(peerPubkey, callType))
            return
        }
        // Scoperta dei relay del peer mentre l'altro squilla: la offer parte
        // comunque subito, ma answer, candidate e hangup troveranno la cache
        // calda e passeranno anche dalla sua inbox.
        signaling.warmPeerRelays(peerPubkey)
        startedAtSec = System.currentTimeMillis() / 1000L
        // Stato iniziale PRIMA di startOutgoing: durante openMedia la sessione
        // emette onRelayDecided e (se video) onVideoStateChange. Sovrascrivere
        // _state con un nuovo UiState() DOPO startOutgoing azzerava relayActive
        // e localVideo, mostrando "Connessione diretta" anche col TURN forzato.
        _state.value = UiState(
            peerPubkey = peerPubkey,
            direction = CallSession.Direction.OUT,
            callType = callType,
        )
        try {
            val s = CallSession.startOutgoing(
                deps(peerPubkey), events(peerPubkey, CallSession.Direction.OUT, callType), scope,
                peerPubkey, callType, ice,
            )
            session = s
            _state.update {
                it.copy(
                    status = s.currentState(),
                    peerPubkey = peerPubkey,
                    direction = CallSession.Direction.OUT,
                    callType = callType,
                    relayBlocked = null,
                )
            }
        } catch (e: Exception) {
            // Il caso di gran lunga più frequente è il permesso microfono o
            // fotocamera negato: va detto, non ingoiato.
            session = null
            _state.value = UiState(
                error = ErroreUi(R.string.call_error_start, e.message)
            )
        }
    }

    /**
     * Token monouso che autorizza "rispondi" arrivato da FUORI dall'app.
     *
     * `MainActivity` è esportata (è il launcher) e non ha `android:permission`,
     * quindi qualsiasi app installata poteva lanciarla con l'extra `accept_call`
     * e far rispondere alla chiamata: microfono aperto, e fotocamera se la
     * chiamata era video, senza che l'utente toccasse niente. L'unico controllo
     * era che l'extra fosse `true`.
     *
     * Il token nasce quando il telefono inizia a squillare, vive SOLO qui in
     * memoria, finisce dentro il PendingIntent della notifica — che un'altra app
     * non può leggere — e viene bruciato al primo uso. Un'app terza non ha modo
     * di indovinarlo, e nemmeno di riusarlo.
     */
    @Volatile
    var acceptToken: String? = null
        private set

    /** Conia un token nuovo per la chiamata che sta per squillare. */
    fun newAcceptToken(): String {
        val bytes = ByteArray(32).also { java.security.SecureRandom().nextBytes(it) }
        val token = bytes.joinToString("") { "%02x".format(it) }
        acceptToken = token
        return token
    }

    /**
     * Consuma il token: vero solo se combacia. Confronto a tempo costante — la
     * differenza pratica è nulla su 32 byte casuali, ma un confronto che esce
     * al primo byte diverso è un oracolo, e non ha senso lasciarne uno in giro.
     */
    fun consumeAcceptToken(candidato: String?): Boolean {
        val atteso = acceptToken ?: return false
        if (candidato == null || candidato.length != atteso.length) return false
        var diff = 0
        for (i in atteso.indices) diff = diff or (atteso[i].code xor candidato[i].code)
        if (diff != 0) return false
        acceptToken = null // monouso
        return true
    }

    suspend fun accept(allowDirect: Boolean = false) {
        val s = mutex.withLock {
            session?.takeIf { it !== inRisposta && it.currentState() == CallSession.State.INCOMING }?.also {
                inRisposta = it
                _state.update { st -> st.copy(answering = true) }
            }
        } ?: return
        try {
            val ice = iceDaVerificare(allowDirect)
            mutex.withLock { rispondi(s, ice) }
        } finally {
            // Solo se è ancora la nostra: nel frattempo può squillare un'altra
            // chiamata, e il suo stato non si tocca.
            if (inRisposta === s) {
                inRisposta = null
                _state.update { st -> st.copy(answering = false) }
            }
        }
    }

    /** Dentro il mutex. */
    private suspend fun rispondi(s: CallSession, ice: CallSession.IceConfig?) {
        // Rifiutata, chiusa o sostituita durante l'attesa.
        if (session !== s) return
        // Prima di qualunque segnale: rispondere apre la connessione, e da lì il
        // nostro indirizzo arriva a chi chiama. Lo squillo continua sotto il
        // dialogo, e Annulla ci riporta lì.
        if (relayMancante(ice)) {
            Log.i(TAG, "sempre relay acceso e relay assente: risposta fermata")
            _state.value = _state.value.copy(relayBlocked = RelayBlocked.In)
            return
        }
        if (_state.value.relayBlocked != null) _state.value = _state.value.copy(relayBlocked = null)
        // Rispondere azzera il budget di quel chiamante (F-20): una chiamata
        // accettata dice che quella persona e' la benvenuta, e il conto non deve
        // seguirla nella conversazione successiva.
        runCatching { ringBudget.azzeraSquilli(s.peerPubkey) }
        // Prima si zittiscono gli altri device, poi si apre il microfono: al
        // contrario, il tempo del permesso sarebbe tutto tempo in cui il telefono
        // dell'altro dispositivo continua a suonare.
        announce(s.callId)
        s.accept(ice)
    }

    suspend fun reject() = mutex.withLock {
        val s = session ?: return@withLock
        announce(s.callId)
        s.reject()
    }

    suspend fun hangup() = mutex.withLock {
        session?.hangup()
    }

    fun toggleMic() {
        val muted = !_state.value.micMuted
        session?.setMicMuted(muted)
        _state.value = _state.value.copy(micMuted = muted)
    }

    /**
     * Accende o spegne la nostra fotocamera a chiamata in corso, rinegoziando.
     *
     * Lo stato NON si scrive qui: lo emette la sessione via onVideoStateChange,
     * e solo quando la fotocamera si e' aperta davvero. Scriverlo in anticipo
     * mostrerebbe "video attivo" anche a fotocamera negata — la stessa specie di
     * bugia dell'indicatore di relay.
     */
    fun toggleCamera() {
        val corrente = _state.value
        val s = session ?: return
        if (corrente.videoBusy) return
        // Il gate delle impostazioni vale anche qui, non solo sulla comparsa del
        // bottone: e' lo stato delle impostazioni a decidere se la fotocamera
        // puo' essere richiesta, non la UI. Stessa regola gia' applicata a
        // startCall. Spegnere resta sempre possibile.
        val acceso = corrente.localVideo
        _state.value = corrente.copy(videoBusy = true)
        scope.launch {
            try {
                if (!acceso && !settingsRepository.current().videoCallsEnabled) return@launch
                s.setLocalVideo(!acceso)
                if (acceso) _state.value = _state.value.copy(frontCamera = true)
            } finally {
                _state.value = _state.value.copy(videoBusy = false)
            }
        }
    }

    /** Alterna fotocamera frontale e posteriore durante una videochiamata attiva. */
    fun switchCamera() {
        val corrente = _state.value
        val s = session ?: return
        if (!corrente.localVideo || corrente.videoBusy) return
        _state.value = corrente.copy(videoBusy = true)
        scope.launch {
            try {
                val isFront = s.switchCamera()
                if (isFront != null) {
                    _state.value = _state.value.copy(frontCamera = isFront)
                }
            } finally {
                _state.value = _state.value.copy(videoBusy = false)
            }
        }
    }

    fun dismissError() {
        _state.value = _state.value.copy(error = null)
    }

    /** "Chiama/Rispondi lo stesso": procede senza relay, l'indirizzo sarà visibile. */
    suspend fun proceedWithoutRelay() {
        val blocked = _state.value.relayBlocked ?: return
        _state.value = _state.value.copy(relayBlocked = null)
        when (blocked) {
            is RelayBlocked.Out -> startCall(blocked.peerPubkey, blocked.callType, allowDirect = true)
            RelayBlocked.In -> accept(allowDirect = true)
        }
    }

    /** "Annulla": in uscita non parte niente; in entrata si torna allo squillo. */
    fun dismissRelayBlocked() {
        _state.value = _state.value.copy(relayBlocked = null)
    }

    /**
     * Logout, cambio identità, spegnimento: chiude tutto senza lasciare tracce.
     *
     * Va chiamata PRIMA che le chiavi spariscano: il 25053 verso il peer si può
     * firmare solo finché l'identità c'è ancora, e senza quello l'altro resta a
     * squillare — o a parlare da solo — fino al timeout.
     *
     * `iceServers.clearCache()` non è un dettaglio: le credenziali TURN sono
     * legate all'entitlement di UNA identità, e lasciarle in cache le
     * regalerebbe alla successiva.
     */
    fun teardown() {
        val s = session
        session = null
        announcedByUs = null
        seenInnerIds.clear()
        synchronized(concludedCalls) { concludedCalls.clear() }
        if (s != null) {
            // Best-effort e fuori dal percorso critico: se il publish non parte
            // (relay giù, signer già revocato) la chiusura locale avviene
            // comunque, perché `hangup()` chiama `end()` in ogni caso.
            scope.launch { runCatching { s.hangup() } }
        }
        iceServers.clearCache()
        _state.value = UiState()
        _localVideo.value = null
        _remoteTrack.value = null
    }

    // ── Segnali in ingresso ──────────────────────────────────────────────────

    private suspend fun handleSignal(signal: NipAC.CallSignal) = mutex.withLock {
        // Fra "decifrato" e "agito" ci sono ancora parecchi filtri che scartano
        // in silenzio (chiamate spente, solo contatti, call-id sconosciuto):
        // questa riga separa "non è arrivato" da "è arrivato e l'ho buttato".
        Log.i(TAG, "segnale kind=${signal.kind} call=${signal.callId.take(8)} da ${signal.senderPubkey.take(8)}")
        if (isDuplicateInner(signal.eventId)) {
            Log.d(TAG, "segnale duplicato ignorato: ${signal.eventId.take(8)}")
            return@withLock
        }
        val self = keyManager.getPublicKeyHex() ?: return@withLock
        val settings = settingsRepository.current()

        // Chiamate spente: si ignora e basta. NON si manda un rifiuto — un 25054
        // confermerebbe al mittente che siamo online, che è proprio
        // l'informazione che spegnere le chiamate deve negare.
        if (!settings.callsEnabled) return@withLock

        // Segnale firmato da NOI: è l'avviso "ho risposto da un altro
        // dispositivo". Va prima dei filtri su chi può chiamarci, perché nella
        // nostra rubrica non ci siamo — "solo contatti" lo scarterebbe.
        if (signal.senderPubkey == self) {
            handleOwnDeviceSignal(signal)
            return@withLock
        }

        val current = session

        // Segnale della chiamata in corso: instradamento diretto, PRIMA dei
        // filtri qui sotto.
        //
        // L'ordine non è un dettaglio, era il guasto. "Solo contatti" e la lista
        // dei bloccati decidono se accettare una chiamata da uno SCONOSCIUTO:
        // rispondono alla domanda "questa persona può farmi squillare il
        // telefono?". Applicarli anche ai segnali di una chiamata che esiste già
        // rispondeva a una domanda diversa e sbagliata — e la risposta era no.
        //
        // Chiamavamo qualcuno fuori dalla nostra rubrica (che è il DEFAULT: le
        // chiamate nascono su "solo contatti"), l'altro rispondeva, e il suo
        // 25051 veniva scartato qui. Chi chiamava continuava a squillare
        // all'infinito, chi rispondeva restava su "connessione" per sempre.
        // Stessa fine per i suoi candidate e per il suo hangup.
        //
        // Non allarga niente: si passa solo se il call-id coincide con quello
        // della sessione viva E il mittente è esattamente il peer con cui la
        // stiamo già facendo. Il call-id lo conoscono solo noi due, e il peer è
        // già fissato. Uno sconosciuto non ha nessuna nuova strada per entrare.
        if (current != null && signal.callId == current.callId && signal.senderPubkey == current.peerPubkey) {
            current.handleSignal(signal)
            return@withLock
        }

        // Se il database non è ancora aperto la lettura lancia: in dubbio si
        // ignora il segnale. Non poter verificare un blocco non è una buona
        // ragione per far squillare il telefono.
        if (runCatching { blockedDao.get().isBlocked(signal.senderPubkey) }.getOrDefault(true)) return@withLock

        // Solo dalla rubrica: si ignora in silenzio, come per le chiamate spente.
        // Un rifiuto direbbe a uno sconosciuto che siamo online, che è esattamente
        // l'informazione che questo filtro esiste per negare.
        if (settings.allowFrom == CallsAllowFrom.CONTACTS && !inRubrica(signal.senderPubkey)) return@withLock

        if (signal.kind == NipAC.KIND_OFFER) {
            // F-20 — budget di squilli per chiamante.
            //
            // Senza, bastava richiamare con un callId nuovo per far ripartire
            // suoneria in loop, vibrazione e notifica a schermo intero, senza
            // limite. "Solo contatti" non protegge da questo: chi molesta di
            // solito e' gia' in rubrica.
            //
            // Si consuma SOLO sulle offer, non sui candidate o sugli hangup: e'
            // lo squillo a essere limitato, non il protocollo. E oltre il budget
            // si ignora in silenzio, come per le chiamate spente e per "solo
            // contatti" — un 25054 direbbe a chi chiama che siamo online.
            if (!ringBudget.consumaSquillo(signal.senderPubkey)) {
                Log.i(TAG, "squillo soppresso: budget esaurito per ${signal.senderPubkey.take(8)}")
                return@withLock
            }
            handleForeignOffer(signal, current, self, settings.videoCallsEnabled)
            return@withLock
        }

        // Candidate di una chiamata che non ha ancora una PeerConnection: è il
        // caso NORMALE mentre squilla, non un'anomalia. Si accumulano nel buffer
        // globale e verranno applicati all'accept.
        if (signal.kind == NipAC.KIND_CANDIDATE) CallSession.bufferCandidateGlobally(signal)
        if (signal.kind == NipAC.KIND_HANGUP || signal.kind == NipAC.KIND_REJECT) {
            markConcluded(signal.callId)
        }
        // Ogni altro kind fuori contesto (hangup di una chiamata già chiusa,
        // answer duplicato) non ha destinatario: si scarta.
    }

    /**
     * Segnale che arriva da un nostro altro dispositivo. Può fare UNA cosa sola:
     * far smettere di squillare una chiamata che sta squillando qui.
     *
     * Deliberatamente stretto. Un evento firmato dalla nostra chiave non può
     * essere fabbricato da estranei, ma può tornare indietro dai relay, essere
     * ritrasmesso da due relay diversi, o riferirsi a una chiamata già conclusa:
     * limitare l'effetto alla sola chiusura di uno squillo in corso rende innocuo
     * ognuno di quei casi.
     */
    private fun handleOwnDeviceSignal(signal: NipAC.CallSignal) {
        if (signal.callId == announcedByUs) return
        if (signal.kind != NipAC.KIND_HANGUP && signal.kind != NipAC.KIND_REJECT) return
        val s = session ?: return
        if (s.callId != signal.callId || s.currentState() != CallSession.State.INCOMING) return
        s.end(CallSession.EndReason.HANDLED_ELSEWHERE)
    }

    /** Offer che non appartiene alla sessione corrente: nuova chiamata, occupato, o glare. */
    private suspend fun handleForeignOffer(
        signal: NipAC.CallSignal,
        current: CallSession?,
        self: String,
        videoEnabled: Boolean,
    ) {
        if (isConcluded(signal.callId)) return
        if (current == null) {
            // Vale anche per chi riceve: la nostra answer e i nostri candidate
            // devono poter passare dall'inbox di chi ci ha chiamato.
            signaling.warmPeerRelays(signal.senderPubkey)
            startedAtSec = System.currentTimeMillis() / 1000L
            // Videochiamata in arrivo con il video spento in Impostazioni: si
            // risponde come chiamata vocale invece di rifiutare. Rifiutare
            // punirebbe chi chiama per una preferenza nostra; così la chiamata si
            // fa e la fotocamera non viene mai richiesta.
            val callType = InboundCallTypePolicy.effectiveIncomingType(signal.callType, videoEnabled)
            val s = CallSession.fromIncomingOffer(
                deps(signal.senderPubkey),
                events(signal.senderPubkey, CallSession.Direction.IN, callType),
                scope,
                signal,
                callType = callType,
            )
            session = s
            _state.value = UiState(
                status = s.currentState(),
                peerPubkey = signal.senderPubkey,
                direction = CallSession.Direction.IN,
                callType = callType,
            )
            _events.tryEmit(Event.Ringing(signal.senderPubkey, callType == NipAC.CallType.VIDEO))
            return
        }

        // Offer incrociate con lo STESSO peer mentre stavamo chiamando lui: è il
        // glare. Vince la pubkey più alta. Perdendo, la nostra chiamata si chiude
        // e si accetta la sua come entrante; vincendo, la sua si rifiuta e la
        // nostra prosegue — sarà lui a fare lo stesso ragionamento al contrario.
        val stessoPeer = signal.senderPubkey == current.peerPubkey
        val stavamoChiamando = current.currentState() == CallSession.State.OFFERING
        if (stessoPeer && stavamoChiamando && CallSession.losesGlare(self, signal.senderPubkey)) {
            current.end(CallSession.EndReason.GLARE_LOST)
            session = null
            handleForeignOffer(signal, null, self, videoEnabled)
            return
        }

        // Occupato con un'altra chiamata: rifiuto esplicito. Qui il 25054 è
        // corretto — l'utente ha già una chiamata in corso, quindi il fatto di
        // essere online non è un'informazione che stiamo proteggendo.
        rejectWithoutSession(signal.senderPubkey, signal.callId)
    }

    // ── Collegamenti alla sessione ───────────────────────────────────────────

    private fun IceServersRepository.IceConfig.toSessionIce(): CallSession.IceConfig =
        CallSession.IceConfig(
            iceServers = iceServers,
            hasRelay = hasRelay,
            ephemeralTurn = source == IceServersRepository.Source.FLECTOS,
            expiresAtMs = expiresAtMs,
        )

    private fun deps(peerPubkey: String) = CallSession.Deps(
        selfPubkey = keyManager.getPublicKeyHex().orEmpty(),
        webrtc = webrtc,
        publishSignal = { template, peer -> signaling.publishSignal(template, peer) },
        resolveIce = { force -> iceServers.resolve(force = force).toSessionIce() },
        forceRelay = {
            val s = settingsRepository.current()
            // Verso chi non è in rubrica il relay si attiva da solo: è l'unico
            // modo di proteggere chi non sa che chiamare qualcuno gli rivela
            // l'indirizzo di rete, e che non potrebbe rimediare dopo.
            s.forceRelay || (s.relayStrangers && !inRubrica(peerPubkey))
        },
        // Seconda barriera: la sessione rilegge l'impostazione quando sta per
        // aprire la fotocamera, invece di fidarsi del tipo che le e' stato
        // passato. Stessa fonte di handleForeignOffer, cosi' le due letture non
        // possono divergere.
        videoCallsEnabled = { settingsRepository.current().videoCallsEnabled },
    )

    private fun events(peerPubkey: String, direction: CallSession.Direction, callType: NipAC.CallType) =
        object : CallSession.Events {
            override fun onStateChange(state: CallSession.State) {
                _state.value = _state.value.copy(status = state)
            }

            override fun onLocalVideo(track: VideoTrack) {
                _localVideo.value = track
            }

            // La UI molla la traccia PRIMA che le risorse native spariscano: un
            // renderer agganciato a una traccia dismessa e' un uso dopo la
            // liberazione, che fuori dallo heap gestito e' un crash nativo.
            override fun onLocalVideoStopped() {
                _localVideo.value = null
            }

            override fun onVideoStateChange(status: CallSession.VideoStatus) {
                _state.value = _state.value.copy(
                    localVideo = status.local,
                    remoteVideo = status.remote,
                )
            }

            override fun onRemoteTrack(track: MediaStreamTrack) {
                // Solo tracce video: l'audio remoto esce direttamente da
                // AudioDeviceModule di libwebrtc. Salvare anche AudioTrack qui
                // sovrascriveva la VideoTrack quando l'audio arrivava dopo,
                // lasciando il video remoto nero in CallOverlay.
                if (track is VideoTrack) _remoteTrack.value = track
            }

            // La decisione vera arriva dalla sessione, che sa anche se un TURN
            // esiste davvero. Dedurla dalle impostazioni direbbe "indirizzo non
            // rivelato" a un utente senza relay disponibile: una promessa falsa.
            override fun onRelayDecided(status: CallSession.RelayStatus) {
                _state.value = _state.value.copy(
                    relayActive = status.relayed,
                    addressExposed = status.addressExposed,
                )
            }

            override fun onError(errore: ErroreUi) {
                _state.value = _state.value.copy(error = errore)
            }

            override fun onEnded(info: CallSession.EndInfo) {
                // Solo se è ANCORA la nostra: `end()` arriva anche da timer e
                // callback WebRTC, che il mutex non trattiene. Fra l'inizio di
                // `end()` su una sessione vecchia e questa riga può essere già
                // stata registrata una chiamata nuova, e azzerarla alla cieca la
                // scollegherebbe — segnali non più instradati e hangup che non
                // fa niente, con il microfono acceso.
                if (session?.callId != info.callId) return
                markConcluded(info.callId)
                session = null
                _localVideo.value = null
                _remoteTrack.value = null
                if (info.reason == CallSession.EndReason.HANDLED_ELSEWHERE) {
                    // Ha risposto un altro nostro dispositivo: qui non è successo
                    // niente da raccontare, e nessuna chiamata persa da segnare.
                    _state.value = UiState()
                    return
                }
                // L'errore SOPRAVVIVE alla fine della chiamata. Prima veniva
                // cancellato proprio qui, un istante dopo che `fail()` l'aveva
                // scritto — e la UI lo mostra solo a chiamata finita, quindi non
                // era visibile né durante né dopo: un guasto raccontato a
                // nessuno. Sul web sopravvive, ed è la ragione per cui là gli
                // errori si vedono.
                _state.value = UiState(error = _state.value.error)
                _events.tryEmit(Event.Ended(info, peerPubkey, direction))
                val started = startedAtSec.takeIf { it > 0L } ?: (System.currentTimeMillis() / 1000L)
                val record = CallRecordEntity(
                    callId = info.callId,
                    conversationId = peerPubkey,
                    peerPubkey = peerPubkey,
                    direction = if (direction == CallSession.Direction.OUT) CallRecordEntity.DIR_OUT else CallRecordEntity.DIR_IN,
                    outcome = CallRecordEntity.outcomeFor(direction, info.reason, info.answered),
                    media = if (info.videoEverActive || callType == NipAC.CallType.VIDEO) {
                        CallRecordEntity.MEDIA_VIDEO
                    } else {
                        CallRecordEntity.MEDIA_VOICE
                    },
                    startedAt = started,
                    durationSec = info.durationSec,
                    relayUsed = info.relayUsed,
                    addressExposed = info.addressExposed,
                )
                scope.launch {
                    runCatching { callHistorySync.recordLocalCall(record) }
                        .onFailure { runCatching { callHistoryDao.get().upsert(record) } }
                }
                if (CallHistorySyncPolicy.shouldSendMissedCallTrace(direction, info)) {
                    scope.launch {
                        runCatching {
                            callHistorySync.sendMissedCallTrace(peerPubkey, record.callId, record.media, record.startedAt)
                        }
                    }
                }
            }
        }

    // ── Utilità ──────────────────────────────────────────────────────────────

    private suspend fun inRubrica(pubkey: String): Boolean =
        runCatching { savedContactDao.get().isSaved(pubkey) }.getOrDefault(false)

    /** Manda un 25054 "secco" a chi ci chiama mentre siamo già occupati. */
    private fun rejectWithoutSession(peerPubkey: String, callId: String) {
        scope.launch {
            runCatching { signaling.publishSignal(NipAC.buildReject(callId, peerPubkey), peerPubkey) }
                // Il chiamante andrà comunque in timeout: non vale un errore in UI.
                .onFailure { Log.d(TAG, "reject non recapitato: ${it.message}") }
        }
    }

    private fun announce(callId: String) {
        val self = keyManager.getPublicKeyHex() ?: return
        announcedByUs = callId
        scope.launch {
            runCatching { signaling.announceHandledElsewhere(callId, self) }
                // Nessuno lo aspetta: senza, gli altri device chiudono al timeout.
                .onFailure { Log.d(TAG, "annuncio non recapitato: ${it.message}") }
        }
    }

    private companion object {
        const val TAG = "CallManager"
        const val SEEN_INNER_TTL_MS = 90_000L
        const val SEEN_INNER_MAX = 256
        const val CONCLUDED_TTL_MS = 90_000L
        const val CONCLUDED_MAX = 32
    }
}
