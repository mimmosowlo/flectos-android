package com.flectos.data.local.entities

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "messages",
    indices = [Index("conversationId"), Index("createdAt"), Index("groupId"), Index(value = ["conversationId", "createdAt", "id"])]
)
data class MessageEntity(
    @PrimaryKey val id: String,
    val conversationId: String,
    val senderPubkey: String,
    val content: String,
    val createdAt: Long,
    val isOwn: Boolean,
    val mediaUrl: String? = null,
    val mediaType: String? = null,
    // Media E2EE (NIP-17 kind:15): presenti solo se il file è cifrato. Il DB è già
    // cifrato at-rest da SQLCipher, quindi questi segreti sono protetti su disco.
    val mediaKey: String? = null,        // AES-GCM key hex (monouso per file)
    val mediaNonce: String? = null,      // AES-GCM nonce hex
    val mediaHash: String? = null,       // SHA-256 hex del ciphertext (tag "x")
    val mediaMime: String? = null,       // MIME del file originale (tag "file-type")
    val mediaName: String? = null,       // Nome file sanitizzato (estensione cifrata "file-name")
    val mediaSize: Long? = null,         // Dimensione del file originale in byte (tag "size")
    val rumorId: String? = null,         // id del kind:14 rumor — uguale per mittente e destinatario
    val replyToId: String? = null,       // rumorId del messaggio citato (tag ["e", ...] NIP-17)
    val replyToContent: String? = null,
    val replyToIsOwn: Boolean? = null,
    val groupId: String? = null,         // null per DM, valorizzato per messaggi di gruppo
    val expiresAt: Long? = null          // NIP-40: unix di scadenza (dal tag "expiration" del gift wrap); purge dopo
)
