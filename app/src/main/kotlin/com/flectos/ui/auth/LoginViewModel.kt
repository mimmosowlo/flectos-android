package com.flectos.ui.auth

import android.content.Intent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flectos.domain.crypto.AmberSignerUtil
import com.flectos.domain.crypto.KeyManager
import com.flectos.domain.crypto.KeyPair
import com.flectos.domain.crypto.Nip46SignerManager
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

sealed interface LoginUiState {
    object Idle : LoginUiState
    object Loading : LoginUiState
    data class LaunchAmberIntent(val intent: Intent) : LoginUiState
    data class ShowNewIdentity(val keyPair: KeyPair, val nsec: String) : LoginUiState
    data class Success(val keyPair: KeyPair) : LoginUiState
    data class Error(val message: String) : LoginUiState
    /** Mostra QR + bottone copia per il flusso nostrconnect://. */
    data class NostrConnectUri(val uri: String) : LoginUiState
}

@HiltViewModel
class LoginViewModel @Inject constructor(
    private val keyManager: KeyManager,
    private val nip46Signer: Nip46SignerManager
) : ViewModel() {

    private val _uiState = MutableStateFlow<LoginUiState>(LoginUiState.Idle)
    val uiState: StateFlow<LoginUiState> = _uiState.asStateFlow()

    private val _isLoggedIn = MutableStateFlow(keyManager.hasKeys())
    val isLoggedIn: StateFlow<Boolean> = _isLoggedIn

    /** Emette l'auth_url quando il bunker chiede approvazione interattiva. */
    private val _authUrlEvent = MutableSharedFlow<String>(extraBufferCapacity = 2)
    val authUrlEvent: SharedFlow<String> = _authUrlEvent.asSharedFlow()

    fun generateNewKeys() {
        viewModelScope.launch {
            _uiState.value = LoginUiState.Loading
            runCatching { keyManager.generateAndSave() }
                .onSuccess { kp ->
                    val nsec = runCatching {
                        Bech32Helper.encodeNsec(kp.privateKeyHex!!)
                    }.getOrElse { kp.privateKeyHex ?: "" }
                    _uiState.value = LoginUiState.ShowNewIdentity(kp, nsec)
                }
                .onFailure { _uiState.value = LoginUiState.Error(it.message ?: "Errore generazione chiavi") }
        }
    }

    fun confirmIdentitySaved() {
        val current = _uiState.value
        if (current is LoginUiState.ShowNewIdentity) {
            _uiState.value = LoginUiState.Success(current.keyPair)
            _isLoggedIn.value = true
        }
    }

    fun importKey(input: String) {
        viewModelScope.launch {
            _uiState.value = LoginUiState.Loading
            runCatching { keyManager.importPrivateKey(input.trim()) }
                .onSuccess { _uiState.value = LoginUiState.Success(it); _isLoggedIn.value = true }
                .onFailure { _uiState.value = LoginUiState.Error(it.message ?: "Chiave non valida") }
        }
    }

    fun requestAmberLogin() {
        _uiState.value = LoginUiState.LaunchAmberIntent(
            AmberSignerUtil.buildGetPublicKeyIntent()
        )
    }

    fun onAmberResult(resultData: Intent?) {
        viewModelScope.launch {
            val pubkey = AmberSignerUtil.extractPublicKey(resultData)
            // SECURITY: validazione esplicita del formato pubkey (deve essere 64 hex
            // lowercase). Un signer malevolo potrebbe restituire qualsiasi stringa,
            // inclusi prefissi npub mal-decodificati.
            if (pubkey.isNullOrBlank() || !pubkey.matches(Regex("^[0-9a-f]{64}$"))) {
                _uiState.value = LoginUiState.Error("Amber non ha restituito una pubkey valida")
                return@launch
            }
            val signerPackage = AmberSignerUtil.extractSignerPackage(resultData)
                ?: AmberSignerUtil.PACKAGE_NAME
            // SECURITY: saveAmberLogin lancia SecurityException se il signerPackage
            // non è nell'allowlist o non è effettivamente installato → bocca il login.
            runCatching { keyManager.saveAmberLogin(pubkey, signerPackage) }
                .onSuccess { _uiState.value = LoginUiState.Success(it); _isLoggedIn.value = true }
                .onFailure { _uiState.value = LoginUiState.Error(it.message ?: "Errore salvataggio Amber") }
        }
    }

    fun clearError() {
        _uiState.value = LoginUiState.Idle
    }

    // ── NIP-46 bunker:// ──────────────────────────────────────────────────────

    fun connectBunker(input: String) {
        viewModelScope.launch {
            _uiState.value = LoginUiState.Loading
            // Forwarda auth_url events alla UI per aprire il browser durante la connessione.
            val authJob = launch {
                nip46Signer.authUrl.collect { url -> _authUrlEvent.emit(url) }
            }
            runCatching { nip46Signer.connectBunker(input) }
                .onSuccess { pubkey ->
                    authJob.cancel()
                    val kp = KeyPair(publicKeyHex = pubkey, privateKeyHex = null)
                    _uiState.value = LoginUiState.Success(kp)
                    _isLoggedIn.value = true
                }
                .onFailure { e ->
                    authJob.cancel()
                    _uiState.value = LoginUiState.Error(e.message ?: "Connessione bunker fallita")
                }
        }
    }

    // ── NIP-46 nostrconnect:// ────────────────────────────────────────────────

    fun startNostrConnect() {
        viewModelScope.launch {
            _uiState.value = LoginUiState.Loading
            runCatching { nip46Signer.startNostrConnect() }
                .onSuccess { (uri, pubkeyDeferred) ->
                    _uiState.value = LoginUiState.NostrConnectUri(uri)
                    // Aspetta il signer in background
                    launch {
                        runCatching { pubkeyDeferred.await() }
                            .onSuccess { pubkey ->
                                val kp = KeyPair(publicKeyHex = pubkey, privateKeyHex = null)
                                _uiState.value = LoginUiState.Success(kp)
                                _isLoggedIn.value = true
                            }
                            .onFailure { e ->
                                if (_uiState.value is LoginUiState.NostrConnectUri) {
                                    _uiState.value = LoginUiState.Error(
                                        e.message ?: "Connessione nostrconnect fallita"
                                    )
                                }
                            }
                    }
                }
                .onFailure { e ->
                    _uiState.value = LoginUiState.Error(e.message ?: "Errore avvio nostrconnect")
                }
        }
    }
}
