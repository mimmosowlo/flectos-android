package com.flectos.data.repository

import com.flectos.data.local.BlockedDao
import com.flectos.data.local.entities.BlockedUserEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Block/mute locale (parità web). I dati vivono nel DB per-account (SQLCipher), mai
 * pubblicati sui relay. Il filtro in ricezione è in MessageRepository.handleGiftWrap.
 */
@Singleton
class BlockRepository @Inject constructor(
    private val blockedDao: BlockedDao,
    private val muteSync: MuteSyncRepository,
) {
    fun blocked(): Flow<List<BlockedUserEntity>> = blockedDao.getAll()

    /** Set delle pubkey bloccate, per controlli reattivi nelle UI. */
    fun blockedPubkeys(): Flow<Set<String>> =
        blockedDao.getAll().map { list -> list.map { it.pubkey }.toSet() }

    suspend fun isBlocked(pubkey: String): Boolean = blockedDao.isBlocked(pubkey)

    suspend fun block(pubkey: String) {
        blockedDao.upsert(BlockedUserEntity(pubkey, System.currentTimeMillis() / 1000))
        muteSync.push() // sync opt-in (no-op se disattivato)
    }

    suspend fun unblock(pubkey: String) {
        blockedDao.delete(pubkey)
        muteSync.push()
    }
}
