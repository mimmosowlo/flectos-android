package com.flectos.domain.crypto

import org.bouncycastle.crypto.agreement.ECDHBasicAgreement
import org.bouncycastle.crypto.engines.ChaCha7539Engine
import org.bouncycastle.crypto.params.ECPrivateKeyParameters
import org.bouncycastle.crypto.params.ECPublicKeyParameters
import org.bouncycastle.crypto.params.KeyParameter
import org.bouncycastle.crypto.params.ParametersWithIV
import java.math.BigInteger
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.spec.SecretKeySpec
import javax.inject.Inject
import javax.inject.Singleton
import android.util.Base64

@Singleton
class Nip44 @Inject constructor() {

    private val domain = NostrCurveParams.DOMAIN
    private val random = SecureRandom()

    companion object {
        private const val VERSION: Byte = 2
        private const val SALT = "nip44-v2"
        private const val MIN_PLAINTEXT_SIZE = 1
        private const val MAX_PLAINTEXT_SIZE = 65535
    }

    fun encrypt(plaintext: String, senderPrivkeyHex: String, recipientPubkeyHex: String): String {
        val convKey = getConversationKey(senderPrivkeyHex, recipientPubkeyHex)
        val nonce = ByteArray(32).also { random.nextBytes(it) }
        val (cipherKey, nonce12, hmacKey) = deriveMessageKeys(convKey, nonce)

        val padded = pad(plaintext)
        val ciphertext = chaCha20(padded, cipherKey, nonce12)
        val mac = hmacSha256(hmacKey, nonce + ciphertext)

        val payload = ByteBuffer.allocate(1 + 32 + ciphertext.size + 32)
            .put(VERSION)
            .put(nonce)
            .put(ciphertext)
            .put(mac)
            .array()

        return Base64.encodeToString(payload, Base64.NO_WRAP)
    }

    /**
     * SECURITY: ogni cammino di errore lancia il MEDESIMO messaggio "decryption failed"
     * (NIP-44 v2 spec MUST: "decryptors MUST raise an error indicating that the message
     * is invalid (and not why)"). Differenziare i motivi abilita oracle attacks.
     * SECURITY: la verifica del MAC usa `MessageDigest.isEqual()` (constant-time da JDK 7);
     * `ByteArray.contentEquals` short-circuita al primo byte diverso → timing side-channel.
     */
    fun decrypt(payload: String, recipientPrivkeyHex: String, senderPubkeyHex: String): String {
        val bytes = try { Base64.decode(payload, Base64.NO_WRAP) } catch (_: Exception) {
            throw IllegalArgumentException("decryption failed")
        }
        if (bytes.size <= 65 || bytes[0] != VERSION) throw IllegalArgumentException("decryption failed")

        val nonce = bytes.copyOfRange(1, 33)
        val mac = bytes.copyOfRange(bytes.size - 32, bytes.size)
        val ciphertext = bytes.copyOfRange(33, bytes.size - 32)

        val convKey = getConversationKey(recipientPrivkeyHex, senderPubkeyHex)
        val (cipherKey, nonce12, hmacKey) = deriveMessageKeys(convKey, nonce)

        val expectedMac = hmacSha256(hmacKey, nonce + ciphertext)
        if (!MessageDigest.isEqual(expectedMac, mac)) throw IllegalArgumentException("decryption failed")

        val padded = chaCha20(ciphertext, cipherKey, nonce12)
        return unpadOrThrow(padded)
    }

    // Cifra/decifra direttamente con una conversation key pre-calcolata (es. group key Tipo B),
    // bypassando lo step ECDH. Il formato del payload è identico a encrypt() — compatibile
    // con nostr-tools encrypt(plaintext, convKey) sul web.
    fun encryptWithConvKey(plaintext: String, convKey: ByteArray): String {
        val nonce = ByteArray(32).also { random.nextBytes(it) }
        val (cipherKey, nonce12, hmacKey) = deriveMessageKeys(convKey, nonce)
        val padded = pad(plaintext)
        val ciphertext = chaCha20(padded, cipherKey, nonce12)
        val mac = hmacSha256(hmacKey, nonce + ciphertext)
        val payload = ByteBuffer.allocate(1 + 32 + ciphertext.size + 32)
            .put(VERSION)
            .put(nonce)
            .put(ciphertext)
            .put(mac)
            .array()
        return Base64.encodeToString(payload, Base64.NO_WRAP)
    }

    fun decryptWithConvKey(payload: String, convKey: ByteArray): String {
        val bytes = try { Base64.decode(payload, Base64.NO_WRAP) } catch (_: Exception) {
            throw IllegalArgumentException("decryption failed")
        }
        if (bytes.size <= 65 || bytes[0] != VERSION) throw IllegalArgumentException("decryption failed")
        val nonce = bytes.copyOfRange(1, 33)
        val mac = bytes.copyOfRange(bytes.size - 32, bytes.size)
        val ciphertext = bytes.copyOfRange(33, bytes.size - 32)
        val (cipherKey, nonce12, hmacKey) = deriveMessageKeys(convKey, nonce)
        val expectedMac = hmacSha256(hmacKey, nonce + ciphertext)
        if (!MessageDigest.isEqual(expectedMac, mac)) throw IllegalArgumentException("decryption failed")
        val padded = chaCha20(ciphertext, cipherKey, nonce12)
        return unpadOrThrow(padded)
    }

