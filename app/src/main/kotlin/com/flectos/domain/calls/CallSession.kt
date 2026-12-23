package com.flectos.domain.calls

import com.flectos.data.repository.IceServersRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.withLock
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.CameraVideoCapturer
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStreamTrack
import org.webrtc.PeerConnection
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.VideoTrack
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import com.flectos.R
import com.flectos.util.ErroreUi

/**
 * Macchina a stati di una chiamata NIP-AC 1:1 e ponte verso WebRTC.
 * Gemello di `src/lib/calls/callSession.ts` sul web.
 *
 * Quattro invarianti che il resto del codice non deve poter violare:
 *
 * 1. NESSUNA PeerConnection e NESSUN accesso al microfono prima che l'utente
 *    accetti. Un ICE candidate contiene IP e porta, e NIP-AC non prevede
 *    offuscazione: raccogliendo candidate al primo squillo, chiunque conosca
 *    una pubkey potrebbe geolocalizzarne il proprietario chiamando e
 *    riagganciando subito. Chi chiama il proprio indirizzo lo espone per forza
 *    (deve pur mandare l'offer); chi riceve no.
 * 2. I candidate ricevuti si accumulano in DUE buffer distinti, come impone la
 *    spec: uno globale per gli eventi arrivati quando la PeerConnection non
 *    esiste ancora — che è il caso normale mentre si squilla — e uno per
 *    sessione, fino a `setRemoteDescription`.
 * 3. Le offer simultanee si risolvono col confronto di pubkey: vince la più
 *    ALTA, chi perde fa rollback. Su Android è possibile alla lettera perché
 *    `SessionDescription.Type.ROLLBACK` esiste nella libreria.
 * 4. Il relay lo mette CHI CHIAMA. Chi risponde parte senza TURN, a meno che
 *    non abbia chiesto di nascondere il proprio indirizzo; se poi ICE fallisce,
 *    lo aggiunge e rinegozia.
 */
