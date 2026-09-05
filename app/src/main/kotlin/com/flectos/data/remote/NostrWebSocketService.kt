package com.flectos.data.remote

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.util.Log
import com.flectos.data.local.RelayRepository
import com.flectos.data.notifications.NotificationHelper
import com.flectos.data.repository.InboxRepository
import com.flectos.data.repository.MessageRepository
import com.flectos.domain.crypto.KeyManager
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class NostrWebSocketService : Service() {

    @Inject lateinit var wsClient: NostrWebSocketClient
    /**
     * Lazy, non iniettato subito: MessageRepository dipende dai DAO, e ogni provider
     * di DAO chiama DatabaseHolder.get(), che LANCIA finché il database non è stato
     * aperto. Con l'iniezione diretta l'eccezione partiva durante onCreate — prima
     * che qualunque nostro controllo potesse girare — e faceva crashare il service.
     */
    @Inject lateinit var messageRepository: dagger.Lazy<MessageRepository>
    /** Serve a sapere se il DB è pronto PRIMA di toccare qualsiasi cosa lo usi. */
    @Inject lateinit var databaseHolder: com.flectos.data.local.DatabaseHolder
    @Inject lateinit var relayRepository: RelayRepository
    @Inject lateinit var inboxRepository: InboxRepository
    /**
     * Segnalazione delle chiamate. Non è lazy come MessageRepository perché non
     * tocca nessun DAO: dipende solo dal client WebSocket e dalla cifratura,
     * quindi può esistere anche prima che il database sia stato aperto.
     */
    @Inject lateinit var callSignaling: com.flectos.data.repository.CallSignalingRepository
    @Inject lateinit var networkMonitor: NetworkMonitor
    @Inject lateinit var keyManager: KeyManager
    @Inject lateinit var notificationHelper: NotificationHelper

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var started = false

    companion object {
        private const val TAG = "NostrWSService"

        /** Avvia il Service se l'utente è loggato. Idempotente. */
        fun start(context: Context) {
            val intent = Intent(context, NostrWebSocketService::class.java)
            // Anche l'AVVIO puo' essere rifiutato dal sistema: dall'API 31 se
            // parte dal background, e dall'API 35 quando la quota giornaliera
            // dataSync e' esaurita. Non e' un errore dell'app ed e' una
            // situazione prevista: si rinuncia al service, non si porta giu'
            // tutto. Chi chiama non deve nemmeno saperlo.
            runCatching { context.startForegroundService(intent) }
                .onFailure { Log.w(TAG, "service non avviato: ${it.message}") }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, NostrWebSocketService::class.java))
        }
    }

    override fun onCreate() {
        super.onCreate()
        notificationHelper.ensureChannels()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Va chiamato entro pochi secondi dall'avvio, altrimenti ANR/crash.
        //
        // Ma puo' anche essere RIFIUTATO. Dall'API 35 un foreground service di
        // tipo dataSync puo' girare al massimo sei ore ogni ventiquattro: oltre,
        // startForeground solleva ForegroundServiceStartNotAllowedException.
        // Non catturarla significava che l'app moriva in mano all'utente per un
        // limite di sistema del tutto previsto — ed e' successo davvero.
        //
        // Rinunciare al service non spegne Flectos: i relay restano connessi
        // finche' l'app e' in primo piano, e per il resto c'e' il push
        // dell'inbox, che esiste proprio per non dipendere da un processo
        // sempre vivo.
        try {
            startForeground(
                NotificationHelper.SERVICE_NOTIFICATION_ID,
                notificationHelper.buildServiceNotification()
            )
        } catch (e: Exception) {
            Log.w(TAG, "foreground negato dal sistema: ${e.message}")
            stopSelf()
            return START_NOT_STICKY
        }

        // Se non loggato, non c'è nulla da ascoltare: fermati.
        val pubkey = keyManager.getPublicKeyHex()
        if (pubkey == null) {
            Log.w(TAG, "Nessuna identità: arresto del service")
            stopSelf()
            return START_NOT_STICKY
        }

        // Database non ancora aperto: succede quando ANDROID resuscita il service da
        // solo (START_STICKY) dopo che il processo è morto — per esempio al riavvio
        // che applica un cambio account, o quando il sistema recupera memoria. In
        // quel momento nessuno ha ancora sbloccato con la biometrica, quindi il DB
        // non c'è e ogni DAO lancia. Prima questo diventava un crash a ripetizione:
        // il service moriva, Android lo ricreava, e daccapo.
        // Ci fermiamo e basta: MainActivity riavvia il service dopo lo sblocco.
        if (!databaseHolder.isReady()) {
            Log.w(TAG, "Database non ancora aperto: il service si ferma e riparte dopo lo sblocco")
            stopSelf()
            return START_NOT_STICKY
        }

        if (!started) {
            started = true
            // Rete tornata → riconnetti subito i relay giù, azzerandone il backoff.
            // Senza, dopo un blackout si aspetterebbe la scadenza della fascia lenta
            // (fino a 5 minuti) pur avendo di nuovo connettività.
            networkMonitor.onAvailable { wsClient.reconnectAllNow() }
            scope.launch {
                // Stesso ordine del ViewModel (FIX S55): registra la sub PRIMA di
                // connettere i relay, così è sempre presente quando arriva l'OK dell'AUTH.
                messageRepository.get().subscribeToMessages(pubkey)
                // Segnalazione chiamate: subscription separata dai DM, con un
                // `since` diverso e nessuno storico da recuperare. Qui e non nel
                // ViewModel perché una chiamata deve poter squillare anche con
                // l'app in background — è il Service a tenere vive le connessioni.
                callSignaling.subscribe(pubkey)
                // Idratazione di riserva dello stato inbox, dal proprio kind:10050.
                // La via principale è l'entitlement (ConversationViewModel.reconcileInbox);
                // questa copre i casi in cui quella non risponde — offline, server giù,
                // bunker NIP-46 irraggiungibile — e non richiede firme. Serve perché
                // l'attivazione è persistita solo in locale: chi ha comprato l'inbox sul
                // web, o rientra su un device nuovo, altrimenti non se la vedrebbe fra i
                // relay. Non blocca: i collect sotto partono subito.
                inboxRepository.reconcileFromOwnDmRelayList()
                // Lista utente e inbox viaggiano su canali SEPARATI del client.
                // Prima erano fusi in un unico updateRelays: ma quella stessa
                // funzione la chiamano anche ConversationViewModel (all'avvio) e
                // SettingsViewModel (aggiungi/rimuovi/ripristina relay) passando la
                // sola lista utente — e ogni loro chiamata cancellava l'inbox appena
                // aggiunta qui, chiudendone la connessione un istante dopo l'apertura.
                // Con updateExtraRelays l'inbox non dipende più da cosa passano gli
                // altri chiamanti.
                launch {
                    relayRepository.relays
                        .distinctUntilChanged()
                        .collect { relays ->
                            wsClient.updateRelays(relays)
                            Log.d(TAG, "Relay utente aggiornati: ${relays.size} (+ discovery)")
                        }
                }
                combine(
                    relayRepository.inboxEnabled(pubkey),
                    relayRepository.inboxHost,
                ) { inboxOn, host ->
                    if (inboxOn) setOf(RelayRepository.inboxRelayUrl(host, pubkey)) else emptySet()
                }
                    .distinctUntilChanged()
                    .collect { inbox ->
                        wsClient.updateExtraRelays(inbox)
                        Log.d(TAG, "Inbox nel set relay: ${inbox.isNotEmpty()}")
                    }
            }
        }

        // START_STICKY: se il SO uccide il service per memoria, lo ricrea appena può.
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    /**
     * Le sei ore giornaliere di dataSync sono finite (API 35+).
     *
     * Il sistema ci avvisa e concede pochi secondi: se non ci fermiamo da soli
     * ci uccide con ForegroundServiceDidNotStopInTimeException, cioe' un altro
     * crash in faccia all'utente. Ci si ferma e basta — la quota si azzera
     * quando l'utente riporta l'app in primo piano, e MainActivity riavvia il
     * service da sola.
     */
    override fun onTimeout(startId: Int) {
        Log.w(TAG, "quota dataSync esaurita: il service si ferma")
        stopSelf()
    }

    /** Variante API 36, che porta anche il tipo di servizio scaduto. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        Log.w(TAG, "quota dataSync esaurita (tipo $fgsType): il service si ferma")
        stopSelf()
    }

    override fun onDestroy() {
        super.onDestroy()
        // NON chiudiamo le connessioni: il NostrWebSocketClient è @Singleton e può
        // essere ancora usato dalla UI. La disconnessione avviene solo al logout.
        scope.cancel()
        started = false
    }
}
