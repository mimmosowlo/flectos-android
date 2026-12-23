package com.flectos.domain.crypto

import org.junit.Assert.*
import org.junit.Test
import java.math.BigInteger

class WireEncodingTest {
    @Test fun hexPreservesAllByteValuesAndLeadingZeroes() {
        val bytes = ByteArray(256) { it.toByte() }
        val hex = bytes.toHex()
        assertEquals(512, hex.length)
        assertTrue(hex.startsWith("000102"))
        assertArrayEquals(bytes, hexToBytes(hex))
        assertArrayEquals(byteArrayOf(0, -1), hexToBytes("00FF"))
    }

    @Test fun unsigned32ByteEncodingPadsAndRemovesOnlyTheSignByte() {
        assertArrayEquals(ByteArray(32), BigInteger.ZERO.toByteArray32())
        assertEquals(1.toByte(), BigInteger.ONE.toByteArray32().last())
        val highBit = BigInteger.ONE.shiftLeft(255)
        assertArrayEquals(byteArrayOf(0x80.toByte()) + ByteArray(31), highBit.toByteArray32())
        assertArrayEquals(ByteArray(32) { 0xff.toByte() }, highBit.shiftLeft(1).subtract(BigInteger.ONE).toByteArray32())
    }
}
