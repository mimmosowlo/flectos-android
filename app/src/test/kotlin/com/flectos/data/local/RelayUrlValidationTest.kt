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

    @Test
    fun `accepts valid https upload server urls`() {
        assertTrue(RelayRepository.isValidUploadServerUrl("https://nostr.build/api/v2/upload/files"))
        assertTrue(RelayRepository.isValidUploadServerUrl("https://media.example.com:8443/upload"))
    }

    @Test
    fun `rejects malformed or non-https upload server urls UX-18`() {
        assertFalse(RelayRepository.isValidUploadServerUrl("https://"))
        assertFalse(RelayRepository.isValidUploadServerUrl("https://bad host"))
        assertFalse(RelayRepository.isValidUploadServerUrl("http://nostr.build"))
        assertFalse(RelayRepository.isValidUploadServerUrl("wss://nostr.build"))
        assertFalse(RelayRepository.isValidUploadServerUrl("https://nostr.build:99999"))
    }
}
