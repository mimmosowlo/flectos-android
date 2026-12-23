package com.flectos.data.local

import org.junit.Assert.assertEquals
import org.junit.Test

class ConversationPrefsPolicyTest {

    @Test
    fun `sortPinnedFirst puts pinned items on top and preserves relative order`() {
        val items = listOf("c1", "c2", "c3", "c4")
        val sorted = RelayRepository.sortPinnedFirst(items, setOf("c4", "c2")) { it }
        assertEquals(listOf("c2", "c4", "c1", "c3"), sorted)
    }

    @Test
    fun `sortPinnedFirst is a no-op when pinned set is empty`() {
        val items = listOf("a", "b", "c")
        assertEquals(items, RelayRepository.sortPinnedFirst(items, emptySet()) { it })
    }
}
