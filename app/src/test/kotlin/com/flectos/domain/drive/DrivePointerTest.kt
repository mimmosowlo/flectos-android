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
    fun `parse rejects uppercase sha256`() {
        // La serializzazione è lowercase; un sha256 uppercase è sospetto
        // (probabilmente un client diverso) e va rifiutato per coerenza.
        val bad = """{"sha256":"${sampleSha.uppercase()}","server":"$sampleServer"}"""
        assertNull(parseDrivePointer(bad))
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
    fun `parse rejects prev with malformed sha256`() {
        // prev è ignorato (non blocca il parse) se sha256 invalido? No:
        // validiamo anche il prev per coerenza, altrimenti un client malevolo
        // può iniettare un prev con sha256 arbitrario.
        val bad = """{"sha256":"$sampleSha","server":"$sampleServer","prev":{"sha256":"xx","server":"$sampleServer"}}"""
        assertNull(parseDrivePointer(bad))
    }

    @Test
    fun `parse ignores extra keys`() {
        // Campi extra non rompono il parse (forward compat con chiavi future).
        val json = """{"sha256":"$sampleSha","server":"$sampleServer","extra":"foo","nested":{"x":1}}"""
        val parsed = parseDrivePointer(json)
        assertNotNull(parsed)
    }
}