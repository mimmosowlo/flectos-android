package com.flectos.data.repository

import com.flectos.data.local.entities.PinnedMessageEntity
import com.flectos.domain.crypto.GroupCryptoService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PinnedMessageTest {

    @Test
    fun `encode and parse pin control round trips cleanly`() {
        val encodedPin = GroupCryptoService.encodePinControl("abc123", true)
        val parsedPin = GroupCryptoService.parseControl(encodedPin)
        assertNotNull(parsedPin)
        assertEquals("pin", parsedPin!!.ctrl)
        assertEquals("abc123", parsedPin.target)
        assertEquals(true, parsedPin.pinned)
        assertNull(parsedPin.emoji)

        val encodedUnpin = GroupCryptoService.encodePinControl("abc123", false)
        val parsedUnpin = GroupCryptoService.parseControl(encodedUnpin)
        assertNotNull(parsedUnpin)
        assertEquals("pin", parsedUnpin!!.ctrl)
        assertEquals("abc123", parsedUnpin.target)
        assertEquals(false, parsedUnpin.pinned)
    }

    @Test
    fun `parseControl rejects malformed pin envelopes`() {
        assertNull(GroupCryptoService.parseControl("""{"__flectosCtrl":1,"ctrl":"pin","target":"  ","pinned":true}"""))
        assertNull(GroupCryptoService.parseControl("""{"__flectosCtrl":1,"ctrl":"pin","target":"abc","pinned":"yes"}"""))
        assertNull(GroupCryptoService.parseControl("""{"__flectosCtrl":1,"ctrl":"pin","target":"abc"}"""))
        val tooLong = "a".repeat(129)
        assertNull(GroupCryptoService.parseControl("""{"__flectosCtrl":1,"ctrl":"pin","target":"$tooLong","pinned":true}"""))
        assertNull(GroupCryptoService.parseControl("""{"__flectosCtrl":2,"ctrl":"pin","target":"abc","pinned":true}"""))
        assertNull(GroupCryptoService.parseControl("""{"__flectosCtrl":1,"ctrl":"unknown","target":"abc","pinned":true}"""))
    }

    @Test
    fun `parseControl still parses reaction and delete envelopes`() {
        val reaction = GroupCryptoService.parseControl("""{"__flectosCtrl":1,"ctrl":"reaction","target":"t1","emoji":"👍"}""")
        assertEquals("reaction", reaction?.ctrl)
        assertEquals("t1", reaction?.target)
        assertEquals("👍", reaction?.emoji)

        val delete = GroupCryptoService.parseControl("""{"__flectosCtrl":1,"ctrl":"delete","target":"t2"}""")
        assertEquals("delete", delete?.ctrl)
        assertEquals("t2", delete?.target)
        assertNull(delete?.pinned)
    }

    @Test
    fun `shouldApply follows LWW and persistent unpin tie-break`() {
        assertFalse(PinnedMessageRepository.shouldApply(null, true, 0L))
        assertFalse(PinnedMessageRepository.shouldApply(null, true, -5L))
        assertTrue(PinnedMessageRepository.shouldApply(null, true, 100L))
        assertTrue(PinnedMessageRepository.shouldApply(null, false, 100L))

        val active = PinnedMessageEntity("chat", "msg1", pinned = true, updatedAt = 100L, pinnedBy = "pk1")
        assertFalse(PinnedMessageRepository.shouldApply(active, false, 99L))
        assertTrue(PinnedMessageRepository.shouldApply(active, false, 100L))
        assertFalse(PinnedMessageRepository.shouldApply(active, true, 100L))
        assertTrue(PinnedMessageRepository.shouldApply(active, true, 101L))

        val tombstone = PinnedMessageEntity("chat", "msg1", pinned = false, updatedAt = 100L, pinnedBy = "pk1")
        assertFalse(PinnedMessageRepository.shouldApply(tombstone, true, 99L))
        assertFalse(PinnedMessageRepository.shouldApply(tombstone, true, 100L))
        assertFalse(PinnedMessageRepository.shouldApply(tombstone, false, 100L))
        assertTrue(PinnedMessageRepository.shouldApply(tombstone, true, 101L))
    }

    @Test
    fun `nextTimestamp is strictly monotonic for rapid toggles`() {
        assertEquals(500L, PinnedMessageRepository.nextTimestamp(null, nowSec = 500L))
        val existing = PinnedMessageEntity("chat", "msg1", pinned = true, updatedAt = 500L, pinnedBy = "pk1")
        assertEquals(501L, PinnedMessageRepository.nextTimestamp(existing, nowSec = 500L))
        assertEquals(501L, PinnedMessageRepository.nextTimestamp(existing, nowSec = 490L))
        assertEquals(600L, PinnedMessageRepository.nextTimestamp(existing, nowSec = 600L))
    }
}
