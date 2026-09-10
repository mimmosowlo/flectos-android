package com.flectos.domain.crypto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * F-66 — il decoder bech32 accettava piu' stringhe per la stessa chiave.
 *
 * Due malleabilita': maiuscole e minuscole mescolate venivano abbassate in
 * silenzio, e i bit che avanzano nella conversione 5→8 venivano scartati senza
 * pretendere che fossero a zero. In entrambi i casi due stringhe DIVERSE, con
 * checksum valido, portavano alla stessa chiave.
 *
 * Non era sfruttabile: chi decodifica ricontrolla l'esadecimale e il range della
 * curva. Lo diventerebbe nel momento in cui la forma bech32 fosse essa stessa
 * l'identificatore da confrontare, elencare o firmare — ed e' un uso normale
 * (un npub in una allowlist, per dirne una).
 */
class Bech32Test {
    private val PUB = "3bf0c63fcb93463407af97a5e5ee64fa883d107ef9e558472c4eb9aaaefa459d"
    private val npub = Bech32.encode("npub", PUB)

    @Test
    fun giroCompleto() {
        assertTrue("forma attesa", npub.startsWith("npub1"))
        assertEquals(PUB, Bech32.decode(npub))
    }

    @Test
    fun tuttoMaiuscoloEuLecito() {
        // BIP-173 lo permette, e i QR lo usano perche' costa meno moduli.
        assertEquals(PUB, Bech32.decode(npub.uppercase()))
    }

    @Test
    fun maiuscoleEminuscoleMescolateRifiutate() {
        // "npub1ABC…": checksum valido, stessa chiave, stringa diversa.
        val misto = npub.substring(0, 6) + npub.substring(6).uppercase()
        assertNotEquals("il caso di prova deve essere davvero misto", npub, misto)
        rifiutata(misto)
    }

    @Test
    fun bitDiPaddingNonNulliRifiutati() {
        // Si altera l'ULTIMO simbolo di dati (prima dei 6 di checksum) e si
        // ricalcola il checksum: la stringa e' valida per il decoder vecchio e
        // produce gli stessi byte, perche' i bit in eccesso venivano buttati.
        val sep = npub.lastIndexOf('1')
        val hrp = npub.substring(0, sep)
        val simboli = npub.substring(sep + 1).dropLast(6).toMutableList()
        val charset = "qpzry9x8gf2tvdw0s3jn54khce6mua7l"
        val ultimo = charset.indexOf(simboli.last())
        // 32 byte = 256 bit = 51 simboli da 5 bit + 1 bit di resto: il bit basso
        // dell'ultimo simbolo e' padding e DEVE essere zero.
        simboli[simboli.size - 1] = charset[ultimo or 1]
        val guasto = Bech32.encodeSymbols(hrp, simboli.map { charset.indexOf(it) })
        rifiutata(guasto)
    }

    @Test
    fun stringheMalformateRifiutate() {
        for (s in listOf("", "1", "npub", "npub1", "npubqqqq", "npub1!!!!")) rifiutata(s)
    }

    @Test
    fun checksumSbagliatoRifiutato() {
        rifiutata(npub.dropLast(1) + if (npub.last() == 'q') 'p' else 'q')
    }

    private fun rifiutata(s: String) {
        var accettata = false
        try {
            Bech32.decode(s)
            accettata = true
        } catch (_: Exception) {
        }
        assertTrue("doveva essere rifiutata: $s", !accettata)
    }
}
