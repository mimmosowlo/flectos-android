package com.flectos.ui.chat

import com.flectos.data.local.entities.MessageEntity
import org.junit.Assert.assertEquals
import org.junit.Test

class ChatMediaGalleryTest {

    private fun msg(
        id: String,
        createdAt: Long,
        mediaType: String? = null,
        mediaUrl: String? = null,
    ) = MessageEntity(
        id = id,
        conversationId = "peer",
        senderPubkey = "peer",
        content = "",
        createdAt = createdAt,
        isOwn = false,
        mediaType = mediaType,
        mediaUrl = mediaUrl,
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
}
