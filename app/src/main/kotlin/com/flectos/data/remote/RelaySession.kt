package com.flectos.data.remote

import android.os.SystemClock
import android.util.Log
import com.flectos.data.local.DatabaseHolder
import com.flectos.data.local.RelayRepository
import com.flectos.data.repository.CallSignalingRepository
import com.flectos.data.repository.InboxRepository
import com.flectos.data.repository.MessageRepository
import com.flectos.domain.crypto.KeyManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

internal const val FOREGROUND_REFRESH_INTERVAL_MS = 5 * 60_000L
internal const val REFRESH_AFTER_BACKGROUND_MS = 5_000L

internal object ForegroundRefreshPolicy {
    fun shouldRefreshOnForeground(
        hadBackground: Boolean,
        backgroundMs: Long,
        minBackgroundMs: Long = REFRESH_AFTER_BACKGROUND_MS,
    ): Boolean = hadBackground && backgroundMs >= minBackgroundMs
}

/**
 * Il collegamento ai relay dell'identita' attiva: relay utente, inbox Flectos,
 * DM e segnalazione chiamate.
 *
 * Prima viveva dentro [NostrWebSocketService]. Con le notifiche push il servizio
 * non resta acceso, e ad app APERTA l'inbox spariva dai relay e le chiamate non
 * venivano ascoltate: i relay utente li collegava comunque la lista chat, il
 * resto no. Ora lo avvia chi c'e': l'app quando e' aperta e sbloccata, il
 * servizio in connessione diretta o durante una sveglia push. Idempotente.
 *
 * Vive quanto il processo, come il [NostrWebSocketClient] che pilota: fermare il
 * servizio non deve togliere l'inbox all'app che e' ancora sullo schermo. Si
 * ferma solo al logout ([stop]); il cambio account riavvia il processo.
 */
