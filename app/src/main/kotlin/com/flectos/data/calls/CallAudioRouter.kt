package com.flectos.data.calls

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton
import com.flectos.R

/** Un'uscita audio selezionabile durante la chiamata. */
data class AudioOut(
    /** Id del dispositivo di sistema; -1 per le voci sintetiche del percorso legacy. */
    val id: Int,
    val type: Int,
    val label: String,
) {
    val isSpeaker: Boolean get() = type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
}

/**
 * Dove esce l'audio della chiamata.
 *
 * Il vivavoce non è un interruttore a due stati: fra capsula e altoparlante
 * possono esserci cuffie a filo, un auricolare Bluetooth, un apparecchio
 * acustico. Ridurre tutto a "acceso/spento" significa che chi ha le cuffie
 * collegate non ha modo di dire dove vuole sentire.
 *
 * Regola di partenza: se c'è un dispositivo esterno collegato vince quello — è
 * il motivo per cui l'utente l'ha collegato. Altrimenti si parte
 * dall'altoparlante in videochiamata (il telefono è davanti agli occhi, non
 * all'orecchio) e dalla capsula in chiamata vocale. Da lì in poi la scelta è
 * dell'utente, video compreso: imporre l'altoparlante a chi ha appena messo le
 * cuffie sarebbe un dispetto, non una funzione.
 */
