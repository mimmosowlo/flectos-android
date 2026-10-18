package com.flectos.domain.groups

import org.junit.Assert.assertEquals
import org.junit.Test

class GroupControlConsentTest {
    private val sender = "a".repeat(64)
    private val me = "b".repeat(64)
    private val key = IncomingGroupKeyPayload("group", "c".repeat(64), 1)

    @Test fun `claimed bootstrap admin cannot distribute keys before consent`() {
        val state = GroupKeyLocalState(true, true, emptyList(), me, groupConfirmed = false, groupType = "small")
        assertEquals(GroupKeyVerdict.Reject(GroupKeyRejectReason.GROUP_UNCONFIRMED), evaluateIncomingGroupKey(key, sender, state))
    }
    @Test fun `consent to small group does not convert it to a key based group`() {
        val state = GroupKeyLocalState(true, true, emptyList(), me, groupConfirmed = true, groupType = "small")
        assertEquals(GroupKeyVerdict.Reject(GroupKeyRejectReason.WRONG_GROUP_TYPE), evaluateIncomingGroupKey(key, sender, state))
    }
    @Test fun `unknown external group key waits for explicit invitation acceptance`() {
        assertEquals(GroupKeyVerdict.PendingInvite, evaluateIncomingGroupKey(key, sender, GroupKeyLocalState(false, false, emptyList(), me)))
    }
    @Test fun `confirmed large group admin can still rotate keys`() {
        assertEquals(GroupKeyVerdict.Accept, evaluateIncomingGroupKey(key.copy(keyVersion = 2), sender, GroupKeyLocalState(true, true, listOf(1), me)))
    }
}
