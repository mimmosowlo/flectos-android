package com.flectos.data.remote

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class PasskeyRelayBackupTest {

    @Test
    fun `resolvePasskeyBackupRelays uses saved relays only when non-empty and falls back when empty PRIV-13`() {
        val defaults = listOf("wss://default-a.example", "wss://default-b.example")
        val saved = listOf("wss://custom.example", "ws://insecure.example", " wss://custom.example ")

        assertEquals(
            listOf("wss://custom.example"),
            resolvePasskeyBackupRelays(saved, defaults),
        )
        assertEquals(
            defaults,
            resolvePasskeyBackupRelays(emptyList(), defaults),
        )
        assertEquals(
            defaults,
            resolvePasskeyBackupRelays(listOf("ws://only-insecure.example", "   "), defaults),
        )
    }

    @Test
    fun `CallHistorySyncRepository does not force DEFAULT_RELAYS publish PRIV-13`() {
        var dir = File(".").absoluteFile
        while (!File(dir, "README.md").exists()) dir = dir.parentFile ?: break
        val src = File(dir, "app/src/main/kotlin/com/flectos/data/repository/CallHistorySyncRepository.kt").readText()
        assertFalse(src.contains("wsClient.publishTo(event, RelayRepository.DEFAULT_RELAYS"))
    }
}
