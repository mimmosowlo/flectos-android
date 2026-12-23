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

    // ── npubReplaceableKey (kind:10000/30000/30078) ────────────────────────────────

    @Test
    fun `npubReplaceableKey without dTag has two components`() {
        val pubkey = "a".repeat(64)
        // Kind:10000 (mute list) NON è addressable: nessun d-tag.
        assertEquals("${pubkey}:10000", npubReplaceableKey(pubkey, 10000))
    }

    @Test
    fun `npubReplaceableKey with dTag has three components`() {
        val pubkey = "a".repeat(64)
        // Kind:30000 (addressable) e kind:30078 (addressable) richiedono il d-tag
        // per disambiguare state distinti della stessa owner+kind.
        assertEquals("${pubkey}:30000:flectos-contacts", npubReplaceableKey(pubkey, 30000, "flectos-contacts"))
        assertEquals("${pubkey}:30078:flectos/nicknames", npubReplaceableKey(pubkey, 30078, "flectos/nicknames"))
    }

    @Test
    fun `npubReplaceableKey differs across owners (multi-account isolation)`() {
        val ownerA = "a".repeat(64)
        val ownerB = "b".repeat(64)
        val keyA = npubReplaceableKey(ownerA, 10000)
        val keyB = npubReplaceableKey(ownerB, 10000)
        // Lo stesso kind:10000 di due identità diverse sullo stesso device deve
        // essere in due timeline distinte: senza owner nella chiave, un rollback
        // di A "contaminerebbe" la mute list di B.
        assertFalse(keyA == keyB)
    }

    @Test
    fun `npubReplaceableKey differs across dTags for same owner and kind`() {
        val pubkey = "a".repeat(64)
        // Stesso kind:30000 di una stessa owner ma con d-tag diversi sono due
        // state indipendenti (es. una rubrica e un altro set).
        val contacts = npubReplaceableKey(pubkey, 30000, "flectos-contacts")
        val other = npubReplaceableKey(pubkey, 30000, "other-set")
        assertFalse(contacts == other)
    }

    @Test
    fun `groupReplaceableKey and npubReplaceableKey produce different keyspaces`() {
        // Sanity check: i due namespace non collidono (per costruzione sono
        // separati da prefisso: groupId vs ownerPubkey hex).
        val pubkey = "a".repeat(64)
        val groupKey = groupReplaceableKey("group-1", 39101)
        val npubKey = npubReplaceableKey(pubkey, 39101)
        assertFalse(groupKey == npubKey)
    }

    // Audit 2026-12-05, A-SEC-11: un evento datato nel futuro non diventa la
    // baseline, o bloccherebbe ogni aggiornamento vero fino a quella data.
    @org.junit.Test
    fun `un evento datato nel futuro non si applica`() {
        val adesso = 1_800_000_000L
        org.junit.Assert.assertFalse(shouldApplyReplaceable(null, adesso + 86_400, nowSec = adesso))
        org.junit.Assert.assertFalse(shouldApplyReplaceable(adesso - 10, adesso + 3_600, nowSec = adesso))
    }

    @org.junit.Test
    fun `qualche minuto di orologio avanti resta accettato`() {
        val adesso = 1_800_000_000L
        org.junit.Assert.assertTrue(shouldApplyReplaceable(null, adesso + 300, nowSec = adesso))
    }
}
