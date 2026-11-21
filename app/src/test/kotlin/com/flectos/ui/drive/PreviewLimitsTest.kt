package com.flectos.ui.drive

import org.junit.Assert.*
import org.junit.Test
import java.io.Reader
import java.io.StringReader

class PreviewLimitsTest {
    @Test fun boundedTextReadStopsAfterOneLookaheadCharacter() {
        var read = 0
        val endless = object : Reader() {
            override fun read(buffer: CharArray, offset: Int, length: Int): Int {
                read += length
                buffer.fill('x', offset, offset + length)
                return length
            }
            override fun close() {}
        }
        val result = readTextExcerpt(endless, 100)
        assertEquals(101, read)
        assertEquals("x".repeat(100), result.text)
        assertTrue(result.truncated)
    }

    @Test fun emptyExactAndUnicodeTextRemainValid() {
        assertEquals(TextExcerpt("", false), readTextExcerpt(StringReader(""), 0))
        assertEquals(TextExcerpt("abc", false), readTextExcerpt(StringReader("abc"), 3))
        assertEquals(TextExcerpt("a", true), readTextExcerpt(StringReader("a\uD83D\uDE00z"), 2))
        assertEquals(TextExcerpt("a\uD83D\uDE00", true), readTextExcerpt(StringReader("a\uD83D\uDE00z"), 3))
    }

    @Test fun pdfPixelsStayBoundedForOrdinaryAndExtremeAspectRatios() {
        for ((width, height) in listOf(595 to 842, 1 to Int.MAX_VALUE, Int.MAX_VALUE to 1, 100_000 to 100_000)) {
            val (w, h) = pdfPreviewSize(width, height, 4000)
            assertTrue(w >= 1 && h >= 1)
            assertTrue("Unexpected pixel budget: $w x $h", w.toLong() * h <= 2_000_000)
            assertTrue(w <= 1600)
        }
    }
}
