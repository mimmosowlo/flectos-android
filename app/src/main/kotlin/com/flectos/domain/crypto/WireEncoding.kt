package com.flectos.domain.crypto

import java.math.BigInteger

// Existing wire conversions shared by signing and verification.
internal fun hexToBytes(hex: String): ByteArray =
    ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

internal fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }

internal fun BigInteger.toByteArray32(): ByteArray {
    val raw = toByteArray()
    return when {
        raw.size == 33 && raw[0] == 0.toByte() -> raw.copyOfRange(1, 33)
        raw.size < 32 -> ByteArray(32 - raw.size) + raw
        else -> raw.copyOf(32)
    }
}
