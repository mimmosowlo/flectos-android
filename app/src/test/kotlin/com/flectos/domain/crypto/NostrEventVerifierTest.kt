package com.flectos.domain.crypto

import com.flectos.domain.model.NostrEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Vettori d'oro CROSS-IMPLEMENTAZIONE per la verifica degli eventi Nostr.
 *
 * Generati con `nostr-tools@2.23.5` — la stessa libreria che usa il client web —
 * firmando eventi reali e registrandone id e firma. Se questo test passa,
 * l'implementazione Android calcola gli stessi id e accetta le stesse firme di
 * quella di riferimento: è il presupposto senza il quale "ricalcola l'id" non
 * sarebbe una difesa ma un modo per scartare messaggi legittimi.
 *
 * I contenuti sono scelti per colpire i punti in cui una serializzazione
 * approssimativa si rompe: virgolette, backslash, i cinque controlli con
 * abbreviazione, accenti, emoji fuori dal BMP, e soprattutto U+2028/U+2029 —
 * che Gson escapa e NIP-01 vuole verbatim. Su quel caso la vecchia
 * serializzazione via Gson produceva un id DIVERSO, ed è la ragione per cui
 * ricalcolarlo sembrava impraticabile.
 *
 * Test PURO JVM: nessuna API Android, nessun Robolectric.
 */
class NostrEventVerifierTest {

