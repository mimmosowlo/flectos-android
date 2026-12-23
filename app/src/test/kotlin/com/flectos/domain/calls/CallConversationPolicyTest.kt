package com.flectos.domain.calls

import com.flectos.data.local.entities.CallRecordEntity
import com.flectos.domain.chat.MessageRequestPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CallConversationPolicyTest {
    private val alice = "a".repeat(64)
    private val bob = "b".repeat(64)
    private val charlie = "c".repeat(64)
    private val me = "f".repeat(64)

    private fun call(
        id: String,
        peer: String,
        startedAt: Long,
        direction: String = CallRecordEntity.DIR_IN,
        outcome: String = CallRecordEntity.OUTCOME_MISSED,
        media: String = CallRecordEntity.MEDIA_VOICE,
        durationSec: Long = 0L,
    ) = CallRecordEntity(
        callId = id,
        conversationId = peer,
        peerPubkey = peer,
        direction = direction,
        outcome = outcome,
        media = media,
        startedAt = startedAt,
        durationSec = durationSec,
        relayUsed = false,
        addressExposed = false,
    )

    @Test
    fun `chiamata piu recente promuove in cima la chat e attiva anteprima chiamata`() {
        val messages = listOf(
            CallConversationPolicy.MessageConvSummary(alice, "vecchio", 100L, false, 0, true),
            CallConversationPolicy.MessageConvSummary(bob, "recente", 200L, true, 0, true),
        )
        val merged = CallConversationPolicy.mergeConversationsWithCalls(
            messages = messages,
            calls = listOf(call("c1", alice, 300L)),
            lastReadByPeer = emptyMap(),
            lastOwnMessageAtByPeer = emptyMap(),
            blocked = emptySet(),
        )
        assertEquals(listOf(alice, bob), merged.map { it.contactPubkey })
        assertTrue(merged[0].showCallPreview)
        assertFalse(merged[1].showCallPreview)
        assertEquals(300L, merged[0].lastTimestamp)
        assertEquals(1, merged[0].unreadCount)
    }

    @Test
    fun `messaggio piu recente mantiene anteprima messaggio ma somma chiamata persa`() {
        val messages = listOf(
            CallConversationPolicy.MessageConvSummary(alice, "ciao", 500L, false, 2, false),
        )
        val merged = CallConversationPolicy.mergeConversationsWithCalls(
            messages = messages,
            calls = listOf(call("c1", alice, 400L)),
            lastReadByPeer = emptyMap(),
            lastOwnMessageAtByPeer = emptyMap(),
            blocked = emptySet(),
        )
        assertFalse(merged[0].showCallPreview)
        assertEquals(500L, merged[0].lastTimestamp)
        assertEquals(3, merged[0].unreadCount)
    }

    @Test
    fun `conversazioni solo chiamate rispettano classificazione richieste`() {
        val calls = listOf(
            call("c-in", alice, 150L, CallRecordEntity.DIR_IN, CallRecordEntity.OUTCOME_MISSED),
            call("c-out", bob, 250L, CallRecordEntity.DIR_OUT, CallRecordEntity.OUTCOME_CANCELLED),
            call("c-ans", charlie, 350L, CallRecordEntity.DIR_IN, CallRecordEntity.OUTCOME_ANSWERED, durationSec = 42L),
        )
        val merged = CallConversationPolicy.mergeConversationsWithCalls(
            messages = emptyList(),
            calls = calls,
            lastReadByPeer = emptyMap(),
            lastOwnMessageAtByPeer = emptyMap(),
            blocked = emptySet(),
        )
        assertEquals(listOf(charlie, bob, alice), merged.map { it.contactPubkey })

        val partitioned = MessageRequestPolicy.partitionConversations(
            conversations = merged,
            myPubkey = me,
            savedContacts = emptySet(),
            nicknames = emptyMap(),
            pubkeyOf = { it.contactPubkey },
            hasOwnMessageOf = { it.hasOwnMessage || it.isOwn || it.hasOwnCall },
        )
        assertEquals(listOf(charlie, bob), partitioned.accepted.map { it.contactPubkey })
        assertEquals(listOf(alice), partitioned.requests.map { it.contactPubkey })
    }

    @Test
    fun `unread si azzera da lastRead, lastSent, chiamata gestita e ignora bloccati`() {
        val calls = listOf(
            call("c1", alice, 100L),
            call("c2", bob, 200L),
            call("c3", charlie, 300L),
            call("c4", charlie, 350L, CallRecordEntity.DIR_OUT, CallRecordEntity.OUTCOME_CANCELLED),
        )
        val merged = CallConversationPolicy.mergeConversationsWithCalls(
            messages = emptyList(),
            calls = calls,
            lastReadByPeer = mapOf(alice to 100L),
            lastOwnMessageAtByPeer = mapOf(bob to 250L),
            blocked = emptySet(),
        )
        assertTrue(merged.all { it.unreadCount == 0 })

        val blockedMerged = CallConversationPolicy.mergeConversationsWithCalls(
            messages = emptyList(),
            calls = calls,
            lastReadByPeer = emptyMap(),
            lastOwnMessageAtByPeer = emptyMap(),
            blocked = setOf(alice),
        )
        assertFalse(blockedMerged.any { it.contactPubkey == alice })
    }

    @Test
    fun `countUnreadCallsTab rispetta seenAt, readAt, lastSent, gestite e blocchi`() {
        val calls = listOf(
            call("c1", alice, 100L),
            call("c2", alice, 200L),
            call("c3", bob, 250L),
            call("c4", charlie, 300L),
            call("c5", charlie, 350L, CallRecordEntity.DIR_IN, CallRecordEntity.OUTCOME_DECLINED),
            call("c6", bob, 400L, CallRecordEntity.DIR_OUT, CallRecordEntity.OUTCOME_MISSED),
        )
        assertEquals(
            1,
            CallConversationPolicy.countUnreadCallsTab(
                calls = calls,
                callsTabSeenAt = 150L,
                lastReadByPeer = emptyMap(),
                lastOwnMessageAtByPeer = emptyMap(),
                blocked = setOf(bob),
            ),
        )
        assertEquals(
            0,
            CallConversationPolicy.countUnreadCallsTab(
                calls = calls,
                callsTabSeenAt = 0L,
                lastReadByPeer = mapOf(alice to 200L),
                lastOwnMessageAtByPeer = mapOf(bob to 260L),
                blocked = emptySet(),
            ),
        )
    }
}
