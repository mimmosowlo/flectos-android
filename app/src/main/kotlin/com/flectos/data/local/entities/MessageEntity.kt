package com.flectos.data.local.entities

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "messages",
    indices = [Index("conversationId"), Index("createdAt"), Index("groupId")]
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
    val rumorId: String? = null,         // id del kind:14 rumor — uguale per mittente e destinatario
    val replyToId: String? = null,       // rumorId del messaggio citato (tag ["e", ...] NIP-17)
    val replyToContent: String? = null,
    val replyToIsOwn: Boolean? = null,
    val groupId: String? = null          // null per DM, valorizzato per messaggi di gruppo
)
