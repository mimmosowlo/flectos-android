package com.flectos.data.calls

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.Ringtone
import android.media.RingtoneManager
import android.media.ToneGenerator
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import com.flectos.data.remote.NostrWebSocketClient
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Policy pura per la selezione dei candidati suoneria e degli attributi vibrazione.
 */
internal object CallRingerPolicy {
    /**
     * Ordine dei candidati: `getDefaultUri(TYPE_RINGTONE)` per primo cosi' il
     * player di sistema risolve la suoneria utente senza passare da URI
     * potenzialmente bloccati su MIUI/HyperOS (app Temi, dual-SIM).
     */
    fun ringtoneCandidates(
        defaultUri: Uri?,
        actualUri: Uri?,
        alarmUri: Uri?,
        notificationUri: Uri?,
    ): List<Uri> = listOfNotNull(defaultUri, actualUri, alarmUri, notificationUri).distinct()

    fun shouldUseVibrationAttributes(sdkInt: Int): Boolean = sdkInt >= Build.VERSION_CODES.TIRAMISU
}

/**
 * Suoneria e vibrazione delle chiamate.
 *
 * Suona la suoneria SCELTA DALL'UTENTE nelle impostazioni di sistema, non un
 * file nostro: è il suono che la persona riconosce come "qualcuno mi sta
 * chiamando", e sostituirlo con qualcosa di inventato peggiora la cosa invece di
 * caratterizzarla.
 *
 * Rispetta la modalità del telefono: in silenzioso non suona, in vibrazione
 * vibra soltanto. Lo fa via AudioManager.ringerMode invece di affidarsi al
 * canale di notifica, perché il canale è deliberatamente muto — la suoneria va
 * fermata nell'istante esatto in cui la chiamata finisce, e un suono legato al
 * canale non offre quel controllo.
 */
