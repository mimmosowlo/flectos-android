package com.flectos.ui.auth

import android.content.Context
import android.content.Intent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flectos.domain.crypto.AmberSignerUtil
import com.flectos.data.repository.AccountsRepository
import com.flectos.domain.crypto.KeyManager
import com.flectos.domain.crypto.KeyPair
import com.flectos.domain.crypto.Nip46SignerManager
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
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
    @ApplicationContext private val context: Context,
    private val keyManager: KeyManager,
    private val nip46Signer: Nip46SignerManager,
    private val accountsRepository: AccountsRepository,
) : ViewModel() {

    private val _uiState = MutableStateFlow<LoginUiState>(LoginUiState.Idle)
    val uiState: StateFlow<LoginUiState> = _uiState.asStateFlow()

    /**
     * Login riuscito: registra l'identità nel registro multi-account (snapshot
     * cifrato per lo switch) e sblocca. Chiamato da tutti i percorsi di login.
     */
    private fun onLoginSuccess(kp: KeyPair) {
        runCatching { accountsRepository.registerActive() }
        _uiState.value = LoginUiState.Success(kp)
        _isLoggedIn.value = true
    }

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
            onLoginSuccess(current.keyPair)
        }
    }

    fun importKey(input: String) {
        viewModelScope.launch {
            _uiState.value = LoginUiState.Loading
            runCatching { keyManager.importPrivateKey(input.trim()) }
                .onSuccess { onLoginSuccess(it) }
                .onFailure { _uiState.value = LoginUiState.Error(it.message ?: "Chiave non valida") }
        }
    }

    fun requestAmberLogin() {
        // Intent EXPLICITO verso un signer fidato e installato: era l'unico dei
        // quattro builder NIP-55 a partire implicito, quindi qualunque app che
        // registri lo schema `nostrsigner:` poteva rispondere al posto di Amber
        // proprio mentre l'utente sceglie la propria identità.
        val intent = AmberSignerUtil.buildGetPublicKeyIntentFor(context)
        if (intent == null) {
            _uiState.value = LoginUiState.Error(
                "Nessun signer NIP-55 riconosciuto è installato. Installa Amber per accedere così."
            )
            return
        }
        _uiState.value = LoginUiState.LaunchAmberIntent(intent)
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
                .onSuccess { onLoginSuccess(it) }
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
                    onLoginSuccess(KeyPair(publicKeyHex = pubkey, privateKeyHex = null))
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
                                onLoginSuccess(KeyPair(publicKeyHex = pubkey, privateKeyHex = null))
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
