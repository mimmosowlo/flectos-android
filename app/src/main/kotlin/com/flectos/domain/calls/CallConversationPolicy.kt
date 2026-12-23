package com.flectos.domain.calls

import com.flectos.data.local.entities.CallRecordEntity

/**
 * Policy pura che fonde lo storico chiamate con l'elenco conversazioni DM
 * (parita' web `src/lib/calls/callConversations.ts`).
 */
object CallConversationPolicy {
    private val HEX64 = Regex("^[0-9a-fA-F]{64}$")

    data class PeerCallSummary(
        val latestCall: CallRecordEntity,
        val hasOwnCall: Boolean,
        val lastHandledCallAt: Long,
        val unreadMissedCount: Int,
    )

    data class MessageConvSummary(
        val contactPubkey: String,
        val lastMessage: String,
        val lastMessageTimestamp: Long,
        val isOwn: Boolean,
        val unreadMessageCount: Int,
        val hasOwnMessage: Boolean,
    )

    data class MergedConvSummary(
        val contactPubkey: String,
        val lastMessage: String,
        val lastTimestamp: Long,
        val isOwn: Boolean,
        val unreadCount: Int,
        val hasOwnMessage: Boolean,
        val lastCall: CallRecordEntity?,
        val showCallPreview: Boolean,
        val hasOwnCall: Boolean,
    )

    fun isIncomingMissed(call: CallRecordEntity): Boolean =
        call.direction == CallRecordEntity.DIR_IN && call.outcome == CallRecordEntity.OUTCOME_MISSED

    fun isOwnOrHandledCall(call: CallRecordEntity): Boolean =
        call.direction == CallRecordEntity.DIR_OUT ||
            call.outcome == CallRecordEntity.OUTCOME_ANSWERED ||
            call.outcome == CallRecordEntity.OUTCOME_DECLINED

    fun isAcceptedCallActivity(call: CallRecordEntity): Boolean =
        call.direction == CallRecordEntity.DIR_OUT ||
            call.outcome == CallRecordEntity.OUTCOME_ANSWERED

    fun summarizeCallsByPeer(
        calls: List<CallRecordEntity>,
        lastReadByPeer: Map<String, Long>,
        lastOwnMessageAtByPeer: Map<String, Long>,
    ): Map<String, PeerCallSummary> {
        val grouped = LinkedHashMap<String, MutableList<CallRecordEntity>>()
        for (call in calls) {
            val peer = call.peerPubkey.lowercase()
            if (!HEX64.matches(peer)) continue
            grouped.getOrPut(peer) { mutableListOf() }.add(call)
        }

        val out = LinkedHashMap<String, PeerCallSummary>(grouped.size)
        for ((peer, list) in grouped) {
            var latest = list.first()
            var hasOwnCall = false
            var lastHandledAt = 0L

            for (c in list) {
                if (
                    c.startedAt > latest.startedAt ||
                    (c.startedAt == latest.startedAt && c.callId < latest.callId)
                ) {
                    latest = c
                }
                if (isAcceptedCallActivity(c)) hasOwnCall = true
                if (isOwnOrHandledCall(c) && c.startedAt > lastHandledAt) {
                    lastHandledAt = c.startedAt
                }
            }

            val boundary = maxOf(
                lastReadByPeer[peer] ?: 0L,
                lastOwnMessageAtByPeer[peer] ?: 0L,
                lastHandledAt,
            )
            val unreadMissed = list.count { isIncomingMissed(it) && it.startedAt > boundary }

            out[peer] = PeerCallSummary(
                latestCall = latest,
                hasOwnCall = hasOwnCall,
                lastHandledCallAt = lastHandledAt,
                unreadMissedCount = unreadMissed,
            )
        }
        return out
    }

