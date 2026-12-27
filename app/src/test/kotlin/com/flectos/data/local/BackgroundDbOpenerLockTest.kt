package com.flectos.data.local

import com.flectos.data.notifications.AppStateTracker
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
}
