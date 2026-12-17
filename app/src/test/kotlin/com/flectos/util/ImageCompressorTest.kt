package com.flectos.util

import android.media.ExifInterface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageCompressorTest {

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
}
