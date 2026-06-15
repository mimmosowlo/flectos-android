package com.flectos.data.local.entities

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "groups",
    indices = [Index("lastMessageAt")]
)
data class GroupEntity(
    @PrimaryKey val groupId: String,
    val name: String,
    val picture: String?,
    val groupType: String,       // "small" | "large"
    val access: String,          // "closed" | "open"
    val myRole: String,          // "admin" | "member"
    val createdAt: Long,
    val lastMessageAt: Long = 0,
    val unreadCount: Int = 0
)
