package com.flectos.domain.crypto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * I tag del token di autorizzazione Blossom, e in particolare il binding al
 * server (BUD-11).
 *
 * Il difetto che questi test chiudono non si vede leggendo il codice del client:
 * il token era valido, firmato bene, con verbo e hash giusti — mancava solo il
 * tag che dice PER QUALE server era stato emesso. BUD-11: "a token that does not
 * include a `server` tag is valid on any Blossom server that accepts it", e per
 * un `delete` significa che, intercettato, cancella lo stesso blob anche da un
 * altro server.
 *
 * Il formato del valore deve combaciare con quello che il server confronta
 * (`new URL(request.url).host` in `functions/lib/blossom/auth.ts`): dominio nudo
 * in minuscolo, porta inclusa quando c'è. Il gemello web è `hostDelServer` in
 * `src/lib/nostr/blossom.ts`; i tre devono restare d'accordo, perché il server
 * rifiuta un token il cui `server` non combacia.
 */
class BlossomAuthTagsTest {

    private val xHash = "a".repeat(64)

    private fun tag(tags: List<List<String>>, nome: String): String? =
        tags.firstOrNull { it.firstOrNull() == nome }?.getOrNull(1)

    @Test
    fun `il token di upload dichiara il server di destinazione`() {
        val tags = blossomAuthTags("upload", xHash, "https://flectos.com/blossom", 1_000L)
        assertEquals("flectos.com", tag(tags, "server"))
    }

    @Test
    fun `il token di delete dichiara il server, ed e' il verbo per cui conta di piu'`() {
        val tags = blossomAuthTags("delete", xHash, "https://blossom.example", 1_000L)
        assertEquals("delete", tag(tags, "t"))
        assertEquals("blossom.example", tag(tags, "server"))
    }

    @Test
    fun `list non porta il tag x ma porta il server`() {
        val tags = blossomAuthTags("list", null, "https://blossom.example", 1_000L)
        assertNull(tag(tags, "x"))
        assertEquals("blossom.example", tag(tags, "server"))
    }

    @Test
    fun `la porta esplicita resta nel dominio, come la vede il server`() {
        // In sviluppo il server sta su localhost:8788. Confrontare la sola
        // hostname farebbe valere qui un token emesso per localhost:9999.
        assertEquals("localhost:8788", hostBlossom("http://localhost:8788/blossom"))
    }

    @Test
    fun `il dominio e' normalizzato in minuscolo`() {
        assertEquals("blossom.example", hostBlossom("https://Blossom.Example/Path"))
        val tags = blossomAuthTags("upload", xHash, "https://Blossom.Example", 1_000L)
        assertEquals("blossom.example", tag(tags, "server"))
    }

    @Test
    fun `il percorso non finisce nel tag, BUD-11 vuole il dominio nudo`() {
        val tags = blossomAuthTags("upload", xHash, "https://flectos.com/blossom", 1_000L)
        val server = tags.filter { it.firstOrNull() == "server" }
        assertEquals(listOf(listOf("server", "flectos.com")), server)
    }

    @Test
    fun `URL non interpretabile, nessun tag server, il resto resta valido`() {
        assertNull(hostBlossom("flectos.com/blossom"))
        assertNull(hostBlossom(null))
        assertNull(hostBlossom("   "))
        val tags = blossomAuthTags("upload", xHash, "flectos.com/blossom", 1_000L)
        assertNull(tag(tags, "server"))
        // Il token resta ben formato: è la richiesta a fallire, non la firma.
        assertEquals("upload", tag(tags, "t"))
        assertEquals(xHash, tag(tags, "x"))
    }

    @Test
    fun `la scadenza e' un'ora avanti, come dichiara il contratto col server`() {
        val tags = blossomAuthTags("upload", xHash, "https://flectos.com", 1_000L)
        assertEquals("4600", tag(tags, "expiration"))
        assertEquals(3600L, BLOSSOM_AUTH_DURATA_SEC)
    }
}
