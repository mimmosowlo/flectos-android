package com.flectos.domain.crypto

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Blob di backup cifrato della passkey (NIP-78 `kind:30078`, tag `d = flectos-passkey-backup-v1`).
 *
 * Formato 100% interoperabile con `src/lib/crypto/passkeyBlob.ts` e `src/lib/auth/passkey.ts` del web:
 *  - `v` assente o `1` → derivazione legacy HKDF-SHA256 con salt vuoto;
 *  - `v >= 2` → derivazione HKDF-SHA256 con `kdfSalt` casuale (32 byte in base64 standard).
 *  - `iv` (12 byte), `ct` (32 byte privkey + 16 byte tag GCM), `credentialId` (rawId) in base64 standard.
 */
data class PasskeyBlob(
    val credentialId: String,
    val iv: String,
    val ct: String,
    val v: Int? = null,
    val kdfSalt: String? = null,
    val loginMethod: String? = null,
)

data class PasskeyAssertion(
    val credentialIdB64: String,
    val userHandlePubkeyHex: String?,
    val prfOutput: ByteArray?,
)

data class PasskeyRegistration(
    val credentialIdB64: String,
    val credentialIdB64Url: String,
    val prfOutput: ByteArray?,
)

/**
 * Crittografia Passkey (WebAuthn PRF → HKDF-SHA256 → AES-256-GCM) e codifica JSON WebAuthn.
 *
 * Tutte le costanti di dominio coincidono byte-per-byte con il client web
 * (`src/lib/auth/passkey.ts` e `src/lib/crypto/passkeyKey.ts`), così la stessa passkey
 * salvata su Proton Pass / Google Password Manager / iCloud funziona su Web, iOS e Android.
 */
object PasskeyCrypto {
    const val RP_ID = "flectos.com"
    const val RP_NAME = "FLECTOS"
    const val BACKUP_KIND = 30078
    const val BACKUP_DTAG = "flectos-passkey-backup-v1"
    const val BLOB_VERSION_CURRENT = 2

    private val PRF_SALT_BYTES = "flectos-nostr-key-prf-v1".toByteArray(Charsets.UTF_8)
    private val HKDF_INFO_BYTES = "flectos-passkey-aes-gcm-v1".toByteArray(Charsets.UTF_8)
    private val random = SecureRandom()

    fun versionOf(blob: PasskeyBlob): Int = blob.v ?: 1

    fun needsRewrap(blob: PasskeyBlob): Boolean = versionOf(blob) < BLOB_VERSION_CURRENT

    /**
     * RFC 5869 HKDF-SHA256 (Extract + Expand), identico a WebCrypto `deriveKey('HKDF', 'SHA-256')`.
     * Quando `salt` è vuoto, RFC 5869 §2.2 usa 32 byte a zero come chiave HMAC.
     */
    internal fun hkdfSha256(
        ikm: ByteArray,
        salt: ByteArray,
        info: ByteArray,
        length: Int = 32,
    ): ByteArray {
        require(length in 1..(255 * 32))
        val effectiveSalt = if (salt.isEmpty()) ByteArray(32) else salt
        val prk = try {
            val extractMac = Mac.getInstance("HmacSHA256").apply {
                init(SecretKeySpec(effectiveSalt, "HmacSHA256"))
            }
            extractMac.doFinal(ikm)
        } finally {
            if (salt.isEmpty()) effectiveSalt.fill(0)
        }

        val okm = ByteArray(length)
        var t = ByteArray(0)
        var offset = 0
        var counter: Byte = 1
        try {
            while (offset < length) {
                val expandMac = Mac.getInstance("HmacSHA256").apply {
                    init(SecretKeySpec(prk, "HmacSHA256"))
                }
                expandMac.update(t)
                expandMac.update(info)
                expandMac.update(counter)
                val next = expandMac.doFinal()
                t.fill(0)
                t = next
                val copy = minOf(t.size, length - offset)
                System.arraycopy(t, 0, okm, offset, copy)
                offset += copy
                counter++
            }
        } finally {
            prk.fill(0)
            t.fill(0)
        }
        return okm
    }

