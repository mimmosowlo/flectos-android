package com.flectos.ui.chat

import com.flectos.data.local.entities.MessageEntity
import com.flectos.data.remote.MediaAvailability
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class ChatMediaGalleryTest {

    private fun msg(
        id: String,
        createdAt: Long,
        mediaType: String? = null,
        mediaUrl: String? = null,
        expiresAt: Long? = null,
        isOwn: Boolean = false,
    ) = MessageEntity(
        id = id,
        conversationId = "peer",
        senderPubkey = "peer",
        content = "",
        createdAt = createdAt,
        isOwn = isOwn,
        mediaType = mediaType,
        mediaUrl = mediaUrl,
        expiresAt = expiresAt,
    )

    @Test
    fun `classifySharedMedia groups newest-first and ignores text messages`() {
        val list = listOf(
            msg("text1", 100),
            msg("img1", 110, "image", "https://b/1"),
            msg("aud1", 120, "audio", "https://b/2"),
            msg("img2", 150, "image", "https://b/3"),
            msg("vid1", 140, "video", "https://b/4"),
            msg("doc1", 130, "file", "https://b/5"),
        )
        val res = classifySharedMedia(list)
        assertEquals(listOf("img2", "img1"), res.photos.map { it.id })
        assertEquals(listOf("vid1", "aud1"), res.audioVideo.map { it.id })
        assertEquals(listOf("doc1"), res.files.map { it.id })
    }

    @Test
    fun `classifySharedMedia excludes expired, non-https, and missing-on-server media`() {
        val nowSec = 1_700_000_000L
        val list = listOf(
            msg("ok", 100, "image", "https://flectos.com/blossom/ok", expiresAt = nowSec + 60),
            msg("expired", 110, "image", "https://flectos.com/blossom/exp", expiresAt = nowSec - 1),
            msg("insecure", 120, "image", "http://example.com/a.jpg"),
            msg("gone404", 130, "file", "https://flectos.com/blossom/gone"),
        )
        val res = classifySharedMedia(list, nowSec = nowSec, missingIds = setOf("gone404"))
        assertEquals(listOf("ok"), res.photos.map { it.id })
        assertEquals(emptyList<String>(), res.files.map { it.id })
    }

    @Test
    fun `filterAvailableConversationMedia probes only own media and drops MISSING`() = runBlocking {
        var calls = 0
        val list = listOf(
            msg("m1", 10, "image", "https://flectos.com/blossom/ok", isOwn = true),
            msg("m2", 20, "image", "https://flectos.com/blossom/gone", isOwn = true),
            msg("m3", 30, "file", "https://flectos.com/blossom/gone", isOwn = true),
            msg("m4", 40, "audio", "https://flectos.com/blossom/offline", isOwn = true),
            msg("m5", 50, "image", "https://evil.example/tracker", isOwn = false),
        )
        val filtered = filterAvailableConversationMedia(list) { url ->
            calls++
            when {
                url.endsWith("/gone") -> MediaAvailability.MISSING
                url.endsWith("/offline") -> MediaAvailability.UNKNOWN
                else -> MediaAvailability.EXISTS
            }
        }
        assertEquals(listOf("m1", "m4", "m5"), filtered.map { it.id })
        assertEquals(3, calls)
    }

    @Test
    fun `filterAvailableConversationMedia makes zero probes for peer-only media and drops blanks [PRIV-05]`() = runBlocking {
        var calls = 0
        val list = listOf(
            msg("peer1", 10, "image", "https://peer.example/a.jpg", isOwn = false),
            msg("blank", 20, "image", "   ", isOwn = false),
            msg("nullurl", 30, "file", null, isOwn = false),
        )
        val filtered = filterAvailableConversationMedia(list) {
            calls++
            MediaAvailability.EXISTS
        }
        assertEquals(listOf("peer1"), filtered.map { it.id })
        assertEquals(0, calls)
    }
}
