package com.flectos.domain.contact

import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.LuminanceSource
import com.google.zxing.NotFoundException
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader

/**
 * Lettura dei QR con zxing, gia' nel progetto per generarli. Niente ML Kit:
 * richiederebbe Google Play Services, che l'app non usa altrove.
 *
 * Funzioni pure su luminanza, cosi' si provano sulla JVM senza fotocamera.
 */
object QrDecoder {

    private val HINTS = mapOf(
        DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
        DecodeHintType.TRY_HARDER to true,
    )

    /** Piano Y di un fotogramma YUV (CameraX ImageAnalysis), con il suo row stride. */
    fun decodeLuminance(y: ByteArray, rowStride: Int, width: Int, height: Int): String? =
        decode(PlanarYUVLuminanceSource(y, rowStride, height, 0, 0, width, height, false))

    /** Pixel ARGB (una foto scelta dalla galleria). */
    fun decodeArgb(pixels: IntArray, width: Int, height: Int): String? =
        decode(RGBLuminanceSource(width, height, pixels))

    /**
     * Foto scelta dalla galleria: prova a questa scala e, se non legge,
     * dimezza e riprova fino a [minSide]. Una foto di 12 MP di uno schermo
     * non si legge a 1536 px e si legge a 768: moduli troppo grandi per le
     * finestre locali di HybridBinarizer, piu' il rumore JPEG.
     */
    fun decodeArgbMultiScale(pixels: IntArray, width: Int, height: Int, minSide: Int = 300): String? {
        var px = pixels
        var w = width
        var h = height
        while (true) {
            decodeArgb(px, w, h)?.let { return it }
            if (maxOf(w, h) / 2 < minSide || minOf(w, h) < 2) return null
            val nw = w / 2
            val nh = h / 2
            px = halve(px, w, nw, nh)
            w = nw
            h = nh
        }
    }

    /** Media 2x2 per canale (box filter), la stessa riduzione di inSampleSize. */
    private fun halve(src: IntArray, srcWidth: Int, nw: Int, nh: Int): IntArray {
        val out = IntArray(nw * nh)
        for (y in 0 until nh) for (x in 0 until nw) {
            val i = (y * 2) * srcWidth + x * 2
            val a = src[i]; val b = src[i + 1]; val c = src[i + srcWidth]; val d = src[i + srcWidth + 1]
            fun ch(shift: Int) = (((a shr shift) and 0xFF) + ((b shr shift) and 0xFF) +
                ((c shr shift) and 0xFF) + ((d shr shift) and 0xFF)) / 4
            out[y * nw + x] = (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
        }
        return out
    }

    private fun decode(source: LuminanceSource): String? {
        // Diritto e poi invertito: i QR chiari su fondo scuro (tema scuro di
        // un'altra app, uno screenshot) zxing li legge solo invertiti.
        for (s in listOf(source, source.invert())) {
            val reader = QRCodeReader()
            try {
                return reader.decode(BinaryBitmap(HybridBinarizer(s)), HINTS).text
            } catch (_: NotFoundException) {
            } catch (_: ReaderException) {
            } finally {
                reader.reset()
            }
        }
        return null
    }
}
