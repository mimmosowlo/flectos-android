package com.flectos.ui.drive

import java.io.Reader
import kotlin.math.sqrt

internal data class TextExcerpt(val text: String, val truncated: Boolean)

/** Read at most limit+1 UTF-16 characters; Reader preserves multibyte decoding. */
internal fun readTextExcerpt(reader: Reader, limit: Int = 500_000): TextExcerpt {
    require(limit >= 0)
    val out = StringBuilder(minOf(limit, 8192))
    val buffer = CharArray(minOf(limit + 1, 8192).coerceAtLeast(1))
    while (out.length <= limit) {
        val count = reader.read(buffer, 0, minOf(buffer.size, limit + 1 - out.length))
        if (count < 0) break
        if (count == 0) continue
        out.append(buffer, 0, count)
    }
    val truncated = out.length > limit
    var end = minOf(out.length, limit)
    // Never cut a supplementary Unicode codepoint in half.
    if (truncated && end > 0 && Character.isHighSurrogate(out[end - 1])) end--
    return TextExcerpt(out.substring(0, end), truncated)
}

/** One displayed page: <=8 MiB of ARGB pixels, including unusual aspect ratios. */
internal fun pdfPreviewSize(width: Int, height: Int, viewportWidth: Int): Pair<Int, Int> {
    val scale = minOf(
        viewportWidth.coerceIn(1, 1600).toDouble() / width.coerceAtLeast(1),
        4096.0 / height.coerceAtLeast(1),
        sqrt(2_000_000.0 / (width.coerceAtLeast(1).toDouble() * height.coerceAtLeast(1))),
    )
    return maxOf(1, (width * scale).toInt()) to maxOf(1, (height * scale).toInt())
}
