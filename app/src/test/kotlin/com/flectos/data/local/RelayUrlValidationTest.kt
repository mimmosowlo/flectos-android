package com.flectos.data.local

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RelayUrlValidationTest {

    @Test
    fun `accepts valid wss relay urls`() {
        assertTrue(RelayRepository.isValidRelayUrl("wss://nos.lol"))
        assertTrue(RelayRepository.isValidRelayUrl("wss://relay.example.com:8443/path"))
    }

    @Test
    fun `rejects malformed or non-wss relay urls`() {
        assertFalse(RelayRepository.isValidRelayUrl("wss://"))
        assertFalse(RelayRepository.isValidRelayUrl("wss://bad host"))
        assertFalse(RelayRepository.isValidRelayUrl("ws://nos.lol"))
        assertFalse(RelayRepository.isValidRelayUrl("https://nos.lol"))
        assertFalse(RelayRepository.isValidRelayUrl("wss://nos.lol:99999"))
    }
}
