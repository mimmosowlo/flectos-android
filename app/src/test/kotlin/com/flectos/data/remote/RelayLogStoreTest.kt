package com.flectos.data.remote

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RelayLogStoreTest {

    @Test
    fun `redactRelayLog rimuove path inbox 64-hex, suffissi sub e delimitatori`() {
        val pub = "a".repeat(64)
        val (url, msg) = redactRelayLog(
            "wss://relay.example/$pub\t\nextra",
            "REQ dm-inbox-deadbeef1234\nclose\rgroup-msgs-0123456789abcdef",
        )

        assertFalse(url.contains(pub))
        assertFalse(url.contains('\n'))
        assertFalse(url.contains('\t'))
        assertTrue(url.contains("/<inbox>"))
        assertFalse(msg.contains("deadbeef1234"))
        assertFalse(msg.contains("0123456789abcdef"))
        assertFalse(msg.contains('\n'))
        assertFalse(msg.contains('\r'))
        assertTrue(msg.contains("dm-inbox-<redacted>"))
        assertTrue(msg.contains("group-msgs-<redacted>"))
    }

    @Test
    fun `save e load applicano la redazione su disco`() {
        val tmp = File.createTempFile("relay-log-test", ".log")
        try {
            val store = RelayLogStore(tmp, cap = 5)
            val pub = "b".repeat(64)
            store.save(
                listOf(
                    RelayLogEntry(
                        ts = 1234L,
                        url = "wss://inbox.example/$pub",
                        msg = "EOSE call-history-abcdef012345",
                    )
                )
            )
            val loaded = store.load()
            assertEquals(1, loaded.size)
            assertEquals("wss://inbox.example/<inbox>", loaded[0].url)
            assertEquals("EOSE call-history-<redacted>", loaded[0].msg)
        } finally {
            tmp.delete()
        }
    }
}
