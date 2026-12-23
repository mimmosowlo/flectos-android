package com.flectos.domain.crypto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Il numero di sicurezza serve solo se i due lati ne calcolano UNO UGUALE senza
 * accordarsi — e "i due lati" qui vuol dire anche piattaforme diverse.
 *
 * I vettori sono gli STESSI fissati in `src/lib/nostr/__tests__/safetyNumber.test.ts`
 * del client web. Se divergessero, un utente Android e uno web che si leggono il
 * numero a voce vedrebbero cose diverse, concluderebbero di essere intercettati
 * e smetterebbero di fidarsi di uno strumento che funziona: il falso allarme
 * qui costa quanto il falso negativo.
 *
 * Test PURO JVM: solo MessageDigest, nessuna API Android.
 */
class SafetyNumberTest {

    private val A = "a".repeat(64)
    private val B = "b".repeat(64)
    private val C = "c".repeat(64)

    // ── Vettori condivisi col client web ─────────────────────────────────────

    @Test
    fun `vettori identici a quelli del web`() {
        val vettori = listOf(
            Triple(A, B, "E2D8 0F78 D790 2755 6D66"),
            Triple(B, A, "E2D8 0F78 D790 2755 6D66"),
            Triple(A, A, "693E 5F0F 347A 5D70 ACBB"),
            Triple("00".repeat(32), "ff".repeat(32), "BBA9 1CA8 5DC9 14B2 EC3E"),
            Triple(
                "f89ecfabfb4f2b2e27eafddb4880d01e387f106614e8516e8774cea56a894016",
                "49c7bbda6f48d91b17576d9cd301ed2dc631035496a119306cdf9e1bb2d516aa",
                "5E79 7105 666C 39C4 459D",
            ),
        )
        for ((a, b, atteso) in vettori) {
            assertEquals("divergenza su ${a.take(8)}+${b.take(8)}", atteso, SafetyNumber.of(a, b))
        }
    }

    // ── Proprietà ────────────────────────────────────────────────────────────

    @Test
    fun `stesso numero comunque siano ordinate le chiavi`() {
        assertEquals(SafetyNumber.of(A, B), SafetyNumber.of(B, A))
    }

    @Test
    fun `cambia se cambia una delle due chiavi`() {
        assertNotEquals(SafetyNumber.of(A, B), SafetyNumber.of(A, C))
        assertNotEquals(SafetyNumber.of(A, C), SafetyNumber.of(B, C))
    }

    @Test
    fun `leggibile a voce, 5 gruppi da 4 cifre`() {
        val n = SafetyNumber.of(A, B)!!
        assertTrue("formato inatteso: $n", Regex("^[0-9A-F]{4}( [0-9A-F]{4}){4}$").matches(n))
    }

    @Test
    fun `maiuscole nelle pubkey indifferenti`() {
        assertEquals(SafetyNumber.of(A, B), SafetyNumber.of(A.uppercase(), B))
    }

    @Test
    fun `chiavi non valide danno null, non un numero inventato`() {
        // Mostrare un'impronta calcolata su spazzatura e' peggio che non
        // mostrarne nessuna: l'utente la confronterebbe in buona fede.
        assertNull(SafetyNumber.of("", B))
        assertNull(SafetyNumber.of("troppo-corta", B))
        assertNull(SafetyNumber.of(A, "z".repeat(64)))
        assertNull(SafetyNumber.of(A, A + "a"))
        assertNull(SafetyNumber.of(null, B))
        assertNull(SafetyNumber.of(A, null))
    }

    @Test
    fun `un solo bit di differenza da un numero scorrelato`() {
        assertNotEquals(SafetyNumber.of("a".repeat(63) + "b", B), SafetyNumber.of(A, B))
    }

    @Test
    fun `emoji di sicurezza identiche al client web`() {
        assertEquals(64, SafetyNumber.EMOJI_TABLE.size)
        assertEquals(64, SafetyNumber.EMOJI_TABLE.toSet().size)
        assertEquals(listOf("🔥", "🍋", "🦄", "🎺", "🍎", "🌸"), SafetyNumber.emojisOf(A, B))
        assertEquals(listOf("🔥", "🍋", "🦄", "🎺", "🍎", "🌸"), SafetyNumber.emojisOf(B, A))
        assertNull(SafetyNumber.emojisOf("", B))
    }

    @Test
    fun `payload e verifica QR identici al client web`() {
        val qrAB = SafetyNumber.qrPayload(A, B)
        val qrAC = SafetyNumber.qrPayload(A, C)
        assertEquals("flectos:safety:E2D80F78D79027556D66", qrAB)
        assertEquals(qrAB, SafetyNumber.qrPayload(B, A))
        assertNull(SafetyNumber.qrPayload("", B))

        assertEquals(SafetyNumber.QrVerdict.MATCH, SafetyNumber.verifyScanned(qrAB, A, B))
        assertEquals(SafetyNumber.QrVerdict.MATCH, SafetyNumber.verifyScanned(qrAB!!.uppercase(), B, A))
        assertEquals(SafetyNumber.QrVerdict.MISMATCH, SafetyNumber.verifyScanned(qrAC, A, B))

        assertEquals(SafetyNumber.QrVerdict.MATCH, SafetyNumber.verifyScanned("E2D8 0F78 D790 2755 6D66", A, B))
        assertEquals(SafetyNumber.QrVerdict.MISMATCH, SafetyNumber.verifyScanned("e2d8 0f78 d790 2755 6d67", A, B))

        val npubB = Bech32.encode("npub", B)
        val npubC = Bech32.encode("npub", C)
        assertEquals(SafetyNumber.QrVerdict.MATCH, SafetyNumber.verifyScanned(npubB, A, B))
        assertEquals(SafetyNumber.QrVerdict.MATCH, SafetyNumber.verifyScanned("nostr:$npubB", A, B))
        assertEquals(SafetyNumber.QrVerdict.MATCH, SafetyNumber.verifyScanned("https://flectos.com/c/$npubB", A, B))
        assertEquals(SafetyNumber.QrVerdict.MISMATCH, SafetyNumber.verifyScanned(npubC, A, B))

        assertEquals(SafetyNumber.QrVerdict.INVALID, SafetyNumber.verifyScanned("flectos:safety:INVALID", A, B))
        assertEquals(SafetyNumber.QrVerdict.INVALID, SafetyNumber.verifyScanned("alice@flectos.com", A, B))
        assertEquals(SafetyNumber.QrVerdict.INVALID, SafetyNumber.verifyScanned("https://flectos.com/#/group/join?id=12345678-1234-1234-1234-1234567890ab", A, B))
        assertEquals(SafetyNumber.QrVerdict.INVALID, SafetyNumber.verifyScanned("", A, B))
    }
}
