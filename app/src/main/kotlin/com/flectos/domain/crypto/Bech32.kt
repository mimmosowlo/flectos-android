package com.flectos.domain.crypto

/**
 * Decodifica nsec1... / npub1... → bytes hex.
 * Implementazione minimale Bech32 conforme a NIP-19.
 */
object Bech32 {
    private const val CHARSET = "qpzry9x8gf2tvdw0s3jn54khce6mua7l"
    private val GEN = intArrayOf(0x3b6a57b2, 0x26508e6d, 0x1ea119fa, 0x3d4233dd, 0x2a1462b3)

    fun decode(bech32: String): String {
        val lower = bech32.lowercase()
        val pos = lower.lastIndexOf('1')
        require(pos >= 1) { "Separatore '1' mancante" }
        val hrp = lower.substring(0, pos)
        val data = lower.substring(pos + 1).map { c ->
            CHARSET.indexOf(c).also { require(it >= 0) { "Char '$c' non valido" } }
        }.toIntArray()
        require(verifyChecksum(hrp, data)) { "Checksum non valido" }
        return convertBits(data.dropLast(6).toIntArray(), 5, 8, false)
            .map { it.toByte() }.toByteArray().toHexString()
    }

    fun encode(hrp: String, hexData: String): String {
        val bytes = hexData.chunked(2).map { it.toInt(16) }.toIntArray()
        val data = convertBits(bytes, 8, 5, true).toIntArray()
        val checksum = createChecksum(hrp, data)
        return hrp + "1" + (data + checksum).map { CHARSET[it] }.joinToString("")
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
