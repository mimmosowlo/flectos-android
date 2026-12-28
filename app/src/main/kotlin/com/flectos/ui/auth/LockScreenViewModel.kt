package com.flectos.ui.auth

import com.flectos.util.svuotaCacheDecifrata
import com.flectos.util.svuotaResiduiLogout
import android.content.Context
import android.util.Log
import androidx.lifecycle.ViewModel
import com.flectos.data.local.BiometricRepository
import com.flectos.data.repository.AccountsRepository
import com.flectos.data.repository.nomiDbDaCancellare
import com.flectos.domain.crypto.BiometricKeyManager
import com.flectos.domain.crypto.KeyManager
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.crypto.Cipher
import javax.inject.Inject

private const val TAG = "LockScreen"

@HiltViewModel
class LockScreenViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val biometricRepository: BiometricRepository,
    private val biometricKeyManager: BiometricKeyManager,
    private val keyManager: KeyManager,
    private val accountsRepository: AccountsRepository,
    private val readStatusRepository: com.flectos.data.local.ReadStatusRepository,
    private val ringBudgetRepository: com.flectos.data.repository.RingBudgetRepository,
) : ViewModel() {

    /**
     * Recupera i dati biometrici cifrati e prepara il Cipher di decifrazione.
     * Restituisce null se i dati non sono presenti (stato inconsistente).
     *
     * Può lanciare [android.security.keystore.KeyPermanentlyInvalidatedException]
     * se nuove impronte sono state aggiunte dopo la creazione della chiave biometrica.
     */
    suspend fun prepareDecryptCipher(): Triple<Cipher, ByteArray, ByteArray>? {
        val (ciphertext, iv) = biometricRepository.getEncryptedPassphrase() ?: return null
        val cipher = biometricKeyManager.getDecryptCipher(iv)
        return Triple(cipher, ciphertext, iv)
    }

    fun decryptPassphrase(ciphertext: ByteArray, authenticatedCipher: Cipher): ByteArray =
        authenticatedCipher.doFinal(ciphertext)

    /**
     * Cancella tutti i dati locali quando la chiave biometrica è stata invalidata
     * (es. nuova impronta aggiunta) e il ripristino non è possibile.
     * Dopo questa chiamata l'utente deve eseguire un nuovo login.
     */
    suspend fun clearAllDataForRecovery() {
        // FL-40 (audit 2026-09-21): si cancellano i database di TUTTI gli account
        // del registro, non il solo `flectos.db`. Quello è il file del PRIMO
        // account; gli account successivi hanno un file per-pubkey, quindi su un
        // device multi-account questa schermata cancellava un file che non era
        // quello in uso e lasciava intatto il resto.
        //
        // I nomi si calcolano PRIMA di svuotare il registro, perché è dal registro
        // che si sanno.
        val daCancellare = nomiDbDaCancellare(accountsRepository.list(), accountsRepository.activePubkey())

        withContext(Dispatchers.IO) {
            biometricRepository.setEnabled(false)
            biometricRepository.clearEncryptedPassphrase()
            biometricKeyManager.deleteKey()
            keyManager.clear()
            accountsRepository.list().forEach { acc ->
                runCatching { accountsRepository.remove(acc.pubkeyHex) }
                    .onFailure { Log.w(TAG, "registro: voce ${acc.pubkeyHex.take(8)} non rimossa", it) }
            }
            daCancellare.forEach { nome ->
                // Un fallimento qui NON va nascosto: è un wipe che non ha cancellato.
                runCatching { context.deleteDatabase(nome) }
                    .onFailure { Log.e(TAG, "cancellazione del database '$nome' fallita", it) }
            }
            // Anche i media E2E decifrati in cache (plaintext su disco).
            // Vedi SettingsViewModel.logout: `drive_preview` è l'altra cache di
            // file decifrati in chiaro, e non la svuotava nessuno.
            // FL-39: stessa lista del logout, una sola dichiarazione.
            svuotaCacheDecifrata(context)
            svuotaResiduiLogout(context)
            listOf(
                "flectos_push",
                "flectos_push_enc",
                "flectos_calls_enc",
                "flectos_settings_enc",
                "flectos_identity_changes",
                "flectos_replaceable_sync",
                "flectos_left_groups",
                "flectos_declined_group_invites",
            ).forEach { name ->
                runCatching { context.deleteSharedPreferences(name) }
                    .onFailure { Log.e(TAG, "preferenze '$name' non cancellate", it) }
            }
            com.flectos.data.local.CallSettingsRepository.deleteLegacyDataStoreFiles(context)
            com.flectos.data.local.RelayRepository.deleteLegacyDataStoreFiles(context)
            // Come il logout (SettingsViewModel): con chi si parla e quando si è
            // letto, chi ha chiamato e quando. Stanno in file di preferenze fuori
            // dai database, quindi cancellare i database non li toccava.
            runCatching { readStatusRepository.clear() }
                .onFailure { Log.e(TAG, "stato di lettura non cancellato", it) }
            runCatching { ringBudgetRepository.azzeraTutto() }
                .onFailure { Log.e(TAG, "registro degli squilli non cancellato", it) }
        }
    }
}
