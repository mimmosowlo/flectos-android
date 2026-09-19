package com.flectos.data.calls

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.ServiceCompat
import com.flectos.data.notifications.CallNotifier
import com.flectos.domain.calls.CallManager
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.cancel
import javax.inject.Inject

/**
 * Tiene viva la chiamata quando l'app non è in primo piano.
 *
 * Senza, Android sospende il processo appena si esce dall'app e la chiamata
 * muore a metà frase: è la differenza fra una funzione dimostrabile e una
 * usabile.
 *
 * Parte SOLO da un'azione dell'utente — quando avvia una chiamata o quando ne
 * accetta una. Non mentre squilla: dall'API 34 un foreground service di tipo
 * microphone non si può avviare dal background, e lo squillo arriva da un
 * WebSocket, non da un tocco. Durante lo squillo bastano la notifica a schermo
 * intero e la suoneria, che non hanno bisogno di questo servizio; il microfono
 * serve solo dopo l'accettazione, che è per definizione un'interazione.
 */
@AndroidEntryPoint
class CallForegroundService : Service() {

    @Inject lateinit var notifier: CallNotifier
    @Inject lateinit var audioRouter: CallAudioRouter
    @Inject lateinit var calls: CallManager
    @Inject lateinit var deviceLocks: CallDeviceLocks

    private var audioConfigurato = false
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var videoJob: Job? = null
    /** Ultimo nome mostrato in notifica: serve per ricostruirla al cambio di tipo. */
    private var nomePeer = ""
    /** Tipi con cui il servizio e' attualmente in foreground. */
    private var videoDichiarato = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nome = intent?.getStringExtra(EXTRA_PEER_NAME).orEmpty()
        val video = intent?.getBooleanExtra(EXTRA_VIDEO, false) ?: false

        try {
            ServiceCompat.startForeground(
                this,
                CallNotifier.ONGOING_ID,
                notifier.buildOngoing(nome, video),
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) tipiServizio(video) else 0,
            )
        } catch (e: Exception) {
            // Un rifiuto del sistema (permesso revocato, restrizione di avvio)
            // non deve portarsi dietro la chiamata: quella continua finché l'app
            // resta in primo piano. Si rinuncia alla sopravvivenza in background,
            // non alla conversazione.
            Log.w(TAG, "foreground non concesso: ${e.message}")
            stopSelf()
            return START_NOT_STICKY
        }

        nomePeer = nome
        videoDichiarato = video
        // Da qui alla fine della chiamata: CPU sveglia e radio Wi-Fi a piena
        // velocità. Il foreground service tiene vivo il PROCESSO, questi due
        // tengono vivo il flusso audio quando lo schermo è spento — vedi
        // CallDeviceLocks. Si prendono DOPO il foreground: se il sistema rifiuta
        // quello, non c'è niente da tenere sveglio.
        deviceLocks.acquire()
        configuraAudio(video)
        osservaVideo()
        // START_NOT_STICKY: una chiamata non ha senso di essere resuscitata dal
        // sistema dopo che il processo è morto — dall'altra parte non c'è più
        // nessuno, e la sessione WebRTC non esiste più.
        return START_NOT_STICKY
    }

    private fun configuraAudio(video: Boolean) {
        if (audioConfigurato) return
        audioRouter.start(video)
        audioConfigurato = true
    }

    /**
     * Segue il video per tutta la chiamata, e non solo al suo avvio.
     *
     * Due conseguenze, entrambe necessarie da quando si puo' passare da voce a
     * video senza riagganciare:
     *
     * 1. L'USCITA AUDIO. Vivavoce se sullo schermo c'e' un video — nostro o suo
     *    — capsula se non c'e' niente da guardare. Prima veniva decisa una volta
     *    sola qui dentro, e spenta la fotocamera l'audio restava in vivavoce.
     * 2. IL TIPO DI SERVIZIO. L'apertura in se' riesce comunque, perche' accende
     *    la fotocamera un tocco dell'utente e in quel momento l'app e' in primo
     *    piano. Il tipo serve DOPO: senza FOREGROUND_SERVICE_TYPE_CAMERA
     *    dichiarato, appena l'utente esce dall'app Android revoca l'accesso
     *    "while-in-use" e il video si spegne da solo a meta' conversazione. Una
     *    chiamata nata vocale il tipo camera non ce l'ha, quindi va ridichiarato
     *    quando la fotocamera si accende — e ritirato quando si spegne, per non
     *    dichiarare al sistema e all'utente un uso che non c'e' piu'.
     */
    private fun osservaVideo() {
        if (videoJob != null) return
        videoJob = calls.state
            .map { it.localVideo to it.remoteVideo }
            .distinctUntilChanged()
            .onEach { (locale, remoto) ->
                audioRouter.retarget(locale || remoto)
                // Solo il video LOCALE conta per il tipo di servizio: e' la
                // nostra fotocamera che il sistema vuole vedere dichiarata.
                if (locale != videoDichiarato) ridichiara(locale)
            }
            .launchIn(scope)
    }

    private fun ridichiara(video: Boolean) {
        val riuscito = runCatching {
            ServiceCompat.startForeground(
                this,
                CallNotifier.ONGOING_ID,
                notifier.buildOngoing(nomePeer, video),
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) tipiServizio(video) else 0,
            )
            true
        }.getOrElse {
            // Il sistema puo' rifiutare (permesso fotocamera revocato, o
            // restrizione di avvio): la chiamata continua com'e', senza il tipo
            // nuovo. Non si abbatte niente per una dichiarazione mancata.
            Log.w(TAG, "tipo di servizio non aggiornato: ${it.message}")
            false
        }
        if (riuscito) videoDichiarato = video
    }

    private fun tipiServizio(video: Boolean): Int {
        var tipi = ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        if (video) tipi = tipi or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
        return tipi
    }

    override fun onDestroy() {
        super.onDestroy()
        // `finally` e non l'ultima riga: il commento diceva «sempre», il codice
        // no. Se una delle chiamate sopra lancia — `audioRouter.stop()` tocca
        // AudioManager, e su alcuni OEM `setMode`/`abandonAudioFocus` lanciano —
        // i due lock resterebbero presi per la vita del processo. Un wake lock
        // dimenticato non si nota: nessuna spia dice «CPU bloccata», si vede
        // solo come batteria che sparisce.
        try {
            scope.cancel()
            videoJob = null
            audioRouter.stop()
        } finally {
            deviceLocks.release()
        }
    }

    companion object {
        private const val TAG = "CallFgService"
        const val EXTRA_PEER_NAME = "peer_name"
        const val EXTRA_VIDEO = "video"

        fun start(context: Context, peerName: String, video: Boolean) {
            val intent = Intent(context, CallForegroundService::class.java)
                .putExtra(EXTRA_PEER_NAME, peerName)
                .putExtra(EXTRA_VIDEO, video)
            // Un rifiuto del sistema qui non deve far cadere la chiamata: vedi
            // il commento in onStartCommand.
            runCatching { context.startForegroundService(intent) }
        }

        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, CallForegroundService::class.java)) }
        }
    }
}
