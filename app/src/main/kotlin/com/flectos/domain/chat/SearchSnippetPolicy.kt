package com.flectos.domain.chat

object SearchSnippetPolicy {
    fun searchResultText(content: String, mediaName: String?, query: String): String {
        val q = query.trim()
        if (q.isNotEmpty() && content.contains(q, ignoreCase = true)) return content
        if (q.isNotEmpty() && !mediaName.isNullOrBlank() && mediaName.contains(q, ignoreCase = true)) {
            return mediaName
        }
        return content.ifBlank { mediaName.orEmpty() }
    }
}
