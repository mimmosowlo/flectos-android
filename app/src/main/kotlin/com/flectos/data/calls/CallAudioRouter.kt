package com.flectos.data.calls

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Dove esce l'audio della chiamata: capsula auricolare o altoparlante.
 *
 * In videochiamata il vivavoce è sempre acceso e non si può spegnere: il
 * telefono è davanti agli occhi, non all'orecchio, e spegnerlo lascerebbe la
 * voce in un altoparlante che nessuno ha vicino. In chiamata vocale invece è una
 * scelta dell'utente, che cambia più volte nella stessa conversazione.
 */
@Singleton
class CallAudioRouter @Inject constructor(
    @ApplicationContext private val context: Context,
) {

    private val audio = context.getSystemService(AudioManager::class.java)

    private val _speakerOn = MutableStateFlow(false)
    val speakerOn: StateFlow<Boolean> = _speakerOn.asStateFlow()

    /** Vero quando il vivavoce non è una scelta: videochiamata. */
    private var bloccatoSuVivavoce = false

    val speakerBloccato: Boolean get() = bloccatoSuVivavoce

    /**
     * Prepara l'audio per una chiamata.
     *
     * MODE_IN_COMMUNICATION non è cosmetico: senza, la voce esce a volume media
     * invece che a volume chiamata, e la cancellazione d'eco hardware non entra
     * mai in funzione — in vivavoce l'altro sente sé stesso.
     */
    fun start(video: Boolean) {
        bloccatoSuVivavoce = video
        runCatching { audio?.mode = AudioManager.MODE_IN_COMMUNICATION }
        applica(video)
    }

    /** Ignorata in videochiamata: là il vivavoce non è negoziabile. */
    fun setSpeaker(on: Boolean) {
        if (bloccatoSuVivavoce) return
        applica(on)
    }

    fun toggle() = setSpeaker(!_speakerOn.value)

    fun stop() {
        bloccatoSuVivavoce = false
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                audio?.clearCommunicationDevice()
            } else {
                @Suppress("DEPRECATION")
                audio?.isSpeakerphoneOn = false
            }
            audio?.mode = AudioManager.MODE_NORMAL
        }
        _speakerOn.value = false
    }

    private fun applica(on: Boolean) {
        val am = audio ?: return
        val riuscito = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                // setSpeakerphoneOn è deprecata dall'API 31 e su alcuni device
                // recenti non ha più effetto: la strada buona è scegliere il
                // dispositivo di comunicazione.
                val tipo = if (on) AudioDeviceInfo.TYPE_BUILTIN_SPEAKER else AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
                val device = am.availableCommunicationDevices.firstOrNull { it.type == tipo }
                if (device != null) am.setCommunicationDevice(device) else am.clearCommunicationDevice()
            } else {
                @Suppress("DEPRECATION")
                am.isSpeakerphoneOn = on
            }
            true
        }.getOrElse {
            Log.w(TAG, "instradamento audio non applicato: ${it.message}")
            false
        }
        // Lo stato mostrato segue ciò che il sistema ha accettato, non ciò che
        // abbiamo chiesto: un interruttore che si accende senza che l'audio si
        // sposti è lo stesso genere di bugia dell'indicatore di relay.
        if (riuscito) _speakerOn.value = on
    }

    private companion object {
        const val TAG = "CallAudio"
    }
}
