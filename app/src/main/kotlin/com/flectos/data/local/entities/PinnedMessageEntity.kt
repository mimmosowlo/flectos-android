package com.flectos.data.local.entities

import androidx.room.Entity
import androidx.room.Index

@Entity(
    tableName = "pinned_messages",
    primaryKeys = ["conversationId", "targetId"],
    indices = [Index(value = ["conversationId", "pinned", "updatedAt"])],
)
data class PinnedMessageEntity(
    val conversationId: String,
    val targetId: String,
    val pinned: Boolean,
    val updatedAt: Long,
    val pinnedBy: String,
)
