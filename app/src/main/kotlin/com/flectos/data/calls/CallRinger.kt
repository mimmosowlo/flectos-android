package com.flectos.data.calls

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.Ringtone
import android.media.RingtoneManager
import android.media.ToneGenerator
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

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
) {

    private val audio = context.getSystemService(AudioManager::class.java)
    private var ringtone: Ringtone? = null
    private var tone: ToneGenerator? = null

    private val vibrator: Vibrator? by lazy {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Vibrator::class.java)
        }
    }

    /** Chiamata in arrivo: suoneria di sistema in loop più vibrazione. */
    fun startIncoming() {
        stop()
        val modo = audio?.ringerMode ?: AudioManager.RINGER_MODE_NORMAL
        if (modo != AudioManager.RINGER_MODE_SILENT) vibra()
        if (modo != AudioManager.RINGER_MODE_NORMAL) return

        runCatching {
            val uri = RingtoneManager.getActualDefaultRingtoneUri(context, RingtoneManager.TYPE_RINGTONE)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
                ?: return
            ringtone = RingtoneManager.getRingtone(context, uri)?.apply {
                audioAttributes = AudioAttributes.Builder()
                    // USAGE_RING la instrada sull'altoparlante della suoneria e la
                    // fa rispettare dal Non disturbare, cosa che USAGE_MEDIA non fa.
                    .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) isLooping = true
                play()
            }
        }
    }

    /**
     * Chiamata in uscita: tono di libero.
     *
     * Serve a dire che sta succedendo qualcosa. Senza, fra il tocco e la
     * risposta ci sono secondi di silenzio totale in cui l'unica ipotesi
     * ragionevole è che l'app si sia rotta.
     */
    fun startOutgoing() {
        stop()
        runCatching {
            tone = ToneGenerator(AudioManager.STREAM_VOICE_CALL, 60).apply {
                startTone(ToneGenerator.TONE_SUP_RINGTONE)
            }
        }
    }

    /** Silenzio. Idempotente: la chiamata può finire da più strade insieme. */
    fun stop() {
        runCatching { ringtone?.stop() }
        ringtone = null
        runCatching { tone?.stopTone() }
        runCatching { tone?.release() }
        tone = null
        runCatching { vibrator?.cancel() }
    }

    private fun vibra() {
        val v = vibrator ?: return
        runCatching {
            // Pausa, colpo, pausa: ripete dall'indice 0 finché non si annulla.
            val pattern = longArrayOf(0, 800, 1000)
            v.vibrate(VibrationEffect.createWaveform(pattern, 0))
        }
    }
}
