package com.flectos.domain.crypto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * Vettori UFFICIALI NIP-44 v2 per la conversation key.
 *
 * La conversation key e' la radice di tutto: da lei discendono chiave ChaCha,
 * nonce e chiave HMAC di ogni messaggio. Se Android la derivasse anche solo di
 * un byte diverso dal web, le due piattaforme non si leggerebbero — e il
 * sintomo sarebbe "il messaggio non arriva", non "la crittografia e' rotta".
 *
 * E' la parte di NIP-44 verificabile in JVM puro: ECDH BouncyCastle piu'
 * HKDF-extract, nessuna dipendenza da Android. Cifratura e decifratura passano
 * invece per android.util.Base64 e servirebbe Robolectric (vedi
 * [Nip44PaddingTest], che isola il padding per lo stesso motivo).
 *
 * Fonte: paulmillr/nip44, nip44.vectors.json — lo STESSO file usato dal client
 * web in src/lib/nostr/__tests__/fixtures/.
 */
class Nip44ConversationKeyTest {
    private val nip44 = Nip44()

    private fun righe(risorsa: String): List<List<String>> =
        javaClass.getResourceAsStream(risorsa)!!
            .bufferedReader()
            .readLines()
            .filter { it.isNotBlank() && !it.startsWith("#") }
            .map { it.split("|") }

    private fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }

    @Test
    fun vettoriValidi() {
        val v = righe("/nip44-conversation-keys.txt")
        assertEquals("vettori caricati", 35, v.size)
        for ((i, r) in v.withIndex()) {
            val (sec1, pub2, atteso) = Triple(r[0], r[1], r[2])
            assertEquals("vettore $i", atteso, nip44.getConversationKey(sec1, pub2).toHex())
        }
    }

    @Test
    fun chiaviNonValideRifiutate() {
        val v = righe("/nip44-conversation-keys-invalid.txt")
        assertEquals("vettori caricati", 8, v.size)
        for (r in v) {
            val (sec1, pub2, nota) = Triple(r[0], r[1], r.getOrElse(2) { "" })
            // Atteso: chiave fuori dall'ordine del gruppo, punto non sulla curva,
            // lunghezza sbagliata. Cosa venga lanciato non conta; conta che non
            // torni una chiave.
            //
            // Oggi a rifiutarle e' BouncyCastle: ECPrivateKeyParameters valida il
            // range di d, e decodePoint fallisce se x non ha radice sulla curva.
            // Non e' scritto da nessuna parte che continuera' a farlo, e il
            // giorno che smettesse la conversation key uscirebbe diversa da
            // quella del web senza un solo errore. Questo test e' il presidio.
            var accettata = false
            try {
                nip44.getConversationKey(sec1, pub2)
                accettata = true
            } catch (_: Exception) {
            }
            assertFalse("doveva essere rifiutata: $nota", accettata)
        }
    }

    @Test
    fun laChiaveEugualeDaiDueLati() {
        // Invariante dell'ECDH, e il motivo per cui una conversazione funziona
        // senza che le due parti si scambino altro che le pubkey. Se valesse solo
        // in una direzione, chi scrive per primo si leggerebbe da solo.
        val v = righe("/nip44-conversation-keys-symmetry.txt")
        assertEquals("vettori caricati", 10, v.size)
        for ((i, r) in v.withIndex()) {
            val (sec1, pub1, sec2) = Triple(r[0], r[1], r[2])
            val pub2 = r[3]
            val atteso = r[4]
            assertEquals("vettore $i, lato 1", atteso, nip44.getConversationKey(sec1, pub2).toHex())
            assertEquals("vettore $i, lato 2", atteso, nip44.getConversationKey(sec2, pub1).toHex())
        }
    }
}
