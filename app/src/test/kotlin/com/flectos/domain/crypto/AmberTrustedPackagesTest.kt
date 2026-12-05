package com.flectos.domain.crypto

import com.flectos.BuildConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Audit 2026-12-05, A-SEC-5: in release la build `.debug` di Amber non è un
 * signer fidato. Il test gira su TUTTE le varianti (debug e release), quindi
 * controlla entrambi i lati della regola.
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
}
