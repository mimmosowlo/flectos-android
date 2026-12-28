package com.flectos.domain.crypto

import java.io.InputStream
import java.io.OutputStream
import java.security.Key
import java.security.KeyStoreSpi
import java.security.Provider
import java.security.Security
import java.security.cert.Certificate
import java.util.Collections
import java.util.Date
import java.util.Enumeration
import javax.crypto.spec.SecretKeySpec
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

    private class InMemoryAndroidKeyStoreProvider : Provider("AndroidKeyStore", 1.0, "Test stub") {
        init {
            put("KeyStore.AndroidKeyStore", InMemoryKeyStoreSpi::class.java.name)
        }
    }

    class InMemoryKeyStoreSpi : KeyStoreSpi() {
        override fun engineGetKey(alias: String?, password: CharArray?): Key = testKey
        override fun engineGetCertificateChain(alias: String?): Array<Certificate>? = null
        override fun engineGetCertificate(alias: String?): Certificate? = null
        override fun engineGetCreationDate(alias: String?): Date = Date(0L)
        override fun engineSetKeyEntry(alias: String?, key: Key?, password: CharArray?, chain: Array<Certificate>?) = Unit
        override fun engineSetKeyEntry(alias: String?, key: ByteArray?, chain: Array<Certificate>?) = Unit
        override fun engineSetCertificateEntry(alias: String?, cert: Certificate?) = Unit
        override fun engineDeleteEntry(alias: String?) = Unit
        override fun engineAliases(): Enumeration<String> = Collections.emptyEnumeration()
        override fun engineContainsAlias(alias: String?): Boolean = true
        override fun engineSize(): Int = 1
        override fun engineIsKeyEntry(alias: String?): Boolean = true
        override fun engineIsCertificateEntry(alias: String?): Boolean = false
        override fun engineGetCertificateAlias(cert: Certificate?): String? = null
        override fun engineStore(stream: OutputStream?, password: CharArray?) = Unit
        override fun engineLoad(stream: InputStream?, password: CharArray?) = Unit

        companion object {
            private val testKey = SecretKeySpec(ByteArray(32) { (it + 1).toByte() }, "AES")
        }
    }

    @Test
    fun `generateEphemeral non persiste finche non viene chiamato saveGeneratedKeyPair`() {
        val provider = InMemoryAndroidKeyStoreProvider()
        Security.insertProviderAt(provider, 1)
        try {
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
        } finally {
            Security.removeProvider(provider.name)
        }
    }
}
