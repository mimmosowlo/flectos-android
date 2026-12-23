package com.flectos.domain.crypto

/**
 * Decodifica nsec1... / npub1... → bytes hex.
 * Implementazione minimale Bech32 conforme a NIP-19.
 */
object Bech32 {
    private const val CHARSET = "qpzry9x8gf2tvdw0s3jn54khce6mua7l"
    private val GEN = intArrayOf(0x3b6a57b2, 0x26508e6d, 0x1ea119fa, 0x3d4233dd, 0x2a1462b3)

    fun decode(bech32: String): String {
        // Maiuscole e minuscole non si possono MESCOLARE (BIP-173). Tutto
        // maiuscolo e' lecito — i QR lo usano perche' costa meno moduli — ma
        // abbassare in silenzio una stringa mista faceva sì che "nsec1x…",
        // "NSEC1X…" e "NsEc1X…" fossero tre stringhe diverse che portano alla
        // STESSA chiave. Oggi non e' sfruttabile, perche' chi decodifica
        // ricontrolla l'esadecimale e il range della curva; lo diventerebbe nel
        // momento in cui la forma bech32 fosse essa stessa l'identificatore da
        // confrontare, elencare o firmare.
        require(!(bech32.any { it in 'a'..'z' } && bech32.any { it in 'A'..'Z' })) {
            "Maiuscole e minuscole mescolate"
        }
        val lower = bech32.lowercase()
        val pos = lower.lastIndexOf('1')
        require(pos >= 1) { "Separatore '1' mancante" }
        val hrp = lower.substring(0, pos)
        // L'HRP deve essere ASCII stampabile: fuori da quel range hrpExpand
        // produrrebbe valori che non corrispondono a nessun encoder reale.
        require(hrp.all { it.code in 33..126 }) { "HRP non valido" }
        val data = lower.substring(pos + 1).map { c ->
            CHARSET.indexOf(c).also { require(it >= 0) { "Char '$c' non valido" } }
        }.toIntArray()
        // Sotto i 6 simboli non c'e' nemmeno il checksum da verificare.
        require(data.size >= 6) { "Dati troppo corti" }
        require(verifyChecksum(hrp, data)) { "Checksum non valido" }
        return convertBits5to8(data.dropLast(6).toIntArray())
            .map { it.toByte() }.toByteArray().toHexString()
    }

    /**
     * Conversione 5→8 bit con i controlli che BIP-173 impone in decodifica.
     *
     * `convertBits(..., pad = false)` scartava in silenzio i bit che avanzano.
     * Significa che due stringhe bech32 diverse — checksum valido in entrambe —
     * potevano produrre gli stessi byte: la coda ignorata era libera. Qui i bit
     * che avanzano devono essere meno di 5 e tutti a zero, che e' esattamente la
     * regola della spec.
     *
     * NOTA sul limite dei 90 caratteri: non c'e', ed e' voluto. BIP-173 lo
     * impone, ma NIP-19 lo esclude ESPLICITAMENTE per le forme lunghe
     * (nprofile/nevent con TLV). Aggiungerlo qui non romperebbe niente oggi —
     * tutti i chiamanti passano npub/nsec — ma murerebbe fuori il primo che
     * decodificasse un nprofile, e sarebbe un difetto scritto apposta.
     */
    private fun convertBits5to8(data: IntArray): List<Int> {
        var acc = 0
        var bits = 0
        val out = mutableListOf<Int>()
        for (v in data) {
            acc = (acc shl 5) or v
            bits += 5
            while (bits >= 8) {
                bits -= 8
                out.add((acc ushr bits) and 0xff)
            }
        }
        require(bits < 5) { "Padding eccessivo" }
        require(acc and ((1 shl bits) - 1) == 0) { "Bit di padding non nulli" }
        return out
    }

    fun encode(hrp: String, hexData: String): String {
        val bytes = hexData.chunked(2).map { it.toInt(16) }.toIntArray()
        val data = convertBits(bytes, 8, 5, true).toIntArray()
        val checksum = createChecksum(hrp, data)
        return hrp + "1" + (data + checksum).map { CHARSET[it] }.joinToString("")
    }

    /**
     * Costruisce una stringa bech32 da simboli da 5 bit GREZZI, con checksum
     * valido. Esiste per i test: e' l'unico modo di fabbricare un caso in cui il
     * checksum torna ma i bit di padding non sono a zero, cioe' la malleabilita'
     * che [convertBits5to8] chiude. `encode` non ci arriva, perche' parte da
     * byte e il padding lo mette lui.
     */
    internal fun encodeSymbols(hrp: String, data: List<Int>): String {
        val d = data.toIntArray()
        val checksum = createChecksum(hrp, d)
        return hrp + "1" + (d + checksum).map { CHARSET[it] }.joinToString("")
    }

    private fun polymod(values: IntArray): Int {
        var chk = 1
        for (p in values) {
            val top = chk ushr 25
            chk = (chk and 0x1ffffff) shl 5 xor p
            for (i in 0..4) if ((top ushr i) and 1 != 0) chk = chk xor GEN[i]
        }
        return chk
    }

    private fun hrpExpand(hrp: String): IntArray {
        val ret = IntArray(hrp.length * 2 + 1)
        for (i in hrp.indices) {
            ret[i] = hrp[i].code ushr 5
            ret[i + hrp.length + 1] = hrp[i].code and 31
        }
        ret[hrp.length] = 0
        return ret
    }

    private fun verifyChecksum(hrp: String, data: IntArray) =
        polymod(hrpExpand(hrp) + data) == 1

    private fun convertBits(data: IntArray, fromBits: Int, toBits: Int, pad: Boolean): List<Int> {
        var acc = 0
        var bits = 0
        val result = mutableListOf<Int>()
        val maxv = (1 shl toBits) - 1
        for (value in data) {
            acc = (acc shl fromBits) or value
            bits += fromBits
            while (bits >= toBits) {
                bits -= toBits
                result.add((acc ushr bits) and maxv)
            }
        }
        if (pad && bits > 0) result.add((acc shl (toBits - bits)) and maxv)
        return result
    }

    private fun createChecksum(hrp: String, data: IntArray): IntArray {
        val values = hrpExpand(hrp) + data + IntArray(6)
        val poly = polymod(values) xor 1
        return IntArray(6) { i -> (poly ushr (5 * (5 - i))) and 31 }
    }

    private fun ByteArray.toHexString() = joinToString("") { "%02x".format(it) }
    private operator fun IntArray.plus(other: IntArray) =
        (this.toList() + other.toList()).toIntArray()
}
