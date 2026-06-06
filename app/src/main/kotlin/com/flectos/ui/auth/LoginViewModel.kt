package com.flectos.ui.auth

import android.content.Intent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flectos.domain.crypto.AmberSignerUtil
import com.flectos.domain.crypto.KeyManager
import com.flectos.domain.crypto.KeyPair
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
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
}

@HiltViewModel
class LoginViewModel @Inject constructor(
    private val keyManager: KeyManager
) : ViewModel() {

    private val _uiState = MutableStateFlow<LoginUiState>(LoginUiState.Idle)
    val uiState: StateFlow<LoginUiState> = _uiState.asStateFlow()

    private val _isLoggedIn = MutableStateFlow(keyManager.hasKeys())
    val isLoggedIn: StateFlow<Boolean> = _isLoggedIn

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
}
