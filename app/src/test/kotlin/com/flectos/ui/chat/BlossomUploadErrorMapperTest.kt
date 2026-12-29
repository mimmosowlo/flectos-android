package com.flectos.ui.chat

import com.flectos.R
import com.flectos.data.remote.BlossomUploadException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BlossomUploadErrorMapperTest {

    @Test
    fun `maps 402 and 507 to localized errors with upgrade CTA`() {
        val outOfSpace = BlossomUploadErrorMapper.mapUploadException(
            BlossomUploadException("402", status = 402, responseBody = """{"error":"quota_exceeded"}"""),
        )
        assertEquals(R.string.chat_upload_out_of_space, outOfSpace.error.messaggio)
        assertTrue(outOfSpace.offerStorageUpgrade)

        val freeFull = BlossomUploadErrorMapper.mapUploadException(
            BlossomUploadException("507", status = 507, responseBody = """{"error":"BLOSSOM_FREE_TIER_FULL"}"""),
        )
        assertEquals(R.string.api_blossom_free_tier_full, freeFull.error.messaggio)
        assertTrue(freeFull.offerStorageUpgrade)
    }

    @Test
    fun `maps 413, 429, and offline null status`() {
        val tooLarge = BlossomUploadErrorMapper.mapUploadException(BlossomUploadException("413", status = 413))
        assertEquals(R.string.chat_attachment_too_large, tooLarge.error.messaggio)
        assertFalse(tooLarge.offerStorageUpgrade)

        val rateLimited = BlossomUploadErrorMapper.mapUploadException(BlossomUploadException("429", status = 429))
        assertEquals(R.string.api_blossom_upload_rate_limited, rateLimited.error.messaggio)

        val offline = BlossomUploadErrorMapper.mapUploadException(BlossomUploadException("no net", status = null))
        assertEquals(R.string.chat_upload_offline, offline.error.messaggio)
    }

    @Test
    fun `maps known CodiciApi errors cleanly without leaking raw json`() {
        val badSig = BlossomUploadErrorMapper.mapUploadException(
            BlossomUploadException(
                "Blossom upload failed: 401 — {\"error\":\"BLOSSOM_AUTH_BAD_SIGNATURE\"}",
                status = 401,
                responseBody = """{"error":"BLOSSOM_AUTH_BAD_SIGNATURE"}""",
            ),
        )
        assertEquals(R.string.api_blossom_auth_bad_signature, badSig.error.messaggio)
        assertFalse(badSig.offerStorageUpgrade)

        val mismatch = BlossomUploadErrorMapper.mapUploadException(
            BlossomUploadException(
                "401",
                status = 401,
                responseBody = """{"error":"BLOSSOM_AUTH_SERVER_MISMATCH"}""",
            ),
        )
        assertEquals(R.string.api_blossom_auth_server_mismatch, mismatch.error.messaggio)
    }

    @Test
    fun `maps unknown server JSON code to code only without raw json`() {
        val unknown = BlossomUploadErrorMapper.mapUploadException(
            BlossomUploadException(
                "500",
                status = 500,
                responseBody = """{"error":"SOME_FUTURE_CODE"}""",
            ),
        )
        assertEquals(R.string.chat_upload_failed, unknown.error.messaggio)
        assertEquals("SOME_FUTURE_CODE", unknown.error.dettaglio)
    }

    @Test
    fun `falls back cleanly on non-JSON body and generic exception`() {
        val plain = BlossomUploadErrorMapper.mapUploadException(
            BlossomUploadException("503", status = 503, responseBody = "service unavailable"),
        )
        assertEquals(R.string.chat_upload_failed, plain.error.messaggio)
        assertEquals("service unavailable", plain.error.dettaglio)

        val generic = BlossomUploadErrorMapper.mapUploadException(IllegalStateException(""))
        assertEquals(R.string.chat_upload_failed_unknown, generic.error.messaggio)
    }
}
