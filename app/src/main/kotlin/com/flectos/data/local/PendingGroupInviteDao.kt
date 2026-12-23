package com.flectos.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.flectos.data.local.entities.PendingGroupInviteEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface PendingGroupInviteDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: PendingGroupInviteEntity)

    @Query("DELETE FROM pending_group_invites WHERE groupId = :groupId AND senderPubkey = :senderPubkey")
    suspend fun delete(groupId: String, senderPubkey: String)

    @Query("DELETE FROM pending_group_invites WHERE groupId = :groupId")
    suspend fun deleteAllForGroup(groupId: String)

    @Query("SELECT * FROM pending_group_invites ORDER BY receivedAt DESC")
    fun observeAll(): Flow<List<PendingGroupInviteEntity>>

    @Query("SELECT * FROM pending_group_invites WHERE groupId = :groupId AND senderPubkey = :senderPubkey LIMIT 1")
    suspend fun get(groupId: String, senderPubkey: String): PendingGroupInviteEntity?

    @Query("SELECT EXISTS(SELECT 1 FROM pending_group_invites WHERE groupId = :groupId AND senderPubkey = :senderPubkey)")
    suspend fun exists(groupId: String, senderPubkey: String): Boolean
}