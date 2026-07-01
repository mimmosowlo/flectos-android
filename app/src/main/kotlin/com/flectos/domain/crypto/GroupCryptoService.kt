package com.flectos.domain.crypto

import com.flectos.domain.model.NostrEvent
import java.security.SecureRandom
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class GroupCryptoService @Inject constructor(
    private val nip44: Nip44,
    private val nip17: Nip17
) {
    private val random = SecureRandom()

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
        keyVersion: Int
    ): NostrEvent {
        val encryptedContent = encryptGroupMessage(content, groupKeyHex)
        return nip17.buildGroupEventAny(encryptedContent, groupId, keyVersion)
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
        plaintextJson: String
    ): NostrEvent {
        val encrypted = encryptGroupMessage(plaintextJson, groupKeyHex)
        return nip17.buildAndSignEvent(kind, listOf(listOf("g", groupId), listOf("d", groupId)), encrypted)
    }
}
