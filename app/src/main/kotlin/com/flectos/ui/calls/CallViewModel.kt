package com.flectos.ui.calls

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flectos.data.local.CallSettings
import com.flectos.data.local.CallSettingsRepository
import com.flectos.data.local.ContactDao
import com.flectos.data.local.ProfileDao
import com.flectos.data.calls.AudioOut
import com.flectos.data.calls.CallAudioRouter
import com.flectos.domain.DisplayNameResolver
import com.flectos.domain.calls.CallManager
import com.flectos.domain.calls.NipAC
import com.flectos.domain.calls.WebRtcFactory
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.webrtc.EglBase
import javax.inject.Inject

@HiltViewModel
class CallViewModel @Inject constructor(
    private val calls: CallManager,
    private val webrtc: WebRtcFactory,
    private val audioRouter: CallAudioRouter,
    settingsRepository: CallSettingsRepository,
    private val profileDao: dagger.Lazy<ProfileDao>,
    private val contactDao: dagger.Lazy<ContactDao>,
    private val pushSettings: com.flectos.data.push.PushSettings,
) : ViewModel() {

    val state = calls.state
    val localVideo = calls.localVideo
    val remoteTrack = calls.remoteTrack

    /** Uscite audio disponibili e quella in uso. */
    val audioDevices = audioRouter.devices
    val audioSelected = audioRouter.selected

    /** Contesto EGL condiviso: i renderer devono usare lo stesso della factory,
     *  o le tracce non si disegnano. */
    val eglBaseContext: EglBase.Context get() = webrtc.eglBase.eglBaseContext

    /** Vero se il dispositivo espone almeno due fotocamere (frontale + posteriore). */
    val hasMultipleCameras: Boolean get() = webrtc.hasMultipleCameras()

    private val _peerName = MutableStateFlow("")
    val peerName: StateFlow<String> = _peerName.asStateFlow()

    /**
     * Notifiche impostate su "non mostrare niente": sopra il blocco del telefono la
     * schermata di chiamata È una notifica, e deve tacere il nome come fa quella
     * (CallNotifier.nomeVisibile). Chi ha il telefono in mano senza saperlo
     * sbloccare vede che c'è una chiamata, non chi chiama.
     */
    fun nascondiNomeSopraBlocco(): Boolean =
        pushSettings.content.value == com.flectos.data.push.NotificationContent.NOTHING

    /** Serve alla UI per decidere se mostrare i pulsanti di chiamata: con le
     *  chiamate spente non devono comparire affatto. */
    val settings: StateFlow<CallSettings> = settingsRepository.settings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CallSettings())

    init {
        // Il nome si risolve dal database LOCALE, mai da un relay. Andare a
        // chiedere il profilo mentre squilla ritarderebbe lo squillo e aprirebbe
        // una connessione verso relay scelti da chi chiama. Senza dati locali
        // resta l'npub abbreviata, che è corretta e non spoofabile.
        calls.state
            .map { it.peerPubkey }
            .distinctUntilChanged()
            .onEach { pubkey ->
                _peerName.value = if (pubkey == null) "" else resolveName(pubkey)
            }
            .launchIn(viewModelScope)
    }

    private suspend fun resolveName(pubkey: String): String {
        val nickname = runCatching { contactDao.get().getContactOnce(pubkey)?.nickname }.getOrNull()
        val profile = runCatching { profileDao.get().getProfileOnce(pubkey) }.getOrNull()
        return DisplayNameResolver.resolve(nickname, profile, pubkey)
    }

    fun startCall(peerPubkey: String, video: Boolean) {
        viewModelScope.launch {
            calls.startCall(peerPubkey, if (video) NipAC.CallType.VIDEO else NipAC.CallType.VOICE)
        }
    }

    fun accept() = viewModelScope.launch { calls.accept() }

    fun reject() = viewModelScope.launch { calls.reject() }

    fun hangup() = viewModelScope.launch { calls.hangup() }

    fun toggleMic() = calls.toggleMic()

    fun toggleCamera() = calls.toggleCamera()

    fun switchCamera() = calls.switchCamera()

    fun toggleSpeaker() = audioRouter.toggleSpeaker()

    fun selectAudioDevice(out: AudioOut) = audioRouter.select(out)

    /** Da chiamare all'apertura del menu: cuffie e Bluetooth vanno e vengono. */
    fun refreshAudioDevices() = audioRouter.aggiornaDispositivi()

    fun dismissError() = calls.dismissError()

    fun proceedWithoutRelay() = viewModelScope.launch { calls.proceedWithoutRelay() }

    fun dismissRelayBlocked() = calls.dismissRelayBlocked()
}