    /** Cifra la privkey (64 hex) in un [PasskeyBlob] versione 2 con salt HKDF e IV casuali. */
    fun encryptPrivkey(
        prfOutput: ByteArray,
        privkeyHex: String,
        credentialIdB64: String,
        loginMethod: String = "nsec",
    ): PasskeyBlob {
        require(prfOutput.isNotEmpty()) { "empty prf" }
        val privBytes = hexToBytes(privkeyHex)
        require(privBytes.size == 32) { "invalid private key" }

        val kdfSalt = ByteArray(32).also { random.nextBytes(it) }
        val iv = ByteArray(12).also { random.nextBytes(it) }
        var aesKey: ByteArray? = null
        val ct = try {
            aesKey = hkdfSha256(prfOutput, kdfSalt, HKDF_INFO_BYTES, 32)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(aesKey, "AES"), GCMParameterSpec(128, iv))
            cipher.doFinal(privBytes)
        } finally {
            privBytes.fill(0)
            aesKey?.fill(0)
        }

        return PasskeyBlob(
            credentialId = credentialIdB64,
            iv = b64Encode(iv),
            ct = b64Encode(ct),
            v = BLOB_VERSION_CURRENT,
            kdfSalt = b64Encode(kdfSalt),
            loginMethod = loginMethod,
        )
    }

    /** Decifra un [PasskeyBlob] (sia v1 legacy che v2) restituendo la privkey hex lowercase (64 char). */
    fun decryptPrivkey(prfOutput: ByteArray, blob: PasskeyBlob): String {
        require(prfOutput.isNotEmpty()) { "empty prf" }
        val salt = if (versionOf(blob) < BLOB_VERSION_CURRENT) {
            ByteArray(0)
        } else {
            val decoded = runCatching { b64Decode(blob.kdfSalt.orEmpty()) }.getOrNull()
            require(decoded != null && decoded.size == 32) { "malformed kdfSalt" }
            decoded
        }
        val iv = b64Decode(blob.iv)
        val ct = b64Decode(blob.ct)
        require(iv.size == 12 && ct.size >= 48) { "malformed encrypted blob" }

        var aesKey: ByteArray? = null
        var plain: ByteArray? = null
        return try {
            aesKey = hkdfSha256(prfOutput, salt, HKDF_INFO_BYTES, 32)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(aesKey, "AES"), GCMParameterSpec(128, iv))
            plain = cipher.doFinal(ct)
            require(plain.size == 32) { "invalid decrypted key" }
            bytesToHex(plain)
        } finally {
            aesKey?.fill(0)
            plain?.fill(0)
        }
    }

    // ── Richieste e risposte JSON per Android Credential Manager ─────────────

    /** Costruisce il JSON `PublicKeyCredentialRequestOptions` con estensione PRF. */
    fun buildGetRequestJson(allowCredentialIdsB64Url: List<String> = emptyList()): String {
        val challenge = ByteArray(32).also { random.nextBytes(it) }
        val allow = JsonArray()
        for (id in allowCredentialIdsB64Url) {
            allow.add(JsonObject().apply {
                addProperty("type", "public-key")
                addProperty("id", id)
            })
        }
        val prfEval = JsonObject().apply {
            addProperty("first", b64UrlEncode(PRF_SALT_BYTES))
        }
        val extensions = JsonObject().apply {
            add("prf", JsonObject().apply { add("eval", prfEval) })
        }
        return JsonObject().apply {
            addProperty("challenge", b64UrlEncode(challenge))
            addProperty("rpId", RP_ID)
            add("allowCredentials", allow)
            addProperty("userVerification", "required")
            add("extensions", extensions)
        }.toString()
    }

    /** Costruisce il JSON `PublicKeyCredentialCreationOptions` (discoverable + PRF). */
    fun buildCreateRequestJson(pubkeyHex: String): String {
        val pubBytes = hexToBytes(pubkeyHex)
        require(pubBytes.size == 32) { "invalid pubkey" }
        val challenge = ByteArray(32).also { random.nextBytes(it) }

        val rp = JsonObject().apply {
            addProperty("id", RP_ID)
            addProperty("name", RP_NAME)
        }
        val user = JsonObject().apply {
            addProperty("id", b64UrlEncode(pubBytes))
            addProperty("name", "flectos:${pubkeyHex.take(12)}")
            addProperty("displayName", "Flectos")
        }
        val pubKeyCredParams = JsonArray().apply {
            add(JsonObject().apply { addProperty("type", "public-key"); addProperty("alg", -7) })
            add(JsonObject().apply { addProperty("type", "public-key"); addProperty("alg", -257) })
        }
        val authSelection = JsonObject().apply {
            addProperty("authenticatorAttachment", "platform")
            addProperty("residentKey", "required")
            addProperty("requireResidentKey", true)
            addProperty("userVerification", "required")
        }
        val extensions = JsonObject().apply {
            add("prf", JsonObject().apply {
                add("eval", JsonObject().apply {
                    addProperty("first", b64UrlEncode(PRF_SALT_BYTES))
                })
            })
        }
        return JsonObject().apply {
            addProperty("challenge", b64UrlEncode(challenge))
            add("rp", rp)
            add("user", user)
            add("pubKeyCredParams", pubKeyCredParams)
            add("authenticatorSelection", authSelection)
            add("extensions", extensions)
        }.toString()
    }

    /** Parsa `authenticationResponseJson` restituito da `CredentialManager.getCredential`. */
    fun parseGetResponse(responseJson: String): PasskeyAssertion {
        val root = JsonParser.parseString(responseJson).asJsonObject
        val rawIdUrl = root.get("rawId")?.asString?.takeIf { it.isNotBlank() }
            ?: root.get("id")?.asString?.takeIf { it.isNotBlank() }
            ?: error("missing credential id")
        val rawIdBytes = b64UrlDecode(rawIdUrl)

        val response = root.getAsJsonObject("response")
        val userHandleHex = response?.get("userHandle")
            ?.takeIf { !it.isJsonNull }
            ?.asString
            ?.takeIf { it.isNotBlank() }
            ?.let { uh ->
                val bytes = b64UrlDecode(uh)
                if (bytes.size == 32) bytesToHex(bytes) else null
            }

        val prfBytes = extractPrfOutput(root)
        return PasskeyAssertion(
            credentialIdB64 = b64Encode(rawIdBytes),
            userHandlePubkeyHex = userHandleHex,
            prfOutput = prfBytes,
        )
    }

    /** Parsa `registrationResponseJson` restituito da `CredentialManager.createCredential`. */
    fun parseCreateResponse(responseJson: String): PasskeyRegistration {
        val root = JsonParser.parseString(responseJson).asJsonObject
        val rawIdUrl = root.get("rawId")?.asString?.takeIf { it.isNotBlank() }
            ?: root.get("id")?.asString?.takeIf { it.isNotBlank() }
            ?: error("missing credential id")
        val rawIdBytes = b64UrlDecode(rawIdUrl)
        return PasskeyRegistration(
            credentialIdB64 = b64Encode(rawIdBytes),
            credentialIdB64Url = b64UrlEncode(rawIdBytes),
            prfOutput = extractPrfOutput(root),
        )
    }

    private fun extractPrfOutput(root: JsonObject): ByteArray? {
        val ext = root.getAsJsonObject("clientExtensionResults") ?: return null
        val prf = ext.getAsJsonObject("prf") ?: return null
        val results = prf.getAsJsonObject("results") ?: return null
        val first = results.get("first")?.takeIf { !it.isJsonNull }?.asString?.takeIf { it.isNotBlank() }
            ?: return null
        return runCatching { b64UrlDecode(first) }.getOrNull()?.takeIf { it.isNotEmpty() }
    }

    internal fun b64Encode(bytes: ByteArray): String =
        Base64.getEncoder().encodeToString(bytes)

    internal fun b64Decode(s: String): ByteArray =
        Base64.getDecoder().decode(s)

    internal fun b64UrlEncode(bytes: ByteArray): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    internal fun b64UrlDecode(s: String): ByteArray =
        Base64.getUrlDecoder().decode(s)

    internal fun hexToBytes(hex: String): ByteArray {
        val clean = hex.trim()
        require(clean.length % 2 == 0) { "odd hex length" }
        return ByteArray(clean.length / 2) { i ->
            clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
    }

    internal fun bytesToHex(bytes: ByteArray): String =
        bytes.joinToString("") { "%02x".format(it) }
}
