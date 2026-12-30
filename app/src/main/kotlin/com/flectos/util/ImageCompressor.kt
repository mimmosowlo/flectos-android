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
 * Client-side image compression and EXIF/GPS metadata removal before E2EE upload:
 * - Default: `compress = true` (max 1920 px JPEG at quality 82) and `stripMetadata = true`
 * - If compression does not shrink the file (or Bitmap decoding fails), strips EXIF/GPS
 *   losslessly instead of falling back to the raw original with metadata intact.
 * - If `compress = false` and `stripMetadata = true`, strips EXIF/GPS losslessly (or bakes
 *   non-normal EXIF orientation via full-resolution re-encode).
 * - If both are `false`, preserves the exact original bytes untouched.
 */
object ImageCompressor {
    const val DEFAULT_MAX_DIM = 1920
    const val DEFAULT_JPEG_QUALITY = 82
    const val MAX_DECODE_PIXELS: Long = 36_000_000L
    const val MAX_RAW_PIXELS: Long = 200_000_000L

    private val SKIPPED_MIMES = setOf("image/gif", "image/svg+xml")

    data class TargetDimensions(val width: Int, val height: Int, val resized: Boolean)

    data class CompressedImage(
        val bytes: ByteArray,
        val mimeType: String,
        val compressed: Boolean,
        val metadataStripped: Boolean = compressed,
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

    internal fun computeSafeInSampleSize(
        srcW: Int,
        srcH: Int,
        maxDim: Int,
        maxPixels: Long = MAX_DECODE_PIXELS,
    ): Int {
        if (srcW <= 0 || srcH <= 0) return 1
        var sample = if (maxDim == Int.MAX_VALUE) 1 else computeInSampleSize(srcW, srcH, maxDim)
        while ((srcW.toLong() / sample) * (srcH.toLong() / sample) > maxPixels) {
            sample *= 2
        }
        return sample
    }

    data class ExifTransform(
        val rotationDegrees: Int = 0,
        val flipHorizontal: Boolean = false,
        val flipVertical: Boolean = false,
    ) {
        val isIdentity: Boolean
            get() = rotationDegrees % 360 == 0 && !flipHorizontal && !flipVertical
    }

    fun exifRotationDegrees(orientation: Int): Int = when (orientation) {
        ExifInterface.ORIENTATION_ROTATE_90 -> 90
        ExifInterface.ORIENTATION_ROTATE_180 -> 180
        ExifInterface.ORIENTATION_ROTATE_270 -> 270
        else -> 0
    }

    fun exifTransform(orientation: Int): ExifTransform = when (orientation) {
        ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> ExifTransform(flipHorizontal = true)
        ExifInterface.ORIENTATION_ROTATE_180 -> ExifTransform(rotationDegrees = 180)
        ExifInterface.ORIENTATION_FLIP_VERTICAL -> ExifTransform(flipVertical = true)
        ExifInterface.ORIENTATION_TRANSPOSE -> ExifTransform(rotationDegrees = 90, flipHorizontal = true)
        ExifInterface.ORIENTATION_ROTATE_90 -> ExifTransform(rotationDegrees = 90)
        ExifInterface.ORIENTATION_TRANSVERSE -> ExifTransform(rotationDegrees = 270, flipHorizontal = true)
        ExifInterface.ORIENTATION_ROTATE_270 -> ExifTransform(rotationDegrees = 270)
        else -> ExifTransform()
    }

    /**
     * True when CameraX reported a non-zero [rotationDegrees] and the JPEG does not
     * already carry a non-normal EXIF Orientation tag. Avoids double-rotating shots
     * where the camera HAL already wrote EXIF orientation.
     */
    fun shouldNormalizeCameraOrientation(bytes: ByteArray, rotationDegrees: Int): Boolean {
        val normalizedDeg = ((rotationDegrees % 360) + 360) % 360
        if (normalizedDeg == 0 || bytes.isEmpty()) return false
        return ImageMetadataStripper.readJpegExifOrientation(bytes) == 1
    }

    /**
     * Bakes CameraX [rotationDegrees] into the JPEG pixels when EXIF Orientation is absent/1.
     * Leaves the input bytes untouched if EXIF already specifies orientation or rotation is 0.
     */
    fun normalizeCameraJpegOrientation(
        bytes: ByteArray,
        rotationDegrees: Int,
        quality: Int = 92,
    ): ByteArray {
        if (!shouldNormalizeCameraOrientation(bytes, rotationDegrees)) return bytes
        val normalizedDeg = ((rotationDegrees % 360) + 360) % 360
        var source: Bitmap? = null
        var rotated: Bitmap? = null
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            val rawPixels = bounds.outWidth.toLong() * bounds.outHeight.toLong()
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0 || rawPixels > MAX_RAW_PIXELS) return bytes
            val opts = BitmapFactory.Options().apply {
                inSampleSize = computeSafeInSampleSize(bounds.outWidth, bounds.outHeight, Int.MAX_VALUE)
            }
            source = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return bytes
            val matrix = Matrix().apply { postRotate(normalizedDeg.toFloat()) }
            val resultBitmap = Bitmap.createBitmap(
                source, 0, 0, source.width, source.height, matrix, true,
            )
            if (resultBitmap !== source) {
                rotated = resultBitmap
                source.recycle()
                source = null
            }
            val out = ByteArrayOutputStream()
            val target = rotated ?: source ?: return bytes
            val ok = target.compress(Bitmap.CompressFormat.JPEG, quality.coerceIn(70, 95), out)
            val result = out.toByteArray()
            if (ok && result.isNotEmpty()) result else bytes
        } catch (_: Throwable) {
            bytes
        } finally {
            rotated?.recycle()
            source?.recycle()
        }
    }

    private fun reencodeAsJpeg(
        bytes: ByteArray,
        maxDim: Int,
        quality: Int,
    ): ByteArray? {
        var current: Bitmap? = null
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            val rawPixels = bounds.outWidth.toLong() * bounds.outHeight.toLong()
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0 || rawPixels > MAX_RAW_PIXELS) return null

            val exifOrientation = runCatching {
                val exif = ExifInterface(ByteArrayInputStream(bytes))
                exif.getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_UNDEFINED,
                )
            }.getOrDefault(ExifInterface.ORIENTATION_UNDEFINED)
            val effectiveOrientation = if (exifOrientation == ExifInterface.ORIENTATION_UNDEFINED) {
                ImageMetadataStripper.readJpegExifOrientation(bytes)
            } else {
                exifOrientation
            }
            val transform = exifTransform(effectiveOrientation)

            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = computeSafeInSampleSize(bounds.outWidth, bounds.outHeight, maxDim)
            }
            current = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts) ?: return null

            if (!transform.isIdentity) {
                val matrix = Matrix().apply {
                    if (transform.rotationDegrees != 0) {
                        postRotate(transform.rotationDegrees.toFloat())
                    }
                    if (transform.flipHorizontal || transform.flipVertical) {
                        postScale(
                            if (transform.flipHorizontal) -1f else 1f,
                            if (transform.flipVertical) -1f else 1f,
                        )
                    }
                }
                val transformed = Bitmap.createBitmap(
                    current, 0, 0, current.width, current.height, matrix, true,
                )
                if (transformed !== current) {
                    current.recycle()
                    current = transformed
                }
            }

            if (maxDim != Int.MAX_VALUE) {
                val target = computeTargetDimensions(current.width, current.height, maxDim)
                if (target.resized) {
                    val scaled = Bitmap.createScaledBitmap(current, target.width, target.height, true)
                    if (scaled !== current) {
                        current.recycle()
                        current = scaled
                    }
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
            if (ok && result.isNotEmpty()) result else null
        } catch (_: Throwable) {
            null
        } finally {
            current?.recycle()
        }
    }

    fun prepareForUpload(
        bytes: ByteArray,
        mimeType: String,
        compress: Boolean = true,
        stripMetadata: Boolean = true,
        maxDim: Int = DEFAULT_MAX_DIM,
        quality: Int = DEFAULT_JPEG_QUALITY,
    ): CompressedImage {
        if (!compress && !stripMetadata) {
            return CompressedImage(bytes, mimeType, compressed = false, metadataStripped = false)
        }
        if (!shouldCompressImage(mimeType, enabled = true) || bytes.isEmpty()) {
            return CompressedImage(bytes, mimeType, compressed = false, metadataStripped = false)
        }

        val jpegOrientation = ImageMetadataStripper.readJpegExifOrientation(bytes)

        if (compress) {
            val reencoded = reencodeAsJpeg(bytes, maxDim, quality)
            if (reencoded != null && reencoded.size < bytes.size) {
                return CompressedImage(reencoded, "image/jpeg", compressed = true, metadataStripped = true)
            }
            if (jpegOrientation == 1) {
                val stripped = ImageMetadataStripper.strip(bytes, mimeType)
                if (stripped != null) {
                    return CompressedImage(stripped, mimeType, compressed = false, metadataStripped = true)
                }
            }
            if (reencoded != null) {
                return CompressedImage(reencoded, "image/jpeg", compressed = true, metadataStripped = true)
            }
            val stripped = ImageMetadataStripper.strip(bytes, mimeType)
            if (stripped != null) {
                return CompressedImage(stripped, mimeType, compressed = false, metadataStripped = true)
            }
            return CompressedImage(bytes, mimeType, compressed = false, metadataStripped = false)
        }

        // compress == false && stripMetadata == true
        if (jpegOrientation != 1) {
            val reencoded = reencodeAsJpeg(bytes, Int.MAX_VALUE, 95)
            if (reencoded != null) {
                return CompressedImage(reencoded, "image/jpeg", compressed = true, metadataStripped = true)
            }
        }
        val stripped = ImageMetadataStripper.strip(bytes, mimeType)
        if (stripped != null) {
            return CompressedImage(stripped, mimeType, compressed = false, metadataStripped = true)
        }
        val fallbackReencoded = reencodeAsJpeg(bytes, Int.MAX_VALUE, 95)
        if (fallbackReencoded != null) {
            return CompressedImage(fallbackReencoded, "image/jpeg", compressed = true, metadataStripped = true)
        }
        return CompressedImage(bytes, mimeType, compressed = false, metadataStripped = false)
    }

    fun compressIfSmaller(
        bytes: ByteArray,
        mimeType: String,
        maxDim: Int = DEFAULT_MAX_DIM,
        quality: Int = DEFAULT_JPEG_QUALITY,
    ): CompressedImage = prepareForUpload(
        bytes = bytes,
        mimeType = mimeType,
        compress = true,
        stripMetadata = true,
        maxDim = maxDim,
        quality = quality,
    )
}

/**
 * Gate fail-closed per upload pubblici (avatar profilo e foto gruppo, PRIV-07):
 * rifiuta `image/svg+xml` e MIME non immagine, richiede `metadataStripped = true`
 * per i formati raster soggetti a pulizia EXIF/GPS e lascia passare `image/gif`.
 */
internal fun requiresUnstrippedE2eeConfirmation(
    originalMime: String,
    stripRequested: Boolean,
    metadataStripped: Boolean,
): Boolean =
    stripRequested &&
        ImageCompressor.shouldCompressImage(originalMime, enabled = true) &&
        !metadataStripped

internal fun isSafeForPublicImageUpload(
    originalMime: String,
    prepared: ImageCompressor.CompressedImage,
): Boolean {
    val normOrig = originalMime.trim().lowercase()
    val normPrepared = prepared.mimeType.trim().lowercase()
    if (!normOrig.startsWith("image/") || !normPrepared.startsWith("image/")) return false
    if (normOrig == "image/svg+xml" || normPrepared == "image/svg+xml") return false
    if (normOrig == "image/gif") return true
    return prepared.metadataStripped
}
