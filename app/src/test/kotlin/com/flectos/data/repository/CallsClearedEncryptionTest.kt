package com.flectos.data.repository

import android.content.Context
import com.flectos.domain.crypto.KeystoreSecretCrypto
import java.io.File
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
class CallsClearedEncryptionTest {

    private class StubKeyStoreProvider : Provider("AndroidKeyStore", 1.0, "Test stub") {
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
            private val key = SecretKeySpec(ByteArray(32) { (it + 13).toByte() }, "AES")
        }
    }

    @Test
    fun `migrates legacy plaintext flectos_calls_cleared into encrypted store and deletes plaintext file PRIV-11`() {
        val provider = StubKeyStoreProvider()
        Security.insertProviderAt(provider, 1)
        try {
            val ctx = RuntimeEnvironment.getApplication()
            val crypto = KeystoreSecretCrypto()
            val pub = "c".repeat(64)
            val peer = "d".repeat(64)
            val suffix = pub.take(16)
            val legacyJson = """{"$peer":1700000000}"""

            ctx.getSharedPreferences("flectos_calls_cleared_$suffix", Context.MODE_PRIVATE)
                .edit().putString("map", legacyJson).commit()
            val prefsDir = File(ctx.applicationInfo.dataDir, "shared_prefs")
            assertTrue(File(prefsDir, "flectos_calls_cleared_$suffix.xml").exists())

            val migrated = readEncryptedCallsClearedJson(ctx, crypto, pub, migrateOnRead = true)
            assertEquals(legacyJson, migrated)
            assertFalse("legacy plaintext file should be deleted", File(prefsDir, "flectos_calls_cleared_$suffix.xml").exists())

            val rawEnc = ctx.getSharedPreferences("flectos_calls_cleared_enc_$suffix", Context.MODE_PRIVATE)
                .getString("map", null)
            assertTrue(rawEnc != null && !rawEnc.contains(peer))

            val updatedJson = """{"$peer":1700000123}"""
            writeEncryptedCallsClearedJson(ctx, crypto, pub, updatedJson)
            assertEquals(updatedJson, readEncryptedCallsClearedJson(ctx, crypto, pub, migrateOnRead = false))
        } finally {
            Security.removeProvider(provider.name)
        }
    }
}
