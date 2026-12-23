package com.flectos.domain.drive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Spec 1:1 con `lib/drive/pointer.ts` del web (commit 9cdb2cc).
 * Modulo puro: sicuro per JVM, nessuna dipendenza Android.
 */
class DrivePointerTest {

    private val sampleSha = "a".repeat(64)
    private val sampleServer = "https://blossom.example.com"

    @Test
    fun `serialize without prev has two keys`() {
        val p = DrivePointer(sampleSha, sampleServer)
        val s = serializeDrivePointer(p)
        assertTrue("manca sha256: $s", s.contains("\"sha256\":\"$sampleSha\""))
        assertTrue("manca server: $s", s.contains("\"server\":\"$sampleServer\""))
        assertTrue("prev non dovrebbe esserci: $s", !s.contains("prev"))
    }

    @Test
    fun `serialize with prev has three keys`() {
        val prevSha = "b".repeat(64)
        val p = DrivePointer(sampleSha, sampleServer, ManifestRef(prevSha, sampleServer))
        val s = serializeDrivePointer(p)
        assertTrue("manca prev: $s", s.contains("\"prev\""))
        assertTrue("manca prev.sha256: $s", s.contains("\"sha256\":\"$prevSha\""))
    }

    @Test
    fun `serialize uses lowercase sha256`() {
        val p = DrivePointer(sampleSha.uppercase(), sampleServer)
        val s = serializeDrivePointer(p)
        assertTrue("sha256 dovrebbe essere lowercase: $s", s.contains("\"sha256\":\"$sampleSha\""))
        assertTrue("sha256 NON dovrebbe essere uppercase: $s", !s.contains(sampleSha.uppercase()))
    }

    @Test
    fun `parse without prev roundtrips`() {
        val original = DrivePointer(sampleSha, sampleServer)
        val parsed = parseDrivePointer(serializeDrivePointer(original))!!
        assertEquals(original, parsed)
    }

    @Test
    fun `parse with prev roundtrips`() {
        val prevSha = "c".repeat(64)
        val original = DrivePointer(sampleSha, sampleServer, ManifestRef(prevSha, sampleServer))
        val parsed = parseDrivePointer(serializeDrivePointer(original))!!
        assertEquals(original, parsed)
        assertNotNull("prev dovrebbe essere preservato", parsed.prev)
        assertEquals(prevSha, parsed.prev!!.sha256)
    }

    @Test
    fun `parse legacy without prev succeeds (backward compat)`() {
        // Puntatore legacy scritto da una versione precedente che non aveva il
        // campo `prev`: parseDrivePointer deve accettarlo e restituire prev=null.
        val legacyJson = """{"sha256":"$sampleSha","server":"$sampleServer"}"""
        val parsed = parseDrivePointer(legacyJson)
        assertNotNull(parsed)
        assertNull("prev dovrebbe essere null per legacy", parsed!!.prev)
    }

    @Test
    fun `parse rejects malformed sha256`() {
        // sha256 troppo corto
        val bad = """{"sha256":"abc","server":"$sampleServer"}"""
        assertNull(parseDrivePointer(bad))
    }

    @Test
    fun `parse lowercases uppercase sha256`() {
        // Spec web ('sha256 lowercased'): un sha256 uppercase referenzia lo stesso
        // blob (hex è case-insensitive) → accettato e normalizzato a lowercase,
        // non rifiutato. Allineato a lib/drive/pointer.ts (HEX64 /i + toLowerCase).
        val json = """{"sha256":"${sampleSha.uppercase()}","server":"$sampleServer"}"""
        val p = parseDrivePointer(json)
        assertNotNull(p)
        assertEquals(sampleSha, p!!.sha256)
    }

    @Test
    fun `parse rejects empty server`() {
        val bad = """{"sha256":"$sampleSha","server":""}"""
        assertNull(parseDrivePointer(bad))
    }

    @Test
    fun `parse rejects invalid JSON`() {
        assertNull(parseDrivePointer("{not valid json"))
    }

    @Test
    fun `parse ignores malformed prev and keeps base`() {
        // Spec web ('prev malformato viene ignorato, il base resta valido'):
        // prev è una rete di rollback best-effort (self-healing) → un prev con
        // sha256 invalido viene SCARTATO e il puntatore base resta valido, NON
        // si rifiuta l'intero puntatore. Allineato a parseRef del web.
        val json = """{"sha256":"$sampleSha","server":"$sampleServer","prev":{"sha256":"xx","server":"$sampleServer"}}"""
        val p = parseDrivePointer(json)
        assertNotNull(p)
        assertEquals(sampleSha, p!!.sha256)
        assertNull(p.prev)
    }

    @Test
    fun `parse ignores extra keys`() {
        // Campi extra non rompono il parse (forward compat con chiavi future).
        val json = """{"sha256":"$sampleSha","server":"$sampleServer","extra":"foo","nested":{"x":1}}"""
        val parsed = parseDrivePointer(json)
        assertNotNull(parsed)
    }
}