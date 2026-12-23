package com.flectos.domain.crypto

import com.flectos.domain.model.NostrEvent
import com.google.gson.GsonBuilder
import com.google.gson.JsonParser
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.RuntimeEnvironment
import okhttp3.OkHttpClient
import kotlin.coroutines.intrinsics.COROUTINE_SUSPENDED
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class Nip17RosterTimestampTest {
    private val crypto = Nip44()
    // Empty Robolectric preferences do not access AndroidKeyStore. These are
    // normal, inactive dependencies: the native path needs public-key derivation
    // only, and no signer connection or ContentProvider request is started.
    private val context = RuntimeEnvironment.getApplication()
    private val keys = KeyManager(context, KeystoreSecretCrypto())
    private val amber = AmberSignerManager(AmberCryptoProvider(context, keys), keys)
    private val nip46 = Nip46SignerManager(keys, crypto, OkHttpClient())
    private val nip17 = Nip17(crypto, keys, amber, nip46)
    private val fixture = JsonParser.parseReader(javaClass.getResourceAsStream("/giftwrap-golden.json")!!.bufferedReader()).asJsonObject
    private val sender = fixture.getAsJsonObject("mittente")
    private val recipient = fixture.getAsJsonObject("destinatario")
    private val gson = GsonBuilder().disableHtmlEscaping().create()

    @Test fun `native rumor created_at override survives signature encryption and unwrap`() {
        val now = System.currentTimeMillis() / 1000
        val first = nip17.createGiftWraps("roster", sender["sec"].asString, sender["pub"].asString, recipient["pub"].asString, rumorCreatedAt = now)
        val second = nip17.createGiftWraps("roster", sender["sec"].asString, sender["pub"].asString, recipient["pub"].asString, rumorCreatedAt = now + 1)
        assertEquals(now, nip17.unwrapGiftWrap(first.toRecipient, recipient["sec"].asString).createdAt)
        assertEquals(now + 1, nip17.unwrapGiftWrap(second.toRecipient, recipient["sec"].asString).createdAt)
        assertNotEquals(first.rumorId, second.rumorId)
    }

    @Test fun `external signer rumor uses the same reserved timestamp`() = runBlocking {
        val timestamp = System.currentTimeMillis() / 1000 + 1
        val sign: suspend (String) -> String = { json ->
            val event = gson.fromJson(json, NostrEvent::class.java)
            val withId = event.copy(id = NostrEventVerifier.computeId(event))
            gson.toJson(withId.copy(sig = nip17.signWith(withId, sender["sec"].asString)))
        }
        val encrypt: suspend (String, String) -> String = { text, pubkey -> crypto.encrypt(text, sender["sec"].asString, pubkey) }
        val pair = suspendCoroutine<Nip17.GiftWrapPair> { continuation ->
            val method = Nip17::class.java.declaredMethods.single { it.name == "createGiftWrapsWithSigner" }.apply { isAccessible = true }
            val result = method.invoke(nip17, "roster", sender["pub"].asString, recipient["pub"].asString, null, null, sign, encrypt, null, timestamp, continuation)
            if (result !== COROUTINE_SUSPENDED) continuation.resume(result as Nip17.GiftWrapPair)
        }
        assertEquals(timestamp, nip17.unwrapGiftWrap(pair.toRecipient, recipient["sec"].asString).createdAt)
        assertEquals(timestamp, nip17.unwrapGiftWrap(pair.toSelf, sender["sec"].asString).createdAt)
    }
}
