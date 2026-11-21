package com.flectos.data.local

import com.flectos.data.local.RelayRepository.Companion.DEFAULT_RELAYS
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
}
