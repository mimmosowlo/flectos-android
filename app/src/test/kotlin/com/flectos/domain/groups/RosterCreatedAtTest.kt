package com.flectos.domain.groups

import org.junit.Assert.*
import org.junit.Test

class RosterCreatedAtTest {
    @Test fun `same second edits advance and both reach a strict receiver`() {
        val first = nextRosterCreatedAt(100, null, null)
        val second = nextRosterCreatedAt(100, first, first)
        assertEquals(100L, first)
        assertEquals(101L, second)
        assertTrue(shouldApplyReplaceable(first, second))
    }
    @Test fun `issued state and applied baseline survive a clock moving backward`() {
        assertEquals(202L, nextRosterCreatedAt(10, 199, 201))
        assertEquals(203L, nextRosterCreatedAt(10, 202, 201))
    }
    @Test fun `future baseline fails before a local mutation can begin`() {
        assertThrows(IllegalArgumentException::class.java) { nextRosterCreatedAt(100, 1000, null) }
        assertEquals(1000L, nextRosterCreatedAt(100, 999, null))
    }

}
