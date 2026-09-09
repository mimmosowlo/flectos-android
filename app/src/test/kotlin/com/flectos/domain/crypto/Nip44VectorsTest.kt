package com.flectos.domain.crypto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Vettori UFFICIALI NIP-44 v2 per cifratura e decifratura.
 *
 * Gira sotto Robolectric per una ragione sola: [Nip44] usa `android.util.Base64`,
 * che in JVM puro e' uno stub che lancia. Robolectric esegue l'implementazione
 * AOSP vera, quindi qui si sta testando esattamente il codice che gira sul
 * telefono — nessun sostituto, nessuna approssimazione.
 *
 * Si verifica la DECIFRATURA dei payload del vettore, non la cifratura:
 * [Nip44.encrypt] genera il nonce da se' e il payload non e' riproducibile byte
 * per byte. La direzione testata e' comunque quella che conta — aprire cio' che
 * un altro client ha prodotto — ed e' letteralmente il caso web -> Android.
 *
 * I 12 casi negativi valgono quanto i 10 positivi: sono payload manomessi (MAC
 * alterato, versione ignota, nonce corto, padding non valido) che DEVONO essere
 * respinti. Una decifratura che li accetta e' peggio di una che non decifra.
 *
 * Fonte: paulmillr/nip44 — lo STESSO file di vettori usato dal client web.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class Nip44VectorsTest {
    private val nip44 = Nip44()

    private fun righe(risorsa: String): List<List<String>> =
        javaClass.getResourceAsStream(risorsa)!!
            .bufferedReader()
            .readLines()
            .filter { it.isNotBlank() && !it.startsWith("#") }
            .map { it.split("|") }

    private fun hexToBytes(hex: String) =
        ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    @Test
    fun decifraIVettoriValidi() {
        val v = righe("/nip44-decrypt.txt")
        assertEquals("vettori caricati", 10, v.size)
        for ((i, r) in v.withIndex()) {
            val atteso = String(hexToBytes(r[2]), Charsets.UTF_8)
            assertEquals("vettore $i", atteso, nip44.decryptWithConvKey(r[1], hexToBytes(r[0])))
        }
    }

    @Test
    fun respingeIPayloadManomessi() {
        val v = righe("/nip44-decrypt-invalid.txt")
        assertEquals("vettori caricati", 12, v.size)
        for (r in v) {
            val nota = r.getOrElse(2) { "" }
            var accettato = false
            try {
                nip44.decryptWithConvKey(r[1], hexToBytes(r[0]))
                accettato = true
            } catch (_: Exception) {
                // Atteso.
            }
            assertFalse("doveva essere respinto: $nota", accettato)
        }
    }

    @Test
    fun unBitAlteratoVieneRespinto() {
        // I vettori negativi sono payload gia' pronti; qui il payload e' VALIDO e
        // viene guastato di un bit in ciascuno dei punti che contano. E' la forma
        // reale dell'attacco: un relay che ritocca cio' che inoltra.
        val r = righe("/nip44-decrypt.txt")[2]
        val convKey = hexToBytes(r[0])
        val atteso = String(hexToBytes(r[2]), Charsets.UTF_8)
        assertEquals("il payload integro si decifra", atteso, nip44.decryptWithConvKey(r[1], convKey))

        val raw = android.util.Base64.decode(r[1], android.util.Base64.NO_WRAP)
        for ((dove, indice) in listOf(
            "versione" to 0,
            "nonce" to 5,
            "ciphertext" to 40,
            "MAC (in coda)" to raw.size - 3,
        )) {
            val guasto = raw.copyOf()
            guasto[indice] = (guasto[indice].toInt() xor 0x01).toByte()
            var accettato = false
            try {
                nip44.decryptWithConvKey(
                    android.util.Base64.encodeToString(guasto, android.util.Base64.NO_WRAP),
                    convKey,
                )
                accettato = true
            } catch (_: Exception) {
                // Atteso.
            }
            assertFalse("$dove alterato doveva essere respinto", accettato)
        }
    }

    @Test
    fun oltreI64KiBUsaIlPrefissoEsteso() {
        // Il confine dove Android leggeva solo il prefisso u16 e scartava i
        // messaggi lunghi del web (vedi Nip44PaddingTest). Qui il giro e'
        // completo, cifratura inclusa, non solo il padding.
        val convKey = hexToBytes(righe("/nip44-decrypt.txt")[0][0])
        for (n in listOf(65535, 65536, 70000)) {
            val testo = "a".repeat(n)
            assertEquals(
                "lunghezza $n",
                testo,
                nip44.decryptWithConvKey(nip44.encryptWithConvKey(testo, convKey), convKey),
            )
        }
    }
}
