package com.flectos.domain.drive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DriveSearchTest {

    private fun entry(id: String, name: String, folder: String) = DriveEntry(
        id = id,
        name = name,
        folder = folder,
        size = 128L,
        mime = "application/octet-stream",
        createdAt = 1_700_000_000L,
        key = "k",
        chunks = emptyList(),
    )

    private val manifest = DriveManifest(
        files = listOf(
            entry("1", "Report.pdf", "/Work"),
            entry("2", "notes.txt", "/"),
            entry("3", "report_final.pdf", "/Archive/2026"),
            entry("4", "photo.jpg", "/allegati"),
        ),
    )

    @Test
    fun `blank query returns empty list`() {
        assertTrue(manifest.searchFiles("").isEmpty())
        assertTrue(manifest.searchFiles("   ").isEmpty())
    }

    @Test
    fun `matches filenames case-insensitively across nested folders`() {
        val hits = manifest.searchFiles("REPORT")
        assertEquals(listOf("1", "3"), hits.map { it.id })
    }

    @Test
    fun `matches folder path`() {
        val hits = manifest.searchFiles("allegati")
        assertEquals(listOf("4"), hits.map { it.id })
    }

    @Test
    fun `sorts deterministically by lowercase name then folder`() {
        val m = DriveManifest(
            files = listOf(
                entry("b", "same.txt", "/z"),
                entry("a", "Same.txt", "/a"),
                entry("c", "alpha.txt", "/z"),
            ),
        )
        assertEquals(listOf("c", "a", "b"), m.searchFiles("txt").map { it.id })
    }
}