    private val vettori = listOf(
        // vettore 0
        NostrEvent(
            id = "65a5f9f4bc1fad2fe0a60bb741ef17f168617b852a516358f359866704447d98",
            pubkey = "f89ecfabfb4f2b2e27eafddb4880d01e387f106614e8516e8774cea56a894016",
            createdAt = 1700000000L,
            kind = 1,
            tags = emptyList(),
            content = "ciao",
            sig = "0f3e9cbb954e794e2b4eeab991e11ce66c464a54a82b8251c29164e99ec7415910c581516414b69408c37283349d64cfe911b8c47aac1ae8fc6e8879a25b9285",
        ),
        // vettore 1
        NostrEvent(
            id = "590231cb3121d0cdc65a03fbf1f844fb5bc7791bdf205802f0612c2e3e9c743b",
            pubkey = "f89ecfabfb4f2b2e27eafddb4880d01e387f106614e8516e8774cea56a894016",
            createdAt = 1700000001L,
            kind = 1,
            tags = listOf(
                listOf("p", "f89ecfabfb4f2b2e27eafddb4880d01e387f106614e8516e8774cea56a894016"),
                listOf("e", "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", "wss://relay.example/", "reply"),
                listOf("strano", "con \"quote\"", "e\\slash", "nl\nqui"),
            ),
            content = "",
            sig = "3994feb54cfbb5867b6d1dacf0db6039c5f8e5849379f7f8fbd9534e86876c2e203e63004f69612faa250b9a1ca0171af7f5bcb68fbadbeefac9d9e3e70e6596",
        ),
        // vettore 2
        NostrEvent(
            id = "fa317f54834980ef2b78e3056d822e6d7d66ea04d46ea87de31643e59518a88d",
            pubkey = "f89ecfabfb4f2b2e27eafddb4880d01e387f106614e8516e8774cea56a894016",
            createdAt = 1700000002L,
            kind = 1,
            tags = listOf(
                listOf("p", "f89ecfabfb4f2b2e27eafddb4880d01e387f106614e8516e8774cea56a894016"),
                listOf("e", "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", "wss://relay.example/", "reply"),
                listOf("strano", "con \"quote\"", "e\\slash", "nl\nqui"),
            ),
            content = "con \"virgolette\" dentro",
            sig = "de4dccdb876201f61a02fd6787f3704d60722b593aa80856e10d687743dc3998ec7f943b71684c19f6cda6fc1d480b867da17d2cda10f4b547e065f3b0e7531b",
        ),
        // vettore 3
        NostrEvent(
            id = "7d927b846ceb5cbdea328a25a65f2889774831d662906133c6513162e44cef72",
            pubkey = "f89ecfabfb4f2b2e27eafddb4880d01e387f106614e8516e8774cea56a894016",
            createdAt = 1700000003L,
            kind = 1,
            tags = emptyList(),
            content = "back\\slash e \"quote\"",
            sig = "a8f464edb9176069d8d41e68d636f6f6968a0fab945baa45a7d090bd23408e769d8f2cecec3af5049e00d0e06d59741a217d6df5c3862914e836a786db54623f",
        ),
        // vettore 4
        NostrEvent(
            id = "7b4c9d5ffb6b2d4abf5349a768f3be26e5159ee710768db8a7686c3f09184175",
            pubkey = "f89ecfabfb4f2b2e27eafddb4880d01e387f106614e8516e8774cea56a894016",
            createdAt = 1700000004L,
            kind = 1,
            tags = listOf(
                listOf("p", "f89ecfabfb4f2b2e27eafddb4880d01e387f106614e8516e8774cea56a894016"),
                listOf("e", "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", "wss://relay.example/", "reply"),
                listOf("strano", "con \"quote\"", "e\\slash", "nl\nqui"),
            ),
            content = "riga1\nriga2\r\ntab\there",
            sig = "7994d0d5964ef00a36c29b03d90c64623d7c22ac2c0dd41993d98b49f171bf60ea35578c66cfa83d6356cd427fa227aefd3d05487b2e7d583f6ae2d6c663fc7d",
        ),
        // vettore 5
        NostrEvent(
            id = "11e2bf5fa8b28b186d195754a9832b67ffee8a6a35fc6b6097566fdf654cfa8e",
            pubkey = "f89ecfabfb4f2b2e27eafddb4880d01e387f106614e8516e8774cea56a894016",
            createdAt = 1700000005L,
            kind = 1,
            tags = listOf(
                listOf("p", "f89ecfabfb4f2b2e27eafddb4880d01e387f106614e8516e8774cea56a894016"),
                listOf("e", "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", "wss://relay.example/", "reply"),
                listOf("strano", "con \"quote\"", "e\\slash", "nl\nqui"),
            ),
            content = "controllo \u0001 e backspace \b formfeed \u000C",
            sig = "734e0efe220128041f86273d7a502a132e5f6f3b50d823717c6d81970e3b1c1c24f85d7b6b650ebce5652ddac2f0151a38dc69c80138957ad5ced54bb10e7610",
        ),
        // vettore 6
        NostrEvent(
            id = "d47381660f99436a4daadd9d15d8b0e999fc4bdcdb2392b79804f36c0ee7f7c1",
            pubkey = "f89ecfabfb4f2b2e27eafddb4880d01e387f106614e8516e8774cea56a894016",
            createdAt = 1700000006L,
            kind = 1,
            tags = emptyList(),
            content = "accenti àèìòù e emoji 🔐🇮🇹",
            sig = "f6ae1ed9ec0461be8524ac0066c38255fc72efb6f91688ea3a7f5f1da22a0ec128f1931ddeb296528e14f448b02384922de5c0b845d59b2446a38ba2825012e5",
        ),
        // vettore 7
        NostrEvent(
            id = "8f7a08151fc814beb0b0539a674a7c06d92939c936835959dae01f1cdf69bf39",
            pubkey = "f89ecfabfb4f2b2e27eafddb4880d01e387f106614e8516e8774cea56a894016",
            createdAt = 1700000007L,
            kind = 1,
            tags = listOf(
                listOf("p", "f89ecfabfb4f2b2e27eafddb4880d01e387f106614e8516e8774cea56a894016"),
                listOf("e", "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", "wss://relay.example/", "reply"),
                listOf("strano", "con \"quote\"", "e\\slash", "nl\nqui"),
            ),
            content = "separatori \u2028 e \u2029 fine",
            sig = "a0bac2b6611af1f8f583f750f7422ec6edbd9ccb5adb5e6a83ed76b64896671c42ff881dc3b60c98e632aac6c251f8906731c8ccbd6f11a79454b6a41342af8b",
        ),
        // vettore 8
        NostrEvent(
            id = "442639aa363857fd6bbea72bf4f6b10f160457cb9ef89f4ed77ace3d3346c0d2",
            pubkey = "f89ecfabfb4f2b2e27eafddb4880d01e387f106614e8516e8774cea56a894016",
            createdAt = 1700000008L,
            kind = 1,
            tags = listOf(
                listOf("p", "f89ecfabfb4f2b2e27eafddb4880d01e387f106614e8516e8774cea56a894016"),
                listOf("e", "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", "wss://relay.example/", "reply"),
                listOf("strano", "con \"quote\"", "e\\slash", "nl\nqui"),
            ),
            content = "json-ish {\"a\":[1,2],\"b\":null}",
            sig = "71c7f2f63d4567cab433267942f3b93ea2c78ce08a9ee6766af093ca6da264788ead3cf7aff81ab4144471363be1fea258971275ba3adfe32c1d5430afe7f890",
        ),
        // vettore 9
        NostrEvent(
            id = "f22b3014bd4ee8ed2fe74a627dbc9a2cf212e7ff1eff2cbf0f4ee7973b22de24",
            pubkey = "f89ecfabfb4f2b2e27eafddb4880d01e387f106614e8516e8774cea56a894016",
            createdAt = 1700000009L,
            kind = 1,
            tags = emptyList(),
            content = "base64 = padding ==",
            sig = "73b13e901d40f7aea711cd4106c59961f1193c39bd5ca78eabc6a3fe15d7673e08c67523506a3c7fd17ed5999a2c0f607be1867b039a345e007cf6f356bf3e4a",
        ),
        // vettore 10
        NostrEvent(
            id = "aaf030b66e59eaf428c2348221f31c604b7d8804f2732df42e94c4e17b1b8227",
            pubkey = "f89ecfabfb4f2b2e27eafddb4880d01e387f106614e8516e8774cea56a894016",
            createdAt = 1700000010L,
            kind = 1,
            tags = listOf(
                listOf("p", "f89ecfabfb4f2b2e27eafddb4880d01e387f106614e8516e8774cea56a894016"),
                listOf("e", "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", "wss://relay.example/", "reply"),
                listOf("strano", "con \"quote\"", "e\\slash", "nl\nqui"),
            ),
            content = "DEL \u007F e nbsp \u00A0",
            sig = "79cd05cbf4cbcf1e8302601131570707081c40b38196a6dddd9c0863bd4cac4055f4a4c58a2a5634fd20f2e5d92db7d38e3eb19502a980c5fd3a6bcd93f359a1",
        ),
    )

