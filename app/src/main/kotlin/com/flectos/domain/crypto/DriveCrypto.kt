package com.flectos.domain.crypto

import android.util.Base64
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.params.HKDFParameters
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Crypto del Drive, INTEROPERABILE col web (byte per byte).
 *  - DB-key: HKDF-SHA256(privkey, salt="flectos-db-v1", info="messages") → 32B.
 *    Identica a WebCrypto (RFC 5869). Cifra il manifest.
 *  - Blob: AES-GCM-256, output IV(12)‖ciphertext(+tag) — come blobCrypto.ts del web.
 *    Usato per i chunk (chiave per-file) e per il manifest (DB-key).
 */
@Singleton
class DriveCrypto @Inject constructor() {

    private val rng = SecureRandom()

    companion object {
        private val HEX64_RE = Regex("^[0-9a-fA-F]{64}$")
    }

    fun deriveDbKey(privkeyHex: String): ByteArray {
        val ikm = hexToBytes(privkeyHex)
        val out = ByteArray(32)
        try {
            val hkdf = HKDFBytesGenerator(SHA256Digest())
            hkdf.init(
                HKDFParameters(
                    ikm,
                    "flectos-db-v1".toByteArray(Charsets.UTF_8),
                    "messages".toByteArray(Charsets.UTF_8),
                )
            )
            hkdf.generateBytes(out, 0, 32)
        } finally {
            ikm.fill(0)
        }
        return out
    }

    fun generateFileKey(): ByteArray = ByteArray(32).also { rng.nextBytes(it) }
    fun keyToB64(key: ByteArray): String = Base64.encodeToString(key, Base64.NO_WRAP)
    fun keyFromB64(b64: String): ByteArray = Base64.decode(b64, Base64.NO_WRAP)

    /** AES-GCM-256 → IV(12)‖ciphertext (tag 128 accodato, come crypto.subtle). */
    fun encryptBytes(data: ByteArray, key: ByteArray): ByteArray {
        val iv = ByteArray(12).also { rng.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        val ct = cipher.doFinal(data)
        return iv + ct
    }

    fun decryptBytes(blob: ByteArray, key: ByteArray): ByteArray {
        require(blob.size > 12) { "blob cifrato troppo corto" }
        val iv = blob.copyOfRange(0, 12)
        val ct = blob.copyOfRange(12, blob.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        return cipher.doFinal(ct)
    }

    private fun hexToBytes(hex: String): ByteArray {
        val clean = hex.trim()
        require(HEX64_RE.matches(clean)) { "Invalid hex64 key" }
        return ByteArray(clean.length / 2) {
            ((Character.digit(clean[it * 2], 16) shl 4) + Character.digit(clean[it * 2 + 1], 16)).toByte()
        }
    }
}
