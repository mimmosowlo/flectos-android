package com.flectos.ui.settings

import com.flectos.data.local.DatabaseHolder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regressione per A-SEC-2 (audit 2026-12-05):
 * - single-account logout → cancella passphrase condivisa e DB (nessun file orfano al re-login);
 * - multi-account logout → conserva passphrase condivisa per gli altri account e attiva il prossimo.
 */
class LogoutCleanupPolicyTest {

    @Test
    fun `unico account - azzera la passphrase condivisa e torna al login`() {
        val plan = LogoutPolicy.plan(emptyList())
        assertTrue(plan.wipeSharedPassphrase)
        assertNull(plan.nextActivePubkey)
    }

    @Test
    fun `multi-account - preserva la passphrase condivisa e passa al prossimo account`() {
        val other = "b".repeat(64)
        val third = "c".repeat(64)
        val plan = LogoutPolicy.plan(listOf(other, third))
        assertFalse(plan.wipeSharedPassphrase)
        assertEquals(other, plan.nextActivePubkey)
    }

    @Test
    fun `DatabaseHolder closeAndReset riporta isReady a false`() {
        val holder = DatabaseHolder()
        assertFalse(holder.isReady())
        holder.closeAndReset()
        assertFalse(holder.isReady())
    }
}