@Singleton
class CallRinger @Inject constructor(
    @ApplicationContext private val context: Context,
    private val wsClient: NostrWebSocketClient,
) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val audio = context.getSystemService(AudioManager::class.java)
    private var ringtone: Ringtone? = null
    private var mediaPlayer: MediaPlayer? = null
    private var tone: ToneGenerator? = null
    private var ringWakeLock: PowerManager.WakeLock? = null
    private var focusRequest: AudioFocusRequest? = null
    private var ringLoopJob: Job? = null
    @Volatile private var lockedRingActive = false

    private val vibrator: Vibrator? by lazy {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Vibrator::class.java)
        }
    }

    /** Chiamata in arrivo: suoneria di sistema in loop più vibrazione. */
    @Synchronized
    fun startIncoming(
        maxDurationMs: Long = DEFAULT_MAX_RING_MS,
        isLockedFallback: Boolean = false,
    ) {
        stop()
        val safeMaxMs = maxDurationMs.coerceAtLeast(RING_WATCHDOG_MS)
        lockedRingActive = isLockedFallback
        acquireWakeLock(safeMaxMs)

        val modo = audio?.ringerMode ?: AudioManager.RINGER_MODE_NORMAL
        wsClient.logRelay(LOG_TAG, "start mode=$modo locked=$isLockedFallback")
        if (modo != AudioManager.RINGER_MODE_SILENT) vibra()
        if (modo == AudioManager.RINGER_MODE_NORMAL) {
            requestRingAudioFocus()
            val candidates = CallRingerPolicy.ringtoneCandidates(
                defaultUri = runCatching { RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE) }.getOrNull(),
                actualUri = runCatching { RingtoneManager.getActualDefaultRingtoneUri(context, RingtoneManager.TYPE_RINGTONE) }.getOrNull(),
                alarmUri = runCatching { RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM) }.getOrNull(),
                notificationUri = runCatching { RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION) }.getOrNull(),
            )
            if (!playWithRingtone(candidates) && !playWithMediaPlayer(candidates)) {
                Log.w(TAG, "all ringtone candidates failed (count=${candidates.size})")
                wsClient.logRelay(LOG_TAG, "all ringtone candidates failed count=${candidates.size}")
            }
        }

        ringLoopJob = scope.launch {
            var elapsed = 0L
            while (isActive && elapsed < safeMaxMs) {
                val wait = minOf(RING_WATCHDOG_MS, safeMaxMs - elapsed)
                delay(wait)
                elapsed += wait
                ensureRingtoneLooping()
            }
            if (isActive) {
                wsClient.logRelay(LOG_TAG, "max duration reached ${safeMaxMs}ms -> stop")
                stop()
            }
        }
    }

    /** Ferma la suoneria solo se avviata come fallback di chiamata bloccata/timeout. */
    fun stopIfLockedFallback() {
        if (lockedRingActive) stop()
    }

    /**
     * Chiamata in uscita: tono di libero.
     *
     * Serve a dire che sta succedendo qualcosa. Senza, fra il tocco e la
     * risposta ci sono secondi di silenzio totale in cui l'unica ipotesi
     * ragionevole è che l'app si sia rotta.
     */
    @Synchronized
    fun startOutgoing() {
        stop()
        runCatching {
            tone = ToneGenerator(AudioManager.STREAM_VOICE_CALL, 60).apply {
                startTone(ToneGenerator.TONE_SUP_RINGTONE)
            }
        }
    }

    /** Silenzio. Idempotente: la chiamata può finire da più strade insieme. */
    @Synchronized
    fun stop() {
        try {
            ringLoopJob?.cancel()
            ringLoopJob = null
            lockedRingActive = false
            runCatching { ringtone?.stop() }
            ringtone = null
            runCatching { mediaPlayer?.stop() }
            runCatching { mediaPlayer?.release() }
            mediaPlayer = null
            runCatching { tone?.stopTone() }
            runCatching { tone?.release() }
            tone = null
            runCatching { vibrator?.cancel() }
            focusRequest?.let { req ->
                runCatching { audio?.abandonAudioFocusRequest(req) }
            }
            focusRequest = null
        } finally {
            runCatching { ringWakeLock?.takeIf { it.isHeld }?.release() }
            ringWakeLock = null
        }
    }

    @Synchronized
    private fun ensureRingtoneLooping() {
        val current = ringtone ?: return
        val stopped = runCatching { !current.isPlaying }.getOrDefault(false)
        if (stopped) {
            runCatching { current.play() }
                .onSuccess { wsClient.logRelay(LOG_TAG, "watchdog restarted ringtone") }
                .onFailure { Log.w(TAG, "ringtone restart failed: ${it.message}") }
        }
    }

    private fun acquireWakeLock(maxDurationMs: Long) {
        runCatching {
            val pm = context.getSystemService(PowerManager::class.java) ?: return
            ringWakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG)?.apply {
                setReferenceCounted(false)
                acquire(maxDurationMs + WAKE_LOCK_EXTRA_MS)
            }
        }.onFailure {
            Log.w(TAG, "ring wake lock failed: ${it.message}")
            wsClient.logRelay(LOG_TAG, "wakelock failed: ${it::class.java.simpleName}")
        }
    }

    private fun requestRingAudioFocus() {
        runCatching {
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(ringAudioAttributes())
                .setAcceptsDelayedFocusGain(false)
                .build()
            audio?.requestAudioFocus(req)
            focusRequest = req
        }.onFailure {
            Log.w(TAG, "audio focus request failed: ${it.message}")
            wsClient.logRelay(LOG_TAG, "audio focus failed: ${it::class.java.simpleName}")
        }
    }

    private fun playWithRingtone(candidates: List<Uri>): Boolean {
        val attrs = ringAudioAttributes()
        candidates.forEachIndexed { index, uri ->
            val started = runCatching {
                val r = RingtoneManager.getRingtone(context, uri) ?: return@runCatching false
                r.audioAttributes = attrs
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) r.isLooping = true
                r.play()
                ringtone = r
                true
            }.onFailure {
                Log.w(TAG, "ringtone candidate $index failed: ${it.message}")
                wsClient.logRelay(LOG_TAG, "ringtone[$index] failed: ${it::class.java.simpleName}")
            }.getOrDefault(false)
            if (started) {
                wsClient.logRelay(LOG_TAG, "started ringtone[$index]")
                return true
            }
        }
        return false
    }

    private fun playWithMediaPlayer(candidates: List<Uri>): Boolean {
        val attrs = ringAudioAttributes()
        candidates.forEachIndexed { index, uri ->
            var player: MediaPlayer? = null
            val started = runCatching {
                player = MediaPlayer().apply {
                    setAudioAttributes(attrs)
                    setDataSource(context, uri)
                    isLooping = true
                    prepare()
                    start()
                }
                mediaPlayer = player
                true
            }.onFailure {
                runCatching { player?.release() }
                Log.w(TAG, "mediaPlayer candidate $index failed: ${it.message}")
                wsClient.logRelay(LOG_TAG, "mediaplayer[$index] failed: ${it::class.java.simpleName}")
            }.getOrDefault(false)
            if (started) {
                wsClient.logRelay(LOG_TAG, "started mediaplayer[$index]")
                return true
            }
        }
        return false
    }

    private fun ringAudioAttributes(): AudioAttributes =
        AudioAttributes.Builder()
            // USAGE_NOTIFICATION_RINGTONE instrada sull'altoparlante della suoneria
            // e la fa rispettare dal Non disturbare, cosa che USAGE_MEDIA non fa.
            .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()

    private fun vibra() {
        val v = vibrator ?: return
        runCatching {
            // Pausa, colpo, pausa: ripete dall'indice 0 finché non si annulla.
            val pattern = longArrayOf(0, 800, 1000)
            val effect = VibrationEffect.createWaveform(pattern, 0)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                CallRingerPolicy.shouldUseVibrationAttributes(Build.VERSION.SDK_INT)
            ) {
                val attrs = VibrationAttributes.Builder()
                    .setUsage(VibrationAttributes.USAGE_RINGTONE)
                    .build()
                v.vibrate(effect, attrs)
            } else {
                @Suppress("DEPRECATION")
                v.vibrate(effect, ringAudioAttributes())
            }
        }.onFailure {
            Log.w(TAG, "vibrate failed: ${it.message}")
            wsClient.logRelay(LOG_TAG, "vibrate failed: ${it::class.java.simpleName}")
        }
    }

    companion object {
        private const val TAG = "CallRinger"
        private const val LOG_TAG = "call-ringer"
        private const val WAKE_LOCK_TAG = "flectos:call_ring"
        private const val WAKE_LOCK_EXTRA_MS = 5_000L
        const val DEFAULT_MAX_RING_MS = 65_000L
        const val LOCKED_FALLBACK_MAX_RING_MS = 35_000L
        private const val RING_WATCHDOG_MS = 1_500L
    }
}
