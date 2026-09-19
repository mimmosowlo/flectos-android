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
     */
    fun start(video: Boolean) {
        runCatching { audio?.mode = AudioManager.MODE_IN_COMMUNICATION }
        sceltaManuale = false
        aggiornaDispositivi()
        applica(video)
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
                AudioOut(-1, AudioDeviceInfo.TYPE_BUILTIN_EARPIECE, "Auricolare"),
                AudioOut(-2, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, "Vivavoce"),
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
        AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "Auricolare"
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "Vivavoce"
        AudioDeviceInfo.TYPE_WIRED_HEADSET,
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "Cuffie"
        AudioDeviceInfo.TYPE_USB_HEADSET -> "Cuffie USB"
        AudioDeviceInfo.TYPE_HEARING_AID -> "Apparecchio acustico"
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