    @Test
    fun `id ricalcolato combacia con nostr-tools su ogni vettore`() {
        for (ev in vettori) {
            assertEquals(
                "id divergente per content=${ev.content.take(30)}",
                ev.id,
                NostrEventVerifier.computeId(ev),
            )
        }
    }

    @Test
    fun `firme reali accettate dalla verifica piena`() {
        for (ev in vettori) {
            assertTrue("firma valida rifiutata: ${ev.id}", NostrEventVerifier.verifyFully(ev))
        }
    }

    /**
     * Il cuore di F-01: un evento con (id, pubkey, sig) autentici ma `content`
     * sostituito. La verifica della sola firma lo accetta — ed è esattamente
     * quello che faceva il percorso di ricezione dai relay.
     */
    @Test
    fun `content sostituito tenendo id e firma viene RIFIUTATO`() {
        for (ev in vettori) {
            val forgiato = ev.copy(content = ev.content + " ...e questo l'ho aggiunto io")
            assertTrue(
                "la sola firma NON deve bastare a smascherarlo (è il senso del fix)",
                NostrEventVerifier.verifySignature(forgiato),
            )
            assertFalse(
                "la verifica piena deve rifiutarlo",
                NostrEventVerifier.verifyFully(forgiato),
            )
        }
    }

    @Test
    fun `kind sostituito tenendo id e firma viene RIFIUTATO`() {
        val ev = vettori.first()
        assertFalse(NostrEventVerifier.verifyFully(ev.copy(kind = 0)))
    }

    @Test
    fun `tag sostituiti tenendo id e firma vengono RIFIUTATI`() {
        val ev = vettori.first()
        val forgiato = ev.copy(tags = ev.tags + listOf(listOf("r", "wss://relay-dell-attaccante.example")))
        assertFalse(NostrEventVerifier.verifyFully(forgiato))
    }

    @Test
    fun `created_at spostato tenendo id e firma viene RIFIUTATO`() {
        val ev = vettori.first()
        assertFalse(NostrEventVerifier.verifyFully(ev.copy(createdAt = ev.createdAt + 86_400L)))
    }

    @Test
    fun `firma manomessa rifiutata`() {
        val ev = vettori.first()
        val sig = ev.sig.toCharArray()
        sig[0] = if (sig[0] == '0') '1' else '0'
        assertFalse(NostrEventVerifier.verifyFully(ev.copy(sig = String(sig))))
    }

    @Test
    fun `campi malformati rifiutati senza eccezioni`() {
        val ev = vettori.first()
        assertFalse(NostrEventVerifier.verifyFully(ev.copy(id = "")))
        assertFalse(NostrEventVerifier.verifyFully(ev.copy(sig = "abc")))
        assertFalse(NostrEventVerifier.verifyFully(ev.copy(pubkey = "z".repeat(64))))
        assertFalse(NostrEventVerifier.verifyFully(ev.copy(id = "z".repeat(64))))
        // pubkey che non è un punto sulla curva: lift_x deve fallire, non lanciare
        assertFalse(NostrEventVerifier.verifyFully(ev.copy(pubkey = "f".repeat(64))))
    }

    @Test
    fun `serializzazione senza spazi e nell ordine NIP-01`() {
        val ev = NostrEvent(
            id = "",
            pubkey = "a".repeat(64),
            createdAt = 1L,
            kind = 1,
            tags = listOf(listOf("p", "b".repeat(64))),
            content = "ciao",
            sig = "",
        )
        assertEquals(
            "[0,\"${"a".repeat(64)}\",1,1,[[\"p\",\"${"b".repeat(64)}\"]],\"ciao\"]",
            NostrEventVerifier.serialize(ev),
        )
    }

    @Test
    fun `gli escape sono solo quelli previsti da NIP-01`() {
        fun serializzaContent(c: String) =
            NostrEventVerifier.serialize(
                NostrEvent("", "a".repeat(64), 1L, 1, emptyList(), c, ""),
            ).removeSuffix("]").substringAfterLast(",")

        assertEquals("\"a\\nb\"", serializzaContent("a\nb"))
        assertEquals("\"a\\\"b\"", serializzaContent("a\"b"))
        assertEquals("\"a\\\\b\"", serializzaContent("a\\b"))
        // U+2028 e U+2029 verbatim: è il punto in cui Gson divergeva.
        assertEquals("\"a\u2028b\"", serializzaContent("a\u2028b"))
        assertEquals("\"a\u2029b\"", serializzaContent("a\u2029b"))
        // Accenti ed emoji verbatim, mai \uXXXX.
        assertEquals("\"àè🔐\"", serializzaContent("àè🔐"))
        // I controlli senza abbreviazione restano \u00XX per restare JSON valido.
        assertEquals("\"\\u0001\"", serializzaContent("\u0001"))
    }
}
