package com.flectos.data.local.entities

import androidx.room.Entity
import androidx.room.Index

@Entity(
    tableName = "group_members",
    primaryKeys = ["groupId", "pubkey"],
    indices = [Index("groupId")]
)
data class GroupMemberEntity(
    val groupId: String,
    val pubkey: String,
    val role: String,            // "admin" | "member"
    val addedAt: Long
)
