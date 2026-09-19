package com.flectos.domain.drive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Le decisioni della ripresa dell'upload.
 *
 * Il difetto che questi test bloccano è il più caro dei tre possibili: una
 * ripresa che riusa i chunk del file SBAGLIATO produce un file corrotto, e
 * l'utente lo scopre solo al download, quando il caricamento originale non c'è
 * più. Gli altri due (riprendere quando non serve, saltare un byte di troppo)
 * costano tempo o un errore di decifratura.
 */
class DriveUploadResumeTest {

    private val chunk = 4

    @Test
    fun `l'impronta cambia con ognuno dei tre campi`() {
        val base = DriveUploadResume.impronta("film.mkv", 1000, 42)
        assertEquals(base, DriveUploadResume.impronta("film.mkv", 1000, 42))
        assertNotEquals(base, DriveUploadResume.impronta("altro.mkv", 1000, 42))
        assertNotEquals(base, DriveUploadResume.impronta("film.mkv", 1001, 42))
        assertNotEquals(base, DriveUploadResume.impronta("film.mkv", 1000, 43))
    }

    @Test
    fun `il separatore non si puo' imitare con i nomi`() {
        // Senza separatore, "a" + 11 e "a1" + 1 darebbero la stessa impronta.
        assertNotEquals(
            DriveUploadResume.impronta("a", 11, 1),
            DriveUploadResume.impronta("a1", 1, 1),
        )
    }

    @Test
    fun `la dimensione dell'ultimo chunk e' quella che avanza`() {
        // 10 byte in chunk da 4: 4 + 4 + 2. L'ultimo e' piu' corto, ed e'
        // l'unico caso in cui un ciclo scritto male produce un file che non si
        // decifra.
        assertEquals(4, DriveUploadResume.dimensioneChunk(0, 10, chunk))
        assertEquals(4, DriveUploadResume.dimensioneChunk(1, 10, chunk))
        assertEquals(2, DriveUploadResume.dimensioneChunk(2, 10, chunk))
    }

    @Test
    fun `un file multiplo esatto non produce un chunk vuoto`() {
        // 8 byte in chunk da 4: due chunk pieni, nessun terzo vuoto.
        assertEquals(4, DriveUploadResume.dimensioneChunk(0, 8, chunk))
        assertEquals(4, DriveUploadResume.dimensioneChunk(1, 8, chunk))
        assertEquals(0, DriveUploadResume.dimensioneChunk(2, 8, chunk))
    }

    @Test
    fun `un file piu' corto di un chunk`() {
        assertEquals(3, DriveUploadResume.dimensioneChunk(0, 3, chunk))
        assertEquals(0, DriveUploadResume.dimensioneChunk(1, 3, chunk))
    }

    @Test
    fun `si riprende solo con la geometria giusta e i primi byte giusti`() {
        // File da 3 chunk, interrotto dopo 2: lo stato salvato ha DUE chunk, e
        // questo è il caso normale — non un file da due chunk.
        val stato = UploadResume(ByteArray(32), total = 3, chunks = listOf(chunkDi(1), chunkDi(2)), testaSha = "testa")
        assertTrue(DriveUploadResume.riprendibile(stato, total = 3, testaSha = "testa"))
        // Geometria diversa: il file non è quello di prima.
        assertFalse(DriveUploadResume.riprendibile(stato, total = 4, testaSha = "testa"))
        // Contenuto diverso: l'impronta combaciava, il file no.
        assertFalse(DriveUploadResume.riprendibile(stato, total = 3, testaSha = "altra"))
        // Nessuno stato salvato.
        assertFalse(DriveUploadResume.riprendibile(null, total = 3, testaSha = "testa"))
    }

    @Test
    fun `un upload gia' completo non e' una ripresa`() {
        // Se tutti i chunk sono su Blossom non c'è niente da riprendere: quello
        // stato è un residuo (il manifest non è stato salvato), e riusarlo
        // scriverebbe una entry senza ricaricare nulla.
        val completo = UploadResume(ByteArray(32), total = 2, chunks = listOf(chunkDi(1), chunkDi(2)), testaSha = "testa")
        assertFalse(DriveUploadResume.riprendibile(completo, total = 2, testaSha = "testa"))
    }

    @Test
    fun `con zero chunk caricati non si riprende`() {
        // Non c'e' niente da riusare: riusare la chiave vecchia servirebbe solo a
        // confondere chi legge lo stato.
        val vuoto = UploadResume(ByteArray(32), total = 1, chunks = emptyList(), testaSha = "testa")
        assertFalse(DriveUploadResume.riprendibile(vuoto, total = 1, testaSha = "testa"))
    }

    @Test
    fun `i byte da saltare sono quelli dei chunk gia' caricati`() {
        assertEquals(0L, DriveUploadResume.byteDaSaltare(chunk, 0))
        assertEquals(8L, DriveUploadResume.byteDaSaltare(chunk, 2))
        // Chunk da 32 MiB: il conto deve restare in Long, non in Int.
        assertEquals(32L * 1024 * 1024 * 50, DriveUploadResume.byteDaSaltare(32 * 1024 * 1024, 50))
    }

    @Test
    fun `lo stato si confronta per contenuto, non per riferimento`() {
        // `fileKey` e' un ByteArray: senza un equals esplicito due stati identici
        // risulterebbero diversi, e chi li mette in una mappa per valore
        // scriverebbe due volte lo stesso upload.
        val a = UploadResume(byteArrayOf(1, 2, 3), total = 1, chunks = listOf(chunkDi(1)), testaSha = "t")
        val b = UploadResume(byteArrayOf(1, 2, 3), total = 1, chunks = listOf(chunkDi(1)), testaSha = "t")
        assertEquals(a, b)
        assertEquals(a.hashCode(), b.hashCode())
    }

    private fun chunkDi(n: Int) = DriveChunk(sha256 = "a".repeat(64), size = n.toLong())
}
