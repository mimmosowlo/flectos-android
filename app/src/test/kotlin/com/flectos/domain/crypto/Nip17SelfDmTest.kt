package com.flectos.domain.crypto

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import okhttp3.OkHttpClient

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class Nip17SelfDmTest {
    private val crypto = Nip44()
    private val context = RuntimeEnvironment.getApplication()
    private val keys = KeyManager(context, KeystoreSecretCrypto())
    private val amber = AmberSignerManager(AmberCryptoProvider(context, keys), keys)
    private val nip46 = Nip46SignerManager(keys, crypto, OkHttpClient())
    private val nip17 = Nip17(crypto, keys, amber, nip46)
    private val fixture = JsonParser.parseReader(
        javaClass.getResourceAsStream("/giftwrap-golden.json")!!.bufferedReader()
    ).asJsonObject
    private val me = fixture.getAsJsonObject("mittente")

    @Test
    fun selfDmCreatesSingleWrapAndUnwrapsCleanly() {
        val sec = me["sec"].asString
        val pub = me["pub"].asString
        val pair = nip17.createGiftWraps("nota salvata", sec, pub, pub)

        assertEquals(pair.toSelf.id, pair.toRecipient.id)
        val unwrapped = nip17.unwrapGiftWrap(pair.toSelf, sec)
        assertEquals(pub, unwrapped.senderPubkey)
        assertEquals(pub, unwrapped.recipientPubkey)
        assertEquals("nota salvata", unwrapped.content)
        assertEquals(pair.rumorId, unwrapped.rumorId)
    }
}
