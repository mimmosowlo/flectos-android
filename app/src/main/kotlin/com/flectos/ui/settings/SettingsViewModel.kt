package com.flectos.ui.settings

import android.app.NotificationManager
import android.content.Context
import androidx.biometric.BiometricManager
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flectos.data.local.BiometricRepository
import com.flectos.data.local.MessageDao
import com.flectos.data.local.RelayRepository
import com.flectos.data.local.ThemePreference
import com.flectos.data.local.ThemeRepository
import com.flectos.data.remote.NostrWebSocketClient
import com.flectos.data.remote.NostrWebSocketService
import com.flectos.data.remote.RelayStatus
import com.flectos.data.repository.ProfileRepository
import com.flectos.domain.crypto.Bech32
import com.flectos.domain.crypto.KeyManager
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

@HiltViewModel
class SettingsViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val relayRepository: RelayRepository,
    private val wsClient: NostrWebSocketClient,
    private val keyManager: KeyManager,
    private val messageDao: MessageDao,
    private val profileRepository: ProfileRepository,
    private val themeRepository: ThemeRepository,
    private val biometricRepository: BiometricRepository
) : ViewModel() {

    val relays: StateFlow<List<String>> = relayRepository.relays
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), RelayRepository.DEFAULT_RELAYS)

    val relayStatuses: StateFlow<Map<String, RelayStatus>> = wsClient.relayStatuses

    val themePreference: StateFlow<ThemePreference> = themeRepository.getTheme()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), ThemePreference.SYSTEM)

    fun setTheme(pref: ThemePreference) {
        viewModelScope.launch { themeRepository.setTheme(pref) }
    }

    val biometricEnabled: StateFlow<Boolean> = biometricRepository.isEnabled
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    /** True se il dispositivo supporta biometrica forte o PIN di sblocco. */
    val isBiometricAvailable: Boolean by lazy {
        val mgr = BiometricManager.from(context)
        mgr.canAuthenticate(
            BiometricManager.Authenticators.BIOMETRIC_STRONG or
            BiometricManager.Authenticators.DEVICE_CREDENTIAL
        ) == BiometricManager.BIOMETRIC_SUCCESS
    }

    fun setBiometricEnabled(enabled: Boolean) {
        viewModelScope.launch { biometricRepository.setEnabled(enabled) }
    }

    val npub: String get() = runCatching {
        val pubkey = keyManager.getPublicKeyHex() ?: return@runCatching "—"
        Bech32.encode("npub", pubkey)
    }.getOrElse { "—" }

    fun addRelay(url: String) {
        viewModelScope.launch {
            relayRepository.addRelay(url)
            wsClient.updateRelays(relays.value + url)
        }
    }

    fun removeRelay(url: String) {
        viewModelScope.launch {
            relayRepository.removeRelay(url)
            wsClient.updateRelays(relays.value - url)
        }
    }

    fun resetRelays() {
        viewModelScope.launch {
            relayRepository.resetToDefaults()
            wsClient.updateRelays(RelayRepository.DEFAULT_RELAYS)
        }
    }

    val uploadServer: StateFlow<String> = relayRepository.uploadServer
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), RelayRepository.DEFAULT_UPLOAD_SERVER)

    fun setUploadServer(url: String) {
        viewModelScope.launch { runCatching { relayRepository.setUploadServer(url) } }
    }

    fun resetUploadServer() {
        viewModelScope.launch { relayRepository.resetUploadServer() }
    }

    /**
     * SECURITY: rimuovere identità + TUTTI gli artifatti residui.
     *  - chiavi: EncryptedSharedPreferences.clear()
     *  - connessioni websocket aperte: chiuse
     *  - Foreground Service: fermato (altrimenti continuerebbe a girare senza identità)
     *  - messaggi storici: cancellati dal DB (non più leggibili da chi prende il device)
     *  - notifiche residue: cancellate
     */
    fun logout(onDone: () -> Unit) {
        viewModelScope.launch {
            wsClient.disconnectAll()
            withContext(Dispatchers.IO) {
                messageDao.clearAll()
                // Anche i profili cachati vanno via col logout: contengono
                // nickname/picture URL/nip05 dei contatti dell'utente, ovvero
                // metadata che identificano la sua rete sociale.
                profileRepository.clearAll()
            }
            keyManager.clear()
            NostrWebSocketService.stop(context)
            (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
                .cancelAll()
            onDone()
        }
    }
}
