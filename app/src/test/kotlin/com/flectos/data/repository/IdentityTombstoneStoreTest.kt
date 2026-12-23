package com.flectos.data.repository

import org.junit.Assert.*
import org.junit.Test

class IdentityTombstoneStoreTest {
    private class Storage(initial: String? = null) {
        var raw = initial
        var revision = if (initial == null) null else "ciphertext-0"
        var reads = 0
        var writes = 0
        var unreadable = false
        var writeFailure = false
        fun store() = IdentityTombstoneStore(
            revision = { revision },
            read = { reads++; if (unreadable) null else raw },
            write = {
                if (writeFailure) error("Keystore unavailable")
                raw = it; revision = "ciphertext-${++writes}"
            },
        )
    }

    @Test fun `legacy per-identity lists survive reads updates and a new process`() {
        val storage = Storage("""{"alice":["left-group"],"bob":["other"]}""")
        val store = storage.store()
        assertTrue(store.contains("alice", "left-group"))
        assertFalse(store.contains("bob", "left-group"))
        store.add("alice", "second")
        store.remove("bob", "other")
        val reopened = storage.store()
        assertTrue(reopened.contains("alice", "left-group"))
        assertTrue(reopened.contains("alice", "second"))
        assertFalse(reopened.contains("bob", "other"))
    }

    @Test fun `repeated receive checks decrypt once and external reset invalidates the cache`() {
        val storage = Storage("""{"alice":["group"]}""")
        val store = storage.store()
        repeat(100) { assertTrue(store.contains("alice", "group")) }
        assertEquals(1, storage.reads)
        storage.raw = """{"bob":["group"]}"""
        storage.revision = "external-write"
        assertFalse(store.contains("alice", "group"))
        assertTrue(store.contains("bob", "group"))
        assertEquals(2, storage.reads)
        storage.raw = null; storage.revision = null
        assertFalse(store.contains("bob", "group"))
    }

    @Test fun `leave and decline namespaces stay independent and additions are idempotent`() {
        val leftStorage = Storage()
        val declinedStorage = Storage()
        val left = leftStorage.store()
        val declined = declinedStorage.store()
        left.add("alice", "group")
        left.add("alice", "group")
        assertEquals(1, leftStorage.writes)
        assertFalse(declined.contains("alice", "group"))
        declined.add("bob", "group")
        assertFalse(left.contains("bob", "group"))
        left.remove("alice", "group")
        assertTrue(declined.contains("bob", "group"))
    }

    @Test fun `legacy read fallback survives but malformed ciphertext is never overwritten`() {
        for (plain in listOf<String?>(null, "{bad", "null", "{\"alice\":null}", "{\"alice\":[3]}")) {
            val storage = Storage(plain).also { it.revision = "present-but-invalid" }
            val store = storage.store()
            assertFalse(store.contains("alice", "replayed-invite"))
            try { store.add("alice", "new"); fail("Must not overwrite unreadable tombstones") }
            catch (_: TombstoneStoreUnreadableException) { }
            assertEquals(0, storage.writes)
            // Recovery of the same key/ciphertext must not be poisoned by a failure cache.
            storage.raw = """{"alice":["original"]}"""
            assertTrue(store.contains("alice", "original"))
            assertFalse(store.contains("alice", "replayed-invite"))
        }
    }

    @Test fun `failed encrypted write does not publish a tombstone that was never saved`() {
        val storage = Storage("""{"alice":["old"]}""")
        val store = storage.store()
        storage.writeFailure = true
        try { store.add("alice", "new"); fail("Expected write failure") }
        catch (_: IllegalStateException) { }
        assertTrue(store.contains("alice", "old"))
        assertFalse(store.contains("alice", "new"))
    }
}
