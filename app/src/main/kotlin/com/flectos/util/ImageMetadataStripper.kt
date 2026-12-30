package com.flectos.util

/**
 * Pure, dependency-free lossless metadata strippers for JPEG, PNG and WebP.
 * Removes EXIF/GPS/XMP/comment/text metadata segments/chunks before E2EE upload
 * while keeping image pixels, color profiles (ICC/Adobe CMYK) and structure intact.
 */
object ImageMetadataStripper {
    private val ASCII_EXIF = byteArrayOf(0x45, 0x78, 0x69, 0x66, 0x00, 0x00) // "Exif\0\0"
    private val ASCII_ICC = byteArrayOf(
        0x49, 0x43, 0x43, 0x5F, 0x50, 0x52, 0x4F, 0x46, 0x49, 0x4C, 0x45, 0x00, // "ICC_PROFILE\0"
    )
    private val ASCII_ADOBE = byteArrayOf(0x41, 0x64, 0x6F, 0x62, 0x65) // "Adobe"
    private val PNG_SIGNATURE = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
    )
    private val PNG_DROPPED_CHUNKS = setOf(
        "eXIf", "tEXt", "iTXt", "zTXt", "tIME", "dSIG", "pCAL", "sCAL",
    )

    private fun matchesBytes(bytes: ByteArray, offset: Int, expected: ByteArray): Boolean {
        if (offset < 0 || offset + expected.size > bytes.size) return false
        for (i in expected.indices) {
            if (bytes[offset + i] != expected[i]) return false
        }
        return true
    }

    private fun u8(bytes: ByteArray, offset: Int): Int = bytes[offset].toInt() and 0xFF

    private fun readU16BE(bytes: ByteArray, offset: Int): Int =
        (u8(bytes, offset) shl 8) or u8(bytes, offset + 1)

    private fun readU16LE(bytes: ByteArray, offset: Int): Int =
        u8(bytes, offset) or (u8(bytes, offset + 1) shl 8)

    private fun readU32BE(bytes: ByteArray, offset: Int): Long =
        (u8(bytes, offset).toLong() shl 24) or
            (u8(bytes, offset + 1).toLong() shl 16) or
            (u8(bytes, offset + 2).toLong() shl 8) or
            u8(bytes, offset + 3).toLong()

    private fun readU32LE(bytes: ByteArray, offset: Int): Long =
        u8(bytes, offset).toLong() or
            (u8(bytes, offset + 1).toLong() shl 8) or
            (u8(bytes, offset + 2).toLong() shl 16) or
            (u8(bytes, offset + 3).toLong() shl 24)

    private fun writeU32LE(bytes: ByteArray, offset: Int, value: Long) {
        bytes[offset] = (value and 0xFFL).toByte()
        bytes[offset + 1] = ((value ushr 8) and 0xFFL).toByte()
        bytes[offset + 2] = ((value ushr 16) and 0xFFL).toByte()
        bytes[offset + 3] = ((value ushr 24) and 0xFFL).toByte()
    }

    private fun asciiFourCC(bytes: ByteArray, offset: Int): String =
        String(bytes, offset, 4, Charsets.US_ASCII)

    private fun isJpeg(bytes: ByteArray): Boolean =
        bytes.size >= 2 && u8(bytes, 0) == 0xFF && u8(bytes, 1) == 0xD8

    private fun isPng(bytes: ByteArray): Boolean =
        matchesBytes(bytes, 0, PNG_SIGNATURE)

    private fun isWebp(bytes: ByteArray): Boolean =
        bytes.size >= 12 &&
            asciiFourCC(bytes, 0) == "RIFF" &&
            asciiFourCC(bytes, 8) == "WEBP"

    /**
     * Reads EXIF Orientation tag (0x0112) from a JPEG APP1 segment.
     * Returns a value in 1..8, or 1 if absent/malformed/not a JPEG.
     */
    fun readJpegExifOrientation(bytes: ByteArray): Int {
        if (!isJpeg(bytes)) return 1
        var pos = 2
        while (pos + 1 < bytes.size) {
            if (u8(bytes, pos) != 0xFF) return 1
            while (pos < bytes.size && u8(bytes, pos) == 0xFF) pos++
            if (pos >= bytes.size) return 1
            val marker = u8(bytes, pos++)
            if (marker == 0x00) return 1
            if (marker == 0xDA || marker == 0xD9) return 1
            if (marker == 0x01 || marker in 0xD0..0xD7) continue
            if (pos + 2 > bytes.size) return 1
            val segLen = readU16BE(bytes, pos)
            if (segLen < 2 || pos + segLen > bytes.size) return 1
            val payloadStart = pos + 2
            val payloadEnd = pos + segLen
            if (marker == 0xE1 && matchesBytes(bytes, payloadStart, ASCII_EXIF)) {
                val tiff = payloadStart + 6
                if (tiff + 8 <= payloadEnd) {
                    val b0 = u8(bytes, tiff)
                    val b1 = u8(bytes, tiff + 1)
                    val littleEndian = b0 == 0x49 && b1 == 0x49 // "II"
                    val bigEndian = b0 == 0x4D && b1 == 0x4D // "MM"
                    if (littleEndian || bigEndian) {
                        val magic = if (littleEndian) readU16LE(bytes, tiff + 2) else readU16BE(bytes, tiff + 2)
                        if (magic == 42) {
                            val ifdOffset = if (littleEndian) readU32LE(bytes, tiff + 4) else readU32BE(bytes, tiff + 4)
                            val ifdStartLong = tiff.toLong() + ifdOffset
                            if (ifdStartLong + 2L <= payloadEnd.toLong()) {
                                val ifdStart = ifdStartLong.toInt()
                                val count = if (littleEndian) readU16LE(bytes, ifdStart) else readU16BE(bytes, ifdStart)
                                for (i in 0 until count) {
                                    val entry = ifdStart + 2 + i * 12
                                    if (entry + 12 > payloadEnd) break
                                    val tag = if (littleEndian) readU16LE(bytes, entry) else readU16BE(bytes, entry)
                                    if (tag == 0x0112) {
                                        val type = if (littleEndian) readU16LE(bytes, entry + 2) else readU16BE(bytes, entry + 2)
                                        if (type == 3) {
                                            val value = if (littleEndian) readU16LE(bytes, entry + 8) else readU16BE(bytes, entry + 8)
                                            if (value in 1..8) return value
                                        }
                                        return 1
                                    }
                                }
                            }
                        }
                    }
                }
            }
            pos = payloadEnd
        }
        return 1
    }

    /**
     * Strips EXIF/GPS/XMP/COM and non-essential APP segments from a JPEG while
     * preserving SOI, APP0 (JFIF), ICC_PROFILE (APP2), Adobe color transform (APP14),
     * quantization/Huffman/frame tables and scan data up through EOI (0xFFD9).
     * Any trailing bytes after EOI (Motion Photo, UltraHDR, MPF, appended XMP) are stripped.
     * Handles both baseline and progressive (multi-SOS) JPEGs.
     * Returns null if invalid, truncated, or missing EOI.
     */
    fun stripJpegMetadata(bytes: ByteArray): ByteArray? {
        if (!isJpeg(bytes)) return null
        val out = java.io.ByteArrayOutputStream(bytes.size)
        out.write(bytes, 0, 2)
        var pos = 2
        var sawEoi = false
        while (pos < bytes.size) {
            val markerStart = pos
            if (u8(bytes, pos) != 0xFF) return null
            while (pos < bytes.size && u8(bytes, pos) == 0xFF) pos++
            if (pos >= bytes.size) return null
            val marker = u8(bytes, pos++)
            if (marker == 0x00) return null

            if (marker == 0xDA) {
                if (pos + 2 > bytes.size) return null
                val segLen = readU16BE(bytes, pos)
                if (segLen < 2 || pos + segLen > bytes.size) return null
                var scanPos = pos + segLen
                var hitNextMarker = false
                while (scanPos < bytes.size) {
                    if (u8(bytes, scanPos) != 0xFF) {
                        scanPos++
                        continue
                    }
                    val ffStart = scanPos
                    var next = scanPos
                    while (next < bytes.size && u8(bytes, next) == 0xFF) next++
                    if (next >= bytes.size) return null
                    val nextMarker = u8(bytes, next)
                    if (nextMarker == 0x00 || nextMarker in 0xD0..0xD7) {
                        // Byte-stuffed 0xFF or RST0..RST7 restart marker: stays inside scan data.
                        scanPos = next + 1
                        continue
                    }
                    out.write(bytes, markerStart, ffStart - markerStart)
                    if (nextMarker == 0xD9) {
                        // EOI: emit marker and discard any trailing bytes after it.
                        out.write(0xFF)
                        out.write(0xD9)
                        sawEoi = true
                        hitNextMarker = true
                        break
                    }
                    // Progressive JPEG: intermediate DHT/DQT/DRI/SOS/COM/APPn before next scan.
                    pos = next - 1
                    hitNextMarker = true
                    break
                }
                if (!hitNextMarker) return null
                if (sawEoi) break
                continue
            }
            if (marker == 0xD9) {
                out.write(0xFF)
                out.write(0xD9)
                sawEoi = true
                break
            }
            if (marker == 0x01 || marker in 0xD0..0xD7) {
                out.write(bytes, markerStart, pos - markerStart)
                continue
            }

            if (pos + 2 > bytes.size) return null
            val segLen = readU16BE(bytes, pos)
            if (segLen < 2 || pos + segLen > bytes.size) return null
            val payloadStart = pos + 2
            val segEnd = pos + segLen

            val drop = when {
                marker == 0xFE || marker == 0xE1 -> true
                marker == 0xE2 -> !matchesBytes(bytes, payloadStart, ASCII_ICC)
                marker in 0xE3..0xEF -> {
                    val isAdobe14 = marker == 0xEE && segLen == 14 && matchesBytes(bytes, payloadStart, ASCII_ADOBE)
                    !isAdobe14
                }
                else -> false
            }

            if (!drop) {
                out.write(bytes, markerStart, segEnd - markerStart)
            }
            pos = segEnd
        }
        return if (sawEoi) out.toByteArray() else null
    }

    /**
     * Strips metadata chunks (eXIf, tEXt, iTXt, zTXt, tIME, dSIG, pCAL, sCAL) from a
     * PNG file while keeping image, color, transparency and animation chunks intact.
     */
    fun stripPngMetadata(bytes: ByteArray): ByteArray? {
        if (!isPng(bytes)) return null
        val out = java.io.ByteArrayOutputStream(bytes.size)
        out.write(bytes, 0, 8)
        var pos = 8
        while (pos + 12 <= bytes.size) {
            val dataLen = readU32BE(bytes, pos)
            val chunkEndLong = pos.toLong() + 12L + dataLen
            if (chunkEndLong > bytes.size.toLong()) return null
            val chunkEnd = chunkEndLong.toInt()
            val type = asciiFourCC(bytes, pos + 4)
            if (type !in PNG_DROPPED_CHUNKS) {
                out.write(bytes, pos, chunkEnd - pos)
            }
            pos = chunkEnd
            if (type == "IEND") {
                return out.toByteArray()
            }
        }
        return null
    }

    /**
     * Strips EXIF and XMP chunks from a WebP RIFF container, clearing the EXIF/XMP
     * flags in VP8X when present and updating the RIFF container length.
     */
    fun stripWebpMetadata(bytes: ByteArray): ByteArray? {
        if (!isWebp(bytes)) return null
        val out = java.io.ByteArrayOutputStream(bytes.size)
        out.write(bytes, 0, 12)
        var pos = 12
        while (pos + 8 <= bytes.size) {
            val fourCC = asciiFourCC(bytes, pos)
            val payloadSize = readU32LE(bytes, pos + 4)
            val paddedSize = payloadSize + (payloadSize and 1L)
            val chunkEndLong = pos.toLong() + 8L + paddedSize
            if (chunkEndLong > bytes.size.toLong()) return null
            val chunkEnd = chunkEndLong.toInt()

            if (fourCC == "EXIF" || fourCC == "XMP ") {
                pos = chunkEnd
                continue
            }

            if (fourCC == "VP8X" && payloadSize >= 10L) {
                val copy = bytes.copyOfRange(pos, chunkEnd)
                copy[8] = (u8(copy, 8) and 0x0C.inv()).toByte()
                out.write(copy)
            } else {
                out.write(bytes, pos, chunkEnd - pos)
            }
            pos = chunkEnd
        }

        val result = out.toByteArray()
        writeU32LE(result, 4, (result.size - 8).toLong())
        return result
    }

    /**
     * Dispatches lossless metadata stripping by magic bytes first, then MIME type.
     * Returns null when the format is unsupported or malformed.
     */
    fun strip(bytes: ByteArray, mimeType: String): ByteArray? {
        if (isJpeg(bytes)) return stripJpegMetadata(bytes)
        if (isPng(bytes)) return stripPngMetadata(bytes)
        if (isWebp(bytes)) return stripWebpMetadata(bytes)

        val norm = mimeType.trim().lowercase().substringBefore(';')
        return when (norm) {
            "image/jpeg", "image/jpg" -> stripJpegMetadata(bytes)
            "image/png" -> stripPngMetadata(bytes)
            "image/webp" -> stripWebpMetadata(bytes)
            else -> null
        }
    }
}
