package com.flectos.domain.crypto

import com.flectos.domain.model.NostrEvent
import com.google.gson.Gson
import com.google.gson.JsonParser
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class Nip17SealVerificationTest {
    private val gson = Gson()
    private val nip44 = Nip44()
    private val context = RuntimeEnvironment.getApplication()
    private val keys = KeyManager(context, KeystoreSecretCrypto())
    private val amber = AmberSignerManager(AmberCryptoProvider(context, keys), keys)
    private val nip46 = Nip46SignerManager(keys, nip44, OkHttpClient())
    private val nip17 = Nip17(nip44, keys, amber, nip46)

    private val fixture = JsonParser.parseReader(
        javaClass.getResourceAsStream("/giftwrap-golden.json")!!.bufferedReader()
    ).asJsonObject
    private val senderSec = fixture.getAsJsonObject("mittente")["sec"].asString
    private val senderPub = fixture.getAsJsonObject("mittente")["pub"].asString
    private val recipientSec = fixture.getAsJsonObject("destinatario")["sec"].asString
    private val recipientPub = fixture.getAsJsonObject("destinatario")["pub"].asString

    private fun wrapSeal(seal: NostrEvent): NostrEvent {
        val ephemPriv = "3".repeat(64)
        val ephemPub = keys.derivePublicKey(ephemPriv)
        val encrypted = nip44.encrypt(gson.toJson(seal), ephemPriv, recipientPub)
        val unsigned = NostrEvent(
            id = "",
            pubkey = ephemPub,
            createdAt = seal.createdAt,
            kind = 1059,
            tags = listOf(listOf("p", recipientPub)),
            content = encrypted,
            sig = "",
        )
        return unsigned.copy(id = NostrEventVerifier.computeId(unsigned))
    }

    @Test
    fun `seal canonico Android si apre correttamente`() {
        val pair = nip17.createGiftWraps("ciao canonico", senderSec, senderPub, recipientPub)
        val unwrapped = nip17.unwrapGiftWrap(pair.toRecipient, recipientSec)
        assertEquals("ciao canonico", unwrapped.content)
        assertEquals(senderPub, unwrapped.senderPubkey)
        assertEquals(recipientPub, unwrapped.recipientPubkey)
    }

    @Test
    fun `fixture golden prodotta dal Web si apre correttamente`() {
        val wrap = gson.fromJson(fixture.getAsJsonObject("wrap"), NostrEvent::class.java)
        val expected = fixture.getAsJsonObject("atteso")
        val unwrapped = nip17.unwrapGiftWrap(wrap, recipientSec)
        assertEquals(expected["content"].asString, unwrapped.content)
        assertEquals(expected["senderPubkey"].asString, unwrapped.senderPubkey)
        assertEquals(expected["recipientPubkey"].asString, unwrapped.recipientPubkey)
    }

    @Test
    fun `rifiuta seal con created_at o tags manomessi anche con firma Schnorr valida sull'id dichiarato`() {
        val pair = nip17.createGiftWraps("segreto", senderSec, senderPub, recipientPub)
        val sealJson = nip44.decrypt(pair.toRecipient.content, recipientSec, pair.toRecipient.pubkey)
        val validSeal = gson.fromJson(sealJson, NostrEvent::class.java)

        val tamperedCreatedAt = validSeal.copy(createdAt = validSeal.createdAt + 60)
        // Verifica la premessa: la sola verifica di firma passerebbe, verifyEventFully no.
        assertTrue(nip17.verifyEventSignature(tamperedCreatedAt))
        assertFalse(nip17.verifyEventFully(tamperedCreatedAt))

        try {
            nip17.unwrapGiftWrap(wrapSeal(tamperedCreatedAt), recipientSec)
            fail("Doveva rifiutare il seal con created_at manomesso")
        } catch (_: IllegalArgumentException) {
            // atteso
        }

        val tamperedTags = validSeal.copy(tags = listOf(listOf("evil", "tag")))
        assertTrue(nip17.verifyEventSignature(tamperedTags))
        assertFalse(nip17.verifyEventFully(tamperedTags))

        try {
            nip17.unwrapGiftWrap(wrapSeal(tamperedTags), recipientSec)
            fail("Doveva rifiutare il seal con tags manomessi")
        } catch (_: IllegalArgumentException) {
            // atteso
        }
    }

    @Test
    fun `rifiuta seal con id o firma alterati`() {
        val pair = nip17.createGiftWraps("segreto", senderSec, senderPub, recipientPub)
        val sealJson = nip44.decrypt(pair.toRecipient.content, recipientSec, pair.toRecipient.pubkey)
        val validSeal = gson.fromJson(sealJson, NostrEvent::class.java)

        val badIdHex = (if (validSeal.id.startsWith("0")) "1" else "0") + validSeal.id.drop(1)
        val badIdSeal = validSeal.copy(id = badIdHex)
        try {
            nip17.unwrapGiftWrap(wrapSeal(badIdSeal), recipientSec)
            fail("Doveva rifiutare il seal con id alterato")
        } catch (_: IllegalArgumentException) {
            // atteso
        }

        val badSigHex = (if (validSeal.sig.startsWith("0")) "1" else "0") + validSeal.sig.drop(1)
        val badSigSeal = validSeal.copy(sig = badSigHex)
        try {
            nip17.unwrapGiftWrap(wrapSeal(badSigSeal), recipientSec)
            fail("Doveva rifiutare il seal con firma alterata")
        } catch (_: IllegalArgumentException) {
            // atteso
        }
    }
}
