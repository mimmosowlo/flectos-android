package com.flectos.data.local

import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.flectos.domain.crypto.KeystoreSecretCrypto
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class ReadStatusRepositoryTest {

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
            private val key = SecretKeySpec(ByteArray(32) { (it + 7).toByte() }, "AES")
        }
    }

    @Test
    fun `readStatus is isolated per owner, supports clearOwner and clear, and guards legacy migration`() = runBlocking {
        val provider = StubKeyStoreProvider()
        Security.insertProviderAt(provider, 1)
        try {
            val ctx = RuntimeEnvironment.getApplication()
            val ownerA = "a".repeat(64)
            val ownerB = "b".repeat(64)
            var activeOwner: String? = ownerA
            val repo = ReadStatusRepository(
                context = ctx,
                keystoreCrypto = KeystoreSecretCrypto(),
                ownerProvider = { activeOwner },
                canInheritLegacy = { it == ownerA },
            )
            repo.clear()

            // Legacy unscoped timestamp is visible only to the legacy owner (A), never to B.
            val legacyReadKey = stringPreferencesKey("read_timestamps")
            ctx.readStatusDataStore.edit { it[legacyReadKey] = "peer_legacy:123" }
            assertEquals(mapOf("peer_legacy" to 123L), repo.getAllLastRead().first())
            activeOwner = ownerB
            assertTrue(repo.getAllLastRead().first().isEmpty())
            activeOwner = ownerA
            repo.markAsReadAt("peer_old", 500L)
            assertEquals(mapOf("peer_legacy" to 123L, "peer_old" to 500L), repo.getAllLastRead().first())
            assertTrue(ctx.readStatusDataStore.data.first()[legacyReadKey] == null)
            activeOwner = ownerB
            assertTrue(repo.getAllLastRead().first().isEmpty())
            assertEquals(0L, repo.observeCallsTabSeenAt().first())

            // Write scoped data for B and verify A still sees only A's data.
            repo.markAsReadAt("peer_b", 2000L)
            repo.markCallsTabSeen(2500L)
            assertEquals(mapOf("peer_b" to 2000L), repo.getAllLastRead().first())
            assertEquals(2500L, repo.observeCallsTabSeenAt().first())

            activeOwner = ownerA
            assertEquals(mapOf("peer_legacy" to 123L, "peer_old" to 500L), repo.getAllLastRead().first())
            assertEquals(0L, repo.observeCallsTabSeenAt().first())
            repo.markCallsTabSeen(1000L)

            // clearOwner(A) wipes A without touching B.
            repo.clearOwner(ownerA)
            assertTrue(repo.getAllLastRead().first().isEmpty())
            assertEquals(0L, repo.observeCallsTabSeenAt().first())

            activeOwner = ownerB
            assertEquals(mapOf("peer_b" to 2000L), repo.getAllLastRead().first())
            assertEquals(2500L, repo.observeCallsTabSeenAt().first())

            // clear() wipes everything.
            repo.clear()
            assertTrue(repo.getAllLastRead().first().isEmpty())
            assertEquals(0L, repo.observeCallsTabSeenAt().first())
        } finally {
            Security.removeProvider(provider.name)
        }
    }
}
