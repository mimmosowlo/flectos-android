package com.flectos.ui.auth

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flectos.R
import com.flectos.domain.crypto.AmberSignerUtil
import com.flectos.data.repository.AccountsRepository
import com.flectos.domain.crypto.KeyManager
import com.flectos.domain.crypto.KeyPair
import com.flectos.domain.crypto.Nip46SignerManager
import com.flectos.domain.crypto.PasskeyLoginResult
import com.flectos.domain.crypto.PasskeyManager
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

sealed interface LoginUiState {
    object Idle : LoginUiState
    object Loading : LoginUiState
    data class LaunchAmberIntent(val intent: Intent) : LoginUiState
    data class ShowNewIdentity(val keyPair: KeyPair, val nsec: String) : LoginUiState
    data class Success(val keyPair: KeyPair) : LoginUiState
    /**
     * Un errore da MOSTRARE, come riferimento a una stringa.
     *
     * Prima era `Error(message: String)`, riempito con `e.message ?: "frase
     * italiana"`: due difetti in una riga. Il primo e' che `e.message` e'
     * scritto per chi legge un log, e in un'app che parla due lingue resta
     * comunque in una sola. Il secondo e' che quel testo, essendo una stringa
     * gia' risolta, non si rilegge al cambio di lingua: un errore a schermo
     * resterebbe nella lingua di prima. Il sito ha pagato esattamente questo
     * difetto, e l'ha risolto con i descrittori in stato.
     *
     * Con un id di risorsa il testo si risolve al render, quindi segue la
     * lingua; il dettaglio tecnico va nel log, che e' il posto suo.
     */
    data class Error(@StringRes val messageRes: Int) : LoginUiState
    /** Mostra QR + bottone copia per il flusso nostrconnect://. */
    data class NostrConnectUri(val uri: String) : LoginUiState
}

