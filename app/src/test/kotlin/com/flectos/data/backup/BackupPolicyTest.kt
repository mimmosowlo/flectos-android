package com.flectos.data.backup

import com.google.gson.JsonObject
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupPolicyTest {

    @Test
    fun `canonical tables include pinned_messages and DB_VERSION matches AppDatabase`() {
        assertTrue("pinned_messages" in BackupSnapshot.CANONICAL_TABLES)
        val candidates = listOf(
            File("src/main/kotlin/com/flectos/data/local/AppDatabase.kt"),
            File("app/src/main/kotlin/com/flectos/data/local/AppDatabase.kt"),
        )
        val appDbFile = candidates.first { it.isFile }
        val roomVersion = Regex("""\bversion\s*=\s*(\d+)""")
            .find(appDbFile.readText())!!
            .groupValues[1]
            .toInt()
        assertEquals(26, BackupRepository.DB_VERSION)
        assertEquals(roomVersion, BackupRepository.DB_VERSION)
    }

    @Test
    fun `extractLegacySnapshotPubkey reads plain and single R8-obfuscated pubkey`() {
        val pubA = "A".repeat(64)
        val plain = JsonObject().apply {
            addProperty("pubkey", pubA)
            addProperty("dbVersion", 15)
        }
        assertEquals(pubA.lowercase(), BackupRepository.extractLegacySnapshotPubkey(plain))

        val obfuscated = JsonObject().apply {
            addProperty("a", pubA)
            addProperty("b", 15)
        }
        assertEquals(pubA.lowercase(), BackupRepository.extractLegacySnapshotPubkey(obfuscated))
    }

    @Test
    fun `extractLegacySnapshotPubkey rejects missing or ambiguous hex fields`() {
        val missing = JsonObject().apply {
            addProperty("a", "not-a-pubkey")
            addProperty("b", 15)
        }
        assertNull(BackupRepository.extractLegacySnapshotPubkey(missing))

        val ambiguous = JsonObject().apply {
            addProperty("a", "a".repeat(64))
            addProperty("b", "b".repeat(64))
        }
        assertNull(BackupRepository.extractLegacySnapshotPubkey(ambiguous))
    }
}
