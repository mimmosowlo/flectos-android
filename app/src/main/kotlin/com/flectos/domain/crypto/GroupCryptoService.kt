package com.flectos.domain.crypto

import com.flectos.domain.model.NostrEvent
import com.google.gson.Gson
import java.security.SecureRandom
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class GroupCryptoService @Inject constructor(
    private val nip44: Nip44,
    private val nip17: Nip17
) {
    private val random = SecureRandom()
    private val gson = Gson()

    // --- Tipo B: envelope media dentro il content cifrato del kind:1060 ---
    // I tag del kind:1060 sono PUBBLICI (evento firmato), quindi la chiave del file
    // NON può stare nei tag come nel Tipo A. Va nel content, già cifrato con la
    // group key. Envelope JSON compatibile col web: { __flectosFile, url, file }.

    data class GroupContent(val text: String, val url: String?, val file: Nip17.FileMeta?)

    /** Serializza un messaggio-file di gruppo Tipo B (poi cifrato con la group key). */
    fun encodeGroupFileContent(url: String, file: Nip17.FileMeta): String = gson.toJson(mapOf(
        "__flectosFile" to 1,
        "url" to url,
        "file" to mapOf(
            "fileType" to file.fileType,
            "encryptionAlgorithm" to "aes-gcm",
            "decryptionKey" to file.decryptionKey,
            "decryptionNonce" to file.decryptionNonce,
            "hash" to file.hash,
            "size" to file.size,
            "dim" to file.dim
        )
    ))

    // --- Tipo B: controllo (reazioni/delete) dentro il content cifrato del kind:1060 ---
    // I gruppi Tipo B non usano gift wrap NIP-59, quindi kind:7/5 del Tipo A qui non si
    // applicano. Reazioni ed elimina-per-tutti viaggiano come un kind:1060 il cui content
    // cifrato (con la group key) è un envelope { __flectosCtrl, ctrl, target, emoji }. Il
    // target è l'id del messaggio kind:1060 bersaglio. Compatibile col web. Vedi
    // docs/wire-format.md sez.5.

    data class GroupControl(val ctrl: String, val target: String, val emoji: String?)

    /** Serializza un envelope di controllo di gruppo Tipo B (poi cifrato con la group key). */
    fun encodeGroupControl(ctrl: String, target: String, emoji: String? = null): String {
        val map = linkedMapOf<String, Any>("__flectosCtrl" to 1, "ctrl" to ctrl, "target" to target)
        if (emoji != null) map["emoji"] = emoji
        return gson.toJson(map)
    }

    /** Interpreta il content decifrato di un kind:1060 come envelope di controllo, o null. */
    fun parseGroupControl(plaintext: String): GroupControl? {
        if (!(plaintext.startsWith("{") && plaintext.contains("\"__flectosCtrl\""))) return null
        return try {
            @Suppress("UNCHECKED_CAST")
            val map = gson.fromJson(plaintext, Map::class.java) as? Map<String, Any?>
            val ctrl = map?.get("ctrl") as? String
            val target = map?.get("target") as? String
            if ((map?.get("__flectosCtrl") as? Double)?.toInt() == 1 &&
                (ctrl == "reaction" || ctrl == "delete") && target != null) {
                GroupControl(ctrl, target, map["emoji"] as? String)
            } else null
        } catch (_: Exception) { null }
    }

    /** Interpreta il content decifrato di un kind:1060: testo semplice o media. */
    fun parseGroupContent(plaintext: String): GroupContent {
        if (plaintext.startsWith("{") && plaintext.contains("\"__flectosFile\"")) {
            try {
                @Suppress("UNCHECKED_CAST")
                val map = gson.fromJson(plaintext, Map::class.java) as? Map<String, Any?>
                if ((map?.get("__flectosFile") as? Double)?.toInt() == 1) {
                    val url = map["url"] as? String
                    @Suppress("UNCHECKED_CAST")
                    val f = map["file"] as? Map<String, Any?>
                    val key = f?.get("decryptionKey") as? String
                    val nonce = f?.get("decryptionNonce") as? String
                    if (url != null && key != null && nonce != null) {
                        return GroupContent("", url, Nip17.FileMeta(
                            fileType = f["fileType"] as? String ?: "application/octet-stream",
                            decryptionKey = key,
                            decryptionNonce = nonce,
                            hash = f["hash"] as? String ?: "",
                            size = (f["size"] as? Double)?.toLong(),
                            dim = f["dim"] as? String
                        ))
                    }
                }
            } catch (_: Exception) { /* non è il nostro envelope: testo */ }
        }
        return GroupContent(plaintext, null, null)
    }

    // --- Tipo B: gestione group key ---

    /** Genera una group key a 32 byte casuale. */
    fun generateGroupKey(): ByteArray = ByteArray(32).also { random.nextBytes(it) }

    fun groupKeyToHex(key: ByteArray): String = key.joinToString("") { "%02x".format(it) }

    fun hexToGroupKey(hex: String): ByteArray =
        ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    // --- Tipo B: cifratura messaggi con group key ---

    fun encryptGroupMessage(content: String, groupKeyHex: String): String {
        val convKey = hexToGroupKey(groupKeyHex)
        return nip44.encryptWithConvKey(content, convKey)
    }

    fun decryptGroupMessage(ciphertext: String, groupKeyHex: String): String {
        val convKey = hexToGroupKey(groupKeyHex)
        return nip44.decryptWithConvKey(ciphertext, convKey)
    }

    // --- Tipo B: build + sign kind:1060 ---

    /** Cifra il content con la group key e costruisce l'evento kind:1060 firmato. */
    suspend fun buildAndSignGroupEvent(
        content: String,
        groupId: String,
        groupKeyHex: String,
        keyVersion: Int,
        expiration: Long? = null
    ): NostrEvent {
        val encryptedContent = encryptGroupMessage(content, groupKeyHex)
        return nip17.buildGroupEventAny(encryptedContent, groupId, keyVersion, expiration)
    }

    /** Decifra un evento kind:1060. */
    fun decryptGroupEvent(event: NostrEvent, groupKeyHex: String): String =
        decryptGroupMessage(event.content, groupKeyHex)

    /**
     * Costruisce e firma un evento addressable Tipo B (kind:39100 metadata o
     * 39101 lista membri): content cifrato con la group key, tag ["g"] e ["d"].
     */
    suspend fun buildAndSignAddressableEvent(
        kind: Int,
        groupId: String,
        groupKeyHex: String,
        plaintextJson: String,
        createdAt: Long = System.currentTimeMillis() / 1000,
    ): NostrEvent {
        val encrypted = encryptGroupMessage(plaintextJson, groupKeyHex)
        return nip17.buildAndSignEvent(kind, listOf(listOf("g", groupId), listOf("d", groupId)), encrypted, createdAt)
    }
}
