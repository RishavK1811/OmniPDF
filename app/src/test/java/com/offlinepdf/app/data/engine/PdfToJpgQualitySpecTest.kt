package com.offlinepdf.app.data.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class PdfToJpgQualitySpecTest {

    @Test
    fun `standard A4 produces exact calibrated dimensions across LOW, MEDIUM, and HIGH`() {
        val (lowW, lowH) = PdfToJpgQualitySpec.computeSafeExportSize(
            pageWidthPt = 595,
            pageHeightPt = 842,
            targetDpi = PdfToJpgPreset.LOW.targetDpi,
            isLowRamDevice = false
        )
        assertEquals(992, lowW)
        assertEquals(1403, lowH)

        val (medW, medH) = PdfToJpgQualitySpec.computeSafeExportSize(
            pageWidthPt = 595,
            pageHeightPt = 842,
            targetDpi = PdfToJpgPreset.MEDIUM.targetDpi,
            isLowRamDevice = false
        )
        assertEquals(1653, medW)
        assertEquals(2339, medH)

        val (highW, highH) = PdfToJpgQualitySpec.computeSafeExportSize(
            pageWidthPt = 595,
            pageHeightPt = 842,
            targetDpi = PdfToJpgPreset.HIGH.targetDpi,
            isLowRamDevice = false
        )
        assertEquals(2479, highW)
        assertEquals(3508, highH)

        // Full A4 at 300 DPI also fits unscaled inside the low-RAM safety cap (~8.7 MP <= 8.8 MP).
        val (lowRamHighW, lowRamHighH) = PdfToJpgQualitySpec.computeSafeExportSize(
            pageWidthPt = 595,
            pageHeightPt = 842,
            targetDpi = PdfToJpgPreset.HIGH.targetDpi,
            isLowRamDevice = true
        )
        assertEquals(2479, lowRamHighW)
        assertEquals(3508, lowRamHighH)
    }

    @Test
    fun `presets strictly increase in DPI, scale, and JPEG quality`() {
        assertEquals(120, PdfToJpgPreset.LOW.targetDpi)
        assertEquals(200, PdfToJpgPreset.MEDIUM.targetDpi)
        assertEquals(300, PdfToJpgPreset.HIGH.targetDpi)

        assertTrue(PdfToJpgPreset.LOW.targetDpi < PdfToJpgPreset.MEDIUM.targetDpi)
        assertTrue(PdfToJpgPreset.MEDIUM.targetDpi < PdfToJpgPreset.HIGH.targetDpi)

        assertTrue(PdfToJpgPreset.LOW.scaleMultiplier < PdfToJpgPreset.MEDIUM.scaleMultiplier)
        assertTrue(PdfToJpgPreset.MEDIUM.scaleMultiplier < PdfToJpgPreset.HIGH.scaleMultiplier)

        assertEquals(75, PdfToJpgPreset.LOW.jpegQuality)
        assertEquals(86, PdfToJpgPreset.MEDIUM.jpegQuality)
        assertEquals(95, PdfToJpgPreset.HIGH.jpegQuality)

        assertTrue(PdfToJpgPreset.LOW.jpegQuality < PdfToJpgPreset.MEDIUM.jpegQuality)
        assertTrue(PdfToJpgPreset.MEDIUM.jpegQuality < PdfToJpgPreset.HIGH.jpegQuality)
    }

    @Test
    fun `giant poster page is proportionally downscaled within safe caps on standard and low-RAM devices`() {
        val posterW = 2400
        val posterH = 3600
        val expectedAspect = posterW.toDouble() / posterH.toDouble()

        val (stdW, stdH) = PdfToJpgQualitySpec.computeSafeExportSize(
            pageWidthPt = posterW,
            pageHeightPt = posterH,
            targetDpi = PdfToJpgPreset.HIGH.targetDpi,
            isLowRamDevice = false
        )
        assertTrue(maxOf(stdW, stdH) <= PdfToJpgQualitySpec.STANDARD_MAX_EDGE_PX)
        assertTrue(stdW.toLong() * stdH.toLong() <= PdfToJpgQualitySpec.STANDARD_MAX_PIXELS)
        assertTrue(abs((stdW.toDouble() / stdH.toDouble()) - expectedAspect) < 0.01)

        val (lowW, lowH) = PdfToJpgQualitySpec.computeSafeExportSize(
            pageWidthPt = posterW,
            pageHeightPt = posterH,
            targetDpi = PdfToJpgPreset.HIGH.targetDpi,
            isLowRamDevice = true
        )
        assertTrue(maxOf(lowW, lowH) <= PdfToJpgQualitySpec.LOW_RAM_MAX_EDGE_PX)
        assertTrue(lowW.toLong() * lowH.toLong() <= PdfToJpgQualitySpec.LOW_RAM_MAX_PIXELS)
        assertTrue(abs((lowW.toDouble() / lowH.toDouble()) - expectedAspect) < 0.01)
        assertTrue(lowW.toLong() * lowH.toLong() <= stdW.toLong() * stdH.toLong())
    }

    @Test
    fun `zero or negative dimensions are handled safely without exceptions`() {
        val (w1, h1) = PdfToJpgQualitySpec.computeSafeExportSize(0, 0, 300, isLowRamDevice = false)
        assertTrue(w1 >= 1 && h1 >= 1)

        val (w2, h2) = PdfToJpgQualitySpec.computeSafeExportSize(-100, -50, 0, isLowRamDevice = true)
        assertTrue(w2 >= 1 && h2 >= 1)
    }
}