class CallSession private constructor(
    val callId: String,
    val peerPubkey: String,
    val direction: Direction,
    var callType: NipAC.CallType,
    private val deps: Deps,
    private val events: Events,
    private val scope: CoroutineScope,
) {

    enum class Direction { IN, OUT }

    enum class State { IDLE, OFFERING, INCOMING, CONNECTING, CONNECTED, ENDED }

    enum class EndReason {
        HANGUP_LOCAL, HANGUP_REMOTE, REJECTED_LOCAL, REJECTED_REMOTE,
        TIMEOUT, FAILED, GLARE_LOST,

        /**
         * Un nostro altro dispositivo ha già risposto o rifiutato: qui non è
         * successo niente da raccontare. Non è una persa, e non va nello storico —
         * la chiamata la registra il device che l'ha presa.
         */
        HANDLED_ELSEWHERE,
    }

    /**
     * Cosa sa il peer del nostro indirizzo, e da dove passa il media.
     *
     * SONO DUE FATTI DIVERSI. Con IceTransportsType.ALL vengono generati
     * candidate host e srflx e noi li spediamo TUTTI: da quel momento il peer
     * conosce il nostro indirizzo, qualunque coppia trasporti poi il media. Se
     * dopo un fallimento si ripiega sul relay, il media ci passa — ma
     * l'indirizzo è uscito da un pezzo.
     *
     * "Instradata via relay" NON implica "indirizzo non rivelato": l'unico caso
     * in cui la seconda è vera è la policy RELAY fin dall'inizio, dove candidate
     * con IP non vengono proprio generati.
     */
    data class RelayStatus(
        /** Il media sta passando dal NOSTRO relay. */
        val relayed: Boolean = false,
        /** È già uscito almeno un candidate che porta il nostro indirizzo. */
        val addressExposed: Boolean = false,
    )

    data class EndInfo(
        /** Portato qui perché una sessione può concludersi PRIMA di essere
         *  registrata da chi la crea: chi salva lo storico non può contare di
         *  averne il riferimento. */
        val callId: String,
        val reason: EndReason,
        val durationSec: Long,
        val relayUsed: Boolean,
        val answered: Boolean,
        /**
         * C'è stato del video, da una parte o dall'altra, anche per un istante.
         *
         * Non è `callType`: quello dice come la chiamata è COMINCIATA, ed è il
         * valore del tag `call-type` sul 25050. Lo storico deve invece
         * descrivere cosa è successo.
         */
        val videoEverActive: Boolean = false,
        val addressExposed: Boolean = false,
    )

    /**
     * Chi sta mandando video, adesso.
     *
     * DUE fatti separati, per la stessa ragione di [RelayStatus]: il video è
     * unilaterale. La spec NIP-AC non ha modo di chiedere «passiamo al video»
     * — `call-type` sta solo sul 25050 — quindi chi accende accende SOLO la
     * propria fotocamera, e il peer riceve senza che nulla di suo si attivi.
     * Da entrambi dipendono il layout e l'uscita audio.
     */
    data class VideoStatus(
        val local: Boolean = false,
        val remote: Boolean = false,
    )

    interface Events {
        fun onStateChange(state: State) {}
        fun onLocalVideo(track: VideoTrack) {}
        /** La nostra fotocamera si è spenta: la traccia non è più valida. */
        fun onLocalVideoStopped() {}
        /** Chi manda video è cambiato, di qua o di là. */
        fun onVideoStateChange(status: VideoStatus) {}
        fun onRemoteTrack(track: MediaStreamTrack) {}
        /** Stato reale della privacy di rete. Vedi [RelayStatus]: due fatti
         *  distinti, e confonderli è già costato una promessa falsa in UI. */
        fun onRelayDecided(status: RelayStatus) {}
        fun onEnded(info: EndInfo) {}
        /**
         * Un guasto da MOSTRARE, come descrittore.
         *
         * Era `message: String`, e chi la riceve la mette in `UiState.error`
         * e poi in un dialogo: una frase composta qui dentro resta nella
         * lingua del momento del guasto, e questo modulo non ha un `Context`.
         * Vedi `ErroreUi` e `JoinResult.Error` per la stessa scelta.
         */
        fun onError(errore: ErroreUi) {}
    }

    class Deps(
        val selfPubkey: String,
        val webrtc: WebRtcFactory,
        /** Pubblica il wrap 21059 verso il peer. */
        val publishSignal: suspend (template: NipAC.Template, peerPubkey: String) -> Unit,
        /** Configurazione ICE corrente (STUN e, se disponibile, TURN). `force` salta la cache. */
        val resolveIce: suspend (force: Boolean) -> IceConfig,
        /**
         * L'utente ha chiesto di nascondere il proprio indirizzo a questo peer.
         *
         * Sospesa: la risposta dipende dalle impostazioni (DataStore) e dal fatto
         * che il peer sia in rubrica (Room), e nessuna delle due è leggibile in
         * modo sincrono. Viene interrogata una volta sola, in openMedia.
         */
        val forceRelay: suspend () -> Boolean,
        /**
         * L'utente consente le videochiamate ADESSO.
         *
         * Sospesa per la stessa ragione di [forceRelay]: la risposta sta nelle
         * impostazioni (DataStore) e non e' leggibile in modo sincrono. Serve
         * alla seconda barriera di openMedia, dove la fotocamera si apre
         * davvero: il tipo di sessione in origine lo sceglie il peer, e non
         * basta da solo a giustificare l'accensione della camera.
         */
        val videoCallsEnabled: suspend () -> Boolean,
        val nowMs: () -> Long = { System.currentTimeMillis() },
    )

    data class IceConfig(
        val iceServers: List<PeerConnection.IceServer>,
        val hasRelay: Boolean,
        /** True per credenziali TURN effimere Flectos (soggette a scadenza/rinnovo). */
        val ephemeralTurn: Boolean = false,
        /** Epoch ms oltre il quale rinnovare le credenziali (include il margine). */
        val expiresAtMs: Long = Long.MAX_VALUE,
    )

    // ── Stato ────────────────────────────────────────────────────────────────

    // I callback di WebRTC arrivano sul suo thread di segnalazione, non sul
    // nostro: questi tre campi si leggono da lì e si scrivono dalle coroutine.
    @Volatile private var state: State = State.IDLE
    @Volatile private var pc: PeerConnection? = null
    private var audioSource: AudioSource? = null
    private var audioTrack: AudioTrack? = null
    /**
     * Il sender della nostra traccia audio.
     *
     * Non serve a sostituire la traccia (qui la registrazione si riavvia, non si
     * cambia traccia), ma a sapere se il microfono è ancora nostro: `audioSender`
     * nullo significa che la sessione non ha più un uplink, e la sorveglianza deve
     * tacere invece di combattere con la chiusura della chiamata.
     */
    private var audioSender: org.webrtc.RtpSender? = null
    /** L'utente ha zittito il microfono: la registrazione che si ferma è voluta. */
    @Volatile private var microfonoMutato = false
    /** Stato della raffica di tentativi di ripresa. Vedi [MicRecoveryPolicy]. */
    @Volatile private var micStato = MicRecoveryPolicy.Stato()
    /** Toglie l'ascoltatore della caduta del microfono alla fine della sessione. */
    private var fermaAscoltoMicrofono: (() -> Unit)? = null
    private var video: WebRtcFactory.VideoBundle? = null

    /** SDP dell'offer entrante, in attesa dell'accept. */
    private var pendingOffer: String? = null

    /** Candidate arrivati dopo la PeerConnection ma prima di setRemoteDescription. */
    private val sessionCandidates = mutableListOf<IceCandidate>()
    /** Candidate locali prodotti prima che offer o answer siano partite. */
    private val outgoingQueue = mutableListOf<NipAC.IceCandidate>()
    /** Letto dal thread di segnalazione WebRTC, scritto dalla coroutine di invio. */
    @Volatile private var localDescriptionSent = false

    private val polite: Boolean = losesGlare(deps.selfPubkey, peerPubkey)
    private var makingOffer = false

    private var ringJob: Job? = null
    private var disconnectJob: Job? = null
    private var disconnectRecoveryJob: Job? = null
    private var turnRenewJob: Job? = null
    private var connectJob: Job? = null
    @Volatile private var lastRecoveryAtMs = 0L
    @Volatile private var lastIceState = PeerConnection.IceConnectionState.NEW
    // Scritto dal thread di segnalazione WebRTC (onIceConnectionChange), letto
    // da end() su un altro thread. Senza @Volatile una chiamata connessa poteva
    // risultare "mai risposta", e finire notificata come persa.
    @Volatile private var connectedAtMs = 0L
    private var relayForced = false
    private var relayInConfig = false
    /** È mai passata dal relay: serve allo storico, non all'indicatore. */
    @Volatile private var relayDetected = false
    /** Cosa sta dicendo l'indicatore adesso, per non riemettere invano. */
    @Volatile private var relayShown = RelayStatus()
    private var relayWatchJob: Job? = null
    @Volatile private var iceRestartTried = false

    /** La configurazione ICE risolta, prima che la scala STUN la riscriva. */
    @Volatile private var iceBase: IceConfig? = null
    /** Il gradino in uso. Vedi IceServersRepository.STUN_LADDER. */
    @Volatile private var stunRung = 0
    private var stunJob: Job? = null
    /** C'e' un gradino nuovo in configurazione che aspetta di poter ripartire. */
    @Volatile private var pendingStunRestart = false
    /**
     * Nel giro di gathering corrente e' uscito almeno un candidate di cui si
     * conosce il tipo, e almeno uno raggiungibile da fuori dalla LAN.
     *
     * Due bandiere e non un insieme: le scrive il thread di segnalazione di
     * WebRTC e le legge il watchdog, e @Volatile su un Boolean costa zero.
     */
    @Volatile private var sawTypedCandidate = false
    @Volatile private var sawReachableCandidate = false
    /**
     * La raccolta e' finita e non e' uscito nulla che il peer possa raggiungere
     * da fuori dalla nostra LAN.
     *
     * Non e' una curiosita' diagnostica, e' la fine della chiamata: il TURN del
     * peer non ci salva. Per accettare il nostro traffico deve installare una
     * permission sull'IP da cui arriva, e l'unico IP che conosce e' quello nei
     * nostri candidate — un indirizzo privato, che non combaciera' mai con l'IP
     * pubblico da cui i pacchetti escono davvero.
     */
    @Volatile private var noPublicPath = false

    /** Il sender della nostra traccia video. Tenuto per RIUSARLO allo
     *  spegnimento e alla riaccensione: un secondo addTrack creerebbe un
     *  transceiver in più, e con lui una m-line in più a ogni ciclo. */
    private var videoSender: org.webrtc.RtpSender? = null
    @Volatile private var videoShown = VideoStatus()
    /** Monotono: una volta acceso non torna indietro. Va nello storico. */
    @Volatile private var videoEverActive = false
    /** Un cambio di stato video è già in volo: senza, due tocchi rapidi sul
     *  bottone aprirebbero due fotocamere e due rinegoziazioni. */
    private val videoMutex = kotlinx.coroutines.sync.Mutex()

    private val endedFlag = java.util.concurrent.atomic.AtomicBoolean(false)
    private val ended: Boolean get() = endedFlag.get()

    fun currentState(): State = state
    fun isPolite(): Boolean = polite

    // ── Creazione ────────────────────────────────────────────────────────────

    companion object {
        /** La spec suggerisce 60s, su entrambi i lati. */
        const val RING_TIMEOUT_MS = 60_000L
        /** Quanto si aspetta su ICE DISCONNECTED prima di tentare un ICE restart. */
        const val ICE_DISCONNECT_RECOVERY_MS = 3_000L
        /** Quanto si aspetta in totale su ICE DISCONNECTED prima di dichiarare caduta la chiamata. */
        const val ICE_DISCONNECT_GRACE_MS = 18_000L
        /** Intervallo minimo fra due ICE restart automatici su chiamate lunghe (anti-loop). */
        const val ICE_RECOVERY_COOLDOWN_MS = 15_000L
        /** Attesa prima di ritentare un rinnovo proattivo TURN fallito in modo transitorio. */
        private const val TURN_RENEW_RETRY_MS = 30_000L

        internal fun canAttemptRecovery(lastRecoveryAtMs: Long, nowMs: Long): Boolean =
            lastRecoveryAtMs == 0L || nowMs - lastRecoveryAtMs >= ICE_RECOVERY_COOLDOWN_MS

        internal fun isTurnExpired(ice: IceConfig?, relayInConfig: Boolean, nowMs: Long): Boolean =
            relayInConfig && ice != null && ice.ephemeralTurn && nowMs >= ice.expiresAtMs

        // Da CONNECTING, quanto si aspetta prima di concludere che il percorso
        // diretto non arriverà e di passare al relay. NON ci si può affidare al
        // solo stato FAILED di ICE: per spec un transport resta in checking
        // finché il peer non ha segnalato la fine dei candidate, quindi un
        // segnale perso per strada lascerebbe la chiamata appesa a "connessione"
        // senza nessuna scadenza.
        // 8s: una coppia che si aggancia in diretta ci mette 1-3s, quindi a 8 il
        // percorso diretto è quasi certamente morto e aspettare oltre è solo
        // schermo nero.
        const val CONNECT_RECOVERY_MS = 8_000L
        /** Dopo il tentativo col relay, quanto ancora prima di arrendersi. */
        const val CONNECT_GIVEUP_MS = 25_000L

        /**
         * Esaurita la scala STUN senza un candidate con indirizzo pubblico —
         * niente srflx, niente relay — non c'è più niente da aspettare: il peer
         * non ha un solo posto dove risponderci, a meno che non sia sulla nostra
         * stessa LAN. Non si chiude all'istante proprio per quel caso: i
         * candidate del restart devono ancora fare il giro dei relay Nostr, e
         * una coppia host-host si aggancia subito dopo.
         */
        const val CONNECT_NO_PATH_GIVEUP_MS = 6_000L

        /**
         * Quanto si aspetta un indirizzo pubblico prima di passare al gradino
         * STUN successivo.
         *
         * Uno STUN che risponde lo fa in poche decine di millisecondi; tre
         * secondi sono già una rete pessima. Uno che NON risponde ci mette 39,5
         * secondi a dirlo (la ritrasmissione completa di RFC 5389), quindi non
         * si può aspettare la fine della raccolta per accorgersene: a quel punto
         * la chiamata è morta da un pezzo.
         */
        const val STUN_ESCALATION_MS = 3_000L

        // Ogni quanto si ricontrolla che l'indicatore di relay dica ancora il
        // vero. ICE può cambiare la coppia selezionata in qualsiasi momento.
        const val RELAY_WATCH_MS = 5_000L

        /**
         * Una chiamata che non aggancia lascia dietro di sé pochissimo: senza
         * queste tracce l'unico dato disponibile è "resta su connessione", che
         * da solo non distingue un segnale perso da un percorso di rete assente.
         */
        private const val LOG_TAG = "CallSession"

        /** Fine della raccolta ICE, nella forma prevista dalla spec. */
        private val END_OF_CANDIDATES = NipAC.IceCandidate(candidate = "", sdpMid = null, sdpMLineIndex = null)

        private const val GLOBAL_BUFFER_MAX_PER_CALL = 64
        private const val GLOBAL_BUFFER_TTL_MS = 90_000L

        /**
         * Quante chiamate distinte si accettano in attesa, in tutto.
         *
         * Il tetto per-chiamata da solo non bastava: era per chiave
         * `mittente:call-id`, e il call-id lo sceglie chi manda. Bastava
         * variarlo a ogni evento per creare chiavi nuove all'infinito, e la
         * memoria cresceva quanto il ritmo degli invii.
         */
        private const val GLOBAL_BUFFER_MAX_CALLS = 16

        /**
         * Tetto ai candidate della chiamata che sta squillando QUI. Mancava del
         * tutto, ed e' il percorso davvero caldo: dopo l'accept i candidate del
         * peer entrano in questa coda finche' non c'e' la remoteDescription.
         */
        private const val SESSION_BUFFER_MAX = 128

        private data class Buffered(val candidates: MutableList<IceCandidate>, var updatedAt: Long)

        // LinkedHashMap con accessOrder=false: conserva l'ordine di
        // inserimento, e le voci vengono reinserite a ogni aggiornamento —
        // cosi' lo sfratto colpisce la meno recente e non la prima nata.
        private val globalBuffer = LinkedHashMap<String, Buffered>()

        private fun key(sender: String, callId: String) = "$sender:$callId"

        /**
         * Accumula un candidate per una chiamata che non ha ancora una
         * PeerConnection. Tetto e scadenza non sono cosmetici: chiunque conosca
         * la nostra pubkey può spedirci 25052 senza che esista alcuna chiamata,
         * e un buffer illimitato sarebbe un modo gratuito di far crescere la
         * memoria del processo.
         */
        @Synchronized
        fun bufferCandidateGlobally(signal: NipAC.CallSignal, nowMs: Long = System.currentTimeMillis()) {
            val c = signal.candidate ?: return
            globalBuffer.entries.removeAll { nowMs - it.value.updatedAt > GLOBAL_BUFFER_TTL_MS }
            val k = key(signal.senderPubkey, signal.callId)
            val esistente = globalBuffer.remove(k)
            if (esistente == null && globalBuffer.size >= GLOBAL_BUFFER_MAX_CALLS) {
                // Al tetto: si sacrifica la piu' vecchia. Sedici squilli
                // contemporanei da mittenti diversi non esistono nell'uso reale.
                globalBuffer.keys.firstOrNull()?.let { globalBuffer.remove(it) }
            }
            val entry = esistente ?: Buffered(mutableListOf(), nowMs)
            if (entry.candidates.size < GLOBAL_BUFFER_MAX_PER_CALL) entry.candidates += c.toWebRtc()
            entry.updatedAt = nowMs
            // Reinserimento in coda: mantiene l'ordine di uso per lo sfratto.
            globalBuffer[k] = entry
        }

        @Synchronized
        fun takeGlobalCandidates(sender: String, callId: String): List<IceCandidate> =
            globalBuffer.remove(key(sender, callId))?.candidates.orEmpty()

        /** Solo per i test: azzera lo stato di processo. */
        @Synchronized
        fun resetGlobalBuffer() = globalBuffer.clear()

        /**
         * Vero se, a offer incrociate, tocca a NOI cedere. Spec: vince la pubkey
         * più alta, chi ha la più bassa fa rollback e accetta l'offer dell'altro.
         *
         * Pura e pubblica: la decisione serve anche al livello sopra, dove due
         * chiamate con call-id diversi verso lo stesso peer non hanno ancora una
         * PeerConnection su cui fare rollback.
         */
        fun losesGlare(selfPubkey: String, peerPubkey: String): Boolean = selfPubkey < peerPubkey

        /** Avvia una chiamata in uscita: crea la PeerConnection, pubblica il 25050, squilla. */
        suspend fun startOutgoing(
            deps: Deps,
            events: Events,
            scope: CoroutineScope,
            peerPubkey: String,
            callType: NipAC.CallType,
            /** Configurazione già controllata da CallManager. Vedi [openMedia]. */
            iceVerificata: IceConfig? = null,
        ): CallSession {
            val s = CallSession(NipAC.newCallId(), peerPubkey, Direction.OUT, callType, deps, events, scope)
            s.openMedia(iceVerificata)
            val pc = s.pc ?: error("PeerConnection not created")
            val offer = pc.createOfferAwait(MediaConstraints())
            pc.setLocalDescriptionAwait(offer)
            s.setState(State.OFFERING)
            s.send(NipAC.buildOffer(s.callId, peerPubkey, pc.localDescription?.description ?: offer.description, callType))
            // `send` NON rilancia: su un fallimento critico chiude la sessione e
            // basta. Senza questo controllo si restituirebbe una sessione GIÀ
            // MORTA, che CallManager metterebbe in `session` — e da lì il guard
            // "una chiamata alla volta" bloccherebbe ogni chiamata futura, con
            // la suoneria che nessuno ferma più e un 25053 fantasma dopo
            // sessanta secondi. Basta un relay irraggiungibile.
            if (s.currentState() == State.ENDED) {
                throw IllegalStateException("signal not delivered to any relay")
            }
            s.flushOutgoingCandidates()
            s.armRingTimeout()
            return s
        }

        /**
         * Registra un offer entrante e mette la sessione in stato INCOMING.
         *
         * Non tocca media né rete: finché l'utente non accetta, al chiamante non
         * trapela nulla — né che siamo online né dove siamo.
         *
         * [callType] e' il tipo GIA' filtrato dall'impostazione utente: chi
         * riceve decide con quale tipo rispondere, mentre il `call-type` del
         * 25050 lo sceglie il peer e non e' una fonte di cui fidarsi. Il default
         * `null` esiste solo per compatibilita' con i chiamanti vecchi, e in quel
         * caso si ricade sul tag del segnale: il percorso normale passa sempre il
         * parametro.
         */
        fun fromIncomingOffer(
            deps: Deps,
            events: Events,
            scope: CoroutineScope,
            signal: NipAC.CallSignal,
            callType: NipAC.CallType? = null,
        ): CallSession {
            require(signal.kind == NipAC.KIND_OFFER && signal.sdp != null) {
                "fromIncomingOffer requires a 25050 with SDP"
            }
            // Il parametro vince sul segnale. La ricaduta sul tag non e' il
            // percorso normale: e' quello che serve a non rompere un chiamante
            // che non lo passa ancora.
            val tipoEffettivo = callType ?: signal.callType ?: NipAC.CallType.VOICE
            val s = CallSession(
                signal.callId, signal.senderPubkey, Direction.IN,
                tipoEffettivo, deps, events, scope,
            )
            s.pendingOffer = signal.sdp
            s.setState(State.INCOMING)
            s.armRingTimeout()
            return s
        }
    }

    // ── Comandi ──────────────────────────────────────────────────────────────

    /** Accetta: da qui in poi il nostro indirizzo diventa visibile al peer. */
    suspend fun accept(iceVerificata: IceConfig? = null) {
        // `ended` va controllato oltre allo stato: il timeout di squillo e
        // l'hangup remoto chiudono la sessione da un altro thread, e il mutex di
        // CallManager non li tocca.
        if (ended || state != State.INCOMING) return
        val offer = pendingOffer ?: return
        clearRingTimeout()
        try {
            openMedia(iceVerificata)
            val pc = pc ?: error("PeerConnection not created")
            pc.setRemoteDescriptionAwait(SessionDescription(SessionDescription.Type.OFFER, offer))
            pendingOffer = null
            drainRemoteCandidates()
            val answer = pc.createAnswerAwait(MediaConstraints())
            pc.setLocalDescriptionAwait(answer)
            // DOPO setLocalDescription, non prima: per chi risponde e'
            // l'applicazione della propria answer a fissare currentDirection.
            // Letto dopo setRemoteDescription darebbe il valore del giro
            // precedente, e il layout resterebbe indietro.
            refreshRemoteVideo()
            setState(State.CONNECTING)
            send(NipAC.buildAnswer(callId, peerPubkey, pc.localDescription?.description ?: answer.description))
            flushOutgoingCandidates()
        } catch (e: Exception) {
            // Sessione già chiusa (l'altro ha riagganciato mentre il permesso
            // era sullo schermo, o è scaduto lo squillo): è successo quello che
            // doveva, non c'è nessun guasto da mostrare.
            if (ended) return
            fail(ErroreUi(R.string.call_error_accept, e.message))
        }
    }

    /**
     * Rifiuta esplicitamente. Il 25054 dice al chiamante che siamo online: è la
     * conseguenza voluta di un'azione dell'utente. Chi non vuole rivelarlo
     * lascia scadere lo squillo, o spegne le chiamate — e in quel caso l'offer
     * non arriva nemmeno a creare una sessione.
     */
    suspend fun reject() {
        if (state != State.INCOMING) return
        send(NipAC.buildReject(callId, peerPubkey))
        end(EndReason.REJECTED_LOCAL)
    }

    suspend fun hangup() {
        if (ended) return
        send(NipAC.buildHangup(callId, peerPubkey))
        end(EndReason.HANGUP_LOCAL)
    }

    fun setMicMuted(muted: Boolean) {
        // Lo stato si ricorda: serve alla sorveglianza del microfono, che non
        // deve riavviare la registrazione di chi si è zittito. Sarebbe il
        // pulsante del muto che smette di funzionare proprio quando serve.
        microfonoMutato = muted
        audioTrack?.setEnabled(!muted)
    }

    /**
     * Accende o spegne la NOSTRA fotocamera a chiamata in corso.
     *
     * Sostituisce il vecchio `setCameraEnabled`, che si limitava a
     * `track.setEnabled(false)`: la fotocamera restava aperta (spia compresa),
     * la m-line video restava viva e al peer arrivavano fotogrammi neri —
     * indistinguibili, da lui, da un video assente.
     *
     * INTEROPERABILITÀ: il cambio di tipo viaggia SOLO dentro l'SDP di un
     * 25055, a cui il peer risponde con un 25051 sullo stesso call-id. Nessun
     * kind nuovo, nessun tag nuovo, `call-type` resta sul 25050 a dire come la
     * chiamata è cominciata. Un client che di questa funzione non sa nulla vede
     * una rinegoziazione ordinaria.
     */
    suspend fun setLocalVideo(enabled: Boolean) {
        // Solo su una chiamata viva: prima dell'accept non esiste
        // PeerConnection (invariante 1) e non c'è niente da rinegoziare.
        if (ended || pc == null || state != State.CONNECTED) return
        videoMutex.withLock {
            if (enabled == videoShown.local) return
            if (enabled) addLocalVideo() else removeLocalVideo()
        }
    }

    /**
     * Alterna fotocamera frontale e posteriore durante una videochiamata attiva.
     * Ritorna `true` se ora è attiva la camera frontale, `false` se posteriore,
     * oppure `null` se il cambio non è disponibile o è fallito.
     */
    suspend fun switchCamera(): Boolean? {
        if (ended || pc == null || state != State.CONNECTED) return null
        return videoMutex.withLock {
            val capturer = video?.capturer as? CameraVideoCapturer ?: return@withLock null
            suspendCancellableCoroutine { cont ->
                capturer.switchCamera(object : CameraVideoCapturer.CameraSwitchHandler {
                    override fun onCameraSwitchDone(isFrontCamera: Boolean) {
                        video?.setFrontCamera(isFrontCamera)
                        if (cont.isActive) cont.resume(isFrontCamera)
                    }

                    override fun onCameraSwitchError(errorDescription: String?) {
                        if (cont.isActive) cont.resume(null)
                    }
                })
            }
        }
    }

    /**
     * Accende la fotocamera. Il 25055 NON parte da qui: aggiungere la traccia
     * (o riportare a SEND_RECV un transceiver che era RECV_ONLY) fa scattare
     * `onRenegotiationNeeded`, che chiama `renegotiate()`. Farlo anche a mano
     * manderebbe due offer.
     */
    private fun addLocalVideo() {
        val connection = pc ?: return
        val capturer = deps.webrtc.createVideoCapturer()
        if (capturer == null) {
            // Nessuna fotocamera utilizzabile (emulatore, device senza camera,
            // permesso negato dal sistema). A differenza dell'avvio NON si
            // abbatte la chiamata: peggio di una fotocamera che non si accende
            // c'è solo una voce che si interrompe per colpa della fotocamera.
            events.onError(ErroreUi(R.string.call_error_camera_unavailable))
            return
        }
        val bundle = runCatching { deps.webrtc.createVideoTrack(capturer) }.getOrElse { e ->
            runCatching { capturer.dispose() }
            events.onError(ErroreUi(R.string.call_error_camera_off, e.message))
            return
        }
        // La sessione può essere finita mentre la fotocamera si apriva: senza
        // questo controllo resterebbe accesa su una chiamata che non c'è più.
        if (ended || pc !== connection) {
            bundle.release()
            return
        }
        video = bundle

        val sender = videoSender
        if (sender != null) {
            // Riuso: c'era già un transceiver video, spento con setTrack(null).
            sender.setTrack(bundle.track, false)
            runCatching { transceiverVideo() }.getOrNull()?.let {
                // Se è già SEND_RECV (il peer manda video e noi ricevevamo
                // soltanto) la m-line è pronta così com'è.
                if (it.direction != RtpTransceiver.RtpTransceiverDirection.SEND_RECV) {
                    // Chiamata esplicita e non assegnazione alla property:
                    // setDirection ritorna Boolean in libwebrtc recente, e con
                    // un setter non-void Kotlin non genera la property.
                    it.setDirection(RtpTransceiver.RtpTransceiverDirection.SEND_RECV)
                }
            }
        } else {
            videoSender = connection.addTrack(bundle.track, listOf(WebRtcFactory.STREAM_ID))
        }

        events.onLocalVideo(bundle.track)
        emitVideoState(videoShown.copy(local = true))
    }

    /**
     * Spegne la fotocamera davvero: niente più invio, niente più cattura.
     *
     * `setTrack(null)` da solo non cambierebbe l'SDP, quindi non ci sarebbe
     * nessuna rinegoziazione e il peer resterebbe con l'ultimo fotogramma
     * congelato — il difetto di prima con un altro nome. È il passaggio a
     * RECV_ONLY a produrre `a=recvonly` (RFC 3264, che libwebrtc gestisce) e a
     * far scattare `onRenegotiationNeeded`.
     *
     * Non si usa `stop()` sul transceiver: porterebbe la m-line a porta 0 e
     * aprirebbe il capitolo del riciclo delle m-line, molto più fragile in
     * interop.
     */
    private fun removeLocalVideo() {
        runCatching { videoSender?.setTrack(null, false) }
        runCatching { transceiverVideo() }.getOrNull()?.let {
            if (it.direction != RtpTransceiver.RtpTransceiverDirection.RECV_ONLY &&
                it.direction != RtpTransceiver.RtpTransceiverDirection.INACTIVE
            ) {
                it.setDirection(RtpTransceiver.RtpTransceiverDirection.RECV_ONLY)
            }
        }
        // La UI molla la traccia PRIMA che le risorse native spariscano: un
        // renderer agganciato a una traccia dismessa è un uso dopo la
        // liberazione, e fuori dallo heap gestito non produce un'eccezione
        // Kotlin ma un crash nativo. È la stessa regola d'ordine di
        // releaseMedia().
        events.onLocalVideoStopped()
        // È QUESTO, e non setEnabled(false), che chiude la fotocamera e spegne
        // la spia: release() ferma il capturer e dismette helper e sorgente.
        video?.release()
        video = null
        emitVideoState(videoShown.copy(local = false))
    }

    /**
     * Il transceiver video, se esiste.
     *
     * NON cattura: `getTransceivers()` solleva su una PeerConnection chiusa, e
     * chi chiama deve poter distinguere "non c'e'" da "non ho potuto leggere".
     * Confondere i due casi farebbe dire all'indicatore che il peer non manda
     * video quando in realta' non lo sappiamo.
     */
    private fun transceiverVideo(): RtpTransceiver? =
        pc?.transceivers?.firstOrNull { it.mediaType == MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO }

    /**
     * Il peer ci sta mandando video?
     *
     * Si legge dal transceiver, NON dagli eventi della traccia remota.
     * `currentDirection` è dal NOSTRO punto di vista: il peer sta inviando se
     * noi riceviamo, cioè in SEND_RECV (mandiamo entrambi) o RECV_ONLY (manda
     * solo lui). Va richiamata dopo ogni applicazione di descrizione, l'unico
     * momento in cui quel valore cambia.
     */
    private fun refreshRemoteVideo() {
        // Sta dentro il try di onRemoteAnswer e onRemoteRenegotiate, dove
        // un'eccezione finisce in fail() e chiude la chiamata. Un INDICATORE non
        // può avere quel potere: se non si legge, si tiene l'ultimo valore noto,
        // come già fa l'indicatore di relay quando le statistiche non arrivano.
        // getOrNull() NON basta: confonderebbe "non sono riuscito a leggere" con
        // "non c'è nessun transceiver video", e il primo caso finirebbe per
        // affermare che il peer non manda video. Il Result si tiene intero.
        val letta = runCatching { transceiverVideo()?.currentDirection }
        if (letta.isFailure) return
        val direzione = letta.getOrNull()
        val attivo = direzione == RtpTransceiver.RtpTransceiverDirection.SEND_RECV ||
            direzione == RtpTransceiver.RtpTransceiverDirection.RECV_ONLY
        emitVideoState(videoShown.copy(remote = attivo))
    }

    private fun emitVideoState(next: VideoStatus) {
        if (next == videoShown) return
        videoShown = next
        if (next.local || next.remote) videoEverActive = true
        events.onVideoStateChange(next)
    }

    // ── Segnali entranti ─────────────────────────────────────────────────────

    /** Instrada un segnale già validato. Ignora in silenzio quelli di altre chiamate. */
    suspend fun handleSignal(signal: NipAC.CallSignal) {
        if (ended) return
        if (signal.callId != callId || signal.senderPubkey != peerPubkey) return

        when (signal.kind) {
            NipAC.KIND_ANSWER -> onRemoteAnswer(signal)
            NipAC.KIND_CANDIDATE -> onRemoteCandidate(signal)
            NipAC.KIND_RENEGOTIATE -> onRemoteRenegotiate(signal)
            NipAC.KIND_HANGUP -> end(EndReason.HANGUP_REMOTE)
            NipAC.KIND_REJECT -> end(EndReason.REJECTED_REMOTE)
            // Un secondo 25050 sullo stesso call-id non è previsto: la
            // rinegoziazione ha un kind suo.
            else -> Unit
        }
    }

    private suspend fun onRemoteAnswer(signal: NipAC.CallSignal) {
        val pc = pc ?: return
        val sdp = signal.sdp ?: return
        // Un answer che arriva quando non stiamo aspettando nulla (doppio invio,
        // o consegnato da due relay dopo il dedup) romperebbe lo stato.
        if (pc.signalingState() != PeerConnection.SignalingState.HAVE_LOCAL_OFFER) return
        try {
            pc.setRemoteDescriptionAwait(SessionDescription(SessionDescription.Type.ANSWER, sdp))
            // Anche l'answer puo' cambiare chi manda video: e' la risposta alla
            // NOSTRA rinegoziazione, ed e' li' che il peer dice se a sua volta invia.
            refreshRemoteVideo()
            drainRemoteCandidates()
            if (state == State.OFFERING) setState(State.CONNECTING)
            clearRingTimeout()
        } catch (e: Exception) {
            fail(ErroreUi(R.string.call_error_answer_rejected, e.message))
        }
    }

    private fun onRemoteCandidate(signal: NipAC.CallSignal) {
        val ricevuto = signal.candidate ?: return
        // DIVERGENZA DICHIARATA dal web. Il candidate vuoto e' la sentinella
        // "ho finito di raccogliere": il web la gira ad addIceCandidate, che nei
        // browser la interpreta. libwebrtc su Android non ha un equivalente —
        // addIceCandidate con sdp vuoto viene rifiutato dal nativo e basta.
        // Quindi la si riconosce e la si scarta, invece di fare una chiamata
        // che fallisce in silenzio. La conseguenza va saputa: qui l'agente ICE
        // non sa mai che il peer ha finito, e per accorgersi che non si
        // aggancia dipende interamente dal watchdog di CONNECT_RECOVERY_MS.
        if (ricevuto.candidate.isEmpty()) return
        val c = ricevuto.toWebRtc()
        val pc = pc
        // Prima di setRemoteDescription addIceCandidate fallisce: si accumula.
        if (pc == null || pc.remoteDescription == null) {
            // Con un tetto: il peer e' gia' filtrato per call-id e mittente, ma
            // resta una coda che cresce su input altrui. Una raccolta ICE reale
            // sta ampiamente sotto questo numero; oltre, i candidate in piu' non
            // aggiungono percorsi, aggiungono memoria.
            if (sessionCandidates.size < SESSION_BUFFER_MAX) sessionCandidates += c
            return
        }
        // Un candidate malformato o scaduto non è motivo per abbattere la
        // chiamata: ICE prosegue con gli altri.
        runCatching { pc.addIceCandidate(c) }
    }

    private suspend fun onRemoteRenegotiate(signal: NipAC.CallSignal) {
        val pc = pc ?: return
        val sdp = signal.sdp ?: return
        val collision = makingOffer || pc.signalingState() != PeerConnection.SignalingState.STABLE

        // Pubkey più alta: la nostra offer ha la precedenza, la loro si ignora.
        if (collision && !polite) return

        try {
            // Il rollback ESPLICITO e' valido solo in HAVE_LOCAL_OFFER.
            // `collision` pero' e' vera anche quando `makingOffer` e' gia'
            // alzato ma setLocalDescription non e' ancora arrivata: li' lo stato
            // e' ancora STABLE, e il rollback fallisce. Finiva nel catch,
            // chiamava fail(), e una chiamata sana veniva abbattuta da una
            // rinegoziazione che doveva solo cedere il passo.
            if (collision && pc.signalingState() == PeerConnection.SignalingState.HAVE_LOCAL_OFFER) {
                pc.setLocalDescriptionAwait(SessionDescription(SessionDescription.Type.ROLLBACK, ""))
            }
            pc.setRemoteDescriptionAwait(SessionDescription(SessionDescription.Type.OFFER, sdp))
            drainRemoteCandidates()
            val answer = pc.createAnswerAwait(MediaConstraints())
            pc.setLocalDescriptionAwait(answer)
            // DOPO setLocalDescription: per chi risponde a una rinegoziazione
            // (es. peer accende/spegne la camera a meta' chiamata), e' la propria
            // answer a fissare currentDirection sul transceiver video remoto.
            refreshRemoteVideo()
            // La spec è esplicita: alla rinegoziazione si risponde con un 25051,
            // stesso call-id. Non con un altro 25055.
            send(NipAC.buildAnswer(callId, peerPubkey, pc.localDescription?.description ?: answer.description))
        } catch (e: Exception) {
            fail(ErroreUi(R.string.call_error_renegotiation, e.message))
        }
    }

    // ── WebRTC ───────────────────────────────────────────────────────────────

    /**
     * [iceVerificata]: con "nascondi sempre il mio indirizzo" CallManager ha già
     * controllato che QUESTA configurazione abbia un relay. Risolverla di nuovo
     * poteva darne un'altra senza relay (cache scaduta nel frattempo), e la
     * chiamata partiva in diretta senza chiedere niente.
     */
    private suspend fun openMedia(iceVerificata: IceConfig? = null) {
        val risolta = iceVerificata ?: deps.resolveIce(false)
        // "Nascondi il mio indirizzo" si può applicare solo se un TURN esiste
        // davvero: con iceTransportsType RELAY e nessun server, ICE non genera
        // alcun candidate e la chiamata non parte. Meglio una chiamata diretta
        // di una che non squilla — e la UI lo dice.
        val forzato = deps.forceRelay() && risolta.hasRelay

        // Le videochiamate sono consentite ADESSO? Si legge qui, con le altre
        // due, perche' anche questa lettura sospende e va fatta una volta sola.
        // Serve alla seconda barriera qui sotto.
        val videoConsentito = deps.videoCallsEnabled()

        // Le letture sopra SOSPENDONO: la rete per le credenziali ICE, DataStore
        // e Room per le preferenze. In quella finestra il timeout di
        // squillo o un hangup remoto possono aver chiuso la sessione — e `end()`
        // gira su un altro thread, senza il mutex di CallManager. Tutto ciò che
        // creassimo adesso resterebbe orfano: microfono compreso, perché end()
        // ha già rilasciato quello che esisteva in quel momento.
        if (ended) throw IllegalStateException("call closed before media were ready")
        relayForced = forzato
        // Con IceTransportsType.RELAY non vengono generati candidate host o
        // srflx: non c'è nessun indirizzo da esporre, ed è l'unico caso in cui
        // si può affermarlo. Altrove l'esposizione si constata guardando cosa
        // esce davvero, non cosa speriamo.
        relayShown = RelayStatus(relayed = relayForced, addressExposed = false)
        events.onRelayDecided(relayShown)

        // Il relay lo mette chi chiama. Quando entrambi i peer ne offrono uno è
        // ICE a scegliere quale finisce nel percorso, e il consumo diventa
        // imprevedibile; con un solo relay in gioco è attribuibile a chi ha
        // iniziato. La connettività non ci rimette: un solo TURN nella coppia
        // basta anche col NAT simmetrico dall'altra parte, perché le permission
        // TURN sono per indirizzo IP e la porta è ignorata (RFC 5766).
        val serveRelay = direction == Direction.OUT || relayForced
        val servers = if (serveRelay) risolta.iceServers else risolta.iceServers.filterNot { it.isTurn() }
        relayInConfig = servers.any { it.isTurn() }
        // Si tiene la configurazione risolta perche' ogni gradino della scala la
        // riscrive: withStunRung lascia i TURN dove sono e sostituisce l'unico STUN.
        iceBase = IceConfig(iceServers = servers, hasRelay = relayInConfig)

        val config = PeerConnection.RTCConfiguration(
            IceServersRepository.withStunRung(servers, stunRung)
        ).apply {
            iceTransportsType =
                if (relayForced) PeerConnection.IceTransportsType.RELAY
                else PeerConnection.IceTransportsType.ALL
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
        }

        val connection = deps.webrtc.createPeerConnection(config, observer)
            ?: error("PeerConnection not created")
        pc = connection
        armStunEscalation()

        val (aSource, aTrack) = deps.webrtc.createAudioTrack()
        audioSource = aSource
        audioTrack = aTrack
        audioSender = connection.addTrack(aTrack, listOf(WebRtcFactory.STREAM_ID))
        // Il microfono può morire a chiamata in corso — a schermo spento, o se
        // un'altra app se lo prende — e libwebrtc lo sa prima di noi: da qui in
        // poi il sender spedisce silenzio e l'altra persona non sente più niente.
        // Ci si mette in ascolto subito, prima che la chiamata parta: una caduta
        // durante lo squillo è già una caduta.
        fermaAscoltoMicrofono = deps.webrtc.osservaCadutaMicrofono { motivo -> onMicrofonoCaduto(motivo) }

        // SECONDA BARRIERA. Il tipo di sessione da solo non basta: in origine e'
        // un dato che sceglie il peer, e un chiamante che tornasse a passare il
        // segnale grezzo riaccenderebbe la fotocamera di chi ha spento le
        // videochiamate. La regola si riapplica QUI, dove la fotocamera si apre
        // davvero, e si legge l'impostazione adesso: e' lo stato delle
        // impostazioni a decidere se la camera puo' essere richiesta, non la UI
        // ne' il peer. In uscita il tipo e' gia' filtrato a monte: ripassare di
        // qui non cambia niente, e' la stessa regola, non una seconda politica.
        callType = InboundCallTypePolicy.effectiveIncomingType(callType, videoConsentito)
        if (callType == NipAC.CallType.VIDEO) {
            val capturer = deps.webrtc.createVideoCapturer()
            if (capturer == null) {
                // Nessuna fotocamera utilizzabile: si degrada a chiamata vocale
                // invece di far fallire tutto.
                callType = NipAC.CallType.VOICE
            } else {
                val bundle = deps.webrtc.createVideoTrack(capturer)
                video = bundle
                // Il sender si tiene da subito: allo spegnimento va riusato,
                // non ricreato. Vale anche per una chiamata nata video, che
                // puo' tornare vocale e poi di nuovo video nella stessa sessione.
                videoSender = connection.addTrack(bundle.track, listOf(WebRtcFactory.STREAM_ID))
                events.onLocalVideo(bundle.track)
                emitVideoState(videoShown.copy(local = true))
            }
        }

        // Ricontrollo dopo la creazione: `end()` può essere arrivata da un altro
        // thread mentre allocavamo le risorse native. Se è successo, quello che
        // abbiamo appena creato non lo rilascerebbe più nessuno.
        if (ended) {
            releaseMedia()
            throw IllegalStateException("call closed before media were ready")
        }
    }

    /**
     * Rilascia microfono, fotocamera e PeerConnection. Idempotente.
     *
     * Estratta perché la chiusura avviene da DUE strade — `end()` e il
     * ricontrollo in `openMedia` — e due copie divergerebbero: basta
     * dimenticarne una per lasciare il microfono acceso a chiamata finita.
     */
    private fun releaseMedia() {
        // ORDINE: prima la PeerConnection, poi le tracce e le sorgenti che le
        // alimentano. E' l'ordine di AppRTCMobile, e non e' stile: dismettere
        // una traccia che una PeerConnection viva sta ancora leggendo e' un uso
        // dopo la liberazione, e fuori dallo heap gestito non produce
        // un'eccezione Kotlin ma un crash nativo.
        //
        // L'ascolto del microfono si toglie PRIMA di tutto: la chiusura della
        // PeerConnection fa fermare la registrazione, e quella callback non deve
        // trovare una sessione ancora convinta di dover riavviare qualcosa.
        fermaAscoltoMicrofono?.invoke()
        fermaAscoltoMicrofono = null

        runCatching { pc?.close() }
        runCatching { pc?.dispose() }
        pc = null

        video?.release()
        video = null
        videoSender = null
        audioSender = null
        runCatching { audioTrack?.dispose() }
        runCatching { audioSource?.dispose() }
        audioTrack = null
        audioSource = null
        microfonoMutato = false
        micStato = MicRecoveryPolicy.Stato()
    }

    /**
     * La registrazione è caduta: si prova a riavviarla, secondo [MicRecoveryPolicy].
     *
     * Arriva sul thread di libwebrtc, quindi qui non si tocca altro che lo stato
     * della raffica (volatile) e la chiamata al modulo audio, che è thread-safe.
     * Si logga il motivo: senza, un "non ti sentivo più" a metà chiamata non
     * lascerebbe alcuna traccia da confrontare con un log di sistema.
     */
    private fun onMicrofonoCaduto(motivo: String) {
        val decisione = MicRecoveryPolicy.decidi(
            chiamataAttiva = !ended && audioSender != null,
            mutato = microfonoMutato,
            ora = deps.nowMs(),
            stato = micStato,
        )
        micStato = decisione.nuovoStato
        if (!decisione.riparti) return
        android.util.Log.w(LOG_TAG, "microfono caduto ($motivo): riavvio la registrazione")
        deps.webrtc.riavviaRegistrazione()
    }

    private val observer = object : PeerConnection.Observer {
        override fun onIceCandidate(candidate: IceCandidate) {
            val tipo = tipoCandidate(candidate.sdp)
            if (tipo != null) {
                sawTypedCandidate = true
                if (tipo != "host") {
                    // Un indirizzo raggiungibile e' uscito: lo STUN in uso ha
                    // fatto il suo lavoro, non c'e' nessun gradino da salire.
                    sawReachableCandidate = true
                    clearStunEscalation()
                }
            }
            // Spedirlo significa consegnare l'indirizzo al peer, e non si può
            // richiamare indietro: da qui in poi nessun indicatore può dire
            // "non rivelato".
            if (portaIndirizzo(candidate.sdp)) {
                emitRelayStatus(relayShown.copy(addressExposed = true))
            }
            val nipac = NipAC.IceCandidate(
                candidate = candidate.sdp,
                sdpMid = candidate.sdpMid,
                sdpMLineIndex = candidate.sdpMLineIndex,
            )
            if (!localDescriptionSent) {
                synchronized(outgoingQueue) { outgoingQueue += nipac }
                return
            }
            scope.launch { send(NipAC.buildCandidate(callId, peerPubkey, nipac)) }
        }

        override fun onTrack(transceiver: RtpTransceiver) {
            transceiver.receiver?.track()?.let { events.onRemoteTrack(it) }
        }

        override fun onIceConnectionChange(newState: PeerConnection.IceConnectionState) {
            onIceState(newState)
        }

        override fun onRenegotiationNeeded() {
            // Scatta anche subito dopo `addTrack`, PRIMA che la offer iniziale
            // sia partita: assecondarlo lì manderebbe un 25055 al posto — o
            // peggio in mezzo — del 25050. La rinegoziazione serve ai cambi a
            // chiamata già stabilita (fotocamera accesa, rete cambiata).
            if (state != State.CONNECTED) return
            scope.launch { renegotiate() }
        }

        // Non usati, ma l'interfaccia li richiede.
        override fun onSignalingChange(state: PeerConnection.SignalingState) {
            if (state == PeerConnection.SignalingState.STABLE) flushPendingStunRestart()
        }
        override fun onIceConnectionReceivingChange(receiving: Boolean) {}
        override fun onIceGatheringChange(state: PeerConnection.IceGatheringState) {
            // "Ho finito di raccogliere" va SPEDITO. Per spec l'ICE agent del peer
            // non dichiara FAILED finché non lo riceve: resta in checking. Tutto il
            // recupero col relay è appeso a quello stato, quindi senza questo
            // segnale una chiamata senza percorso diretto resta "connessione…" per
            // sempre. Su Android non arriva come candidate nullo (onIceCandidate
            // non è mai chiamato con null) ma solo di qui.
            if (state != PeerConnection.IceGatheringState.COMPLETE) return
            // La diagnosi e l'eventuale cambio di gradino toccano la
            // PeerConnection: vanno fatti FUORI dal thread di segnalazione di
            // WebRTC, come tutto il resto in questo observer.
            if (!localDescriptionSent) {
                synchronized(outgoingQueue) { outgoingQueue += END_OF_CANDIDATES }
                scope.launch { onGatheringComplete() }
                return
            }
            scope.launch {
                send(NipAC.buildCandidate(callId, peerPubkey, END_OF_CANDIDATES))
                onGatheringComplete()
            }
        }
        override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>) {}
        override fun onAddStream(stream: org.webrtc.MediaStream) {}
        override fun onRemoveStream(stream: org.webrtc.MediaStream) {}
        override fun onDataChannel(channel: org.webrtc.DataChannel) {}
    }

    private fun onIceState(st: PeerConnection.IceConnectionState) {
        lastIceState = st
        when (st) {
            PeerConnection.IceConnectionState.CONNECTED,
            PeerConnection.IceConnectionState.COMPLETED -> {
                clearDisconnectTimer()
                // La connessione è viva: riapre il recupero per futuri cambi rete
                // (Wi-Fi ↔ 4G/5G) durante chiamate lunghe; il cooldown evita loop.
                iceRestartTried = false
                if (state != State.CONNECTED) {
                    connectedAtMs = deps.nowMs()
                    setState(State.CONNECTED)
                }
                // Fuori dal ramo "prima volta": dopo un restart ICE si torna qui
                // con la sessione già connessa, ed è esattamente il momento in cui
                // il percorso può essere passato da diretto a relay o viceversa.
                scope.launch { refreshRelayIndicator() }
                startRelayWatch()
                armTurnRenewal()
            }
            PeerConnection.IceConnectionState.DISCONNECTED -> {
                // Breve finestra per rientro spontaneo, poi tentativo attivo di
                // ICE restart (con credenziali TURN fresche se scadute) invece di
                // lasciar morire la chiamata senza provarci.
                if (disconnectRecoveryJob == null && !iceRestartTried && canAttemptRecovery(lastRecoveryAtMs, deps.nowMs())) {
                    disconnectRecoveryJob = scope.launch {
                        delay(ICE_DISCONNECT_RECOVERY_MS)
                        disconnectRecoveryJob = null
                        if (!ended && lastIceState == PeerConnection.IceConnectionState.DISCONNECTED && !iceRestartTried) {
                            attemptRecovery()
                        }
                    }
                }
                if (disconnectJob == null) {
                    disconnectJob = scope.launch {
                        delay(ICE_DISCONNECT_GRACE_MS)
                        fail(ErroreUi(R.string.call_error_lost))
                    }
                }
            }
            PeerConnection.IceConnectionState.FAILED -> {
                clearDisconnectTimer()
                if (!iceRestartTried && canAttemptRecovery(lastRecoveryAtMs, deps.nowMs())) {
                    attemptRecovery()
                } else {
                    fail(connectFailureMessage())
                }
            }
            else -> Unit
        }
    }

    /**
     * Tentativo di recupero quando ICE fallisce, resta disconnesso o scade il watchdog.
     *
     * Se siamo partiti senza TURN — o se le credenziali TURN effimere sono ormai
     * scadute — ricarica una configurazione ICE fresca prima di rinegoziare.
     */
    private fun attemptRecovery() {
        if (iceRestartTried) return
        iceRestartTried = true
        lastRecoveryAtMs = deps.nowMs()
        // Il restart raccoglie da capo: la diagnosi va rifatta sui candidate
        // nuovi, che col TURN appena messo in configurazione possono essere
        // tutt'altri.
        resetGatheringDiagnostics()
        armStunEscalation()
        // Il restart richiede tempo suo: si riapre la finestra prima di arrendersi.
        if (state == State.CONNECTING) armConnectTimeout(CONNECT_GIVEUP_MS)
        val turnExpired = isTurnExpired(iceBase, relayInConfig, deps.nowMs())
        scope.launch {
            if (relayInConfig && !turnExpired) renegotiate(iceRestart = true)
            else addRelayAndRestart(forceRefresh = turnExpired)
        }
    }

    // ── Indicatore di relay ──────────────────────────────────────────────────

    /**
     * Il nostro indirizzo sta passando dal relay, ADESSO? `null` se non si può
     * saperlo.
     *
     * Si guarda il candidate LOCALE della coppia SELEZIONATA. Due precisazioni
     * che sembrano dettagli e non lo sono:
     *
     * - il candidate remoto non c'entra. Un relay dall'altra parte nasconde
     *   l'indirizzo del peer a noi, non il nostro a lui: con TURN è chi alloca a
     *   dover creare una permission verso l'indirizzo dell'altro, quindi il
     *   nostro esce comunque. L'unica cosa che ci nasconde è un relay NOSTRO.
     * - la coppia dev'essere quella selezionata, non una qualsiasi riuscita. ICE
     *   può averne diverse in stato "succeeded" e usarne una sola: dire "relay"
     *   perché ne esiste una inutilizzata sarebbe una protezione inventata.
     */
    private suspend fun currentRelayState(): Boolean? {
        // Con IceTransportsType.RELAY non esistono candidate locali che non siano
        // relay: non c'è niente da verificare.
        if (relayForced) return true
        val pc = this.pc ?: return null
        val report = try {
            suspendCancellableCoroutine<org.webrtc.RTCStatsReport?> { cont ->
                pc.getStats { r -> if (cont.isActive) cont.resume(r) }
            }
        } catch (e: Exception) {
            null
        } ?: return null

        val stats = report.statsMap
        val selectedId = stats.values
            .firstOrNull { it.type == "transport" }
            ?.members?.get("selectedCandidatePairId") as? String
        val pair = selectedId?.let { stats[it] }
            ?: stats.values.firstOrNull {
                it.type == "candidate-pair" &&
                    (it.members["selected"] == true ||
                        (it.members["nominated"] == true && it.members["state"] == "succeeded"))
            }
        val localId = pair?.members?.get("localCandidateId") as? String ?: return null
        val tipo = stats[localId]?.members?.get("candidateType") as? String ?: return null
        return tipo == "relay"
    }

    /**
     * Riallinea l'indicatore alla realtà, in entrambe le direzioni.
     *
     * Non basta guardare una volta all'aggancio: ICE può cambiare la coppia
     * selezionata in corsa (cambio rete, restart, una coppia migliore che vince),
     * e un indicatore fermo al primo valore finirebbe per dire "indirizzo non
     * rivelato" mentre l'indirizzo è appena uscito. È l'unica riga della UI che
     * fa una promessa di privacy verificabile: o è vera in ogni istante, o è
     * peggio che non averla.
     */
    private suspend fun refreshRelayIndicator() {
        val adesso = currentRelayState() ?: return
        // La sessione può essere finita mentre le statistiche erano in volo:
        // scrivere adesso vorrebbe dire aggiornare l'indicatore di una chiamata
        // che non c'è più.
        if (ended) return
        // Per lo storico la domanda è diversa — «è mai passata dal relay» —
        // quindi lì il vero resta appiccicato.
        if (adesso) relayDetected = true
        emitRelayStatus(relayShown.copy(relayed = adesso))
    }

    /**
     * Un candidate che non sia di tipo relay porta con sé un indirizzo
     * raggiungibile. Il tipo NON è un campo di org.webrtc.IceCandidate: sta
     * dentro la stringa SDP, nella forma "... typ srflx ...".
     *
     * Formato inatteso significa "non lo so", e qui il non-sapere si risolve
     * assumendo l'esposizione: sbagliare in eccesso costa un avviso di troppo,
     * sbagliare in difetto costa una promessa di privacy falsa.
     */
    /**
     * Il tipo di un candidate (host/srflx/prflx/relay), o null se non si riesce
     * a stabilirlo.
     *
     * La differenza fra "non e' di quel tipo" e "non lo so" conta: su un tipo
     * ignoto non si diagnostica niente e non si sale di gradino, altrimenti si
     * chiuderebbero chiamate sane per una riga SDP non prevista.
     */
    private fun tipoCandidate(sdp: String): String? {
        val i = sdp.indexOf(" typ ")
        if (i < 0) return null
        return sdp.substring(i + 5).substringBefore(' ').ifEmpty { null }
    }

    private fun resetGatheringDiagnostics() {
        sawTypedCandidate = false
        sawReachableCandidate = false
        noPublicPath = false
    }

    /**
     * Arma l'attesa di un indirizzo pubblico per il gathering appena iniziato.
     *
     * Non serve con IceTransportsType.RELAY: li' di STUN non se ne usa, i
     * candidate sono solo relay e arrivano dal TURN.
     */
    private fun armStunEscalation() {
        clearStunEscalation()
        if (relayForced || ended) return
        if (stunRung >= IceServersRepository.STUN_LADDER.size - 1) return
        stunJob = scope.launch {
            delay(STUN_ESCALATION_MS)
            escalateStun()
        }
    }

    private fun clearStunEscalation() {
        stunJob?.cancel()
        stunJob = null
    }

    /**
     * Il gradino corrente non ha prodotto un indirizzo pubblico: si passa al
     * successivo, DA SOLO.
     *
     * "Da solo" e' il punto: withStunRung lascia in configurazione un unico
     * STUN, perche' e' la convivenza a fare danno — un server che risponde male
     * si porta dietro le risposte degli altri, che passano tutte dallo stesso
     * socket (vedi FILTERED_NET_STUN). Il socket nuovo arriva dal restart.
     */
    private fun escalateStun() {
        stunJob = null
        val connection = pc ?: return
        val base = iceBase ?: return
        if (ended || state == State.CONNECTED) return
        if (stunRung >= IceServersRepository.STUN_LADDER.size - 1) return

        stunRung += 1
        connection.setConfiguration(
            PeerConnection.RTCConfiguration(
                IceServersRepository.withStunRung(base.iceServers, stunRung)
            ).apply {
                iceTransportsType =
                    if (relayForced) PeerConnection.IceTransportsType.RELAY
                    else PeerConnection.IceTransportsType.ALL
                sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            }
        )
        resetGatheringDiagnostics()

        // Un ICE restart in mezzo a una offer non ancora risposta non si puo'
        // fare: createOffer vuole lo stato STABLE. Capita spesso, perche' lo
        // STUN muto lo si scopre in tre secondi e il peer puo' squillare per un
        // minuto. La configurazione e' gia' applicata; il restart parte appena
        // c'e' una risposta.
        if (connection.signalingState() != PeerConnection.SignalingState.STABLE) {
            pendingStunRestart = true
            return
        }
        armStunEscalation()
        scope.launch { renegotiate(iceRestart = true) }
    }

    /** Il restart rimandato perche' la sessione non era stabile. */
    private fun flushPendingStunRestart() {
        if (!pendingStunRestart || ended) return
        pendingStunRestart = false
        armStunEscalation()
        scope.launch { renegotiate(iceRestart = true) }
    }

    /**
     * La raccolta ICE e' finita: si guarda cosa e' uscito davvero.
     *
     * Solo candidate host significa che nessuno, fuori dalla nostra LAN, ha un
     * indirizzo a cui risponderci. Se restano gradini si sale subito — il
     * gradino ha gia' detto tutto quello che aveva da dire — altrimenti si
     * accorcia l'attesa invece di far scadere i 25 secondi buoni davanti a uno
     * schermo fermo su "Connessione...".
     */
    private fun onGatheringComplete() {
        // Nessun candidate di cui si conosca il tipo: non si conclude niente.
        if (!sawTypedCandidate) return
        noPublicPath = !sawReachableCandidate
        if (!noPublicPath) return
        if (stunRung < IceServersRepository.STUN_LADDER.size - 1) {
            escalateStun()
            return
        }
        if (state == State.CONNECTING && iceRestartTried) armConnectTimeout(CONNECT_NO_PATH_GIVEUP_MS)
    }

    /** Perche' la chiamata non si e' agganciata, per quel poco che se ne sa. */
    private fun connectFailureMessage(): ErroreUi =
        if (noPublicPath) ErroreUi(R.string.call_error_no_path)
        else ErroreUi(R.string.call_error_not_established)

    private fun portaIndirizzo(sdp: String): Boolean {
        val i = sdp.indexOf(" typ ")
        if (i < 0) return true
        return sdp.substring(i + 5).substringBefore(' ') != "relay"
    }

    private fun emitRelayStatus(next: RelayStatus) {
        if (next == relayShown) return
        relayShown = next
        events.onRelayDecided(next)
    }

    private fun startRelayWatch() {
        if (relayWatchJob?.isActive == true) return
        relayWatchJob = scope.launch {
            while (!ended) {
                delay(RELAY_WATCH_MS)
                if (ended) return@launch
                refreshRelayIndicator()
            }
        }
    }

    private fun clearRelayWatch() {
        relayWatchJob?.cancel()
        relayWatchJob = null
    }

    /**
     * Recupero per chi era partito senza TURN: rimette i server relay nella
     * configurazione e rinegozia. È la rete di sicurezza che permette di NON
     * allocare un relay per default senza perdere chiamate.
     */
    private suspend fun addRelayAndRestart(forceRefresh: Boolean = false) {
        val connection = pc ?: return
        try {
            val ice = deps.resolveIce(forceRefresh)
            if (ice.hasRelay) {
                // Il gradino STUN raggiunto finora si tiene: la configurazione
                // nuova porta il TURN, non riporta indietro gli STUN scartati.
                iceBase = ice
                connection.setConfiguration(
                    PeerConnection.RTCConfiguration(
                        IceServersRepository.withStunRung(ice.iceServers, stunRung)
                    ).apply {
                        iceTransportsType = if (relayForced) {
                            PeerConnection.IceTransportsType.RELAY
                        } else {
                            PeerConnection.IceTransportsType.ALL
                        }
                        sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
                    }
                )
                relayInConfig = true
                armTurnRenewal()
            }
            // Anche senza TURN il restart si fa: la rete può essere cambiata
            // sotto i piedi (Wi-Fi→dati) e i candidate nuovi possono bastare.
            renegotiate(iceRestart = true)
        } catch (e: Exception) {
            fail(ErroreUi(R.string.call_error_recovery, e.message))
        }
    }

    /**
     * Rinnovo proattivo delle credenziali TURN effimere su chiamate molto lunghe.
     * `expiresAtMs` include già il margine rispetto alla scadenza reale su Cloudflare.
     */
    private fun armTurnRenewal() {
        clearTurnRenewal()
        if (ended || state != State.CONNECTED) return
        val ice = iceBase ?: return
        if (!relayInConfig || !ice.ephemeralTurn) return
        val delayMs = maxOf(1_000L, ice.expiresAtMs - deps.nowMs())
        turnRenewJob = scope.launch {
            delay(delayMs)
            turnRenewJob = null
            renewTurnCredentials()
        }
    }

    private suspend fun renewTurnCredentials() {
        val connection = pc ?: return
        if (ended || state != State.CONNECTED) return
        try {
            val ice = deps.resolveIce(true)
            if (ended || pc == null) return
            if (ice.hasRelay) {
                iceBase = ice
                connection.setConfiguration(
                    PeerConnection.RTCConfiguration(
                        IceServersRepository.withStunRung(ice.iceServers, stunRung)
                    ).apply {
                        iceTransportsType = if (relayForced) {
                            PeerConnection.IceTransportsType.RELAY
                        } else {
                            PeerConnection.IceTransportsType.ALL
                        }
                        sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
                    }
                )
                armTurnRenewal()
                renegotiate(iceRestart = true)
            } else {
                scheduleTurnRenewRetry()
            }
        } catch (_: Exception) {
            scheduleTurnRenewRetry()
        }
    }

    private fun scheduleTurnRenewRetry() {
        if (ended || state != State.CONNECTED || turnRenewJob?.isActive == true) return
        turnRenewJob = scope.launch {
            delay(TURN_RENEW_RETRY_MS)
            turnRenewJob = null
            renewTurnCredentials()
        }
    }

    private fun clearTurnRenewal() {
        turnRenewJob?.cancel()
        turnRenewJob = null
    }

    private suspend fun renegotiate(iceRestart: Boolean = false) {
        val connection = pc ?: return
        if (ended || makingOffer) return
        try {
            makingOffer = true
            val constraints = MediaConstraints().apply {
                if (iceRestart) mandatory.add(MediaConstraints.KeyValuePair("IceRestart", "true"))
            }
            if (iceRestart) connection.restartIce()
            val offer = connection.createOfferAwait(constraints)
            // Fra createOffer e setLocalDescription lo stato può essere cambiato
            // (un rollback concorrente): senza questo controllo si lancerebbe.
            if (connection.signalingState() != PeerConnection.SignalingState.STABLE) return
            connection.setLocalDescriptionAwait(offer)
            send(NipAC.buildRenegotiate(callId, peerPubkey, connection.localDescription?.description ?: offer.description))
        } catch (e: Exception) {
            events.onError(ErroreUi(R.string.call_error_renegotiation_failed, e.message))
        } finally {
            makingOffer = false
        }
    }

    // ── Invio ────────────────────────────────────────────────────────────────

    private suspend fun send(template: NipAC.Template) {
        try {
            android.util.Log.i(LOG_TAG, "invio kind=${template.kind} per ${callId.take(8)}")
            deps.publishSignal(template, peerPubkey)
            if (template.kind == NipAC.KIND_OFFER ||
                template.kind == NipAC.KIND_ANSWER ||
                template.kind == NipAC.KIND_RENEGOTIATE
            ) {
                localDescriptionSent = true
            }
        } catch (e: Exception) {
            // Un candidate perso è tollerabile: ICE ne manda molti. Una offer o
            // una answer persa no — la chiamata resterebbe a squillare a vuoto.
            if (template.kind == NipAC.KIND_CANDIDATE) return
            fail(ErroreUi(R.string.call_error_signal_not_delivered, e.message))
        }
    }

    private suspend fun flushOutgoingCandidates() {
        val coda = synchronized(outgoingQueue) {
            val copia = outgoingQueue.toList()
            outgoingQueue.clear()
            copia
        }
        coda.forEach { send(NipAC.buildCandidate(callId, peerPubkey, it)) }
    }

    /** Applica i candidate dei due buffer, ora che remoteDescription esiste. */
    private fun drainRemoteCandidates() {
        val connection = pc ?: return
        if (connection.remoteDescription == null) return
        val pending = takeGlobalCandidates(peerPubkey, callId) + sessionCandidates
        sessionCandidates.clear()
        pending.forEach { runCatching { connection.addIceCandidate(it) } }
    }

    // ── Stato e chiusura ─────────────────────────────────────────────────────

    private fun setState(next: State) {
        if (state == next) return
        android.util.Log.i(LOG_TAG, "chiamata ${callId.take(8)}: $state -> $next")
        state = next
        // CONNECTING è l'unico stato che nessun evento è garantito di far uscire:
        // ci si entra e ci si può restare per sempre. Gli si dà una scadenza qui,
        // così vale per ogni percorso che ci porta.
        if (next == State.CONNECTING) armConnectTimeout() else clearConnectTimeout()
        events.onStateChange(next)
    }

    private fun armConnectTimeout(ms: Long = CONNECT_RECOVERY_MS) {
        clearConnectTimeout()
        connectJob = scope.launch {
            delay(ms)
            if (state != State.CONNECTING) return@launch
            // attemptRecovery riapre da sé la finestra: qui non si riarma nulla.
            if (!iceRestartTried) attemptRecovery() else fail(connectFailureMessage())
        }
    }

    private fun clearConnectTimeout() {
        connectJob?.cancel()
        connectJob = null
    }

    private fun armRingTimeout() {
        // Difesa in profondità: armare un timer su una sessione già chiusa
        // produrrebbe, sessanta secondi dopo, un 25053 per una chiamata che non
        // è mai esistita.
        if (ended) return
        clearRingTimeout()
        ringJob = scope.launch {
            delay(RING_TIMEOUT_MS)
            // Scaduto lo squillo lato CHIAMATO non si manda nulla: un hangup
            // direbbe al chiamante che eravamo raggiungibili ma non abbiamo
            // risposto. Il chiamante ha il proprio timeout dello stesso valore e
            // conclude da solo.
            if (direction == Direction.OUT) send(NipAC.buildHangup(callId, peerPubkey))
            end(EndReason.TIMEOUT)
        }
    }

    private fun clearRingTimeout() {
        ringJob?.cancel()
        ringJob = null
    }

    private fun clearDisconnectTimer() {
        disconnectJob?.cancel()
        disconnectJob = null
        disconnectRecoveryJob?.cancel()
        disconnectRecoveryJob = null
    }

    private fun fail(errore: ErroreUi) {
        events.onError(errore)
        end(EndReason.FAILED)
    }

    /** Chiude la sessione. Idempotente: hangup locale e remoto possono incrociarsi. */
    fun end(reason: EndReason) {
        // compareAndSet e non `if (ended) { ended = true }`: quel controllo su un
        // campo, per quanto @Volatile, non è atomico, ed `end()` arriva da
        // thread diversi — timer, callback WebRTC, comando dell'utente. Due
        // ingressi simultanei rilascerebbero due volte le stesse risorse native
        // e pubblicherebbero due esiti per la stessa chiamata.
        if (!endedFlag.compareAndSet(false, true)) return
        clearRingTimeout()
        clearDisconnectTimer()
        clearConnectTimeout()
        clearStunEscalation()
        clearRelayWatch()
        clearTurnRenewal()

        val answered = connectedAtMs > 0L
        val durata = if (answered) (deps.nowMs() - connectedAtMs) / 1000 else 0L

        releaseMedia()

        // I candidate ancora in coda per questa chiamata non servono più.
        takeGlobalCandidates(peerPubkey, callId)
        sessionCandidates.clear()

        setState(State.ENDED)
        // Per lo storico la domanda è «è passata dal relay», non «l'avevamo
        // chiesto»: una chiamata recuperata col relay dopo un fallimento ICE ci
        // è passata davvero, anche senza che nessuno l'avesse imposto.
        events.onEnded(
            EndInfo(
                callId = callId,
                reason = reason,
                durationSec = durata,
                relayUsed = relayForced || relayDetected,
                answered = answered,
                videoEverActive = videoEverActive,
                addressExposed = relayShown.addressExposed,
            )
        )
    }
}