    fun getConversationKey(privkeyHex: String, pubkeyHex: String): ByteArray {
        val privInt = BigInteger(privkeyHex, 16)
        val privParams = ECPrivateKeyParameters(privInt, domain)

        val pubBytes = hexToBytes(pubkeyHex)
        require(pubBytes.size == 32) { "pubkey deve essere 32 byte" }
        val compressed = ByteArray(33)
        compressed[0] = 0x02
        pubBytes.copyInto(compressed, 1)
        val pubPoint = domain.curve.decodePoint(compressed).normalize()
        val pubParams = ECPublicKeyParameters(pubPoint, domain)

        val agreement = ECDHBasicAgreement()
        agreement.init(privParams)
        val raw = agreement.calculateAgreement(pubParams).toByteArray()
        // BigInteger.toByteArray() può restituire 33 byte (prefisso 0x00 per il segno) o
        // meno di 32 byte se la coordinata x ha zeri iniziali. Normalizziamo a 32 byte.
        val sharedSecret = when {
            raw.size == 33 && raw[0] == 0.toByte() -> raw.copyOfRange(1, 33)
            raw.size == 32 -> raw
            raw.size < 32  -> ByteArray(32 - raw.size) + raw
            else           -> raw.copyOf(32)
        }

        return hkdfExtract(sharedSecret, SALT.toByteArray(Charsets.UTF_8))
    }

    private data class MessageKeys(val cipherKey: ByteArray, val nonce12: ByteArray, val hmacKey: ByteArray)

    private fun deriveMessageKeys(convKey: ByteArray, nonce: ByteArray): MessageKeys {
        val expanded = hkdfExpand(convKey, nonce, 76)
        return MessageKeys(
            cipherKey = expanded.slice(0..31).toByteArray(),
            nonce12   = expanded.slice(32..43).toByteArray(),
            hmacKey   = expanded.slice(44..75).toByteArray()
        )
    }

    /**
     * NIP-44 v2 usa ChaCha20 RAW (stream cipher, RFC 8439), NON ChaCha20-Poly1305 (AEAD).
     * - L'autenticazione è fatta separatamente via HMAC-SHA256(nonce || ciphertext).
     * - Counter iniziale = 0 (default di ChaCha7539Engine), matcha noble-ciphers usato da
     *   nostr-tools (web).
     * - Encrypt/decrypt sono la stessa operazione (XOR con keystream): un solo metodo.
     *
     * BUG STORICO: in passato usavamo ChaCha20Poly1305 (AEAD), che appende un tag Poly1305
     * di 16 byte al ciphertext. Risultato: payload di 16 byte più lungo di quanto previsto
     * dalla spec NIP-44, incompatibile con TUTTI gli altri client Nostr.
     */
    private fun chaCha20(input: ByteArray, key: ByteArray, nonce12: ByteArray): ByteArray {
        val engine = ChaCha7539Engine()
        engine.init(true, ParametersWithIV(KeyParameter(key), nonce12))
        val out = ByteArray(input.size)
        engine.processBytes(input, 0, input.size, out, 0)
        return out
    }

    private fun hkdfExtract(ikm: ByteArray, salt: ByteArray): ByteArray = hmacSha256(salt, ikm)

    private fun hkdfExpand(prk: ByteArray, info: ByteArray, length: Int): ByteArray {
        val result = mutableListOf<Byte>()
        var t = byteArrayOf()
        var counter = 1
        while (result.size < length) {
            t = hmacSha256(prk, t + info + byteArrayOf(counter.toByte()))
            result.addAll(t.toList())
            counter++
        }
        return result.take(length).toByteArray()
    }

    private fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        val mac = javax.crypto.Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }

    private fun pad(plaintext: String): ByteArray {
        val bytes = plaintext.toByteArray(Charsets.UTF_8)
        val len = bytes.size
        require(len in MIN_PLAINTEXT_SIZE..MAX_PLAINTEXT_SIZE) { "Plaintext fuori range" }
        val paddedLen = calcPaddedLen(len)
        val result = ByteBuffer.allocate(2 + paddedLen)
        result.putShort(len.toShort())
        result.put(bytes)
        return result.array()
    }

    /** Variante per il path di decrypt: errori unificati come "decryption failed". */
    private fun unpadOrThrow(padded: ByteArray): String {
        if (padded.size < 2) throw IllegalArgumentException("decryption failed")
        val len = ((padded[0].toInt() and 0xFF) shl 8) or (padded[1].toInt() and 0xFF)
        if (len <= 0 || len + 2 > padded.size) throw IllegalArgumentException("decryption failed")
        return String(padded, 2, len, Charsets.UTF_8)
    }

    private fun calcPaddedLen(len: Int): Int {
        if (len <= 32) return 32
        val nextPow = Integer.highestOneBit(len - 1) shl 1
        val chunk = if (nextPow <= 256) 32 else nextPow / 8
        return chunk * ((len - 1) / chunk + 1)
    }

    private fun hexToBytes(hex: String): ByteArray =
        ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}
