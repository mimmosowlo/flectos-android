package com.flectos.domain.chat

import org.junit.Assert.assertEquals
import org.junit.Test

class SearchSnippetPolicyTest {

    @Test
    fun prefersContentWhenMatched() {
        assertEquals(
            "hello invoice",
            SearchSnippetPolicy.searchResultText("hello invoice", "other.pdf", "invoice"),
        )
    }

    @Test
    fun fallsBackToMatchingMediaName() {
        assertEquals(
            "invoice-2026.pdf",
            SearchSnippetPolicy.searchResultText("", "invoice-2026.pdf", "invoice"),
        )
        assertEquals(
            "report.pdf",
            SearchSnippetPolicy.searchResultText("see attached", "report.pdf", "report"),
        )
    }

    @Test
    fun returnsNonBlankFallbackWhenQueryEmpty() {
        assertEquals(
            "notes.txt",
            SearchSnippetPolicy.searchResultText("", "notes.txt", ""),
        )
    }
}
