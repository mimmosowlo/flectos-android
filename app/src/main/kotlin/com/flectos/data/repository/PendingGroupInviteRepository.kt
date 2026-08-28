package com.flectos.data.repository

import com.flectos.data.local.PendingGroupInviteDao
import com.flectos.data.local.entities.PendingGroupInviteEntity
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Wrapper Hilt-thin sopra [PendingGroupInviteDao]. Le regole di trust e la logica
 * di "accetta/rifiuta" restano in [GroupRepository]: qui solo persistenza e
 * reattività, per non allargare il contratto del repository principale.
 */
@Singleton
class PendingGroupInviteRepository @Inject constructor(
    private val dao: PendingGroupInviteDao,
) {
    fun observeAll(): Flow<List<PendingGroupInviteEntity>> = dao.observeAll()

    suspend fun get(groupId: String, senderPubkey: String): PendingGroupInviteEntity? =
        dao.get(groupId, senderPubkey)

    suspend fun exists(groupId: String, senderPubkey: String): Boolean =
        dao.exists(groupId, senderPubkey)

    suspend fun upsert(entity: PendingGroupInviteEntity) = dao.upsert(entity)

    suspend fun delete(groupId: String, senderPubkey: String) =
        dao.delete(groupId, senderPubkey)
}