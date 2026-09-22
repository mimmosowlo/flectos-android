package com.flectos.util

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.BufferedSource
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

/**
 * FL-46 (audit 2026-09-21): il download del backup leggeva `body.bytes()` senza
 * tetto. Il server lo sceglie il puntatore, quindi è un input: uno stream infinito
 * finiva tutto in memoria. Qui si verifica il tetto in due forme — quella
 * dichiarata dal server (che può mancare o mentire) e quella reale, durante la
 * lettura — perché è la seconda a contare.
 */
class CorpoConTettoTest {

    private val tipo = "application/octet-stream".toMediaType()

    /** Corpo con lunghezza DICHIARATA dal server (il caso facile). */
    private fun corpoDichiarato(bytes: ByteArray): ResponseBody = bytes.toResponseBody(tipo)

    /** Corpo senza lunghezza dichiarata (`-1`): lettura a chunk, come una risposta chunked. */
    private fun corpoSenzaLunghezza(bytes: ByteArray): ResponseBody = object : ResponseBody() {
        override fun contentType() = tipo
        override fun contentLength(): Long = -1L
        override fun source(): BufferedSource = Buffer().apply { write(bytes) }
    }

    @Test
    fun `sotto il tetto restituisce i byte esatti`() {
        val dati = ByteArray(1024) { (it % 251).toByte() }
        assertArrayEquals(dati, leggiCorpoConTetto(corpoDichiarato(dati), 4096, "Prova"))
    }

    @Test
    fun `esattamente al tetto passa`() {
        val dati = ByteArray(4096) { 7 }
        assertEquals(4096, leggiCorpoConTetto(corpoDichiarato(dati), 4096, "Prova").size)
    }

    @Test
    fun `lunghezza dichiarata oltre il tetto viene rifiutata senza leggere`() {
        val dati = ByteArray(8192)
        val e = assertThrows(IOException::class.java) {
            leggiCorpoConTetto(corpoDichiarato(dati), 4096, "Prova")
        }
        assertEquals(true, e.message?.contains("troppo grande"))
    }

    @Test
    fun `lunghezza NON dichiarata ma stream oltre il tetto viene rifiutata`() {
        // È il caso che conta: il server può omettere la lunghezza (chunked) e
        // mandare comunque un flusso senza fine. Il tetto deve scattare leggendo.
        val dati = ByteArray(64 * 1024) { 3 }
        val e = assertThrows(IOException::class.java) {
            leggiCorpoConTetto(corpoSenzaLunghezza(dati), 4096, "Prova")
        }
        assertEquals(true, e.message?.contains("oltre"))
    }
}
