package com.flectos.domain.crypto

import com.flectos.BuildConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Audit 2026-12-05, A-SEC-5:
 * - in release la build `.debug` di Amber non è un signer fidato;
 * - `com.greenart7c3.nostrsigner` è accettato solo se firmato col certificato
 *   ufficiale pinnato (SHA-256).
 */
class AmberTrustedPackagesTest {

    @Test
    fun `Amber ufficiale e' sempre fidato`() =
        assertTrue("com.greenart7c3.nostrsigner" in AmberSignerUtil.TRUSTED_PACKAGES)

    @Test
    fun `la build debug di Amber e' fidata solo nelle build debug di Flectos`() =
        assertEquals(
            BuildConfig.DEBUG,
            "com.greenart7c3.nostrsigner.debug" in AmberSignerUtil.TRUSTED_PACKAGES,
        )

    @Test
    fun `il pin SHA-256 ufficiale di Amber e' valido (64 hex) e accetta maiuscole o due punti`() {
        assertTrue(AmberSignerUtil.OFFICIAL_CERT_SHA256_PINS.isNotEmpty())
        assertTrue(AmberSignerUtil.OFFICIAL_CERT_SHA256_PINS.all { it.matches(Regex("^[0-9a-f]{64}$")) })
        assertTrue(
            AmberSignerUtil.matchesPinnedCert(
                listOf("E8:AB:8C:69:33:3B:68:63:6D:D4:6C:E2:42:40:8C:79:55:3A:7F:D9:05:5D:05:4D:61:DA:AB:AB:AD:A5:3B:BF")
            )
        )
    }

    @Test
    fun `un certificato diverso o lista vuota vengono rifiutati`() {
        assertFalse(AmberSignerUtil.matchesPinnedCert(emptyList()))
        assertFalse(AmberSignerUtil.matchesPinnedCert(listOf("0".repeat(64))))
    }

    @Test
    fun `encodeSignEventUriPayload escapes only hash fragment separator`() {
        val plain = """{"kind":1,"content":"hello world","tags":[]}"""
        assertEquals(plain, AmberSignerUtil.encodeSignEventUriPayload(plain))
        val withHash = """{"kind":1,"content":"hi #nostr","tags":[["#p","abc"]]}"""
        assertEquals(
            """{"kind":1,"content":"hi %23nostr","tags":[["%23p","abc"]]}""",
            AmberSignerUtil.encodeSignEventUriPayload(withHash),
        )
    }
}
