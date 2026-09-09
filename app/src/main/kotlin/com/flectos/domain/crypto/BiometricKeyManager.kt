package com.flectos.domain.crypto

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Gestisce la chiave AES-256-GCM nell'AndroidKeyStore con vincolo biometrico forte.
 *
 * La chiave è vincolata a BIOMETRIC_STRONG: può essere usata SOLO dopo una verifica
 * biometrica hardware (impronta/volto). Questo rende la biometria crittograficamente
 * necessaria, non solo un gate UI bypassabile modificando un flag.
 *
 * Flusso abilitazione: getEncryptCipher() → BiometricPrompt.authenticate(CryptoObject) →
 *   cipher.doFinal(passphrase) → storeEncryptedPassphrase()
 *
 * Flusso sblocco: getDecryptCipher(iv) → BiometricPrompt.authenticate(CryptoObject) →
 *   cipher.doFinal(ciphertext) → passphrase → DatabaseModule.openDatabase()
 */
@Singleton
class BiometricKeyManager @Inject constructor() {

    companion object {
        private const val KEY_ALIAS = "flectos_biometric_wrap"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_TAG_BITS = 128
    }

    private fun loadKey(): SecretKey? = runCatching {
        KeyStore.getInstance("AndroidKeyStore")
            .apply { load(null) }
            .getKey(KEY_ALIAS, null) as? SecretKey
    }.getOrNull()

    private fun createKey(): SecretKey {
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setUserAuthenticationRequired(true)
            // Invalidata al primo nuovo enrollment biometrico. È il DEFAULT per una
            // chiave auth-per-uso, ma esplicitarlo toglie una dipendenza da un
            // default: se cadesse, un dito aggiunto da qualcun altro sbloccherebbe
            // una chiave creata prima che esistesse. LockScreen ci conta — è ciò
            // che fa scattare KeyPermanentlyInvalidatedException e porta l'utente
            // sull'azione esplicita di recupero.
            .setInvalidatedByBiometricEnrollment(true)
            // setUserAuthenticationParameters è API 30+ (minSdk qui è 26). Su 26-29
            // l'equivalente "auth a ogni uso" è setUserAuthenticationValidityDurationSeconds(-1),
            // che l'API 30 ha rimpiazzato con timeout=0.
            //
            // La postura NON è degradata su 26-29, contrariamente a quanto diceva
            // prima questo commento: Android consente solo ai biometrici Class 3
            // (STRONG) di sbloccare una chiave Keystore legata a un CryptoObject, e
            // con validità -1 la credenziale del dispositivo non la sblocca. Il
            // vincolo "biometrico forte, a ogni uso" vale su tutta la fascia; su
            // 30+ lo si dichiara esplicitamente invece di ereditarlo dalla
            // piattaforma.
            .apply {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
                } else {
                    @Suppress("DEPRECATION")
                    setUserAuthenticationValidityDurationSeconds(-1)
                }
            }
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            .apply { init(spec) }
            .generateKey()
    }

    fun getOrCreateKey(): SecretKey = loadKey() ?: createKey()

    /** Cipher pronto per la cifratura — richiede BiometricPrompt.CryptoObject prima dell'uso. */
    fun getEncryptCipher(): Cipher =
        Cipher.getInstance(TRANSFORMATION).also { it.init(Cipher.ENCRYPT_MODE, getOrCreateKey()) }

    /**
     * Cipher pronto per la decifrazione con l'IV salvato.
     * Può lanciare [android.security.keystore.KeyPermanentlyInvalidatedException] se
     * sono state aggiunte nuove impronte dopo la creazione della chiave.
     */
    fun getDecryptCipher(iv: ByteArray): Cipher {
        val key = loadKey() ?: error("Chiave biometrica non trovata nell'AndroidKeyStore")
        return Cipher.getInstance(TRANSFORMATION).also {
            it.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        }
    }

    fun hasKey(): Boolean = loadKey() != null

    fun deleteKey() {
        runCatching {
            KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(KEY_ALIAS)
        }
    }
}
