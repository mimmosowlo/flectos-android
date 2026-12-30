package com.flectos.domain.crypto

import android.graphics.BitmapFactory
import com.flectos.util.SafeMime
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Media E2EE (NIP-17 kind:15). Il file viene cifrato AES-GCM-256 PRIMA dell'upload:
 * su Blossom finisce solo ciphertext, chiave/nonce/hash viaggiano nei tag del rumor
 * (cifrato NIP-44). Formato compatibile con WebCrypto del sito: AES-GCM, nonce 12
 * byte, tag GCM 128 bit accodato al ciphertext (come `crypto.subtle`).
 */
@Singleton
class MediaCrypto @Inject constructor() {
    private val random = SecureRandom()

    companion object {
        private val KEY_HEX_RE = Regex("^[0-9a-fA-F]{64}$")
        private val NONCE_HEX_RE = Regex("^[0-9a-fA-F]{24}$")
    }

    data class EncryptedUpload(val ciphertext: ByteArray, val meta: Nip17.FileMeta)

    /** Cifra il file con chiave/nonce casuali monouso e produce i FileMeta del rumor. */
    fun encrypt(plain: ByteArray, mimeType: String, fileName: String? = null): EncryptedUpload {
        val normMime = SafeMime.normalizeDeclared(mimeType)
        val cleanName = fileName?.takeIf { it.isNotBlank() }?.let { SafeMime.sanitizeFileName(it, normMime) }
        val key = ByteArray(32).also { random.nextBytes(it) }
        val nonce = ByteArray(12).also { random.nextBytes(it) }
        val ciphertext: ByteArray
        val keyHex: String
        val nonceHex: String
        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
            ciphertext = cipher.doFinal(plain)
            keyHex = key.toHex()
            nonceHex = nonce.toHex()
        } finally {
            key.fill(0)
            nonce.fill(0)
        }
        return EncryptedUpload(
            ciphertext = ciphertext,
            meta = Nip17.FileMeta(
                fileType = normMime,
                decryptionKey = keyHex,
                decryptionNonce = nonceHex,
                hash = sha256Hex(ciphertext),
                size = plain.size.toLong(),
                dim = imageDim(plain, normMime),
                fileName = cleanName
            )
        )
    }

    /**
     * Verifica l'integrità (SHA-256 contro `expectedHash`, tag "x") e decifra.
     * Lancia se l'hash non combacia (file sostituito) o se il tag GCM non torna.
     */
    fun decrypt(ciphertext: ByteArray, keyHex: String, nonceHex: String, expectedHash: String?): ByteArray {
        require(KEY_HEX_RE.matches(keyHex) && NONCE_HEX_RE.matches(nonceHex)) {
            "Invalid media encryption key or nonce"
        }
        if (!expectedHash.isNullOrEmpty()) {
            require(sha256Hex(ciphertext).equals(expectedHash, ignoreCase = true)) {
                "Integrità media non valida: il file non corrisponde all'hash del messaggio"
            }
        }
        // F-67: la chiave arriva come hex e non serve ad altro che a questo
        // Cipher: l'array si azzera appena init l'ha copiata.
        val keyBytes = keyHex.hexToBytes()
        val nonceBytes = nonceHex.hexToBytes()
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(keyBytes, "AES"), GCMParameterSpec(128, nonceBytes))
            cipher.doFinal(ciphertext)
        } finally {
            keyBytes.fill(0)
            nonceBytes.fill(0)
        }
    }

    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    // Best-effort: dimensioni immagine per riservare lo spazio (niente logica di sicurezza).
    private fun imageDim(bytes: ByteArray, mime: String): String? {
        if (SafeMime.mediaCategory(mime) != "image") return null
        return try {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            if (opts.outWidth > 0 && opts.outHeight > 0) "${opts.outWidth}x${opts.outHeight}" else null
        } catch (_: Exception) { null }
    }

    private fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }
    private fun String.hexToBytes() = ByteArray(length / 2) { substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}
