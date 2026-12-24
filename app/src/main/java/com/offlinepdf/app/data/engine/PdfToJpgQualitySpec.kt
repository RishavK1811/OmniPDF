package com.offlinepdf.app.data.engine

import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Pure, unit-testable quality tiers and OOM-safe dimension calculator for PDF-to-JPG exports.
 */
enum class PdfToJpgPreset(
    val label: String,
    val hint: String,
    val targetDpi: Int,
    val jpegQuality: Int
) {
    LOW(
        label = "Low",
        hint = "120 DPI",
        targetDpi = 120,
        jpegQuality = 75
    ),
    MEDIUM(
        label = "Medium",
        hint = "200 DPI",
        targetDpi = 200,
        jpegQuality = 86
    ),
    HIGH(
        label = "High",
        hint = "300 DPI HD",
        targetDpi = 300,
        jpegQuality = 95
    );

    val scaleMultiplier: Float
        get() = targetDpi / PDF_POINTS_PER_INCH

    companion object {
        const val PDF_POINTS_PER_INCH = 72f
    }
}

object PdfToJpgQualitySpec {
    const val STANDARD_MAX_PIXELS: Long = 12_000_000L
    const val STANDARD_MAX_EDGE_PX: Int = 4096

    const val LOW_RAM_MAX_PIXELS: Long = 8_800_000L
    const val LOW_RAM_MAX_EDGE_PX: Int = 3600

    /**
     * Converts PDF page dimensions in points (`72 pt = 1 in`) to target export pixels at
     * [targetDpi], enforcing both a hard megapixel ceiling and a max-side ceiling while
     * preserving exact aspect ratio. Handles zero or negative inputs safely.
     */
    fun computeSafeExportSize(
        pageWidthPt: Int,
        pageHeightPt: Int,
        targetDpi: Int,
        isLowRamDevice: Boolean
    ): Pair<Int, Int> {
        val safeW = pageWidthPt.coerceAtLeast(1)
        val safeH = pageHeightPt.coerceAtLeast(1)
        val safeDpi = targetDpi.coerceAtLeast(1)

        val maxPixels = if (isLowRamDevice) LOW_RAM_MAX_PIXELS else STANDARD_MAX_PIXELS
        val maxEdgePx = if (isLowRamDevice) LOW_RAM_MAX_EDGE_PX else STANDARD_MAX_EDGE_PX

        val rawW = safeW.toDouble() * safeDpi.toDouble() / PdfToJpgPreset.PDF_POINTS_PER_INCH.toDouble()
        val rawH = safeH.toDouble() * safeDpi.toDouble() / PdfToJpgPreset.PDF_POINTS_PER_INCH.toDouble()

        val longestEdge = maxOf(rawW, rawH)
        val edgeScale = if (longestEdge > maxEdgePx) maxEdgePx.toDouble() / longestEdge else 1.0

        val rawPixels = rawW * rawH
        val pixelScale = if (rawPixels > maxPixels.toDouble()) {
            sqrt(maxPixels.toDouble() / rawPixels)
        } else {
            1.0
        }

        val scale = min(edgeScale, pixelScale)
        val outW = (rawW * scale).roundToInt().coerceIn(1, maxEdgePx)
        val outH = (rawH * scale).roundToInt().coerceIn(1, maxEdgePx)
        return outW to outH
    }
}
