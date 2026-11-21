package com.flectos.util

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.IOException
import java.util.concurrent.CancellationException

class AttachmentBytesTest {
    @Test fun absentOrDishonestMetadataCannotBypassTheStreamingLimit() {
        for (declared in listOf(null, 1L)) {
            var consumed = 0
            val endless = object : InputStream() {
                override fun read(): Int { consumed++; return 1 }
                override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                    consumed += length
                    bytes.fill(1, offset, offset + length)
                    return length
                }
            }
            assertThrows(AttachmentTooLargeException::class.java) { readAttachmentBytes(endless, declared, 100) }
            assertEquals(101, consumed)
        }
    }
    @Test fun declaredOversizeIsRejectedBeforeReadingAndExactBoundaryIsAccepted() {
        val input = ByteArrayInputStream(byteArrayOf(0, 1, -1))
        assertThrows(AttachmentTooLargeException::class.java) { readAttachmentBytes(input, 4, 3) }
        assertEquals(3, input.available())
        assertArrayEquals(byteArrayOf(0, 1, -1), readAttachmentBytes(input, 3, 3))
        assertArrayEquals(byteArrayOf(), readAttachmentBytes(ByteArrayInputStream(byteArrayOf()), limit = 0))
    }
    @Test fun cancellationAndReadFailureArePropagatedInsteadOfSendingPartialBytes() {
        assertThrows(CancellationException::class.java) {
            readAttachmentBytes(ByteArrayInputStream(byteArrayOf(1))) { throw CancellationException() }
        }
        assertThrows(IOException::class.java) {
            readAttachmentBytes(object : InputStream() { override fun read(): Int = throw IOException("provider error") })
        }
    }
    @Test fun temporaryRecordingIsDeletedAfterSuccessOversizeAndCancellation() {
        fun recording() = java.io.File.createTempFile("voice-test", ".tmp").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val accepted = recording()
        assertArrayEquals(byteArrayOf(1, 2, 3), readTemporaryAttachmentFile(accepted, 3))
        assertFalse(accepted.exists())
        val oversized = recording()
        assertThrows(AttachmentTooLargeException::class.java) { readTemporaryAttachmentFile(oversized, 2) }
        assertFalse(oversized.exists())
        val cancelled = recording()
        assertThrows(CancellationException::class.java) {
            readTemporaryAttachmentFile(cancelled, 3) { throw CancellationException() }
        }
        assertFalse(cancelled.exists())
    }
}
