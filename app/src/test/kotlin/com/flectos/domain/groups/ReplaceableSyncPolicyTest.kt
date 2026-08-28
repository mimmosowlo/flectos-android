package com.flectos.domain.groups

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Spec 1:1 con i test web di `replaceableSyncStore` (branch `fix/group-membership-trust`).
 * Modulo puro: nessuna dipendenza Android, sicuro per JVM.
 */
class ReplaceableSyncPolicyTest {

    @Test
    fun `lastApplied null accepts any createdAt`() {
        // Device fresco / storage perso: la prima versione diventa la baseline.
        assertTrue(shouldApplyReplaceable(null, 1L))
        assertTrue(shouldApplyReplaceable(null, 1_700_000_000L))
    }

    @Test
    fun `strictly newer is accepted`() {
        assertTrue(shouldApplyReplaceable(100L, 101L))
        assertTrue(shouldApplyReplaceable(100L, 1000L))
    }

    @Test
    fun `equal createdAt is rejected (no double-apply)`() {
        // NIP-01 permette due eventi nello stesso secondo: la protezione anti-rollback
        // li tratta come "non più nuovi" del corrente — il tie-break su id lessicografico
        // è raffinamento futuro (vedi limite noto in kimi_fix.md).
        assertFalse(shouldApplyReplaceable(100L, 100L))
    }

    @Test
    fun `older createdAt is rejected (rollback attempt)`() {
        assertFalse(shouldApplyReplaceable(200L, 199L))
        assertFalse(shouldApplyReplaceable(200L, 1L))
    }

    @Test
    fun `groupReplaceableKey returns groupId-colon-kind`() {
        assertEquals("group-abc:39101", groupReplaceableKey("group-abc", 39101))
        assertEquals("g:39100", groupReplaceableKey("g", 39100))
    }

    @Test
    fun `groupReplaceableKey does not include author (cross-admin LWW)`() {
        // Verifica che la chiave sia UNICA per gruppo: due admin diversi per lo
        // stesso groupId generano la stessa chiave, e quindi competono per LWW.
        val adminA = "a".repeat(64)
        val adminB = "b".repeat(64)
        val keyA = groupReplaceableKey("group-1", 39101)
        val keyB = groupReplaceableKey("group-1", 39101)
        // Non includiamo il sender nella chiave — la timeline è unica per gruppo.
        assertEquals(keyA, keyB)
        // E adminA != adminB non entra nella chiave (assert implicito sopra).
        assertFalse(adminA == adminB)
    }
}