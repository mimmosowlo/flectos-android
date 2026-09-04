package com.flectos.data.calls

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.ServiceCompat
import com.flectos.data.notifications.CallNotifier
import dagger.hilt.android.AndroidEntryPoint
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

    private var audioConfigurato = false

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

        configuraAudio(video)
        // START_NOT_STICKY: una chiamata non ha senso di essere resuscitata dal
        // sistema dopo che il processo è morto — dall'altra parte non c'è più
        // nessuno, e la sessione WebRTC non esiste più.
        return START_NOT_STICKY
    }

    /**
     * Instrada l'audio come una telefonata invece che come un contenuto
     * multimediale: senza, la voce esce dall'altoparlante a volume media e la
     * cancellazione d'eco non entra mai in funzione.
     */
    private fun configuraAudio(video: Boolean) {
        if (audioConfigurato) return
        val am = getSystemService(AudioManager::class.java) ?: return
        runCatching {
            am.mode = AudioManager.MODE_IN_COMMUNICATION
            // Vivavoce solo in video: con lo schermo davanti il telefono non è
            // all'orecchio. In vocale si lascia il comportamento naturale.
            @Suppress("DEPRECATION")
            am.isSpeakerphoneOn = video
        }
        audioConfigurato = true
    }

    private fun ripristinaAudio() {
        val am = getSystemService(AudioManager::class.java) ?: return
        runCatching {
            @Suppress("DEPRECATION")
            am.isSpeakerphoneOn = false
            am.mode = AudioManager.MODE_NORMAL
        }
    }

    private fun tipiServizio(video: Boolean): Int {
        var tipi = ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        if (video) tipi = tipi or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
        return tipi
    }

    override fun onDestroy() {
        super.onDestroy()
        ripristinaAudio()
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
