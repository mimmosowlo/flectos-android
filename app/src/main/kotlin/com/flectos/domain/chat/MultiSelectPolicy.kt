package com.flectos.domain.chat

object MultiSelectPolicy {
    fun toggle(selectedIds: Set<String>, id: String): Set<String> =
        if (id in selectedIds) selectedIds - id else selectedIds + id

    fun <T> selectedInOrder(
        items: List<T>,
        selectedIds: Set<String>,
        idOf: (T) -> String,
    ): List<T> {
        if (selectedIds.isEmpty()) return emptyList()
        return items.filter { idOf(it) in selectedIds }
    }

    fun formatForCopy(messages: List<Pair<String, String?>>): String =
        messages
            .map { (content, mediaUrl) -> content.trim().ifEmpty { mediaUrl.orEmpty() } }
            .filter { it.isNotEmpty() }
            .joinToString("\n")
}
