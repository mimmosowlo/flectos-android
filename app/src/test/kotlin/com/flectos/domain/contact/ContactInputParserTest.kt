package com.flectos.domain.contact

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Stessi casi del web (`src/lib/nostr/__tests__/contactInput.test.ts`). I
 * vettori bech32 sono generati da nostr-tools, la libreria del web: se il
 * parser Android li legge, le due app si capiscono.
 */
class ContactInputParserTest {

    private val hex = "a".repeat(63) + "b"
    private val npub = "npub1424242424242424242424242424242424242424242424242424sg6tqgp"
    // nostr-tools mette i relay (TLV tipo 1) PRIMA della pubkey (tipo 0):
    // il parser deve scorrere i TLV, non leggere i primi 32 byte.
    private val nprofile = "nprofile1qyxhwumn8ghj7mn0wvhxcmmvqyt8wumn8ghj7un9d3shjtnswf5k6ctv9ehx2aqqyz42424242424242424242424242424242424242424242424242kzjyc2k"
    private val note = "note1424242424242424242424242424242424242424242424242424sesga3f"
    private val nsec = "nsec1qyqszqgpqyqszqgpqyqszqgpqyqszqgpqyqszqgpqyqszqgpqyqstywftw"
    private val uuid = "123e4567-e89b-42d3-a456-426614174000"

    private fun parse(s: String) = ContactInputParser.parse(s)

    @Test fun `npub con o senza nostr - il QR del pannello identita' lo ha`() {
        assertEquals(ContactInput.Pubkey(hex), parse(npub))
        assertEquals(ContactInput.Pubkey(hex), parse("nostr:$npub"))
        assertEquals(ContactInput.Pubkey(hex), parse("  NOSTR:${npub.uppercase()}  "))
    }

    @Test fun `nprofile - prende la pubkey e ignora i relay`() {
        assertEquals(ContactInput.Pubkey(hex), parse(nprofile))
        assertEquals(ContactInput.Pubkey(hex), parse("nostr:$nprofile"))
    }

    @Test fun `hex a 64 caratteri in minuscolo`() {
        assertEquals(ContactInput.Pubkey(hex), parse(hex.uppercase()))
    }

    @Test fun `NIP-05 in minuscolo`() {
        assertEquals(ContactInput.Nip05("mario@flectos.com"), parse("Mario@Flectos.com"))
        assertEquals(ContactInput.Nip05("_@flectos.com"), parse("_@flectos.com"))
    }

    @Test fun `invito flectos_com ricostruito dai soli parametri noti`() {
        val r = parse("https://flectos.com/#/group/join?id=$uuid&name=Amici%20miei&admin=${hex.uppercase()}&evil=1")
        assertEquals(
            ContactInput.GroupInvite("https://flectos.com/#/group/join?id=$uuid&name=Amici+miei&admin=$hex"),
            r,
        )
    }

    @Test fun `invito vecchio con key - la conserva per il messaggio formato vecchio`() {
        val r = parse("https://flectos.com/#/group/join?id=$uuid&key=$hex")
        assertEquals(ContactInput.GroupInvite("https://flectos.com/#/group/join?id=$uuid&key=$hex"), r)
    }

    @Test fun `rifiuta bech32 corrotti e altri tipi`() {
        val corrotto = npub.dropLast(1) + if (npub.endsWith('q')) "p" else "q"
        assertNull(parse(corrotto))
        assertNull(parse(note))
        assertNull(parse("nostr:$nsec"))
        assertNull(parse(nsec))
    }

    @Test fun `casi ostili`() {
        listOf(
            "https://evil.example/#/group/join?id=$uuid",
            "https://flectos.com.evil.example/#/group/join?id=$uuid",
            "https://evil.example/flectos.com/#/group/join?id=$uuid",
            "http://flectos.com/#/group/join?id=$uuid",
            "https://flectos.com:8443/#/group/join?id=$uuid",
            "https://user@flectos.com/#/group/join?id=$uuid",
            "https://flectos.com/#/drive",
            "https://flectos.com/#/group/join?id=../../x",
            "https://flectos.com/#/group/join",
            "javascript:alert(1)",
            "data:text/html,<script>alert(1)</script>",
            "nostr:mario@flectos.com",
            "mario@localhost",
            "ciao",
            "",
            "   ",
            npub + "x".repeat(3000),
        ).forEach { assertNull(it.take(60), parse(it)) }
    }

    @Test fun `sintassi NIP-05 condivisa`() {
        assertEquals(Nip05Address("a.b-c_d", "sub.example.org"), parseNip05Address(" A.B-C_D@Sub.Example.ORG "))
        assertNull(parseNip05Address("@flectos.com"))
        assertNull(parseNip05Address("mario@"))
        assertNull(parseNip05Address("mario@https://x.com"))
        assertNull(parseNip05Address("ma rio@flectos.com"))
    }

    @Test fun `trova il contatto dentro un testo condiviso`() {
        assertEquals(ContactInput.Pubkey(hex), ContactInputParser.findIn("Ecco il mio npub: nostr:$npub."))
        assertEquals(
            ContactInput.GroupInvite("https://flectos.com/#/group/join?id=$uuid"),
            ContactInputParser.findIn("Entra nel gruppo (https://flectos.com/#/group/join?id=$uuid)!"),
        )
        assertNull(ContactInputParser.findIn("niente di utile qui, solo https://evil.example"))
    }

    @Test fun `forma mostrata nel campo`() {
        assertEquals(npub, ContactInputParser.displayForm(ContactInput.Pubkey(hex)))
        assertEquals("mario@flectos.com", ContactInputParser.displayForm(ContactInput.Nip05("mario@flectos.com")))
    }
}
