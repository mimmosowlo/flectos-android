package com.flectos.util

import com.flectos.data.remote.BlossomUploader
import java.io.IOException
import java.io.InputStream
import okio.Buffer
import okio.source

// Ciphertext must fit the recipient's existing download limit (AES-GCM adds 16 bytes).
internal const val MAX_ATTACHMENT_BYTES = BlossomUploader.MAX_MEDIA_BYTES - 16L
internal class AttachmentTooLargeException : IOException("Attachment exceeds the transfer limit")

/** Metadata may be absent or dishonest; stop after at most limit+1 actual bytes. */
internal fun readAttachmentBytes(
    input: InputStream,
    declaredSize: Long? = null,
    limit: Long = MAX_ATTACHMENT_BYTES,
    checkCancelled: () -> Unit = {},
): ByteArray {
    require(limit in 0 until Int.MAX_VALUE.toLong())
    if (declaredSize != null && declaredSize > limit) throw AttachmentTooLargeException()
    val source = input.source()
    val out = Buffer()
    var total = 0L
    while (true) {
        checkCancelled()
        val read = source.read(out, minOf(64L * 1024, limit + 1 - total))
        if (read == -1L) break
        total += read
        if (total > limit) throw AttachmentTooLargeException()
    }
    checkCancelled()
    return out.readByteArray()
}

/** Recorder output is owned by this read and is deleted on every exit path. */
internal fun readTemporaryAttachmentFile(
    file: java.io.File,
    limit: Long = MAX_ATTACHMENT_BYTES,
    checkCancelled: () -> Unit = {},
): ByteArray = try {
    file.inputStream().use { readAttachmentBytes(it, file.length(), limit, checkCancelled) }
} finally {
    file.delete()
}