@Singleton
class RelaySession @Inject constructor(
    private val wsClient: NostrWebSocketClient,
    /** Lazy: i DAO lanciano finche' il database non e' aperto. */
    private val messageRepository: dagger.Lazy<MessageRepository>,
    private val groupRepository: dagger.Lazy<com.flectos.data.repository.GroupRepository>,
    private val databaseHolder: DatabaseHolder,
    private val relayRepository: RelayRepository,
    private val inboxRepository: InboxRepository,
    private val callSignaling: CallSignalingRepository,
    private val callHistorySync: com.flectos.data.repository.CallHistorySyncRepository,
    private val networkMonitor: NetworkMonitor,
    private val keyManager: KeyManager,
    private val outbox: com.flectos.data.repository.OutboxRepository,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    private var foregroundWatchdogJob: Job? = null
    private var pubkey: String? = null
    private var networkHooked = false

    /**
     * Avvia il collegamento se non e' gia' attivo per l'identita' corrente.
     * Ritorna false se manca l'identita' o il database e' ancora chiuso
     * (blocco biometrico): si riprova dopo lo sblocco.
     */
    @Synchronized
    fun start(): Boolean {
        val pk = keyManager.getPublicKeyHex() ?: return false
        if (!databaseHolder.isReady()) return false
        if (job?.isActive == true && pubkey == pk) {
            if (!wsClient.hasActiveSubscription(MessageRepository.inboxSubId(pk))) {
                scope.launch { runCatching { messageRepository.get().subscribeToMessages(pk) } }
            }
            return true
        }
        job?.cancel()
        pubkey = pk
        if (!networkHooked) {
            networkHooked = true
            // Rete tornata: riconnetti subito i relay giu', azzerandone il backoff.
            // Senza, dopo un blackout si aspetterebbe la fascia lenta (fino a 5 minuti).
            networkMonitor.onAvailable { switched ->
                if (job?.isActive == true) wsClient.reconnectAllNow(forceRecycleConnected = switched)
            }
        }
        job = scope.launch {
            // Registra la sub PRIMA di connettere i relay (FIX S55), cosi' e' gia'
            // presente quando arriva l'OK dell'AUTH.
            messageRepository.get().subscribeToMessages(pk)
            // Anche i gruppi grandi (kind:1060/39100/39101), cosi' una sveglia push
            // a processo freddo riceve e notifica anche i messaggi di gruppo.
            runCatching { groupRepository.get().subscribeToGroupMessages() }
            // Coda di uscita: i messaggi rimasti senza OK ripartono da soli appena
            // un relay si connette (vedi OutboxRepository).
            outbox.start()
            // Segnalazione chiamate: sub separata dai DM, con un `since` diverso e
            // nessuno storico da recuperare.
            callSignaling.subscribe(pk)
            callHistorySync.subscribe(pk)
            // Idratazione di riserva dello stato inbox, dal proprio kind:10050. La
            // via principale e' l'entitlement (ConversationViewModel.reconcileInbox);
            // questa copre offline, server giu', bunker NIP-46 irraggiungibile.
            // L'attivazione e' persistita solo in locale: chi ha comprato l'inbox sul
            // web, o rientra su un device nuovo, altrimenti non la vedrebbe.
            inboxRepository.reconcileFromOwnDmRelayList()
            // Lista utente e inbox viaggiano su canali SEPARATI del client: anche
            // ConversationViewModel e SettingsViewModel chiamano updateRelays con la
            // sola lista utente, e un canale unico cancellava l'inbox appena aggiunta.
            launch {
                relayRepository.relays
                    .distinctUntilChanged()
                    .collect { relays ->
                        wsClient.updateRelays(relays)
                        Log.d(TAG, "Relay utente aggiornati: ${relays.size} (+ discovery)")
                    }
            }
            combine(
                relayRepository.inboxEnabled(pk),
                relayRepository.inboxHost,
            ) { inboxOn, host ->
                if (inboxOn) setOf(RelayRepository.inboxRelayUrl(host, pk)) else emptySet()
            }
                .distinctUntilChanged()
                .collect { inbox ->
                    wsClient.updateExtraRelays(inbox)
                    Log.d(TAG, "Inbox nel set relay: ${inbox.isNotEmpty()}")
                }
        }
        return true
    }

    /** Inizio del background corrente (elapsedRealtime), 0 = app in primo piano. */
    @Volatile private var backgroundedAt = 0L

    /**
     * L'app torna in primo piano.
     *
     * Sveglia le connessioni: i relay finiti in fascia lenta mentre l'app era in
     * background ripartono subito, e i socket rimasti "aperti" a processo congelato
     * vengono riaperti. Poi avvia la sessione se non e' attiva (mai partita, o il
     * job e' morto): [start] non fa nulla se c'e' gia', o se mancano identita' o DB.
     * Prima di questo, riaprire l'app dopo un po' la lasciava senza relay finche'
     * non la si chiudeva del tutto.
     *
     * Il tempo si misura qui, che vive quanto il processo, e con elapsedRealtime:
     * conta anche il sonno profondo, che e' proprio quando i socket muoiono.
     */
    fun onForeground() {
        val since = backgroundedAt
        backgroundedAt = 0L
        val hadBackground = since > 0L
        val backgroundMs = if (hadBackground) SystemClock.elapsedRealtime() - since else 0L
        wsClient.onForeground(backgroundMs)
        if (start()) {
            Log.d(TAG, "Primo piano dopo ${backgroundMs}ms: connessioni svegliate")
            outbox.flush()
            if (ForegroundRefreshPolicy.shouldRefreshOnForeground(hadBackground, backgroundMs)) {
                scope.launch {
                    keyManager.getPublicKeyHex()?.let { pk ->
                        runCatching { messageRepository.get().refreshMessageSubscription(pk) }
                    }
                }
            }
            startForegroundWatchdog()
        }
    }

    @Synchronized
    private fun startForegroundWatchdog() {
        foregroundWatchdogJob?.cancel()
        foregroundWatchdogJob = scope.launch {
            while (isActive) {
                delay(FOREGROUND_REFRESH_INTERVAL_MS)
                val stuck = wsClient.recoverStuckConnections()
                val pk = keyManager.getPublicKeyHex()
                val refreshed = if (pk != null && databaseHolder.isReady()) {
                    runCatching { messageRepository.get().refreshMessageSubscription(pk) }.getOrDefault(0)
                } else {
                    0
                }
                Log.d(TAG, "watchdog: stuckReopened=$stuck dmInboxRefreshed=$refreshed")
            }
        }
    }

    @Synchronized
    fun onBackground() {
        foregroundWatchdogJob?.cancel()
        foregroundWatchdogJob = null
        backgroundedAt = SystemClock.elapsedRealtime()
        wsClient.onBackground()
    }

    /**
     * Sveglia push in background (FCM / UnifiedPush): avvia la sessione se il
     * processo era spento, oppure ricicla subito eventuali socket congelati dal
     * sistema se il processo era ancora in memoria.
     */
    fun wakeForPush(): Boolean {
        val alreadyActive = job?.isActive == true && pubkey == keyManager.getPublicKeyHex()
        if (!start()) return false
        if (alreadyActive) wsClient.wakeForPush()
        return true
    }

    /** Al logout: niente deve riaprire connessioni per un'identita' uscita. */
    @Synchronized
    fun stop() {
        foregroundWatchdogJob?.cancel()
        foregroundWatchdogJob = null
        outbox.stop()
        pubkey?.let {
            wsClient.unsubscribe(MessageRepository.inboxSubId(it))
            callSignaling.unsubscribe(it)
            callHistorySync.unsubscribe(it)
        }
        job?.cancel()
        job = null
        pubkey = null
    }

    private companion object { const val TAG = "RelaySession" }
}
