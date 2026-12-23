package com.flectos.domain.crypto

import com.google.gson.JsonParser
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PasskeyCryptoTest {

    private val prf = ByteArray(32) { 0x42 }
    private val expectedPrivHex = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"

    // Vettori d'oro prodotti da WebCrypto (`crypto.subtle`) con le costanti del client web
    // (`src/lib/crypto/passkeyKey.ts` e `src/lib/crypto/passkeyBlob.ts`).
    @Test
    fun decryptsWebGoldenVectorV1Legacy() {
        val blobV1 = PasskeyBlob(
            credentialId = "Y3JlZA==",
            iv = "ERERERERERERERER",
            ct = "GVwxSz2tNcj45UVht+ob0VDHnAImnaMiA6StVBDJEqc2y3S2on/fBCiKFjroZCDV",
            v = null,
            kdfSalt = null,
            loginMethod = "nsec",
        )
        assertEquals(1, PasskeyCrypto.versionOf(blobV1))
        assertTrue(PasskeyCrypto.needsRewrap(blobV1))
        assertEquals(expectedPrivHex, PasskeyCrypto.decryptPrivkey(prf, blobV1))
    }

    @Test
    fun decryptsWebGoldenVectorV2Salted() {
        val blobV2 = PasskeyBlob(
            credentialId = "Y3JlZA==",
            iv = "ERERERERERERERER",
            ct = "S+wW7x2bCi0zkCA51/9zXlPhVJfqRQ5gRxqxvk9+E+/6Fe4v9M4FfEsTt8nJ1fut",
            v = 2,
            kdfSalt = "d3d3d3d3d3d3d3d3d3d3d3d3d3d3d3d3d3d3d3d3d3c=",
            loginMethod = "generated",
        )
        assertEquals(2, PasskeyCrypto.versionOf(blobV2))
        assertFalse(PasskeyCrypto.needsRewrap(blobV2))
        assertEquals(expectedPrivHex, PasskeyCrypto.decryptPrivkey(prf, blobV2))
    }

    @Test
    fun encryptAndDecryptRoundTripProducesV2Blob() {
        val blob = PasskeyCrypto.encryptPrivkey(prf, expectedPrivHex, "Y3JlZC1pZA==")
        assertEquals(2, blob.v)
        assertNotNull(blob.kdfSalt)
        assertFalse(PasskeyCrypto.needsRewrap(blob))
        assertEquals(expectedPrivHex, PasskeyCrypto.decryptPrivkey(prf, blob))
    }

    @Test(expected = Exception::class)
    fun wrongPrfFailsGcmAuthentication() {
        val blob = PasskeyCrypto.encryptPrivkey(prf, expectedPrivHex, "Y3JlZA==")
        val wrongPrf = ByteArray(32) { 0x99.toByte() }
        PasskeyCrypto.decryptPrivkey(wrongPrf, blob)
    }

    @Test
    fun buildAndParseGetAndCreateJson() {
        val getJson = PasskeyCrypto.buildGetRequestJson()
        val getObj = JsonParser.parseString(getJson).asJsonObject
        assertEquals("flectos.com", getObj["rpId"].asString)
        assertEquals(0, getObj["allowCredentials"].asJsonArray.size())
        assertEquals("required", getObj["userVerification"].asString)
        val saltB64Url = getObj["extensions"].asJsonObject["prf"].asJsonObject["eval"].asJsonObject["first"].asString
        assertEquals("flectos-nostr-key-prf-v1", String(PasskeyCrypto.b64UrlDecode(saltB64Url), Charsets.UTF_8))

        val pubHex = "a".repeat(64)
        val createJson = PasskeyCrypto.buildCreateRequestJson(pubHex)
        val createObj = JsonParser.parseString(createJson).asJsonObject
        assertEquals("flectos.com", createObj["rp"].asJsonObject["id"].asString)
        val userIdB64Url = createObj["user"].asJsonObject["id"].asString
        assertEquals(pubHex, PasskeyCrypto.bytesToHex(PasskeyCrypto.b64UrlDecode(userIdB64Url)))

        val fakeResp = """
            {
              "id": "${PasskeyCrypto.b64UrlEncode(byteArrayOf(1, 2, 3, 4))}",
              "rawId": "${PasskeyCrypto.b64UrlEncode(byteArrayOf(1, 2, 3, 4))}",
              "response": {
                "userHandle": "$userIdB64Url"
              },
              "clientExtensionResults": {
                "prf": {
                  "results": {
                    "first": "${PasskeyCrypto.b64UrlEncode(prf)}"
                  }
                }
              }
            }
        """.trimIndent()
        val assertion = PasskeyCrypto.parseGetResponse(fakeResp)
        assertEquals(PasskeyCrypto.b64Encode(byteArrayOf(1, 2, 3, 4)), assertion.credentialIdB64)
        assertEquals(pubHex, assertion.userHandlePubkeyHex)
        assertArrayEquals(prf, assertion.prfOutput)

        val noPrfResp = """{"id":"AQIDBA","response":{}}"""
        val noPrf = PasskeyCrypto.parseGetResponse(noPrfResp)
        assertNull(noPrf.prfOutput)
        assertNull(noPrf.userHandlePubkeyHex)
    }
}
