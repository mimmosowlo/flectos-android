package com.flectos.data.repository

import android.util.Log
import com.flectos.data.local.CallSettingsRepository
import com.flectos.data.remote.NostrWebSocketClient
import com.flectos.domain.calls.EphemeralWrap
import com.flectos.domain.calls.NipAC
import com.flectos.domain.model.NostrEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Trasporto della segnalazione NIP-AC: sottoscrizione ai wrap ephemeral 21059
 * indirizzati a noi, e pubblicazione di quelli che mandiamo.
 *
 * Gemello di `subscribeToCallSignaling` / `publishCallSignal` /
 * `publishToOwnDevices` sul web (`lib/nostr/client.ts`).
 *
 * Non conosce la macchina a stati: decifra, valida, e consegna [CallSignal] già
 * verificati. Chi decide se far squillare è il livello sopra.
 */
@Singleton
class CallSignalingRepository @Inject constructor(
    private val wsClient: NostrWebSocketClient,
    private val ephemeralWrap: EphemeralWrap,
    private val dmRelayRepository: DmRelayRepository,
    private val callSettings: CallSettingsRepository,
) {
    // Come gli altri repository: lo scope se lo fa il repository, non c'è un
    // provider nel grafo Hilt.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _signals = MutableSharedFlow<NipAC.CallSignal>(extraBufferCapacity = 64)

    /** Segnali già decifrati, con firma verificata e contenuto validato. */
    val signals: SharedFlow<NipAC.CallSignal> = _signals

    private var selfPubkey: String? = null

    init {
        observeIncomingWraps()
    }

    // ── Ricezione ────────────────────────────────────────────────────────────

    /**
     * Apre la subscription ai wrap di segnalazione.
     *
     * Il `since` va all'INDIETRO di 48 ore, non "adesso". Sembra il contrario di
     * quel che serve per eventi live, ma è l'unico valore che funziona in
     * interop: NIP-59 permette di randomizzare il created_at del wrap fino a due
     * giorni nel passato, e i relay applicano i filtri anche agli eventi in
     * arrivo. Con `since` = adesso, i wrap di un client che segue NIP-59 alla
     * lettera verrebbero scartati dal relay e la chiamata non squillerebbe mai.
     *
     * Nessun rischio di scaricare storico: i kind 2xxxx non li conserva nessun
     * relay. La freschezza vera si verifica sull'evento INTERNO (±60s, in
     * EphemeralWrap), che è l'unico timestamp che il mittente non può gonfiare
     * senza invalidare la firma.
     */
    fun subscribe(publicKey: String) {
        // Cambio identità: la REQ della precedente va chiusa, o il relay
        // continuerebbe a mandarci wrap indirizzati a un'identità che qui non è
        // più attiva — e che quindi non sappiamo nemmeno più decifrare.
        selfPubkey?.let { if (it != publicKey) wsClient.unsubscribe(subId(it)) }
        selfPubkey = publicKey
        // Traccia volutamente permanente: senza questa REQ nessuna answer e
        // nessuno squillo arrivano mai, e il guasto è indistinguibile da un
        // problema di rete. Sapere se è stata aperta, e quando, è la prima
        // domanda a cui rispondere davanti a una chiamata che non aggancia.
        Log.i(TAG, "sub segnalazione aperta per ${publicKey.take(8)}")
        wsClient.subscribe(
            subId(publicKey),
            mapOf(
                "kinds" to listOf(EphemeralWrap.WRAP_KIND),
                "#p" to listOf(publicKey),
                "since" to (System.currentTimeMillis() / 1000 - EphemeralWrap.WRAP_BACKDATE_TOLERANCE_SEC),
            ),
        )
    }

    fun unsubscribe(publicKey: String) {
        if (selfPubkey == publicKey) selfPubkey = null
        wsClient.unsubscribe(subId(publicKey))
    }

    // NIP-01 limita il subscription_id a 64 caratteri: con la pubkey intera
    // alcuni relay droppano la REQ in silenzio. Stesso troncamento dei DM.
    private fun subId(publicKey: String): String = "call-${publicKey.take(16)}"

    private fun observeIncomingWraps() {
        wsClient.events
            .filter { it.kind == EphemeralWrap.WRAP_KIND }
            .onEach { handleWrap(it) }
            .launchIn(scope)
    }

    private suspend fun handleWrap(wrap: NostrEvent) {
        // Il wrap è arrivato dal socket: da qui in poi ogni scarto ha un motivo
        // scritto. L'assenza di questa riga significa che il problema è a monte
        // — REQ mai aperta, relay sbagliato, evento mai pubblicato — e non
        // nella decifratura.
        Log.i(TAG, "wrap 21059 ricevuto, id ${wrap.id.take(8)}")
        // Chiamate spente: si scarta PRIMA di decifrare.
        //
        // Il controllo esisteva già, ma stava a valle — in CallManager, dopo che
        // il wrap era stato aperto. Nel frattempo ogni 21059 in arrivo costava un
        // ECDH più un decrypt NIP-44, e con Amber o un bunker NIP-46 anche un IPC
        // Binder o un giro di rete per ogni evento. Cioè chiunque su Nostr poteva
        // far lavorare il telefono di chi le chiamate non le ha nemmeno accese —
        // che è l'impostazione di default. Il web questo gate ce l'ha già prima
        // dell'unwrap.
        if (!callSettings.current().callsEnabled) return

        val self = selfPubkey
        if (self == null) {
            // Successo silenzioso mancato: c'è una connessione che ci consegna
            // wrap ma nessuna identità sottoscritta per decifrarli. Succede se
            // subscribe() non è mai stato chiamato, per esempio quando il
            // Service muore prima di arrivarci.
            Log.w(TAG, "nessuna identità sottoscritta: wrap ignorato")
            return
        }
        val signal = try {
            NipAC.parseSignal(ephemeralWrap.unwrap(wrap), self)
        } catch (e: Exception) {
            // Wrap non nostro, malformato, scaduto o firmato male: chiunque può
            // spedircene, quindi è normale amministrazione e non un errore da
            // mostrare. In debug si vede il motivo, in release nemmeno quello:
            // il messaggio può contenere frammenti di ciò che ci hanno mandato.
            Log.d(TAG, "wrap di segnalazione scartato: ${e.message}")
            return
        }
        if (!_signals.tryEmit(signal)) Log.w(TAG, "buffer dei segnali pieno: ${signal.kind} scartato")
    }

    // ── Invio ────────────────────────────────────────────────────────────────

    /**
     * Pubblica un segnale verso il peer.
     *
     * Due scelte che la distinguono dall'invio di un DM, e derivano entrambe dal
     * fatto che una chiamata è viva e un messaggio no:
     *
     * - si usano SOLO i DM-relay già in cache, senza il fetch di scoperta. Per un
     *   DM quella ri-pubblicazione tardiva è preziosa, perché arrivare dieci
     *   secondi dopo va benissimo. Qui no: la subscription del peer o è viva
     *   adesso, o l'evento è perso comunque.
     * - si salta la propria inbox. Conserva solo i messaggi del titolare e li
     *   rifiuterebbe, ma prima li VEDE — e il wrap porta il pubkey del
     *   destinatario nel tag #p. Mandarglielo direbbe alla nostra infrastruttura
     *   chi stiamo chiamando e quando.
     */
    /**
     * Scalda la cache dei DM-relay del peer. Non blocca e non lancia.
     *
     * `publishSignal` legge SOLO la cache, di proposito: una chiamata è viva, e
     * una scoperta che ne blocchi l'invio la ucciderebbe. Ma quella cache la
     * riempiva soltanto l'invio di un DM — chiamando qualcuno a cui non si era
     * ancora scritto restava vuota, e il segnale partiva unicamente sui relay
     * generici. Fra i relay del peer c'è anche la sua inbox, che è l'unico su
     * cui è sempre in ascolto e che conserva i 21059 per 75 secondi apposta per
     * far squillare un dispositivo svegliato da un push.
     *
     * Si chiama all'INIZIO della chiamata: lo squillo dura secondi, e offer o
     * answer partono comunque subito senza aspettare questa.
     */
    fun warmPeerRelays(peerPubkeyHex: String) {
        scope.launch { runCatching { dmRelayRepository.fetchDmRelays(peerPubkeyHex) } }
    }

    suspend fun publishSignal(template: NipAC.Template, peerPubkeyHex: String) {
        val wrap = ephemeralWrap.createWrap(template, peerPubkeyHex)
        wsClient.publish(wrap, skipOwnInbox = true)
        val cached = dmRelayRepository.cachedRelaysOrEmpty(peerPubkeyHex)
        // Quanti relay del peer conosciamo conta più di quanto sembri: se sono
        // zero, il segnale viaggia SOLO sui nostri, e arriva soltanto se i due
        // insiemi si sovrappongono per caso.
        Log.i(TAG, "segnale ${template.kind} pubblicato, relay del peer in cache: ${cached.size}")
        if (cached.isNotEmpty()) {
            // Consegna aggiuntiva, mai bloccante: se i relay del peer sono lenti
            // o irraggiungibili, il segnale è comunque già partito sui nostri.
            scope.launch { wsClient.publishTo(wrap, cached, skipAlreadyInPool = true) }
        } else if (template.kind == NipAC.KIND_OFFER || template.kind == NipAC.KIND_ANSWER) {
            // Cache fredda (es. prima chiamata dopo avvio app): scopre i DM-relay
            // del peer (inclusa la sua inbox) in background e ripubblica lo STESSO
            // wrap firmato (idempotente per event.id) senza ritardare l'invio.
            scope.launch {
                val discovered = runCatching { dmRelayRepository.fetchDmRelays(peerPubkeyHex) }.getOrDefault(emptyList())
                if (discovered.isNotEmpty()) {
                    Log.i(TAG, "follow-up ${template.kind} su ${discovered.size} DM-relay scoperti del peer")
                    wsClient.publishTo(wrap, discovered, skipAlreadyInPool = true)
                }
            }
        }
    }

    /**
     * Pubblica un wrap destinato ai PROPRI altri dispositivi ("ho risposto io",
     * così gli altri smettono di squillare).
     *
     * Anche qui si salta la propria inbox, ma per il motivo opposto: l'inbox
     * esiste per bufferizzare quando si è offline e per far scattare il push, e
     * qui non serve né l'uno né l'altro. Un dispositivo spento non ha niente da
     * zittire, e un push verso sé stessi sarebbe una notifica mentre si sta già
     * parlando. Passando solo dai relay condivisi il messaggio arriva a chi è
     * online — che è esattamente l'insieme che interessa — e il problema del push
     * non si pone alla radice, senza dover marcare nulla in chiaro sulla busta.
     */
    suspend fun announceHandledElsewhere(callId: String, selfPubkeyHex: String) {
        val wrap = ephemeralWrap.createWrap(
            NipAC.buildHangup(callId, selfPubkeyHex),
            selfPubkeyHex,
        )
        wsClient.publish(wrap, skipOwnInbox = true)
    }

    private companion object {
        const val TAG = "CallSignaling"
    }
}
