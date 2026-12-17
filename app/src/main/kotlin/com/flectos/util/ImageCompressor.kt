package com.flectos.util

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.media.ExifInterface
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Optional client-side image compression before E2EE upload:
 * - Resizes longest edge to [DEFAULT_MAX_DIM] (1920 px), preserving aspect ratio
 * - Applies EXIF rotation and re-encodes as JPEG at [DEFAULT_JPEG_QUALITY] (82),
 *   automatically stripping EXIF metadata (camera model, GPS, timestamps)
 * - Skips GIF/SVG and falls back to the original bytes if decoding fails or if
 *   the compressed output is not smaller than the input.
 */
object ImageCompressor {
    const val DEFAULT_MAX_DIM = 1920
    const val DEFAULT_JPEG_QUALITY = 82

    private val SKIPPED_MIMES = setOf("image/gif", "image/svg+xml")

    data class TargetDimensions(val width: Int, val height: Int, val resized: Boolean)

    data class CompressedImage(
        val bytes: ByteArray,
        val mimeType: String,
        val compressed: Boolean,
    )

    fun shouldCompressImage(mimeType: String, enabled: Boolean): Boolean {
        if (!enabled) return false
        val norm = mimeType.trim().lowercase()
        if (!norm.startsWith("image/")) return false
        return norm !in SKIPPED_MIMES
    }

    fun computeTargetDimensions(
        width: Int,
        height: Int,
        maxDim: Int = DEFAULT_MAX_DIM,
    ): TargetDimensions {
        if (width <= 0 || height <= 0 || maxDim <= 0) {
            return TargetDimensions(max(0, width), max(0, height), resized = false)
        }
        val longest = max(width, height)
        if (longest <= maxDim) {
            return TargetDimensions(width, height, resized = false)
        }
        val scale = maxDim.toDouble() / longest.toDouble()
        return TargetDimensions(
            width = max(1, (width * scale).roundToInt()),
            height = max(1, (height * scale).roundToInt()),
            resized = true,
        )
    }

    fun computeInSampleSize(
        rawWidth: Int,
        rawHeight: Int,
        maxDim: Int = DEFAULT_MAX_DIM,
    ): Int {
        if (rawWidth <= 0 || rawHeight <= 0 || maxDim <= 0) return 1
        var sample = 1
        var longest = max(rawWidth, rawHeight)
        while (longest / 2 >= maxDim) {
            sample *= 2
            longest /= 2
        }
        return sample
    }

    fun exifRotationDegrees(orientation: Int): Int = when (orientation) {
        ExifInterface.ORIENTATION_ROTATE_90 -> 90
        ExifInterface.ORIENTATION_ROTATE_180 -> 180
        ExifInterface.ORIENTATION_ROTATE_270 -> 270
        else -> 0
    }

    fun compressIfSmaller(
        bytes: ByteArray,
        mimeType: String,
        maxDim: Int = DEFAULT_MAX_DIM,
        quality: Int = DEFAULT_JPEG_QUALITY,
    ): CompressedImage {
        if (!shouldCompressImage(mimeType, enabled = true) || bytes.isEmpty()) {
            return CompressedImage(bytes, mimeType, compressed = false)
        }
        var current: Bitmap? = null
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                return CompressedImage(bytes, mimeType, compressed = false)
            }

            val rotation = runCatching {
                val exif = ExifInterface(ByteArrayInputStream(bytes))
                exifRotationDegrees(
                    exif.getAttributeInt(
                        ExifInterface.TAG_ORIENTATION,
                        ExifInterface.ORIENTATION_NORMAL,
                    ),
                )
            }.getOrDefault(0)

            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = computeInSampleSize(bounds.outWidth, bounds.outHeight, maxDim)
            }
            current = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)
                ?: return CompressedImage(bytes, mimeType, compressed = false)

            if (rotation != 0) {
                val matrix = Matrix().apply { postRotate(rotation.toFloat()) }
                val rotated = Bitmap.createBitmap(
                    current, 0, 0, current.width, current.height, matrix, true,
                )
                if (rotated !== current) {
                    current.recycle()
                    current = rotated
                }
            }

            val target = computeTargetDimensions(current.width, current.height, maxDim)
            if (target.resized) {
                val scaled = Bitmap.createScaledBitmap(current, target.width, target.height, true)
                if (scaled !== current) {
                    current.recycle()
                    current = scaled
                }
            }

            if (current.hasAlpha()) {
                val flattened = Bitmap.createBitmap(
                    current.width, current.height, Bitmap.Config.ARGB_8888,
                )
                val canvas = Canvas(flattened)
                canvas.drawColor(Color.WHITE)
                canvas.drawBitmap(current, 0f, 0f, null)
                current.recycle()
                current = flattened
            }

            val out = ByteArrayOutputStream()
            val ok = current.compress(Bitmap.CompressFormat.JPEG, quality.coerceIn(50, 95), out)
            val result = out.toByteArray()
            if (ok && result.isNotEmpty() && result.size < bytes.size) {
                CompressedImage(result, "image/jpeg", compressed = true)
            } else {
                CompressedImage(bytes, mimeType, compressed = false)
            }
        } catch (_: Throwable) {
            CompressedImage(bytes, mimeType, compressed = false)
        } finally {
            current?.recycle()
        }
    }
}
