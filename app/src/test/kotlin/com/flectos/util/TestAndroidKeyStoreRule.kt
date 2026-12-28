package com.flectos.util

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
import org.junit.rules.ExternalResource

/**
 * JUnit rule che registra uno stub deterministico di AndroidKeyStore per i test
 * Robolectric su store cifrati tramite [com.flectos.data.local.SecurePreferences] (PRIV-11).
 */
class TestAndroidKeyStoreRule : ExternalResource() {

    private var provider: StubKeyStoreProvider? = null

    override fun before() {
        val p = StubKeyStoreProvider()
        provider = p
        Security.removeProvider(p.name)
        Security.insertProviderAt(p, 1)
    }

    override fun after() {
        provider?.let { Security.removeProvider(it.name) }
        provider = null
    }

    class StubKeyStoreProvider : Provider("AndroidKeyStore", 1.0, "Test stub") {
        init {
            put("KeyStore.AndroidKeyStore", StubKeyStoreSpi::class.java.name)
        }
    }

    class StubKeyStoreSpi : KeyStoreSpi() {
        override fun engineGetKey(alias: String?, password: CharArray?): Key = key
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
            private val key = SecretKeySpec(ByteArray(32) { (it + 17).toByte() }, "AES")
        }
    }
}
