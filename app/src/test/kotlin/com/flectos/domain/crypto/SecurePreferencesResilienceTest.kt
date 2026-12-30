package com.flectos.domain.crypto

import com.flectos.data.local.SecurePreferences
import java.io.InputStream
import java.io.OutputStream
import java.security.Key
import java.security.KeyStoreException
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
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class SecurePreferencesResilienceTest {

    enum class Mode { OK, TRANSIENT_ONCE, TRANSIENT_ALWAYS, MISSING_ALIAS, WRONG_KEY }

    private class StubKeyStoreProvider : Provider("AndroidKeyStore", 1.0, "Test stub") {
        init {
            put("KeyStore.AndroidKeyStore", StubKeyStoreSpi::class.java.name)
        }
    }

    class StubKeyStoreSpi : KeyStoreSpi() {
        override fun engineGetKey(alias: String?, password: CharArray?): Key? {
            calls++
            return when (mode) {
                Mode.OK -> primaryKey
                Mode.TRANSIENT_ONCE -> {
                    if (calls == 1) throw KeyStoreException("temporary binder error")
                    primaryKey
                }
                Mode.TRANSIENT_ALWAYS -> throw KeyStoreException("persistent transient keystore outage")
                Mode.MISSING_ALIAS -> null
                Mode.WRONG_KEY -> rotatedKey
            }
        }
        override fun engineGetCertificateChain(alias: String?): Array<Certificate>? = null
        override fun engineGetCertificate(alias: String?): Certificate? = null
        override fun engineGetCreationDate(alias: String?): Date = Date(0L)
        override fun engineSetKeyEntry(alias: String?, key: Key?, password: CharArray?, chain: Array<Certificate>?) = Unit
        override fun engineSetKeyEntry(alias: String?, key: ByteArray?, chain: Array<Certificate>?) = Unit
        override fun engineSetCertificateEntry(alias: String?, cert: Certificate?) = Unit
        override fun engineDeleteEntry(alias: String?) = Unit
        override fun engineAliases(): Enumeration<String> = Collections.emptyEnumeration()
        override fun engineContainsAlias(alias: String?): Boolean = mode != Mode.MISSING_ALIAS
        override fun engineSize(): Int = if (mode == Mode.MISSING_ALIAS) 0 else 1
        override fun engineIsKeyEntry(alias: String?): Boolean = mode != Mode.MISSING_ALIAS
        override fun engineIsCertificateEntry(alias: String?): Boolean = false
        override fun engineGetCertificateAlias(cert: Certificate?): String? = null
        override fun engineStore(stream: OutputStream?, password: CharArray?) = Unit
        override fun engineLoad(stream: InputStream?, password: CharArray?) = Unit

        companion object {
            var mode: Mode = Mode.OK
            var calls: Int = 0
            val primaryKey = SecretKeySpec(ByteArray(32) { (it + 1).toByte() }, "AES")
            val rotatedKey = SecretKeySpec(ByteArray(32) { (it + 99).toByte() }, "AES")
        }
    }

    @Before
    fun resetState() {
        StubKeyStoreSpi.mode = Mode.OK
        StubKeyStoreSpi.calls = 0
    }

    private fun withProvider(block: () -> Unit) {
        val provider = StubKeyStoreProvider()
        Security.insertProviderAt(provider, 1)
        try {
            block()
        } finally {
            Security.removeProvider(provider.name)
        }
    }

    @Test
    fun `errore Keystore transitorio non cancella chiavi o passphrase e si riprende`() = withProvider {
        val context = RuntimeEnvironment.getApplication()
        val crypto = KeystoreSecretCrypto()
        val initial = KeyManager(context, crypto)
        initial.clear()
        val kp = initial.generateAndSave()
        val pass = initial.getOrCreateDbPassphrase().toString(Charsets.UTF_8)

        // Errore transitorio persistente all'init: KeyManager NON deve azzerare lo store.
        StubKeyStoreSpi.mode = Mode.TRANSIENT_ALWAYS
        StubKeyStoreSpi.calls = 0
        val degraded = KeyManager(context, crypto)
        assertTrue(degraded.hasKeys())
        assertTrue(degraded.hasDbPassphrase())
        assertThrows(IllegalStateException::class.java) { degraded.getOrCreateDbPassphrase() }

        // Al ripristino del Keystore i dati originali devono essere ancora intatti.
        StubKeyStoreSpi.mode = Mode.OK
        StubKeyStoreSpi.calls = 0
        val recovered = KeyManager(context, crypto)
        assertEquals(kp.publicKeyHex, recovered.getPublicKeyHex())
        assertEquals(kp.privateKeyHex, recovered.getPrivateKeyHex())
        assertEquals(pass, recovered.getOrCreateDbPassphrase().toString(Charsets.UTF_8))

        // Retry trasparente su singola eccezione transitoria.
        StubKeyStoreSpi.mode = Mode.TRANSIENT_ONCE
        StubKeyStoreSpi.calls = 0
        val sp = SecurePreferences(context, "flectos_keys_v2", crypto)
        val read = sp.readStringResult("public_key_hex")
        assertTrue(read is SecurePreferences.ReadResult.Ok)
        assertEquals(kp.publicKeyHex, (read as SecurePreferences.ReadResult.Ok).value)
    }

    @Test
    fun `alias assente o chiave ruotata (AEADBadTagException) azzera lo store per re-login`() = withProvider {
        val context = RuntimeEnvironment.getApplication()
        val crypto = KeystoreSecretCrypto()
        val km1 = KeyManager(context, crypto)
        km1.clear()
        km1.generateAndSave()
        assertTrue(km1.hasKeys())

        StubKeyStoreSpi.mode = Mode.MISSING_ALIAS
        val afterMissing = KeyManager(context, crypto)
        assertFalse(afterMissing.hasKeys())

        StubKeyStoreSpi.mode = Mode.OK
        afterMissing.generateAndSave()
        assertTrue(afterMissing.hasKeys())

        StubKeyStoreSpi.mode = Mode.WRONG_KEY
        val afterRotation = KeyManager(context, crypto)
        assertFalse(afterRotation.hasKeys())
    }
}
