package com.flectos.data.local.entities

import androidx.room.Entity

@Entity(
    tableName = "group_keys",
    primaryKeys = ["groupId", "keyVersion"]
)
data class GroupKeyEntity(
    val groupId: String,
    val keyVersion: Int,
    val keyHex: String,          // 32 byte hex; cifrato a riposo da SQLCipher
    val receivedAt: Long
)
