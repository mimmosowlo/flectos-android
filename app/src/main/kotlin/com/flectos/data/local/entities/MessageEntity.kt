package com.flectos.data.local.entities

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "messages",
    indices = [Index("conversationId"), Index("createdAt")]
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
    val replyToId: String? = null,
    val replyToContent: String? = null,
    val replyToIsOwn: Boolean? = null
)
