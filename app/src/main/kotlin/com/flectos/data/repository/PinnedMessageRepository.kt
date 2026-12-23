package com.flectos.data.repository

import com.flectos.data.local.PinnedMessageDao
import com.flectos.data.local.PinnedMessageRow
import com.flectos.data.local.entities.PinnedMessageEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class PinnedMessageRepository @Inject constructor(
    private val dao: PinnedMessageDao,
) {
    fun observeResolvedForConversation(conversationId: String): Flow<List<PinnedMessageRow>> =
        dao.observeResolvedForConversation(conversationId).map { rows ->
            val nowSec = System.currentTimeMillis() / 1000L
            rows
                .filter { it.expiresAt == null || it.expiresAt > nowSec }
                .distinctBy { it.targetId }
        }

    fun observePinnedTargetIds(conversationId: String): Flow<Set<String>> =
        dao.observeActiveForConversation(conversationId).map { entries ->
            entries.map { it.targetId }.toSet()
        }

    suspend fun get(conversationId: String, targetId: String): PinnedMessageEntity? =
        dao.get(conversationId, targetId.trim())

    suspend fun applyPin(
        conversationId: String,
        targetId: String,
        pinned: Boolean,
        updatedAt: Long,
        pinnedBy: String,
    ): Boolean {
        val cleanTarget = targetId.trim()
        if (conversationId.isBlank() || cleanTarget.isEmpty() || cleanTarget.length > MAX_TARGET_ID_LEN) {
            return false
        }
        val existing = dao.get(conversationId, cleanTarget)
        if (!shouldApply(existing, pinned, updatedAt)) return false
        dao.upsert(
            PinnedMessageEntity(
                conversationId = conversationId,
                targetId = cleanTarget,
                pinned = pinned,
                updatedAt = updatedAt,
                pinnedBy = pinnedBy,
            )
        )
        return true
    }

    suspend fun deleteConversation(conversationId: String) =
        dao.deleteConversation(conversationId)

    companion object {
        const val MAX_PINNED_PER_CONVERSATION = 10
        const val MAX_TARGET_ID_LEN = 128

        /**
         * LWW merge rule with deterministic unpin tie-break (parity with Web `pinPolicy.ts`):
         * - Older timestamp is ignored (prevents stale replays).
         * - Newer timestamp wins.
         * - Equal timestamp applies only when unpinning an active pin.
         */
        fun shouldApply(
            existing: PinnedMessageEntity?,
            incomingPinned: Boolean,
            incomingUpdatedAt: Long,
        ): Boolean {
            if (incomingUpdatedAt <= 0L) return false
            if (existing == null) return true
            if (incomingUpdatedAt < existing.updatedAt) return false
            if (incomingUpdatedAt > existing.updatedAt) return true
            return existing.pinned && !incomingPinned
        }

        /** Monotonic timestamp so rapid pin -> unpin -> pin within one second converges. */
        fun nextTimestamp(
            existing: PinnedMessageEntity?,
            nowSec: Long = System.currentTimeMillis() / 1000L,
        ): Long {
            val safeNow = if (nowSec > 0L) nowSec else System.currentTimeMillis() / 1000L
            return if (existing == null) safeNow else maxOf(safeNow, existing.updatedAt + 1L)
        }
    }
}
