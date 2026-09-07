package com.flectos.ui.auth

import android.content.Context
import androidx.lifecycle.ViewModel
import com.flectos.data.local.BiometricRepository
import com.flectos.domain.crypto.BiometricKeyManager
import com.flectos.domain.crypto.KeyManager
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.crypto.Cipher
import javax.inject.Inject

@HiltViewModel
class LockScreenViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val biometricRepository: BiometricRepository,
    private val biometricKeyManager: BiometricKeyManager,
    private val keyManager: KeyManager,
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
        biometricRepository.setEnabled(false)
        biometricRepository.clearEncryptedPassphrase()
        biometricKeyManager.deleteKey()
        keyManager.clear()
        withContext(Dispatchers.IO) {
            context.deleteDatabase("flectos.db")
            // Anche i media E2E decifrati in cache (plaintext su disco).
            // Vedi SettingsViewModel.logout: `drive_preview` è l'altra cache di
            // file decifrati in chiaro, e non la svuotava nessuno.
            runCatching { java.io.File(context.cacheDir, "enc_media").deleteRecursively() }
            runCatching { java.io.File(context.cacheDir, "drive_preview").deleteRecursively() }
        }
    }
}