@Singleton
class CallAudioRouter @Inject constructor(
    @ApplicationContext private val context: Context,
) {

    private val audio = context.getSystemService(AudioManager::class.java)

    /**
     * La richiesta di fuoco audio, costruita una volta.
     *
     * `AUDIOFOCUS_GAIN_TRANSIENT` è quello che si chiede per una conversazione:
     * temporaneo (chi ascoltava musica la riprende quando la chiamata finisce) e
     * con `setWillPauseWhenDucked`, cioè se qualcuno vuole abbassarci preferiamo
     * che si fermi — una voce abbassata a metà è incomprensibile.
     *
     * `USAGE_VOICE_COMMUNICATION` non è decorativo: è l'attributo che il sistema
     * legge per instradare la voce sulla capsula invece che sull'altoparlante
     * multimediale.
     */
    private val focusRequest: AudioFocusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
        )
        .setWillPauseWhenDucked(true)
        .setOnAudioFocusChangeListener { stato ->
            val nome = when (stato) {
                AudioManager.AUDIOFOCUS_LOSS -> "perso"
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> "perso temporaneamente"
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> "da abbassare"
                AudioManager.AUDIOFOCUS_GAIN -> "riottenuto"
                else -> "stato $stato"
            }
            Log.i(TAG, "audio focus $nome (la chiamata continua)")
        }
        .build()

    private val _devices = MutableStateFlow<List<AudioOut>>(emptyList())
    /** Uscite disponibili adesso. Vuota fuori dalla chiamata. */
    val devices: StateFlow<List<AudioOut>> = _devices.asStateFlow()

    private val _selected = MutableStateFlow<AudioOut?>(null)
    val selected: StateFlow<AudioOut?> = _selected.asStateFlow()

    /**
     * L'utente ha scelto l'uscita a mano durante QUESTA chiamata.
     *
     * Da quel momento l'automatismo tace, fino a fine chiamata. Spostare
     * l'audio sotto le mani di chi l'ha appena messo dove voleva e' peggio del
     * problema che l'automatismo risolve.
     */
    private var sceltaManuale = false

    /**
     * Prepara l'audio per una chiamata.
     *
     * MODE_IN_COMMUNICATION è il presupposto di tutto il resto: senza, la voce
     * esce a volume media invece che a volume chiamata e la cancellazione d'eco
     * hardware non entra mai in funzione — in vivavoce l'altro sente sé stesso.
     *
     * L'AUDIO FOCUS va chiesto nello stesso momento, e non era mai stato chiesto.
     * Non è una formalità: è il modo con cui si dice al sistema (e alle altre app)
     * che l'audio in corso è una conversazione. Senza, una notifica sonora o una
     * app musicale che riprende non hanno motivo di abbassarsi né di fermarsi, e
     * su alcuni dispositivi il modo `IN_COMMUNICATION` viene riportato a `NORMAL`
     * da chi arriva dopo — con la conseguenza che l'instradamento su capsula e la
     * cancellazione d'eco decadono a metà chiamata.
     *
     * Sul fuoco perso non si fa nulla, ed è una scelta: una chiamata non si mette
     * in pausa. Lo si annota soltanto, perché se qualcuno segnala "l'audio si è
     * abbassato a metà conversazione" la causa è quasi sempre questa, e senza una
     * riga di log non ci sarebbe modo di saperlo.
     */
    fun start(video: Boolean) {
        runCatching { audio?.mode = AudioManager.MODE_IN_COMMUNICATION }
        richiediFuoco()
        sceltaManuale = false
        aggiornaDispositivi()
        applica(video)
    }

    private fun richiediFuoco() {
        val am = audio ?: return
        runCatching { am.requestAudioFocus(focusRequest) }.onFailure {
            Log.w(TAG, "audio focus non concesso: ${it.message}")
        }
    }

    /**
     * Ricalcola l'uscita quando cambia cosa c'e' DA GUARDARE.
     *
     * La regola: vivavoce se sullo schermo c'e' un video — nostro o suo —
     * capsula se non c'e' nessun video. Serve perche' una chiamata puo' passare
     * da voce a video e viceversa a meta': prima l'uscita veniva decisa una
     * volta sola all'avvio, e spenta la fotocamera l'audio restava in vivavoce.
     *
     * Due cose la fermano, ed e' giusto:
     *   - una scelta manuale dell'utente, che vince per il resto della chiamata;
     *   - un dispositivo esterno collegato, che vince su tutto (vedi applica).
     */
    fun retarget(videoSulloSchermo: Boolean) {
        if (sceltaManuale) return
        if (_devices.value.isEmpty()) return
        applica(videoSulloSchermo)
    }

    /** Sceglie l'uscita giusta per lo stato video corrente. Cuffie e simili
     *  battono sia capsula sia altoparlante: chi le ha collegate ha gia' detto
     *  dove vuole l'audio. */
    private fun applica(video: Boolean) {
        val scelta = _devices.value.let { lista ->
            lista.firstOrNull { esterno(it.type) }
                ?: lista.firstOrNull { if (video) it.isSpeaker else it.type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE }
                ?: lista.firstOrNull()
        }
        if (scelta == null) {
            _selected.value = null
            return
        }
        // Gia' li': non si tocca il sistema per nulla.
        if (scelta.id == _selected.value?.id) return
        applicaSelezione(scelta)
    }

    /** Scelta esplicita dell'utente: da qui in poi l'automatismo non si muove piu'. */
    fun select(out: AudioOut) {
        sceltaManuale = true
        applicaSelezione(out)
    }

    private fun applicaSelezione(out: AudioOut) {
        val am = audio ?: return
        val riuscito = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val device = am.availableCommunicationDevices.firstOrNull { it.id == out.id }
                if (device != null) am.setCommunicationDevice(device) else am.clearCommunicationDevice()
            } else {
                // Sotto l'API 31 il sistema non espone una scelta esplicita: con
                // l'altoparlante spento l'audio segue da solo l'eventuale cuffia
                // collegata, che è il comportamento giusto in mancanza d'altro.
                @Suppress("DEPRECATION")
                am.isSpeakerphoneOn = out.isSpeaker
            }
            true
        }.getOrElse {
            Log.w(TAG, "instradamento audio non applicato: ${it.message}")
            false
        }
        // Lo stato mostrato segue ciò che il sistema ha ACCETTATO, non ciò che
        // abbiamo chiesto: un'uscita selezionata mentre l'audio resta dov'era è
        // lo stesso genere di bugia dell'indicatore di relay.
        if (riuscito) _selected.value = out
    }

    /** Scorciatoia per il caso più frequente: capsula ⇄ altoparlante. */
    fun toggleSpeaker() {
        val lista = _devices.value
        val target =
            if (_selected.value?.isSpeaker == true) {
                lista.firstOrNull { esterno(it.type) }
                    ?: lista.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE }
            } else {
                lista.firstOrNull { it.isSpeaker }
            }
        if (target != null) select(target)
    }

    fun stop() {
        sceltaManuale = false
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                audio?.clearCommunicationDevice()
            } else {
                @Suppress("DEPRECATION")
                audio?.isSpeakerphoneOn = false
            }
            audio?.mode = AudioManager.MODE_NORMAL
            // Restituire il fuoco e' cio' che fa ripartire la musica di chi
            // l'aveva messa in pausa accettando la chiamata.
            audio?.abandonAudioFocusRequest(focusRequest)
        }
        _devices.value = emptyList()
        _selected.value = null
    }

    /**
     * Rilegge l'elenco delle uscite. Va richiamata quando qualcosa può essere
     * cambiato — l'utente apre il menu, collega o stacca delle cuffie.
     */
    fun aggiornaDispositivi() {
        val am = audio
        if (am == null) {
            _devices.value = emptyList()
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val trovati = runCatching { am.availableCommunicationDevices }.getOrDefault(emptyList())
                // Uno stesso dispositivo può comparire due volte (per esempio un
                // auricolare visto sia come SCO sia come BLE): si tiene la prima
                // occorrenza per tipo, o l'elenco mostrerebbe doppioni identici.
                .distinctBy { it.type }
                .map { AudioOut(it.id, it.type, etichetta(it.type, it.productName?.toString())) }
            _devices.value = trovati
            // Il dispositivo selezionato può essere sparito (cuffie staccate):
            // in quel caso il sistema ha già instradato altrove e lo stato
            // mostrato deve seguirlo.
            val attuale = runCatching { am.communicationDevice }.getOrNull()
            _selected.value = trovati.firstOrNull { it.id == attuale?.id }
                ?: trovati.firstOrNull { it.type == attuale?.type }
                ?: _selected.value?.takeIf { s -> trovati.any { it.id == s.id } }
        } else {
            // Percorso legacy: le uniche due voci che si possono davvero imporre.
            @Suppress("DEPRECATION")
            val speakerAcceso = runCatching { am.isSpeakerphoneOn }.getOrDefault(false)
            val lista = listOf(
                AudioOut(-1, AudioDeviceInfo.TYPE_BUILTIN_EARPIECE, context.getString(R.string.call_audio_earpiece)),
                AudioOut(-2, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, context.getString(R.string.call_audio_speaker)),
            )
            _devices.value = lista
            _selected.value = if (speakerAcceso) lista[1] else lista[0]
        }
    }

    private fun esterno(type: Int): Boolean = when (type) {
        AudioDeviceInfo.TYPE_WIRED_HEADSET,
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
        AudioDeviceInfo.TYPE_USB_HEADSET,
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
        AudioDeviceInfo.TYPE_BLE_HEADSET,
        AudioDeviceInfo.TYPE_HEARING_AID -> true
        else -> false
    }

    private fun etichetta(type: Int, nome: String?): String = when (type) {
        AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> context.getString(R.string.call_audio_earpiece)
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> context.getString(R.string.call_audio_speaker)
        AudioDeviceInfo.TYPE_WIRED_HEADSET,
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> context.getString(R.string.call_audio_headset)
        AudioDeviceInfo.TYPE_USB_HEADSET -> context.getString(R.string.call_audio_usb_headset)
        AudioDeviceInfo.TYPE_HEARING_AID -> context.getString(R.string.call_audio_hearing_aid)
        // Il nome del prodotto è quello che l'utente riconosce ("WF-1000XM5"),
        // molto più utile della parola "Bluetooth".
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
        AudioDeviceInfo.TYPE_BLE_HEADSET -> nome?.takeIf { it.isNotBlank() } ?: "Bluetooth"
        else -> nome?.takeIf { it.isNotBlank() } ?: context.getString(R.string.call_other_device)
    }

    private companion object {
        const val TAG = "CallAudio"
    }
}
