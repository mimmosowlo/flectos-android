package com.flectos.data.repository

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OutboxPolicyTest {

    @Test
    fun `appena inviato e' in invio, dopo la soglia e' non inviato`() {
        assertEquals(SendState.SENDING, OutboxPolicy.stateOf(createdAtMs = 1_000, nowMs = 1_000))
        assertEquals(SendState.SENDING, OutboxPolicy.stateOf(1_000, 1_000 + OutboxPolicy.FAILED_AFTER_MS - 1))
        assertEquals(SendState.FAILED, OutboxPolicy.stateOf(1_000, 1_000 + OutboxPolicy.FAILED_AFTER_MS))
    }

    @Test
    fun `un messaggio ancora in volo non si ripubblica`() {
        assertFalse(OutboxPolicy.dueForRetry(createdAtMs = 10_000, nowMs = 10_000 + 100))
        assertTrue(OutboxPolicy.dueForRetry(10_000, 10_000 + OutboxPolicy.RETRY_MIN_AGE_MS))
    }

    @Test
    fun `basta un relay che accetta, i rifiuti degli altri non contano`() {
        assertFalse(OutboxPolicy.accepted(emptyList()))
        assertFalse(OutboxPolicy.accepted(listOf(false, false)))
        assertTrue(OutboxPolicy.accepted(listOf(false, true)))
    }
}
