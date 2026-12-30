package com.flectos.domain.crypto

import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class CryptoValidationTest {

    @Test(expected = IllegalArgumentException::class)
    fun `DriveCrypto deriveDbKey rejects non-hex64 input`() {
        DriveCrypto().deriveDbKey("not-a-valid-hex64-key")
    }

    @Test(expected = IllegalArgumentException::class)
    fun `DriveCrypto deriveDbKey rejects short hex input`() {
        DriveCrypto().deriveDbKey("abcd")
    }

    @Test
    fun `GroupCryptoService hexToGroupKey accepts hex64 and rejects invalid input`() {
        val crypto = Nip44()
        val context = RuntimeEnvironment.getApplication()
        val keys = KeyManager(context, KeystoreSecretCrypto())
        val amber = AmberSignerManager(AmberCryptoProvider(context, keys), keys)
        val nip46 = Nip46SignerManager(keys, crypto, OkHttpClient())
        val service = GroupCryptoService(crypto, Nip17(crypto, keys, amber, nip46))

        val valid = service.hexToGroupKey("a".repeat(64))
        assertEquals(32, valid.size)

        val failed = runCatching { service.hexToGroupKey("zzzz") }.exceptionOrNull()
        assertEquals(IllegalArgumentException::class.java, failed?.javaClass)
    }
}
