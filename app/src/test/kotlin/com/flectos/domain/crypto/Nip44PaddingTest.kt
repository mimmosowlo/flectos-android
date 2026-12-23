package com.flectos.domain.crypto

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Regressione sul padding NIP-44 v2 (prefisso u16 <65536, prefisso ESTESO 6 byte
 * [0x00,0x00][u32] >=65536). Prima del fix, Android leggeva solo il prefisso u16:
 * un messaggio lungo dal web (prefisso esteso) veniva scartato al decrypt.
 *
 * Test PURO JVM: pad/unpadOrThrow non toccano Android (solo ByteBuffer/String),
 * quindi girano senza Robolectric. NB: il round-trip completo encrypt/decrypt usa
 * android.util.Base64 e richiederebbe Robolectric — qui isoliamo il padding, che
 * era il punto del bug.
 */
class Nip44PaddingTest {
    private val nip44 = Nip44()

    private fun roundTrip(len: Int) {
        val s = "a".repeat(len) // ASCII → 1 byte/char UTF-8 → esattamente len byte
        val back = nip44.unpadOrThrow(nip44.pad(s))
        assertEquals("round-trip len=$len", s, back)
    }

    @Test fun roundTrip_small() = roundTrip(10)
    @Test fun roundTrip_u16_boundary_65535() = roundTrip(65535)
    @Test fun roundTrip_extended_boundary_65536() = roundTrip(65536)
    @Test fun roundTrip_extended_65537() = roundTrip(65537)
    @Test fun roundTrip_grande_100k() = roundTrip(100_000)

    @Test fun prefisso_u16_sotto_soglia() {
        val padded = nip44.pad("a".repeat(65535))
        // u16(65535) big-endian = 0xFF,0xFF
        assertEquals(0xFF, padded[0].toInt() and 0xFF)
        assertEquals(0xFF, padded[1].toInt() and 0xFF)
    }

    // ── Lunghezza canonica (F-49) ────────────────────────────────────────────
    // Senza questo controllo, lo stesso plaintext viaggiava dentro buffer con
    // code di padding di lunghezze diverse: testo identico, evento diverso.
    // nostr-tools il controllo lo fa, Android no.

    @Test(expected = IllegalArgumentException::class)
    fun padding_troppo_lungo_rifiutato() {
        val padded = nip44.pad("ciao")
        nip44.unpadOrThrow(padded + ByteArray(32)) // coda in piu'
    }

    @Test(expected = IllegalArgumentException::class)
    fun padding_troppo_corto_rifiutato() {
        val padded = nip44.pad("ciao")
        nip44.unpadOrThrow(padded.copyOf(padded.size - 1))
    }

    @Test(expected = IllegalArgumentException::class)
    fun padding_esteso_non_canonico_rifiutato() {
        val padded = nip44.pad("a".repeat(65536))
        nip44.unpadOrThrow(padded + ByteArray(64))
    }

    @Test fun prefisso_esteso_alla_soglia() {
        val padded = nip44.pad("a".repeat(65536))
        // esteso: [0x00,0x00] poi u32(65536)=0x00,0x01,0x00,0x00 big-endian
        assertEquals(0x00, padded[0].toInt() and 0xFF)
        assertEquals(0x00, padded[1].toInt() and 0xFF)
        assertEquals(0x00, padded[2].toInt() and 0xFF)
        assertEquals(0x01, padded[3].toInt() and 0xFF)
        assertEquals(0x00, padded[4].toInt() and 0xFF)
        assertEquals(0x00, padded[5].toInt() and 0xFF)
    }
}
