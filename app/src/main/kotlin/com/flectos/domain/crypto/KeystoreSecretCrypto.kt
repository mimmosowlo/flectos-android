package com.flectos.domain.crypto

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.security.KeyStoreException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Singleton

/** Thrown when the AndroidKeyStore alias is genuinely absent (e.g., reset or fresh store). */
class KeystoreKeyMissingException(message: String) : Exception(message)

/**
 * Cifratura simmetrica AES-256-GCM con chiave nell'AndroidKeyStore.
 *
 * Sostituisce `androidx.security:security-crypto` (EncryptedSharedPreferences/Tink),
 * deprecata e con bug noti di corruzione del keyset che causavano crash loop all'avvio.
 * Qui usiamo direttamente il Keystore di sistema con uno schema minimale e robusto:
 * IV random per ogni cifratura (gestito dal sistema), tag GCM a 128 bit.
 *
 * La chiave NON è vincolata a biometria/credenziale: deve essere utilizzabile
 * all'avvio dell'app e dal BootReceiver senza interazione utente, esattamente come
 * la vecchia master key di EncryptedSharedPreferences. Non viene invalidata dai
 * cambi di lock screen o di impronte (non è auth-bound); sopravvive a update OS.
 */
@Singleton
class KeystoreSecretCrypto @Inject constructor() {

    companion object {
        private const val KEY_ALIAS = "flectos_secret_key_v1"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_TAG_BITS = 128
        private const val IV_LEN = 12
    }

    private fun getExistingKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (!ks.containsAlias(KEY_ALIAS)) {
            throw KeystoreKeyMissingException("AndroidKeyStore alias $KEY_ALIAS not found")
        }
        return (ks.getKey(KEY_ALIAS, null) as? SecretKey)
            ?: throw KeyStoreException("AndroidKeyStore key $KEY_ALIAS unavailable")
    }

    private fun getOrCreateKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            // Niente setUserAuthenticationRequired: deve essere usabile senza biometria.
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            .apply { init(spec) }
            .generateKey()
    }

    /** Restituisce IV(12) || ciphertext(+tag GCM). */
    fun encrypt(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION).apply {
            init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        }
        val iv = cipher.iv // generato dal sistema (randomized encryption required)
        val ct = cipher.doFinal(plain)
        return iv + ct
    }

    /**
     * Decifra un blob prodotto da [encrypt]. Lancia [KeystoreKeyMissingException] se
     * l'alias non esiste nel Keystore, [javax.crypto.AEADBadTagException] se il dato
     * è corrotto/manomesso o decifrato con una chiave diversa, oppure un'eccezione
     * Keystore/Binder transitoria senza mai creare silenziosamente una nuova chiave.
     */
    fun decrypt(blob: ByteArray): ByteArray {
        require(blob.size > IV_LEN) { "Blob cifrato troppo corto" }
        val iv = blob.copyOfRange(0, IV_LEN)
        val ct = blob.copyOfRange(IV_LEN, blob.size)
        val cipher = Cipher.getInstance(TRANSFORMATION).apply {
            init(Cipher.DECRYPT_MODE, getExistingKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
        }
        return cipher.doFinal(ct)
    }
}
