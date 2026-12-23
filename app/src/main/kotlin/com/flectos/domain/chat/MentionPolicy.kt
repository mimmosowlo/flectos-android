package com.flectos.domain.chat

data class MentionCandidate(
    val pubkey: String,
    val name: String,
)

data class ActiveMentionQuery(
    val start: Int,
    val end: Int,
    val query: String,
)

data class MentionApplied(
    val text: String,
    val cursor: Int,
)

data class MentionRange(
    val start: Int,
    val endExclusive: Int,
)

object MentionPolicy {
    private const val MAX_QUERY_LEN = 40
    private val leadingBoundaries = setOf('(', '[', '{', '"', '\'', '«')
    private val trailingBoundaries = setOf('.', ',', '!', '?', ':', ';', ')', ']', '}', '"', '\'', '»')

    private fun isLeadingBoundary(ch: Char): Boolean = ch.isWhitespace() || ch in leadingBoundaries

    private fun isTrailingBoundary(ch: Char): Boolean = ch.isWhitespace() || ch in trailingBoundaries

    fun findActiveQuery(text: String, cursorPos: Int): ActiveMentionQuery? {
        val clamped = cursorPos.coerceIn(0, text.length)
        val lowerBound = (clamped - MAX_QUERY_LEN - 1).coerceAtLeast(0)
        for (i in clamped - 1 downTo lowerBound) {
            val ch = text[i]
            if (ch.isWhitespace()) return null
            if (ch == '@') {
                if (i > 0 && !isLeadingBoundary(text[i - 1])) return null
                return ActiveMentionQuery(
                    start = i,
                    end = clamped,
                    query = text.substring(i + 1, clamped),
                )
            }
        }
        return null
    }

    fun filterCandidates(
        candidates: List<MentionCandidate>,
        query: String,
        limit: Int = 6,
    ): List<MentionCandidate> {
        val deduped = LinkedHashMap<String, MentionCandidate>()
        for (candidate in candidates) {
            val clean = candidate.name.trim()
            if (clean.isEmpty() || deduped.containsKey(candidate.pubkey)) continue
            deduped[candidate.pubkey] = MentionCandidate(candidate.pubkey, clean)
        }
        val list = deduped.values.toList()
        val q = query.trim().lowercase()
        val comparator = compareBy<MentionCandidate> { it.name.lowercase() }
        if (q.isEmpty()) {
            return list.sortedWith(comparator).take(limit)
        }
        val prefix = mutableListOf<MentionCandidate>()
        val substring = mutableListOf<MentionCandidate>()
        for (item in list) {
            val lower = item.name.lowercase()
            when {
                lower.startsWith(q) -> prefix.add(item)
                lower.contains(q) -> substring.add(item)
            }
        }
        prefix.sortWith(comparator)
        substring.sortWith(comparator)
        return (prefix + substring).take(limit)
    }

    fun applySelection(
        text: String,
        active: ActiveMentionQuery,
        candidateName: String,
    ): MentionApplied {
        val cleanName = candidateName.trim()
        val before = text.substring(0, active.start)
        val after = text.substring(active.end)
        val insertion = "@$cleanName"
        val suffix = if (after.startsWith(" ")) "" else " "
        return MentionApplied(
            text = "$before$insertion$suffix$after",
            cursor = before.length + insertion.length + 1,
        )
    }

    fun findMentionRanges(text: String, memberNames: List<String>): List<MentionRange> {
        if (text.isEmpty() || memberNames.isEmpty()) return emptyList()
        val lowerNames = memberNames
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .sortedByDescending { it.length }
            .map { it.lowercase() }
        if (lowerNames.isEmpty()) return emptyList()

        val lowerText = text.lowercase()
        val ranges = mutableListOf<MentionRange>()
        var i = 0
        while (i < text.length) {
            if (text[i] == '@' && (i == 0 || isLeadingBoundary(text[i - 1]))) {
                var matchedEnd = -1
                for (name in lowerNames) {
                    val end = i + 1 + name.length
                    if (end <= text.length && lowerText.startsWith(name, startIndex = i + 1)) {
                        if (end == text.length || isTrailingBoundary(text[end])) {
                            matchedEnd = end
                            break
                        }
                    }
                }
                if (matchedEnd > i) {
                    ranges.add(MentionRange(start = i, endExclusive = matchedEnd))
                    i = matchedEnd
                    continue
                }
            }
            i++
        }
        return ranges
    }
}
