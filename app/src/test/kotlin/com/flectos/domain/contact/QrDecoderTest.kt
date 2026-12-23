package com.flectos.domain.contact

import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QrDecoderTest {

    private val text = "nostr:npub1424242424242424242424242424242424242424242424242424sg6tqgp"

    /** QR generato come fa il pannello identita', su un fondo piu' grande (inquadratura). */
    private fun frame(content: String, inverted: Boolean = false, size: Int = 480, qr: Int = 240): Pair<IntArray, Int> {
        val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, qr, qr)
        val off = (size - qr) / 2
        val dark = if (inverted) 0xFFFFFFFF.toInt() else 0xFF000000.toInt()
        val light = if (inverted) 0xFF111111.toInt() else 0xFFFFFFFF.toInt()
        val px = IntArray(size * size) { light }
        for (y in 0 until qr) for (x in 0 until qr) if (matrix[x, y]) px[(y + off) * size + x + off] = dark
        return px to size
    }

    @Test fun `legge un QR da pixel ARGB`() {
        val (px, s) = frame(text)
        assertEquals(text, QrDecoder.decodeArgb(px, s, s))
    }

    @Test fun `legge un QR chiaro su fondo scuro`() {
        val (px, s) = frame(text, inverted = true)
        assertEquals(text, QrDecoder.decodeArgb(px, s, s))
    }

    @Test fun `legge dal piano Y con row stride piu' largo della riga`() {
        val (px, s) = frame(text)
        val stride = s + 32 // padding a fine riga, come su molti sensori
        val y = ByteArray(stride * s)
        for (r in 0 until s) for (c in 0 until s) y[r * stride + c] = (px[r * s + c] and 0xFF).toByte()
        assertEquals(text, QrDecoder.decodeLuminance(y, stride, s, s))
    }

    @Test fun `nessun QR - null, non eccezione`() {
        assertNull(QrDecoder.decodeArgb(IntArray(100 * 100) { 0xFF808080.toInt() }, 100, 100))
    }

    @Test fun `multiscala - a piena scala legge subito`() {
        val (px, s) = frame(text)
        assertEquals(text, QrDecoder.decodeArgbMultiScale(px, s, s))
    }

    @Test fun `multiscala - nessun QR, null dopo aver ridotto fino al minimo`() {
        assertNull(QrDecoder.decodeArgbMultiScale(IntArray(1200 * 1200) { 0xFF808080.toInt() }, 1200, 1200))
    }

    @Test fun `multiscala - riduce e legge un QR che a piena scala non si legge`() {
        // Rumore a scacchiera di 1 pixel sulle zone chiare: a piena scala il
        // binarizzatore vede bianco e nero alternati e non trova i marcatori;
        // dimezzando, la media 2x2 lo trasforma in un grigio uniforme. E' la
        // stessa famiglia di guasto del moire' di una foto fatta a uno schermo.
        val (nitido, s) = frame(text, size = 960, qr = 480)
        val px = IntArray(nitido.size) { i ->
            val chiaro = (nitido[i] and 0xFF) > 128
            if (chiaro && ((i % s) + (i / s)) % 2 == 0) 0xFF000000.toInt() else nitido[i]
        }
        assertNull("a piena scala non deve leggere, se no il test non prova nulla", QrDecoder.decodeArgb(px, s, s))
        assertEquals(text, QrDecoder.decodeArgbMultiScale(px, s, s))
    }
}
