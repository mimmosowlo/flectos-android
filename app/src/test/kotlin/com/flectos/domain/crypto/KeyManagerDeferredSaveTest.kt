package com.flectos.domain.crypto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class KeyManagerDeferredSaveTest {

    @Test
    fun `generateEphemeral non persiste finche non viene chiamato saveGeneratedKeyPair`() {
        val context = RuntimeEnvironment.getApplication()
        val km = KeyManager(context, KeystoreSecretCrypto())
        km.clear()
        assertFalse(km.hasKeys())

        val kp = km.generateEphemeral()
        assertFalse("La chiave non deve essere salvata prima della conferma backup", km.hasKeys())
        assertEquals(64, kp.publicKeyHex.length)
        assertEquals(64, kp.privateKeyHex?.length)

        km.saveGeneratedKeyPair(kp)
        assertTrue(km.hasKeys())
        assertEquals(kp.publicKeyHex, km.getPublicKeyHex())
        assertEquals(kp.privateKeyHex, km.getPrivateKeyHex())
    }
}
