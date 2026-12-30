package com.flectos.util

import android.media.ExifInterface
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class ImageCompressorTest {

    private fun u16be(v: Int): ByteArray = byteArrayOf(((v ushr 8) and 0xFF).toByte(), (v and 0xFF).toByte())
    private fun u16le(v: Int): ByteArray = byteArrayOf((v and 0xFF).toByte(), ((v ushr 8) and 0xFF).toByte())
    private fun u32be(v: Int): ByteArray = byteArrayOf(
        ((v ushr 24) and 0xFF).toByte(),
        ((v ushr 16) and 0xFF).toByte(),
        ((v ushr 8) and 0xFF).toByte(),
        (v and 0xFF).toByte(),
    )
    private fun u32le(v: Int): ByteArray = byteArrayOf(
        (v and 0xFF).toByte(),
        ((v ushr 8) and 0xFF).toByte(),
        ((v ushr 16) and 0xFF).toByte(),
        ((v ushr 24) and 0xFF).toByte(),
    )

    private fun concat(vararg parts: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        parts.forEach { out.write(it) }
        return out.toByteArray()
    }

    private fun jpegSegment(marker: Int, payload: ByteArray): ByteArray =
        concat(byteArrayOf(0xFF.toByte(), marker.toByte()), u16be(payload.size + 2), payload)

    private fun buildExifApp1(orientation: Int, littleEndian: Boolean, markerText: String = "GPS_SECRET_COORD"): ByteArray {
        val u16: (Int) -> ByteArray = if (littleEndian) ::u16le else ::u16be
        val u32: (Int) -> ByteArray = if (littleEndian) ::u32le else ::u32be
        val tiff = concat(
            if (littleEndian) byteArrayOf(0x49, 0x49) else byteArrayOf(0x4D, 0x4D),
            u16(42),
            u32(8),
            u16(1),
            u16(0x0112),
            u16(3),
            u32(1),
            u16(orientation),
            byteArrayOf(0, 0),
            u32(0),
        )
        return jpegSegment(
            0xE1,
            concat(byteArrayOf(0x45, 0x78, 0x69, 0x66, 0x00, 0x00), tiff, markerText.toByteArray(Charsets.US_ASCII)),
        )
    }

    private fun buildTestJpeg(orientation: Int = 1, littleEndian: Boolean = true): ByteArray {
        val soi = byteArrayOf(0xFF.toByte(), 0xD8.toByte())
        val app0 = jpegSegment(0xE0, concat("JFIF\u0000".toByteArray(Charsets.US_ASCII), byteArrayOf(1, 2, 0, 0, 1, 0, 1, 0, 0)))
        val app1Exif = buildExifApp1(orientation, littleEndian)
        val app1Xmp = jpegSegment(0xE1, "http://ns.adobe.com/xap/1.0/\u0000<xmp>SECRET_XMP</xmp>".toByteArray(Charsets.US_ASCII))
        val app2Icc = jpegSegment(0xE2, concat("ICC_PROFILE\u0000".toByteArray(Charsets.US_ASCII), byteArrayOf(1, 1, 0x42)))
        val app13 = jpegSegment(0xED, "Photoshop 3.0 SECRET_IPTC".toByteArray(Charsets.US_ASCII))
        val com = jpegSegment(0xFE, "SECRET_COMMENT".toByteArray(Charsets.US_ASCII))
        val sof0 = jpegSegment(0xC0, byteArrayOf(8, 0, 1, 0, 1, 1, 1, 0x11, 0))
        val sos = byteArrayOf(0xFF.toByte(), 0xDA.toByte(), 0x00, 0x08, 0x01, 0x01, 0x00, 0x00, 0x3F, 0x00, 0x12, 0x34, 0xFF.toByte(), 0xD9.toByte())
        return concat(soi, app0, app1Exif, app1Xmp, app2Icc, app13, com, sof0, sos)
    }

    private fun pngChunk(type: String, data: ByteArray): ByteArray =
        concat(u32be(data.size), type.toByteArray(Charsets.US_ASCII), data, byteArrayOf(0, 0, 0, 0))

    private fun buildTestPng(): ByteArray {
        val sig = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        val ihdr = pngChunk("IHDR", byteArrayOf(0, 0, 0, 1, 0, 0, 0, 1, 8, 2, 0, 0, 0))
        val exif = pngChunk("eXIf", "GPS_PNG_EXIF".toByteArray(Charsets.US_ASCII))
        val text = pngChunk("tEXt", "Author\u0000SECRET_AUTHOR".toByteArray(Charsets.US_ASCII))
        val itxt = pngChunk("iTXt", "XML:com.adobe.xmp\u0000\u0000\u0000\u0000\u0000SECRET_ITXT".toByteArray(Charsets.US_ASCII))
        val ztxt = pngChunk("zTXt", "Comment\u0000\u0000SECRET_ZTXT".toByteArray(Charsets.US_ASCII))
        val time = pngChunk("tIME", byteArrayOf(0x07, 0xEA.toByte(), 12, 21, 13, 0, 0))
        val idat = pngChunk("IDAT", byteArrayOf(0x78, 0x9C.toByte(), 0x63, 0x00, 0x00, 0x00, 0x02, 0x00, 0x01))
        val iend = pngChunk("IEND", ByteArray(0))
        return concat(sig, ihdr, exif, text, itxt, ztxt, time, idat, iend)
    }

    private fun webpChunk(fourCC: String, payload: ByteArray): ByteArray {
        val pad = if (payload.size % 2 == 1) byteArrayOf(0) else ByteArray(0)
        return concat(fourCC.toByteArray(Charsets.US_ASCII), u32le(payload.size), payload, pad)
    }

    private fun buildTestWebp(): ByteArray {
        val vp8x = webpChunk("VP8X", byteArrayOf(0x0C, 0, 0, 0, 0, 0, 0, 0, 0, 0))
        val vp8 = webpChunk("VP8 ", byteArrayOf(1, 2, 3, 4))
        val exif = webpChunk("EXIF", "GPS_WEBP_EXIF".toByteArray(Charsets.US_ASCII))
        val xmp = webpChunk("XMP ", "<xmp>WEBP_XMP</xmp>".toByteArray(Charsets.US_ASCII))
        val body = concat("WEBP".toByteArray(Charsets.US_ASCII), vp8x, vp8, exif, xmp)
        return concat("RIFF".toByteArray(Charsets.US_ASCII), u32le(body.size), body)
    }

    private fun containsAscii(bytes: ByteArray, needle: String): Boolean =
        String(bytes, Charsets.ISO_8859_1).contains(needle)

    @Test
    fun `shouldCompressImage respects opt-in flag and skips gif svg and non-images`() {
        assertFalse(ImageCompressor.shouldCompressImage("image/jpeg", enabled = false))
        assertTrue(ImageCompressor.shouldCompressImage("image/jpeg", enabled = true))
        assertTrue(ImageCompressor.shouldCompressImage("IMAGE/PNG", enabled = true))
        assertTrue(ImageCompressor.shouldCompressImage("image/webp", enabled = true))
        assertTrue(ImageCompressor.shouldCompressImage("image/heic", enabled = true))
        assertFalse(ImageCompressor.shouldCompressImage("image/gif", enabled = true))
        assertFalse(ImageCompressor.shouldCompressImage("image/svg+xml", enabled = true))
        assertFalse(ImageCompressor.shouldCompressImage("video/mp4", enabled = true))
        assertFalse(ImageCompressor.shouldCompressImage("application/pdf", enabled = true))
    }

    @Test
    fun `computeTargetDimensions downscales only when longest edge exceeds maxDim`() {
        assertEquals(
            ImageCompressor.TargetDimensions(1920, 1440, resized = true),
            ImageCompressor.computeTargetDimensions(4000, 3000, 1920),
        )
        assertEquals(
            ImageCompressor.TargetDimensions(1440, 1920, resized = true),
            ImageCompressor.computeTargetDimensions(3000, 4000, 1920),
        )
        assertEquals(
            ImageCompressor.TargetDimensions(1280, 720, resized = false),
            ImageCompressor.computeTargetDimensions(1280, 720, 1920),
        )
    }

    @Test
    fun `computeInSampleSize picks largest safe power of two`() {
        assertEquals(1, ImageCompressor.computeInSampleSize(1920, 1080, 1920))
        assertEquals(1, ImageCompressor.computeInSampleSize(3000, 2000, 1920))
        assertEquals(2, ImageCompressor.computeInSampleSize(4000, 3000, 1920))
        assertEquals(4, ImageCompressor.computeInSampleSize(8000, 6000, 1920))
    }

    @Test
    fun `exifRotationDegrees maps standard orientations`() {
        assertEquals(0, ImageCompressor.exifRotationDegrees(ExifInterface.ORIENTATION_NORMAL))
        assertEquals(90, ImageCompressor.exifRotationDegrees(ExifInterface.ORIENTATION_ROTATE_90))
        assertEquals(180, ImageCompressor.exifRotationDegrees(ExifInterface.ORIENTATION_ROTATE_180))
        assertEquals(270, ImageCompressor.exifRotationDegrees(ExifInterface.ORIENTATION_ROTATE_270))
    }

    @Test
    fun `exifTransform maps all 8 EXIF orientations including flips`() {
        assertTrue(ImageCompressor.exifTransform(ExifInterface.ORIENTATION_NORMAL).isIdentity)
        assertTrue(ImageCompressor.exifTransform(ExifInterface.ORIENTATION_UNDEFINED).isIdentity)
        assertEquals(
            ImageCompressor.ExifTransform(rotationDegrees = 0, flipHorizontal = true),
            ImageCompressor.exifTransform(ExifInterface.ORIENTATION_FLIP_HORIZONTAL),
        )
        assertEquals(
            ImageCompressor.ExifTransform(rotationDegrees = 180),
            ImageCompressor.exifTransform(ExifInterface.ORIENTATION_ROTATE_180),
        )
        assertEquals(
            ImageCompressor.ExifTransform(rotationDegrees = 0, flipVertical = true),
            ImageCompressor.exifTransform(ExifInterface.ORIENTATION_FLIP_VERTICAL),
        )
        assertEquals(
            ImageCompressor.ExifTransform(rotationDegrees = 90, flipHorizontal = true),
            ImageCompressor.exifTransform(ExifInterface.ORIENTATION_TRANSPOSE),
        )
        assertEquals(
            ImageCompressor.ExifTransform(rotationDegrees = 90),
            ImageCompressor.exifTransform(ExifInterface.ORIENTATION_ROTATE_90),
        )
        assertEquals(
            ImageCompressor.ExifTransform(rotationDegrees = 270, flipHorizontal = true),
            ImageCompressor.exifTransform(ExifInterface.ORIENTATION_TRANSVERSE),
        )
        assertEquals(
            ImageCompressor.ExifTransform(rotationDegrees = 270),
            ImageCompressor.exifTransform(ExifInterface.ORIENTATION_ROTATE_270),
        )
    }

    @Test
    fun `normalizeCameraJpegOrientation avoids double-rotation when EXIF orientation is already present`() {
        val noRotation = buildTestJpeg(1, littleEndian = true)
        assertFalse(ImageCompressor.shouldNormalizeCameraOrientation(noRotation, 0))
        assertFalse(ImageCompressor.shouldNormalizeCameraOrientation(noRotation, 360))
        assertSameOrEqual(noRotation, ImageCompressor.normalizeCameraJpegOrientation(noRotation, 0))

        val withExif90 = buildTestJpeg(6, littleEndian = true)
        assertFalse(ImageCompressor.shouldNormalizeCameraOrientation(withExif90, 90))
        assertArrayEquals(withExif90, ImageCompressor.normalizeCameraJpegOrientation(withExif90, 90))

        assertTrue(ImageCompressor.shouldNormalizeCameraOrientation(noRotation, 90))
        assertTrue(ImageCompressor.shouldNormalizeCameraOrientation(noRotation, 270))
    }

    private fun assertSameOrEqual(expected: ByteArray, actual: ByteArray) {
        assertArrayEquals(expected, actual)
    }

    @Test
    fun `ImageMetadataStripper reads orientation in LE and BE TIFF headers`() {
        assertEquals(1, ImageMetadataStripper.readJpegExifOrientation(buildTestJpeg(1, littleEndian = true)))
        assertEquals(6, ImageMetadataStripper.readJpegExifOrientation(buildTestJpeg(6, littleEndian = true)))
        assertEquals(8, ImageMetadataStripper.readJpegExifOrientation(buildTestJpeg(8, littleEndian = false)))
        assertEquals(1, ImageMetadataStripper.readJpegExifOrientation(byteArrayOf(0, 1, 2)))
    }

    @Test
    fun `ImageMetadataStripper strips JPEG PNG and WebP metadata while keeping image and color profiles`() {
        val rawJpeg = buildTestJpeg(1, littleEndian = true)
        val strippedJpeg = ImageMetadataStripper.stripJpegMetadata(rawJpeg)
        assertNotNull(strippedJpeg)
        assertTrue(strippedJpeg!!.size < rawJpeg.size)
        assertTrue(containsAscii(strippedJpeg, "JFIF"))
        assertTrue(containsAscii(strippedJpeg, "ICC_PROFILE"))
        assertFalse(containsAscii(strippedJpeg, "GPS_SECRET_COORD"))
        assertFalse(containsAscii(strippedJpeg, "SECRET_XMP"))
        assertFalse(containsAscii(strippedJpeg, "SECRET_IPTC"))
        assertFalse(containsAscii(strippedJpeg, "SECRET_COMMENT"))
        assertEquals(0xFF, strippedJpeg[strippedJpeg.size - 2].toInt() and 0xFF)
        assertEquals(0xD9, strippedJpeg[strippedJpeg.size - 1].toInt() and 0xFF)

        val rawPng = buildTestPng()
        val strippedPng = ImageMetadataStripper.stripPngMetadata(rawPng)
        assertNotNull(strippedPng)
        assertTrue(strippedPng!!.size < rawPng.size)
        assertTrue(containsAscii(strippedPng, "IHDR"))
        assertTrue(containsAscii(strippedPng, "IDAT"))
        assertTrue(containsAscii(strippedPng, "IEND"))
        assertFalse(containsAscii(strippedPng, "GPS_PNG_EXIF"))
        assertFalse(containsAscii(strippedPng, "SECRET_AUTHOR"))
        assertFalse(containsAscii(strippedPng, "SECRET_ITXT"))
        assertFalse(containsAscii(strippedPng, "SECRET_ZTXT"))
        assertFalse(containsAscii(strippedPng, "tIME"))

        val rawWebp = buildTestWebp()
        val strippedWebp = ImageMetadataStripper.stripWebpMetadata(rawWebp)
        assertNotNull(strippedWebp)
        assertTrue(strippedWebp!!.size < rawWebp.size)
        assertTrue(containsAscii(strippedWebp, "VP8X"))
        assertTrue(containsAscii(strippedWebp, "VP8 "))
        assertFalse(containsAscii(strippedWebp, "GPS_WEBP_EXIF"))
        assertFalse(containsAscii(strippedWebp, "WEBP_XMP"))
        assertEquals(0, strippedWebp[20].toInt() and 0x0C)
        val riffSize = (strippedWebp[4].toInt() and 0xFF) or
            ((strippedWebp[5].toInt() and 0xFF) shl 8) or
            ((strippedWebp[6].toInt() and 0xFF) shl 16) or
            ((strippedWebp[7].toInt() and 0xFF) shl 24)
        assertEquals(strippedWebp.size - 8, riffSize)
    }

    @Test
    fun `prepareForUpload strips EXIF even on fallback and preserves intact original when requested`() {
        val rawJpeg = buildTestJpeg(1, littleEndian = true)

        // Bugfix regression: compress=true must never fall back to raw bytes with EXIF/GPS.
        val fallback = ImageCompressor.prepareForUpload(rawJpeg, "image/jpeg", compress = true, stripMetadata = true)
        assertTrue(fallback.metadataStripped)
        assertFalse(containsAscii(fallback.bytes, "GPS_SECRET_COORD"))
        assertFalse(containsAscii(fallback.bytes, "SECRET_XMP"))
        assertTrue(fallback.bytes.size < rawJpeg.size)

        // Lossless strip keeping original MIME
        val lossless = ImageCompressor.prepareForUpload(rawJpeg, "image/jpeg", compress = false, stripMetadata = true)
        assertEquals("image/jpeg", lossless.mimeType)
        assertFalse(lossless.compressed)
        assertTrue(lossless.metadataStripped)
        assertFalse(containsAscii(lossless.bytes, "GPS_SECRET_COORD"))
        assertTrue(containsAscii(lossless.bytes, "ICC_PROFILE"))

        // Explicit opt-out keeps original bytes untouched
        val intact = ImageCompressor.prepareForUpload(rawJpeg, "image/jpeg", compress = false, stripMetadata = false)
        assertFalse(intact.compressed)
        assertFalse(intact.metadataStripped)
        assertArrayEquals(rawJpeg, intact.bytes)
        assertTrue(containsAscii(intact.bytes, "GPS_SECRET_COORD"))
    }

    @Test
    fun `isSafeForPublicImageUpload blocks SVG, non-images, and unstripped rasters while allowing GIF PRIV-07`() {
        val raw = byteArrayOf(1, 2, 3)
        val unstrippedJpeg = ImageCompressor.CompressedImage(raw, "image/jpeg", compressed = false, metadataStripped = false)
        val strippedJpeg = ImageCompressor.CompressedImage(raw, "image/jpeg", compressed = false, metadataStripped = true)
        val gif = ImageCompressor.CompressedImage(raw, "image/gif", compressed = false, metadataStripped = false)
        val svg = ImageCompressor.CompressedImage(raw, "image/svg+xml", compressed = false, metadataStripped = true)
        val nonImg = ImageCompressor.CompressedImage(raw, "application/octet-stream", compressed = false, metadataStripped = true)

        assertFalse(isSafeForPublicImageUpload("image/jpeg", unstrippedJpeg))
        assertTrue(isSafeForPublicImageUpload("image/jpeg", strippedJpeg))
        assertTrue(isSafeForPublicImageUpload("IMAGE/GIF", gif))
        assertFalse(isSafeForPublicImageUpload("image/svg+xml", svg))
        assertFalse(isSafeForPublicImageUpload("image/png", svg))
        assertFalse(isSafeForPublicImageUpload("application/octet-stream", nonImg))
        assertFalse(isSafeForPublicImageUpload("image/heic", unstrippedJpeg.copy(mimeType = "image/heic")))
    }

    @Test
    fun `stripJpegMetadata strips trailing bytes after EOI and handles progressive scans`() {
        val soi = byteArrayOf(0xFF.toByte(), 0xD8.toByte())
        val app0 = jpegSegment(0xE0, concat("JFIF\u0000".toByteArray(Charsets.US_ASCII), byteArrayOf(1, 2, 0, 0, 1, 0, 1, 0, 0)))
        val sof2 = jpegSegment(0xC2, byteArrayOf(8, 0, 1, 0, 1, 1, 1, 0x11, 0))
        val sos1 = byteArrayOf(
            0xFF.toByte(), 0xDA.toByte(), 0x00, 0x08, 0x01, 0x01, 0x00, 0x00, 0x00, 0x00,
            0x12, 0xFF.toByte(), 0x00, 0x34, 0xFF.toByte(), 0xD0.toByte(), 0x56,
        )
        val midCom = jpegSegment(0xFE, "MID_SCAN_SECRET_COMMENT".toByteArray(Charsets.US_ASCII))
        val sos2 = byteArrayOf(
            0xFF.toByte(), 0xDA.toByte(), 0x00, 0x08, 0x01, 0x01, 0x00, 0x01, 0x3F, 0x00,
            0x78, 0x9A.toByte(), 0xFF.toByte(), 0xD9.toByte(),
        )
        val trailer = "MOTION_PHOTO_GPS_TRAILER".toByteArray(Charsets.US_ASCII)
        val raw = concat(soi, app0, sof2, sos1, midCom, sos2, trailer)

        val stripped = ImageMetadataStripper.stripJpegMetadata(raw)
        assertNotNull(stripped)
        assertFalse(containsAscii(stripped!!, "MOTION_PHOTO_GPS_TRAILER"))
        assertFalse(containsAscii(stripped, "MID_SCAN_SECRET_COMMENT"))
        assertTrue(containsAscii(stripped, "JFIF"))
        assertArrayEquals(concat(soi, app0, sof2, sos1, sos2), stripped)

        val truncated = concat(soi, sof2, byteArrayOf(0xFF.toByte(), 0xDA.toByte(), 0x00, 0x08, 1, 1, 0, 0, 0, 0, 0x12))
        assertEquals(null, ImageMetadataStripper.stripJpegMetadata(truncated))
    }

    @Test
    fun `computeSafeInSampleSize caps total decoded pixels`() {
        // 12000 x 10000 = 120 MP > 36 MP -> sample must be >= 2 (6000x5000 = 30 MP <= 36 MP)
        val sample = ImageCompressor.computeSafeInSampleSize(12_000, 10_000, Int.MAX_VALUE)
        assertEquals(2, sample)
        assertTrue((12_000L / sample) * (10_000L / sample) <= ImageCompressor.MAX_DECODE_PIXELS)
        assertEquals(1, ImageCompressor.computeSafeInSampleSize(4000, 3000, Int.MAX_VALUE))
    }

    @Test
    fun `requiresUnstrippedE2eeConfirmation flags only unstripped raster images when requested`() {
        assertTrue(requiresUnstrippedE2eeConfirmation("image/jpeg", stripRequested = true, metadataStripped = false))
        assertFalse(requiresUnstrippedE2eeConfirmation("image/jpeg", stripRequested = true, metadataStripped = true))
        assertFalse(requiresUnstrippedE2eeConfirmation("image/jpeg", stripRequested = false, metadataStripped = false))
        assertFalse(requiresUnstrippedE2eeConfirmation("image/gif", stripRequested = true, metadataStripped = false))
        assertFalse(requiresUnstrippedE2eeConfirmation("application/pdf", stripRequested = true, metadataStripped = false))
    }
}
