package com.flectos.data.local

import com.flectos.data.notifications.AppStateTracker
import com.flectos.data.notifications.executeNotificationAction
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackgroundDbOpenerLockTest {

    @Test
    fun `isEffectivelyLocked returns false when biometric is disabled`() {
        val state = AppStateTracker()
        state.isAppLocked = true
        state.backgroundedAtElapsedMs = 1_000L
        assertFalse(state.isEffectivelyLocked(biometricEnabled = false, nowElapsedMs = 999_999L))
    }

    @Test
    fun `isEffectivelyLocked returns true when explicitly locked`() {
        val state = AppStateTracker()
        state.isAppLocked = true
        assertTrue(state.isEffectivelyLocked(biometricEnabled = true, nowElapsedMs = 10_000L))
    }

    @Test
    fun `isEffectivelyLocked returns true once background timeout elapses`() {
        val state = AppStateTracker()
        state.backgroundedAtElapsedMs = 10_000L
        val timeout = AppStateTracker.DEFAULT_LOCK_AFTER_BG_MS
        assertFalse(state.isEffectivelyLocked(biometricEnabled = true, nowElapsedMs = 10_000L + timeout - 1L))
        assertTrue(state.isEffectivelyLocked(biometricEnabled = true, nowElapsedMs = 10_000L + timeout))
    }

    @Test
    fun `executeNotificationAction invokes onLocked and skips side effects when DB locked`() = runBlocking {
        var lockedCalled = false
        var dmSent = false
        var dmRead = false
        var cancelled = false

        val ok = executeNotificationAction(
            isPubkey = true,
            replyText = "hello",
            openDbIfAllowed = { false },
            ensureRelayConnected = {},
            sendDm = { dmSent = true },
            sendGroup = {},
            markDmRead = { dmRead = true },
            markGroupRead = {},
            cancelNotification = { cancelled = true },
            onLocked = { lockedCalled = true },
        )

        assertFalse(ok)
        assertTrue(lockedCalled)
        assertFalse(dmSent)
        assertFalse(dmRead)
        assertFalse(cancelled)
    }
}
