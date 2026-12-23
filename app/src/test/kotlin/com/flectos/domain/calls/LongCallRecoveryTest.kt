package com.flectos.domain.calls

import com.flectos.data.repository.IceServersRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Guardrail per chiamate lunghe su Android:
 *  1. le credenziali TURN effimere vengono marcate in scadenza con margine di
 *     anticipo (2 minuti per TTL lunghi, metà TTL per TTL corti);
 *  2. il recovery ICE ha un cooldown anti-loop ma si riabilita per cambi rete
 *     successivi durante chiamate lunghe;
 *  3. la scadenza del TURN forza il ricaricamento di nuove credenziali prima
 *     dell'ICE restart, mentre i TURN custom (`ephemeralTurn = false`) non
 *     vengono trattati come scaduti.
 */
class LongCallRecoveryTest {

    @Test
    fun `computeExpiresAtMs sottrae 2 minuti su TTL di 4 ore`() {
        val now = 1_000_000L
        val exp = IceServersRepository.computeExpiresAtMs(now, hasRelay = true, ttlSec = 14_400L)
        assertEquals(now + (14_400L * 1000L - 120_000L), exp)
    }

    @Test
    fun `computeExpiresAtMs usa meta TTL su TTL corti senza scendere sotto 30s`() {
        val now = 1_000_000L
        val expShort = IceServersRepository.computeExpiresAtMs(now, hasRelay = true, ttlSec = 120L)
        assertEquals(now + 60_000L, expShort)

        val expMin = IceServersRepository.computeExpiresAtMs(now, hasRelay = true, ttlSec = 40L)
        assertEquals(now + 30_000L, expMin)
    }

    @Test
    fun `canAttemptRecovery rispetta il cooldown anti-loop`() {
        assertTrue(CallSession.canAttemptRecovery(0L, 10_000L))
        assertFalse(CallSession.canAttemptRecovery(10_000L, 10_000L + CallSession.ICE_RECOVERY_COOLDOWN_MS - 1L))
        assertTrue(CallSession.canAttemptRecovery(10_000L, 10_000L + CallSession.ICE_RECOVERY_COOLDOWN_MS))
    }

    @Test
    fun `isTurnExpired rileva solo TURN effimeri scaduti`() {
        val eph = CallSession.IceConfig(emptyList(), hasRelay = true, ephemeralTurn = true, expiresAtMs = 5_000L)
        val custom = CallSession.IceConfig(emptyList(), hasRelay = true, ephemeralTurn = false, expiresAtMs = 5_000L)

        assertFalse(CallSession.isTurnExpired(eph, relayInConfig = true, nowMs = 4_999L))
        assertTrue(CallSession.isTurnExpired(eph, relayInConfig = true, nowMs = 5_000L))
        assertFalse(CallSession.isTurnExpired(eph, relayInConfig = false, nowMs = 6_000L))
        assertFalse(CallSession.isTurnExpired(custom, relayInConfig = true, nowMs = 6_000L))
    }

    @Test
    fun `grace di disconnessione lascia margine dopo il trigger di recovery`() {
        assertTrue(CallSession.ICE_DISCONNECT_RECOVERY_MS > 0L)
        assertTrue(CallSession.ICE_DISCONNECT_GRACE_MS >= CallSession.ICE_DISCONNECT_RECOVERY_MS + 10_000L)
    }
}
