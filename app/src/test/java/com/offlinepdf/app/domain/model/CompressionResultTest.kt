package com.offlinepdf.app.domain.model

import org.junit.Assert.assertEquals
import org.junit.Test

class CompressionResultTest {

    @Test
    fun `calculateSavedPercent returns 0 when originalBytes is zero or negative`() {
        assertEquals(0, CompressionResult.calculateSavedPercent(originalBytes = 0L, compressedBytes = 0L))
        assertEquals(0, CompressionResult.calculateSavedPercent(originalBytes = 0L, compressedBytes = 500L))
        assertEquals(0, CompressionResult.calculateSavedPercent(originalBytes = -100L, compressedBytes = 50L))
    }

    @Test
    fun `calculateSavedPercent clamps larger or equal compressed output to 0 percent`() {
        assertEquals(0, CompressionResult.calculateSavedPercent(originalBytes = 1000L, compressedBytes = 1000L))
        assertEquals(0, CompressionResult.calculateSavedPercent(originalBytes = 1000L, compressedBytes = 1350L))
    }

    @Test
    fun `calculateSavedPercent computes expected percentage for normal reductions`() {
        assertEquals(25, CompressionResult.calculateSavedPercent(originalBytes = 1000L, compressedBytes = 750L))
        assertEquals(75, CompressionResult.calculateSavedPercent(originalBytes = 10_000_000L, compressedBytes = 2_500_000L))
        assertEquals(100, CompressionResult.calculateSavedPercent(originalBytes = 1000L, compressedBytes = 0L))
        assertEquals(100, CompressionResult.calculateSavedPercent(originalBytes = 1000L, compressedBytes = -10L))
    }

    @Test
    fun `domain option enums expose expected defaults and parameters`() {
        assertEquals(0f, MarginOption.NONE.points, 0.001f)
        assertEquals(18f, MarginOption.SMALL.points, 0.001f)
        assertEquals(36f, MarginOption.MEDIUM.points, 0.001f)

        assertEquals("jpg", ImageOutputFormat.JPG.extension)
        assertEquals("image/jpeg", ImageOutputFormat.JPG.mimeType)
        assertEquals("JPG", ImageOutputFormat.JPG.label)
        assertEquals("png", ImageOutputFormat.PNG.extension)
        assertEquals("image/png", ImageOutputFormat.PNG.mimeType)
        assertEquals("PNG", ImageOutputFormat.PNG.label)
        assertEquals("tif", ImageOutputFormat.TIFF.extension)
        assertEquals("image/tiff", ImageOutputFormat.TIFF.mimeType)
        assertEquals("TIFF", ImageOutputFormat.TIFF.label)

        assertEquals(120f / 72f, RenderScale.LOW.multiplier, 0.001f)
        assertEquals("Low", RenderScale.LOW.label)
        assertEquals(120, RenderScale.LOW.targetDpi)
        assertEquals(75, RenderScale.LOW.jpegQuality)

        assertEquals(200f / 72f, RenderScale.STANDARD.multiplier, 0.001f)
        assertEquals("Medium", RenderScale.STANDARD.label)
        assertEquals(200, RenderScale.STANDARD.targetDpi)
        assertEquals(86, RenderScale.STANDARD.jpegQuality)

        assertEquals(300f / 72f, RenderScale.HIGH_HD.multiplier, 0.001f)
        assertEquals("High", RenderScale.HIGH_HD.label)
        assertEquals(300, RenderScale.HIGH_HD.targetDpi)
        assertEquals(95, RenderScale.HIGH_HD.jpegQuality)

        assertEquals(1800, CompressionLevel.LOW.maxImageDimension)
        assertEquals(82, CompressionLevel.LOW.jpegQuality)
        assertEquals(1280, CompressionLevel.MEDIUM.maxImageDimension)
        assertEquals(65, CompressionLevel.MEDIUM.jpegQuality)
        assertEquals(900, CompressionLevel.HIGH.maxImageDimension)
        assertEquals(45, CompressionLevel.HIGH.jpegQuality)
    }
}
