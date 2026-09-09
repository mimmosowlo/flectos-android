package com.flectos.domain.crypto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * Vettori UFFICIALI BIP-340 contro [NostrEventVerifier.schnorrVerify].
 *
 * La verifica Schnorr qui e' scritta a mano su BigInteger e BouncyCastle, non
 * presa da una libreria: e' la funzione che decide se un evento arriva davvero
 * da chi dice, e finora nessun vettore la copriva. Un errore in lift_x, nel
 * tagged hash o nel controllo di parita' della y non fa fallire nulla di
 * visibile — accetta firme che dovrebbe rifiutare, e basta.
 *
 * I casi negativi sono la meta' che conta: fra loro ci sono la firma con y
 * dispari, r fuori dal campo, s oltre l'ordine del gruppo e il punto non sulla
 * curva. Ognuno corrisponde a una riga di controllo dell'implementazione.
 *
 * Fonte: bitcoin/bips, bip-0340/test-vectors.csv. Filtrati ai messaggi da 32
 * byte, che e' l'unico caso che schnorrVerify accetta (in Nostr il messaggio
 * firmato e' sempre un event id); i quattro vettori a lunghezza variabile sono
 * fuori dominio per costruzione, e il test lo verifica esplicitamente sotto.
 */
class Bip340VectorsTest {

    private data class Vettore(
        val indice: String,
        val pubkey: String,
        val messaggio: String,
        val firma: String,
        val attesa: Boolean,
        val nota: String,
    )

    private fun vettori(): List<Vettore> =
        javaClass.getResourceAsStream("/bip340-vectors.txt")!!
            .bufferedReader()
            .readLines()
            .filter { it.isNotBlank() && !it.startsWith("#") }
            .map { riga ->
                val c = riga.split("|")
                Vettore(c[0], c[1], c[2], c[3], c[4] == "TRUE", c.getOrElse(5) { "" })
            }

    @Test
    fun vettoriUfficiali() {
        val v = vettori()
        // Se il file sparisce o si svuota, un test che itera su zero righe
        // passerebbe senza verificare niente.
        assertEquals("vettori caricati", 15, v.size)

        for (x in v) {
            val esito = NostrEventVerifier.schnorrVerify(x.pubkey, x.messaggio, x.firma)
            val descrizione = "vettore ${x.indice}${if (x.nota.isEmpty()) "" else " (${x.nota})"}"
            assertEquals(descrizione, x.attesa, esito)
        }
    }

    @Test
    fun messaggioDiLunghezzaDiversaDa32ByteRifiutato() {
        // Non e' una limitazione da aggirare: accettare messaggi di lunghezza
        // arbitraria qui vorrebbe dire verificare firme su qualcosa che non e'
        // un event id, e l'id e' l'unico legame fra la firma e il contenuto.
        val v = vettori().first { it.attesa }
        assertFalse(NostrEventVerifier.schnorrVerify(v.pubkey, "", v.firma))
        assertFalse(NostrEventVerifier.schnorrVerify(v.pubkey, "ab", v.firma))
        assertFalse(NostrEventVerifier.schnorrVerify(v.pubkey, v.messaggio + "ab", v.firma))
    }

    @Test
    fun campiMalformatiRifiutatiSenzaEccezioni() {
        val v = vettori().first { it.attesa }
        assertFalse(NostrEventVerifier.schnorrVerify("", v.messaggio, v.firma))
        assertFalse(NostrEventVerifier.schnorrVerify(v.pubkey, v.messaggio, ""))
        assertFalse(NostrEventVerifier.schnorrVerify("zz".repeat(32), v.messaggio, v.firma))
        assertFalse(NostrEventVerifier.schnorrVerify(v.pubkey, v.messaggio, "zz".repeat(64)))
    }
}
