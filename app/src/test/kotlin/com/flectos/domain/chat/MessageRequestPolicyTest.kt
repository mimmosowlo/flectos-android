package com.flectos.domain.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MessageRequestPolicyTest {

    private val me = "a".repeat(64)
    private val alice = "b".repeat(64)
    private val bob = "c".repeat(64)
    private val stranger = "d".repeat(64)
    private val stranger2 = "e".repeat(64)

    @Test
    fun selfChatIsAccepted() {
        assertFalse(
            MessageRequestPolicy.isMessageRequest(
                contactPubkey = me,
                myPubkey = me,
                savedContacts = emptySet(),
                nicknames = emptyMap(),
                hasOwnMessage = false,
                hasIncomingMessage = true,
            ),
        )
    }

    @Test
    fun savedContactIsAccepted() {
        assertFalse(
            MessageRequestPolicy.isMessageRequest(
                contactPubkey = alice,
                myPubkey = me,
                savedContacts = setOf(alice),
                nicknames = emptyMap(),
                hasOwnMessage = false,
                hasIncomingMessage = true,
            ),
        )
    }

    @Test
    fun nicknamedContactIsAcceptedButBlankNicknameStaysRequest() {
        assertFalse(
            MessageRequestPolicy.isMessageRequest(
                contactPubkey = alice,
                myPubkey = me,
                savedContacts = emptySet(),
                nicknames = mapOf(alice to "Alice"),
                hasOwnMessage = false,
                hasIncomingMessage = true,
            ),
        )
        assertTrue(
            MessageRequestPolicy.isMessageRequest(
                contactPubkey = stranger,
                myPubkey = me,
                savedContacts = emptySet(),
                nicknames = mapOf(stranger to "   "),
                hasOwnMessage = false,
                hasIncomingMessage = true,
            ),
        )
    }

    @Test
    fun conversationWithOwnMessageIsAccepted() {
        assertFalse(
            MessageRequestPolicy.isMessageRequest(
                contactPubkey = stranger,
                myPubkey = me,
                savedContacts = emptySet(),
                nicknames = emptyMap(),
                hasOwnMessage = true,
                hasIncomingMessage = true,
            ),
        )
    }

    @Test
    fun emptyChatWithoutIncomingMessageIsNotRequest() {
        assertFalse(
            MessageRequestPolicy.isMessageRequest(
                contactPubkey = stranger,
                myPubkey = me,
                savedContacts = emptySet(),
                nicknames = emptyMap(),
                hasOwnMessage = false,
                hasIncomingMessage = false,
            ),
        )
    }

    @Test
    fun unsavedUnnamedIncomingOnlyDmIsRequest() {
        assertTrue(
            MessageRequestPolicy.isMessageRequest(
                contactPubkey = stranger,
                myPubkey = me,
                savedContacts = emptySet(),
                nicknames = emptyMap(),
                hasOwnMessage = false,
                hasIncomingMessage = true,
            ),
        )
    }

    @Test
    fun partitionConversationsPreservesOrder() {
        data class Item(val pk: String, val own: Boolean)
        val items = listOf(
            Item(stranger, false),
            Item(alice, false),
            Item(me, true),
            Item(bob, true),
            Item(stranger2, false),
        )
        val result = MessageRequestPolicy.partitionConversations(
            conversations = items,
            myPubkey = me,
            savedContacts = setOf(alice),
            nicknames = emptyMap(),
            pubkeyOf = { it.pk },
            hasOwnMessageOf = { it.own },
        )
        assertEquals(listOf(alice, me, bob), result.accepted.map { it.pk })
        assertEquals(listOf(stranger, stranger2), result.requests.map { it.pk })
    }
}
