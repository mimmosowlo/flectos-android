package com.flectos.domain.profile

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileChangePolicyTest {

    @Test
    fun `initial load without previous profile produces no alert`() {
        val next = ProfileSnapshot(name = "alice", displayName = "Alice", picture = "https://example.com/a.png", nip05 = "alice@example.com")
        assertTrue(ProfileChangePolicy.detect(null, next).isEmpty())
    }

    @Test
    fun `field disappearance produces no alert`() {
        val prev = ProfileSnapshot(name = "alice", displayName = "Alice", picture = "https://example.com/a.png", nip05 = "alice@example.com")
        val next = ProfileSnapshot(name = null, displayName = null, picture = null, nip05 = null)
        assertTrue(ProfileChangePolicy.detect(prev, next).isEmpty())
    }

    @Test
    fun `case-only name and nip05 changes are ignored`() {
        val prev = ProfileSnapshot(name = "alice", displayName = "Alice", picture = "https://example.com/a.png", nip05 = "Alice@Example.com")
        val next = ProfileSnapshot(name = "ALICE", displayName = " alice ", picture = "https://example.com/a.png", nip05 = "alice@example.com")
        assertTrue(ProfileChangePolicy.detect(prev, next).isEmpty())
    }

    @Test
    fun `detects name homoglyph, picture and nip05 changes`() {
        val prev = ProfileSnapshot(name = "Alice", displayName = "Alice", picture = "https://example.com/a.png", nip05 = "alice@flectos.com")
        val next = ProfileSnapshot(name = "Аlice", displayName = "Аlice", picture = "https://example.com/b.png", nip05 = "alice@evil.example")

        val changes = ProfileChangePolicy.detect(prev, next)
        assertEquals(3, changes.size)
        assertEquals(IdentityField.NAME, changes[0].field)
        assertEquals("Alice", changes[0].before)
        assertEquals("Аlice", changes[0].after)
        assertEquals(IdentityField.PICTURE, changes[1].field)
        assertEquals(IdentityField.NIP05, changes[2].field)
        assertEquals("alice@flectos.com", changes[2].before)
        assertEquals("alice@evil.example", changes[2].after)
    }

    @Test
    fun `merge preserves original before value across rapid changes`() {
        val first = ProfileChangePolicy.merge(
            existing = null,
            incoming = listOf(IdentityFieldChange(IdentityField.NAME, "Alice", "Bob")),
            nowMs = 100L,
        )
        val second = ProfileChangePolicy.merge(
            existing = first,
            incoming = listOf(
                IdentityFieldChange(IdentityField.NAME, "Bob", "Carol"),
                IdentityFieldChange(IdentityField.NIP05, "alice@flectos.com", "carol@evil.example"),
            ),
            nowMs = 200L,
        )

        assertEquals(200L, second?.detectedAt)
        assertEquals(2, second?.changes?.size)
        assertEquals(IdentityFieldChange(IdentityField.NAME, "Alice", "Carol"), second?.changes?.get(0))
        assertEquals(IdentityFieldChange(IdentityField.NIP05, "alice@flectos.com", "carol@evil.example"), second?.changes?.get(1))
    }

    @Test
    fun `merge removes field when reverted back to original value`() {
        val first = ProfileChangePolicy.merge(
            existing = null,
            incoming = listOf(IdentityFieldChange(IdentityField.NAME, "Alice", "Bob")),
            nowMs = 100L,
        )
        val reverted = ProfileChangePolicy.merge(
            existing = first,
            incoming = listOf(IdentityFieldChange(IdentityField.NAME, "Bob", "alice")),
            nowMs = 200L,
        )
        assertNull(reverted)
    }
}
