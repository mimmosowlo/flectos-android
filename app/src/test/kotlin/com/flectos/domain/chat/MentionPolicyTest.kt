package com.flectos.domain.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MentionPolicyTest {

    @Test
    fun findActiveQuery_detectsStartWhitespaceAndPunctuation() {
        assertEquals(ActiveMentionQuery(0, 3, "al"), MentionPolicy.findActiveQuery("@al", 3))
        assertEquals(ActiveMentionQuery(0, 1, ""), MentionPolicy.findActiveQuery("@", 1))
        assertEquals(ActiveMentionQuery(5, 8, "bo"), MentionPolicy.findActiveQuery("ciao @bo", 8))
        assertEquals(ActiveMentionQuery(1, 4, "lu"), MentionPolicy.findActiveQuery("(@lu", 4))
        assertEquals(ActiveMentionQuery(1, 4, "ma"), MentionPolicy.findActiveQuery("«@ma", 4))
        assertEquals(ActiveMentionQuery(11, 14, "ga"), MentionPolicy.findActiveQuery("prima riga\n@ga", 14))
    }

    @Test
    fun findActiveQuery_ignoresEmailsAndMidWord() {
        assertNull(MentionPolicy.findActiveQuery("alice@flectos.com", 17))
        assertNull(MentionPolicy.findActiveQuery("foo@bar", 7))
        assertNull(MentionPolicy.findActiveQuery("@alice ciao", 11))
        assertNull(MentionPolicy.findActiveQuery("@al", -3))
    }

    @Test
    fun filterCandidates_dedupsRanksAndLimits() {
        val candidates = listOf(
            MentionCandidate("1", "Carla"),
            MentionCandidate("2", "Alice"),
            MentionCandidate("3", "Malika"),
            MentionCandidate("4", "Alberto"),
            MentionCandidate("2", "Alice Duplicate"),
            MentionCandidate("5", "   "),
            MentionCandidate("6", "Bruno"),
            MentionCandidate("7", "Davide"),
            MentionCandidate("8", "Elena"),
            MentionCandidate("9", "Fabio"),
        )
        assertEquals(
            listOf("Alberto", "Alice", "Bruno", "Carla", "Davide", "Elena"),
            MentionPolicy.filterCandidates(candidates, "").map { it.name },
        )
        assertEquals(
            listOf("Alberto", "Alice", "Malika"),
            MentionPolicy.filterCandidates(candidates, "al", limit = 5).map { it.name },
        )
    }

    @Test
    fun applySelection_replacesQueryAndAvoidsDoubleSpaces() {
        assertEquals(
            MentionApplied("ehi @Bob ", 9),
            MentionPolicy.applySelection("ehi @b", ActiveMentionQuery(4, 6, "b"), "Bob"),
        )
        assertEquals(
            MentionApplied("@Alice testa", 7),
            MentionPolicy.applySelection("@al testa", ActiveMentionQuery(0, 3, "al"), "Alice"),
        )
        assertEquals(
            MentionApplied("@Bob !", 5),
            MentionPolicy.applySelection("@b!", ActiveMentionQuery(0, 2, "b"), "Bob"),
        )
    }

    @Test
    fun findMentionRanges_matchesLongestNamesFirstAndRespectsBoundaries() {
        val text = "Ciao @Alice Rossi e @alice, scrivi a mail@alice.com o @alice2!"
        val ranges = MentionPolicy.findMentionRanges(text, listOf("Alice", "Alice Rossi"))
        assertEquals(
            listOf("@Alice Rossi", "@alice"),
            ranges.map { text.substring(it.start, it.endExclusive) },
        )
        val punct = "@Bob (@Carla) «@Bob»."
        assertEquals(
            listOf("@Bob", "@Carla", "@Bob"),
            MentionPolicy.findMentionRanges(punct, listOf("Bob", "Carla"))
                .map { punct.substring(it.start, it.endExclusive) },
        )
    }
}