    fun mergeConversationsWithCalls(
        messages: List<MessageConvSummary>,
        calls: List<CallRecordEntity>,
        lastReadByPeer: Map<String, Long>,
        lastOwnMessageAtByPeer: Map<String, Long>,
        blocked: Set<String>,
    ): List<MergedConvSummary> {
        val blockedLower = blocked.map { it.lowercase() }.toSet()
        val normalizedRead = lastReadByPeer.mapKeys { it.key.lowercase() }
        val normalizedOwnMsg = lastOwnMessageAtByPeer.mapKeys { it.key.lowercase() }
        val summaries = summarizeCallsByPeer(
            calls = calls.filter { it.peerPubkey.lowercase() !in blockedLower },
            lastReadByPeer = normalizedRead,
            lastOwnMessageAtByPeer = normalizedOwnMsg,
        )

        val seen = HashSet<String>()
        val merged = ArrayList<MergedConvSummary>(messages.size + summaries.size)

        for (msg in messages) {
            val peer = msg.contactPubkey.lowercase()
            if (peer in blockedLower) continue
            seen.add(peer)
            val callSummary = summaries[peer]
            val latestCall = callSummary?.latestCall
            val showCallPreview = latestCall != null && latestCall.startedAt >= msg.lastMessageTimestamp
            val lastTs = if (latestCall != null) maxOf(msg.lastMessageTimestamp, latestCall.startedAt) else msg.lastMessageTimestamp
            val unreadMissed = callSummary?.unreadMissedCount ?: 0

            merged.add(
                MergedConvSummary(
                    contactPubkey = msg.contactPubkey,
                    lastMessage = msg.lastMessage,
                    lastTimestamp = lastTs,
                    isOwn = msg.isOwn,
                    unreadCount = msg.unreadMessageCount + unreadMissed,
                    hasOwnMessage = msg.hasOwnMessage,
                    lastCall = latestCall,
                    showCallPreview = showCallPreview,
                    hasOwnCall = callSummary?.hasOwnCall ?: false,
                )
            )
        }

        for ((peer, callSummary) in summaries) {
            if (peer in seen || peer in blockedLower) continue
            merged.add(
                MergedConvSummary(
                    contactPubkey = peer,
                    lastMessage = "",
                    lastTimestamp = callSummary.latestCall.startedAt,
                    isOwn = false,
                    unreadCount = callSummary.unreadMissedCount,
                    hasOwnMessage = false,
                    lastCall = callSummary.latestCall,
                    showCallPreview = true,
                    hasOwnCall = callSummary.hasOwnCall,
                )
            )
        }

        merged.sortWith(
            compareByDescending<MergedConvSummary> { it.lastTimestamp }
                .thenBy { it.contactPubkey.lowercase() }
        )
        return merged
    }

    fun countUnreadCallsTab(
        calls: List<CallRecordEntity>,
        callsTabSeenAt: Long,
        lastReadByPeer: Map<String, Long>,
        lastOwnMessageAtByPeer: Map<String, Long>,
        blocked: Set<String>,
    ): Int {
        val blockedLower = blocked.map { it.lowercase() }.toSet()
        val normalizedRead = lastReadByPeer.mapKeys { it.key.lowercase() }
        val normalizedOwnMsg = lastOwnMessageAtByPeer.mapKeys { it.key.lowercase() }
        val lastHandledByPeer = HashMap<String, Long>()

        for (c in calls) {
            val peer = c.peerPubkey.lowercase()
            if (!HEX64.matches(peer) || peer in blockedLower) continue
            if (isOwnOrHandledCall(c)) {
                val prev = lastHandledByPeer[peer] ?: 0L
                if (c.startedAt > prev) lastHandledByPeer[peer] = c.startedAt
            }
        }

        var count = 0
        for (c in calls) {
            if (!isIncomingMissed(c)) continue
            val peer = c.peerPubkey.lowercase()
            if (!HEX64.matches(peer) || peer in blockedLower) continue
            val boundary = maxOf(
                callsTabSeenAt,
                normalizedRead[peer] ?: 0L,
                normalizedOwnMsg[peer] ?: 0L,
                lastHandledByPeer[peer] ?: 0L,
            )
            if (c.startedAt > boundary) count++
        }
        return count
    }
}
