package com.flectos.domain.chat

import org.junit.Assert.assertEquals
import org.junit.Test

class MultiSelectPolicyTest {

    @Test
    fun toggle_addsAndRemovesWithoutMutatingOriginal() {
        val initial = setOf("a")
        val added = MultiSelectPolicy.toggle(initial, "b")
        assertEquals(setOf("a"), initial)
        assertEquals(setOf("a", "b"), added)
        assertEquals(setOf("b"), MultiSelectPolicy.toggle(added, "a"))
    }

    @Test
    fun selectedInOrder_preservesConversationOrder() {
        val items = listOf("1" to "uno", "2" to "due", "3" to "tre")
        val selected = MultiSelectPolicy.selectedInOrder(items, setOf("3", "1")) { it.first }
        assertEquals(listOf("1", "3"), selected.map { it.first })
    }

    @Test
    fun formatForCopy_usesMediaUrlFallbackAndDropsBlanks() {
        val rows = listOf(
            "  ciao  " to null,
            "" to "https://example.com/file.bin",
            "   " to "",
            "a presto" to null,
        )
        assertEquals(
            "ciao\nhttps://example.com/file.bin\na presto",
            MultiSelectPolicy.formatForCopy(rows),
        )
    }
}
