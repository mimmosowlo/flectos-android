package com.flectos.data.local

import com.flectos.data.local.RelayRepository.Companion.DEFAULT_RELAYS
import com.flectos.data.local.RelayRepository.Companion.RELAY_LIST_VERSION
import com.flectos.data.local.RelayRepository.Companion.effectiveRelays
import com.flectos.data.local.RelayRepository.Companion.migrateStoredRelays
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * Parità con src/store/__tests__/relayStoreMigration.test.ts del sito: chi aveva
 * relay.0xchat.com (NXDOMAIN dal 2026-11) riceve nostr.mom, chi non l'aveva no.
 */
class RelayMigrationTest {

    @Test
    fun `il vecchio default con 0xchat diventa il nuovo default`() {
        val old = setOf("wss://nos.lol", "wss://relay.primal.net", "wss://relay.damus.io", "wss://relay.0xchat.com")
        assertEquals(DEFAULT_RELAYS.sorted(), migrateStoredRelays(old))
    }

    @Test
    fun `chi non aveva 0xchat non riceve il sostituto`() {
        assertEquals(
            listOf("wss://my.relay.example", "wss://nos.lol"),
            migrateStoredRelays(setOf("wss://nos.lol", "wss://my.relay.example")),
        )
    }

    @Test
    fun `nessun doppione se il sostituto c'era gia'`() {
        assertEquals(listOf("wss://nostr.mom"), migrateStoredRelays(setOf("wss://nostr.mom", "wss://relay.0xchat.com")))
    }

    @Test
    fun `deprecati senza sostituto e url non validi spariscono`() {
        assertEquals(
            listOf("wss://nos.lol"),
            migrateStoredRelays(setOf("wss://relay.snort.social", "https://nos.lol", "wss://nos.lol")),
        )
    }

    @Test
    fun `lista vuota o solo deprecati torna ai default`() {
        assertEquals(DEFAULT_RELAYS, migrateStoredRelays(null))
        assertEquals(DEFAULT_RELAYS, migrateStoredRelays(setOf("wss://relay.snort.social")))
    }

    @Test
    fun `i default non contengono relay ritirati e sono allineati al sito`() {
        assertFalse("wss://relay.0xchat.com" in DEFAULT_RELAYS)
        assertEquals(listOf("wss://nos.lol", "wss://relay.primal.net", "wss://relay.damus.io", "wss://nostr.mom"), DEFAULT_RELAYS)
    }

    // Il ritiro è una tantum, legato alla versione salvata (parità col sito).
    // Prima spariva a ogni lettura anche un relay riaggiunto apposta.

    @Test
    fun `lista senza versione - riceve il ritiro`() {
        assertEquals(listOf("wss://nos.lol", "wss://nostr.mom"),
            effectiveRelays(setOf("wss://nos.lol", "wss://relay.0xchat.com", "wss://relay.snort.social"), null))
    }

    @Test
    fun `lista alla versione corrente - un relay ritirato riaggiunto resta`() {
        assertEquals(listOf("wss://nos.lol", "wss://relay.0xchat.com"),
            effectiveRelays(setOf("wss://nos.lol", "wss://relay.0xchat.com"), RELAY_LIST_VERSION))
    }

    @Test
    fun `alla versione corrente restano controllo URL e default`() {
        assertEquals(listOf("wss://nos.lol"),
            effectiveRelays(setOf("https://evil.example", "wss://nos.lol"), RELAY_LIST_VERSION))
        assertEquals(DEFAULT_RELAYS, effectiveRelays(emptySet(), RELAY_LIST_VERSION))
    }
}