@HiltViewModel
class LoginViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val keyManager: KeyManager,
    private val nip46Signer: Nip46SignerManager,
    private val accountsRepository: AccountsRepository,
    private val passkeyManager: PasskeyManager,
) : ViewModel() {

    val isPasskeySupported: Boolean get() = passkeyManager.isSupported

    private companion object {
        /**
         * Il tag dei log. Il dettaglio tecnico di un fallimento finisce qui, non
         * a schermo: e' scritto per chi indaga, e in una lingua sola.
         */
        const val TAG = "LoginViewModel"
    }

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
            runCatching { withContext(Dispatchers.Default) { keyManager.generateEphemeral() } }
                .onSuccess { kp ->
                    val nsec = runCatching {
                        Bech32Helper.encodeNsec(kp.privateKeyHex!!)
                    }.getOrElse { kp.privateKeyHex ?: "" }
                    _uiState.value = LoginUiState.ShowNewIdentity(kp, nsec)
                }
                .onFailure {
                    Log.w(TAG, "generazione chiavi fallita", it)
                    _uiState.value = LoginUiState.Error(R.string.auth_error_generate_keys)
                }
        }
    }

    fun confirmIdentitySaved() {
        val current = _uiState.value
        if (current is LoginUiState.ShowNewIdentity) {
            viewModelScope.launch {
                runCatching { withContext(Dispatchers.IO) { keyManager.saveGeneratedKeyPair(current.keyPair) } }
                    .onSuccess { onLoginSuccess(current.keyPair) }
                    .onFailure {
                        Log.w(TAG, "salvataggio nuova identità fallito", it)
                        _uiState.value = LoginUiState.Error(R.string.auth_error_generate_keys)
                    }
            }
        }
    }

    fun cancelNewIdentity() {
        if (_uiState.value is LoginUiState.ShowNewIdentity) {
            _uiState.value = LoginUiState.Idle
        }
    }

    fun importKey(input: String) {
        viewModelScope.launch {
            _uiState.value = LoginUiState.Loading
            runCatching { keyManager.importPrivateKey(input.trim()) }
                .onSuccess { onLoginSuccess(it) }
                .onFailure {
                    // Il dettaglio di `KeyManager` NON si mostra: e' prosa
                    // italiana scritta per chi legge un log, e «Chiave non
                    // valida» dice gia' tutto quello che l'utente puo' fare.
                    Log.w(TAG, "import chiave fallito", it)
                    _uiState.value = LoginUiState.Error(R.string.auth_error_invalid_key)
                }
        }
    }

    fun loginWithPasskey(activity: Activity) {
        viewModelScope.launch {
            _uiState.value = LoginUiState.Loading
            when (val res = passkeyManager.loginWithPasskey(activity)) {
                is PasskeyLoginResult.Success -> {
                    runCatching { keyManager.importPrivateKey(res.privkeyHex) }
                        .onSuccess { onLoginSuccess(it) }
                        .onFailure {
                            Log.w(TAG, "import chiave da passkey fallito", it)
                            _uiState.value = LoginUiState.Error(R.string.auth_passkey_error_decrypt)
                        }
                }
                PasskeyLoginResult.Cancelled -> _uiState.value = LoginUiState.Idle
                PasskeyLoginResult.NoCredential -> _uiState.value = LoginUiState.Error(R.string.auth_passkey_error_no_credential)
                PasskeyLoginResult.PrfUnsupported -> _uiState.value = LoginUiState.Error(R.string.auth_passkey_error_prf)
                PasskeyLoginResult.BackupMissing -> _uiState.value = LoginUiState.Error(R.string.auth_passkey_error_backup_missing)
                PasskeyLoginResult.DecryptFailed -> _uiState.value = LoginUiState.Error(R.string.auth_passkey_error_decrypt)
                PasskeyLoginResult.Error -> _uiState.value = LoginUiState.Error(R.string.auth_passkey_error_generic)
            }
        }
    }

    fun requestAmberLogin() {
        // Intent EXPLICITO verso un signer fidato e installato: era l'unico dei
        // quattro builder NIP-55 a partire implicito, quindi qualunque app che
        // registri lo schema `nostrsigner:` poteva rispondere al posto di Amber
        // proprio mentre l'utente sceglie la propria identità.
        val intent = AmberSignerUtil.buildGetPublicKeyIntentFor(context)
        if (intent == null) {
            _uiState.value = LoginUiState.Error(R.string.auth_error_no_signer)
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
                Log.w(TAG, "Amber ha restituito una pubkey non valida")
                _uiState.value = LoginUiState.Error(R.string.auth_error_amber_pubkey)
                return@launch
            }
            val signerPackage = AmberSignerUtil.extractSignerPackage(resultData)
                ?: AmberSignerUtil.PACKAGE_NAME
            // SECURITY: saveAmberLogin lancia SecurityException se il signerPackage
            // non è nell'allowlist o non è effettivamente installato → bocca il login.
            runCatching { keyManager.saveAmberLogin(pubkey, signerPackage) }
                .onSuccess { onLoginSuccess(it) }
                .onFailure {
                    Log.w(TAG, "saveAmberLogin fallito", it)
                    _uiState.value = LoginUiState.Error(R.string.auth_error_amber_save)
                }
        }
    }

    private var nostrConnectJob: Job? = null

    fun clearError() {
        nostrConnectJob?.cancel()
        nostrConnectJob = null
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
                    Log.w(TAG, "connessione bunker fallita", e)
                    _uiState.value = LoginUiState.Error(R.string.auth_error_bunker)
                }
        }
    }

    // ── NIP-46 nostrconnect:// ────────────────────────────────────────────────

    fun startNostrConnect() {
        nostrConnectJob?.cancel()
        nostrConnectJob = viewModelScope.launch {
            _uiState.value = LoginUiState.Loading
            runCatching { nip46Signer.startNostrConnect() }
                .onSuccess { (uri, pubkeyDeferred) ->
                    _uiState.value = LoginUiState.NostrConnectUri(uri)
                    // Aspetta il signer: legato a nostrConnectJob, quindi clearError() lo annulla.
                    runCatching { pubkeyDeferred.await() }
                        .onSuccess { pubkey ->
                            onLoginSuccess(KeyPair(publicKeyHex = pubkey, privateKeyHex = null))
                        }
                        .onFailure { e ->
                            if (_uiState.value is LoginUiState.NostrConnectUri) {
                                Log.w(TAG, "nostrconnect fallita", e)
                                _uiState.value =
                                    LoginUiState.Error(R.string.auth_error_nostrconnect)
                            }
                        }
                }
                .onFailure { e ->
                    Log.w(TAG, "avvio nostrconnect fallito", e)
                    _uiState.value = LoginUiState.Error(R.string.auth_error_nostrconnect_start)
                }
        }
    }
}
