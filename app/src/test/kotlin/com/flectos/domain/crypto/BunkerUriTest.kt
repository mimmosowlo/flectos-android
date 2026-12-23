package com.flectos.domain.crypto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Audit 2026-12-05, A-SEC-10: il canale del bunker NIP-46 solo su wss://. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BunkerUriTest {
    private val pk = "a".repeat(64)

    @Test
    fun `un bunker su wss viene accettato`() {
        val b = BunkerUri.parse("bunker://$pk?relay=wss%3A%2F%2Frelay.example&secret=s")
        assertEquals("wss://relay.example", b?.relay)
        assertEquals(pk, b?.pubkey)
    }

    @Test
    fun `un bunker in chiaro su ws viene rifiutato`() {
        assertNull(BunkerUri.parse("bunker://$pk?relay=ws%3A%2F%2Frelay.example"))
    }
}
