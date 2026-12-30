package com.flectos.ui.chat

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatMarkdownTest {

    @Test
    fun annotateMarkdown_parsesHeadingBoldItalicAndLinks() {
        val result = "# Title\n**bold** *italic* https://example.com/a.".annotateMarkdown(Color.Blue)
        assertEquals("Title\nbold italic https://example.com/a.", result.text)
        assertTrue(result.spanStyles.any { it.item.fontWeight == FontWeight.Bold && it.start == 0 && it.end == 5 })
        assertTrue(result.spanStyles.any { it.item.fontWeight == FontWeight.Bold && it.start == 6 && it.end == 10 })
        assertTrue(result.spanStyles.any { it.item.fontStyle == FontStyle.Italic && it.start == 11 && it.end == 17 })
        val links = result.getLinkAnnotations(0, result.length)
        assertEquals(1, links.size)
        assertEquals(18, links[0].start)
        assertEquals(39, links[0].end)
    }

    @Test
    fun highlightMentions_skipsMentionsInsideUrls() {
        val annotated = "Ciao @Alice vedi https://example.com/@Alice ok".annotateMarkdown(Color.Blue)
        val highlighted = annotated.highlightMentions(listOf("Alice"), Color.Magenta, Color.LightGray)
        val mentionSpans = highlighted.spanStyles.filter { it.item.color == Color.Magenta }
        assertEquals(1, mentionSpans.size)
        assertEquals("@Alice", highlighted.text.substring(mentionSpans[0].start, mentionSpans[0].end))
    }

    @Test
    fun annotateMarkdown_supportsUppercaseHttpsAndMultiWordItalicWithoutMathFalsePositives() {
        val upper = "Visit HTTPS://Example.com/path".annotateMarkdown(Color.Blue)
        val links = upper.getLinkAnnotations(0, upper.length)
        assertEquals(1, links.size)
        assertEquals("HTTPS://Example.com/path", upper.text.substring(links[0].start, links[0].end))

        val multiWord = "*multi word italic*".annotateMarkdown(Color.Blue)
        assertEquals("multi word italic", multiWord.text)
        assertTrue(multiWord.spanStyles.any { it.item.fontStyle == FontStyle.Italic && it.start == 0 && it.end == multiWord.length })

        val math = "2 * 3 * 4".annotateMarkdown(Color.Blue)
        assertTrue(math.spanStyles.none { it.item.fontStyle == FontStyle.Italic })
    }

    @Test
    fun annotateMarkdown_attachesListenerWhenRequestedAndExtractsHost() {
        val defaultLinks = "https://example.org/a".annotateMarkdown(Color.Blue).getLinkAnnotations(0, 21)
        assertEquals(1, defaultLinks.size)
        assertNull((defaultLinks[0].item as androidx.compose.ui.text.LinkAnnotation.Url).linkInteractionListener)

        var clicked: String? = null
        val intercepted = "https://example.org/a".annotateMarkdown(Color.Blue) { clicked = it }
            .getLinkAnnotations(0, 21)
        val urlAnn = intercepted[0].item as androidx.compose.ui.text.LinkAnnotation.Url
        assertNotNull(urlAnn.linkInteractionListener)
        urlAnn.linkInteractionListener!!.onClick(urlAnn)
        assertEquals("https://example.org/a", clicked)
        assertEquals("example.org", extractLinkHost("https://example.org/path?x=1"))
    }
}