// ── Adattatori e attese ────────────────────────────────────────────────────

private fun PeerConnection.IceServer.isTurn(): Boolean =
    urls.any { it.startsWith("turn:", true) || it.startsWith("turns:", true) }

private fun NipAC.IceCandidate.toWebRtc(): IceCandidate =
    IceCandidate(sdpMid ?: "", sdpMLineIndex ?: 0, candidate)

/**
 * L'API WebRTC è a callback: `SdpObserver` con quattro metodi, di cui due
 * pertinenti a ogni chiamata. Queste attese la riportano a funzioni sospese, e
 * il resto della classe si legge come il gemello TypeScript invece che come una
 * catena di callback annidati.
 */
private suspend fun PeerConnection.createOfferAwait(c: MediaConstraints): SessionDescription =
    suspendCancellableCoroutine { cont ->
        createOffer(object : SdpObserver {
            override fun onCreateSuccess(sdp: SessionDescription) {
                if (cont.isActive) cont.resume(sdp)
            }
            override fun onCreateFailure(error: String?) {
                if (cont.isActive) cont.resumeWithException(IllegalStateException("createOffer: $error"))
            }
            override fun onSetSuccess() {}
            override fun onSetFailure(error: String?) {}
        }, c)
    }

private suspend fun PeerConnection.createAnswerAwait(c: MediaConstraints): SessionDescription =
    suspendCancellableCoroutine { cont ->
        createAnswer(object : SdpObserver {
            override fun onCreateSuccess(sdp: SessionDescription) {
                if (cont.isActive) cont.resume(sdp)
            }
            override fun onCreateFailure(error: String?) {
                if (cont.isActive) cont.resumeWithException(IllegalStateException("createAnswer: $error"))
            }
            override fun onSetSuccess() {}
            override fun onSetFailure(error: String?) {}
        }, c)
    }

private suspend fun PeerConnection.setLocalDescriptionAwait(sdp: SessionDescription): Unit =
    suspendCancellableCoroutine { cont ->
        setLocalDescription(object : SdpObserver {
            override fun onSetSuccess() {
                if (cont.isActive) cont.resume(Unit)
            }
            override fun onSetFailure(error: String?) {
                if (cont.isActive) cont.resumeWithException(IllegalStateException("setLocalDescription: $error"))
            }
            override fun onCreateSuccess(sdp: SessionDescription?) {}
            override fun onCreateFailure(error: String?) {}
        }, sdp)
    }

private suspend fun PeerConnection.setRemoteDescriptionAwait(sdp: SessionDescription): Unit =
    suspendCancellableCoroutine { cont ->
        setRemoteDescription(object : SdpObserver {
            override fun onSetSuccess() {
                if (cont.isActive) cont.resume(Unit)
            }
            override fun onSetFailure(error: String?) {
                if (cont.isActive) cont.resumeWithException(IllegalStateException("setRemoteDescription: $error"))
            }
            override fun onCreateSuccess(sdp: SessionDescription?) {}
            override fun onCreateFailure(error: String?) {}
        }, sdp)
    }
