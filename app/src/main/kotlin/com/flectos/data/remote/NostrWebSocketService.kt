package com.flectos.data.remote

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import com.flectos.data.notifications.NotificationHelper
import com.flectos.data.push.PushSettings
import com.flectos.domain.crypto.KeyManager
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class NostrWebSocketService : Service() {

    @Inject lateinit var relaySession: RelaySession
    /** Serve a sapere se il DB è pronto PRIMA di toccare qualsiasi cosa lo usi. */
    @Inject lateinit var databaseHolder: com.flectos.data.local.DatabaseHolder
    @Inject lateinit var keyManager: KeyManager
    @Inject lateinit var notificationHelper: NotificationHelper
    @Inject lateinit var callManager: com.flectos.domain.calls.CallManager

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    /** Fine della finestra di una sveglia push; ogni sveglia nuova la sposta. */
    private var wakeStop: Job? = null
    @Volatile private var callWakeLock: PowerManager.WakeLock? = null

    companion object {
        private const val TAG = "NostrWSService"
        private const val CALL_WAKE_LOCK_TAG = "flectos:ws_call_wake"

        private const val EXTRA_WAKE = "wake"
        private const val EXTRA_WAKE_CALL = "wake_call"
        /** Quanto resta acceso dopo una sveglia push: il tempo di scaricare i messaggi. */
        private const val WAKE_WINDOW_MS = 30_000L
        /** Per una chiamata di piu': deve poter squillare finche' il chiamante aspetta. */
        private const val WAKE_WINDOW_CALL_MS = 60_000L

        /**
         * Avvia il Service se l'utente è loggato. Idempotente.
         *
         * Solo in modalita' "connessione diretta": con le notifiche push il
         * servizio sempre acceso e' proprio cio' che si vuole evitare, e ci
         * pensa [wake] ad accenderlo quando arriva qualcosa.
         */
        fun start(context: Context) {
            if (!PushSettings.modeOf(context).keepsServiceRunning) return
            startService(context, Intent(context, NostrWebSocketService::class.java))
        }

        /**
         * Allinea il servizio alla modalita' attuale: lo avvia SOLO in connessione
         * diretta, e lo ferma subito in Google / UnifiedPush / Spente (rimuovendo
         * eventuali servizi residui o sveglie ancora aperte).
         */
        fun syncWithMode(context: Context) {
            if (PushSettings.modeOf(context).keepsServiceRunning) start(context) else stop(context)
        }

        /**
         * Sveglia push: il servizio parte, scarica, notifica e si ferma da solo.
         * Ritorna false se il sistema non l'ha lasciato partire (chi chiama
         * mostra allora una notifica generica).
         *
         * Un messaggio FCM ad alta priorita' concede proprio questo permesso
         * (avviare un servizio in primo piano dal background); per UnifiedPush
         * lo concede il distributore.
         */
        fun wake(context: Context, isCall: Boolean): Boolean =
            startService(context, Intent(context, NostrWebSocketService::class.java)
                .putExtra(EXTRA_WAKE, true).putExtra(EXTRA_WAKE_CALL, isCall))

        private fun startService(context: Context, intent: Intent): Boolean {
            // Anche l'AVVIO puo' essere rifiutato dal sistema: dall'API 31 se
            // parte dal background, e dall'API 35 quando la quota giornaliera
            // dataSync e' esaurita. Non e' un errore dell'app ed e' una
            // situazione prevista: si rinuncia al service, non si porta giu'
            // tutto. Chi chiama non deve nemmeno saperlo.
            return runCatching { context.startForegroundService(intent) }
                .onFailure { Log.w(TAG, "service non avviato: ${it.message}") }
                .isSuccess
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

        val isWake = intent?.getBooleanExtra(EXTRA_WAKE, false) == true
        val keepsRunning = PushSettings.modeOf(this).keepsServiceRunning
        // In modalita' push (Google / UnifiedPush) o Spente il servizio NON deve
        // mai restare acceso in modo permanente: se il sistema lo ha resuscitato
        // da un vecchio START_STICKY (intent == null) o da un avvio non-wake, si
        // ferma subito e rimuove la notifica "Flectos attivo".
        if (!keepsRunning && !isWake) {
            runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
            stopSelf()
            return START_NOT_STICKY
        }

        // Se non loggato, non c'è nulla da ascoltare: fermati.
        val pubkey = keyManager.getPublicKeyHex()
        if (pubkey == null) {
            Log.w(TAG, "Nessuna identità: arresto del service")
            runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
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
            runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
            stopSelf()
            return START_NOT_STICKY
        }

        // Relay utente, inbox, DM e chiamate: li tiene RelaySession, che vive col
        // processo. Il servizio la avvia (connessione diretta, sveglia push) e la
        // tiene viva in background; ad app aperta la avvia anche MainActivity.
        relaySession.wakeForPush()

        // Sveglia push (es. chiamata in arrivo): resta acceso solo per la finestra
        // necessaria e poi si ferma da solo, senza mai tornare START_STICKY.
        if (isWake && !keepsRunning) {
            val isCallWake = intent.getBooleanExtra(EXTRA_WAKE_CALL, false)
            val window = if (isCallWake) WAKE_WINDOW_CALL_MS else WAKE_WINDOW_MS
            wakeStop?.cancel()
            wakeStop = scope.launch {
                val lock = if (isCallWake) acquireCallWakeLock() else null
                try {
                    if (isCallWake) {
                        // Chiude appena la chiamata viene presa in carico da
                        // CallForegroundService (CONNECTING/CONNECTED) o termina,
                        // invece di lasciare la notifica "Flectos attivo" per 60s.
                        val startMs = android.os.SystemClock.elapsedRealtime()
                        var sawIncoming = false
                        while (android.os.SystemClock.elapsedRealtime() - startMs < window) {
                            val st = callManager.state.value.status
                            if (st == com.flectos.domain.calls.CallSession.State.INCOMING) sawIncoming = true
                            val handedOff = st == com.flectos.domain.calls.CallSession.State.CONNECTING ||
                                st == com.flectos.domain.calls.CallSession.State.CONNECTED
                            val endedAfterRing = sawIncoming && (
                                st == com.flectos.domain.calls.CallSession.State.IDLE ||
                                    st == com.flectos.domain.calls.CallSession.State.ENDED
                                )
                            if (handedOff || endedAfterRing) break
                            delay(500L)
                        }
                    } else {
                        delay(window)
                    }
                    Log.d(TAG, "finestra della sveglia push finita: il service si ferma")
                    runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
                    stopSelf()
                } finally {
                    if (lock != null) releaseCallWakeLock(lock)
                }
            }
            // Non STICKY: il sistema non deve resuscitarlo, la prossima sveglia
            // arrivera' dal server.
            return START_NOT_STICKY
        }

        // START_STICKY: solo in modalita' connessione diretta.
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

    @Synchronized
    private fun acquireCallWakeLock(): PowerManager.WakeLock? {
        val prev = callWakeLock
        val next = runCatching {
            getSystemService(PowerManager::class.java)
                ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, CALL_WAKE_LOCK_TAG)
                ?.apply {
                    setReferenceCounted(false)
                    acquire(WAKE_WINDOW_CALL_MS + 5_000L)
                }
        }.getOrNull()
        callWakeLock = next
        runCatching { prev?.takeIf { it.isHeld }?.release() }
        return next
    }

    @Synchronized
    private fun releaseCallWakeLock(lock: PowerManager.WakeLock? = callWakeLock) {
        runCatching { lock?.takeIf { it.isHeld }?.release() }
        if (lock != null && callWakeLock === lock) callWakeLock = null
    }

    override fun onDestroy() {
        super.onDestroy()
        // Rimuove esplicitamente la notifica persistente allo stop del servizio.
        try {
            runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
            // NON chiudiamo le connessioni: il NostrWebSocketClient è @Singleton e può
            // essere ancora usato dalla UI. La disconnessione avviene solo al logout.
            scope.cancel()
        } finally {
            releaseCallWakeLock()
        }
    }
}
