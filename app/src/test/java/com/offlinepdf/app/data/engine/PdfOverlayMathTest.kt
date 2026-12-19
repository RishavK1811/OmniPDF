package com.offlinepdf.app.data.engine

import com.offlinepdf.app.domain.model.PageNumberConfig
import com.offlinepdf.app.domain.model.PageNumberPosition
import com.offlinepdf.app.domain.model.WatermarkConfig
import com.offlinepdf.app.domain.model.WatermarkPosition
import org.junit.Assert.assertEquals
import org.junit.Test

class PdfOverlayMathTest {

    @Test
    fun `PageNumberConfig formats labels with and without total pages`() {
        val withTotal = PageNumberConfig(
            position = PageNumberPosition.BOTTOM_CENTER,
            startNumber = 1,
            includeTotalPages = true
        )
        assertEquals("1 / 12", withTotal.formatLabel(pageIndex = 0, totalPages = 12))
        assertEquals("12 / 12", withTotal.formatLabel(pageIndex = 11, totalPages = 12))

        val customStartNoTotal = PageNumberConfig(
            position = PageNumberPosition.BOTTOM_RIGHT,
            startNumber = 5,
            includeTotalPages = false
        )
        assertEquals("5", customStartNoTotal.formatLabel(pageIndex = 0, totalPages = 10))
        assertEquals("8", customStartNoTotal.formatLabel(pageIndex = 3, totalPages = 10))
    }

    @Test
    fun `WatermarkConfig clamps opacity and fontSize to safe bounds`() {
        assertEquals(0.05f, WatermarkConfig(text = "DRAFT", opacity = 0f).clampedOpacity, 0.0001f)
        assertEquals(0.05f, WatermarkConfig(text = "DRAFT", opacity = -1f).clampedOpacity, 0.0001f)
        assertEquals(0.9f, WatermarkConfig(text = "DRAFT", opacity = 1.5f).clampedOpacity, 0.0001f)
        assertEquals(0.25f, WatermarkConfig(text = "DRAFT").clampedOpacity, 0.0001f)

        assertEquals(8f, WatermarkConfig(text = "DRAFT", fontSize = 2f).clampedFontSize, 0.0001f)
        assertEquals(144f, WatermarkConfig(text = "DRAFT", fontSize = 300f).clampedFontSize, 0.0001f)
        assertEquals(44f, WatermarkConfig(text = "DRAFT").clampedFontSize, 0.0001f)
    }

    @Test
    fun `watermark center, header, footer, and RGB extraction compute expected coordinates`() {
        val rgb = PdfOverlayEngine.extractRgb(0xFF38BDF8.toInt())
        assertEquals(0x38, rgb.red)
        assertEquals(0xBD, rgb.green)
        assertEquals(0xF8, rgb.blue)

        val center = PdfOverlayEngine.calculateDiagonalCenter(pageWidth = 595f, pageHeight = 842f)
        assertEquals(297.5f, center.x, 0.01f)
        assertEquals(421f, center.y, 0.01f)

        val offset = PdfOverlayEngine.calculateCenteredTextOffset(textWidth = 200f, fontSize = 40f)
        assertEquals(-100f, offset.x, 0.01f)
        assertEquals(-14f, offset.y, 0.01f)

        val header = PdfOverlayEngine.calculateWatermarkOrigin(
            position = WatermarkPosition.TOP_HEADER,
            pageWidth = 600f,
            pageHeight = 800f,
            textWidth = 120f,
            fontSize = 20f
        )
        assertEquals(240f, header.x, 0.01f)
        assertEquals(756f, header.y, 0.01f)

        val footerNoPageNum = PdfOverlayEngine.calculateWatermarkOrigin(
            position = WatermarkPosition.BOTTOM_FOOTER,
            pageWidth = 600f,
            pageHeight = 800f,
            textWidth = 120f,
            fontSize = 20f,
            hasBottomPageNumbers = false
        )
        assertEquals(240f, footerNoPageNum.x, 0.01f)
        assertEquals(24f, footerNoPageNum.y, 0.01f)

        val footerWithPageNum = PdfOverlayEngine.calculateWatermarkOrigin(
            position = WatermarkPosition.BOTTOM_FOOTER,
            pageWidth = 600f,
            pageHeight = 800f,
            textWidth = 120f,
            fontSize = 20f,
            hasBottomPageNumbers = true
        )
        assertEquals(48f, footerWithPageNum.y, 0.01f)
    }

    @Test
    fun `page number coordinates center and right-align cleanly`() {
        val centered = PdfOverlayEngine.calculatePageNumberOrigin(
            position = PageNumberPosition.BOTTOM_CENTER,
            pageWidth = 595f,
            textWidth = 35f
        )
        assertEquals(280f, centered.x, 0.01f)
        assertEquals(24f, centered.y, 0.01f)

        val rightAligned = PdfOverlayEngine.calculatePageNumberOrigin(
            position = PageNumberPosition.BOTTOM_RIGHT,
            pageWidth = 595f,
            textWidth = 35f
        )
        assertEquals(528f, rightAligned.x, 0.01f)
        assertEquals(24f, rightAligned.y, 0.01f)
    }

    @Test
    fun `WatermarkConfig clamps angleDegrees to safe bounds`() {
        assertEquals(-45f, WatermarkConfig(text = "KYC").clampedAngleDegrees, 0.0001f)
        assertEquals(-60f, WatermarkConfig(text = "KYC", angleDegrees = -120f).clampedAngleDegrees, 0.0001f)
        assertEquals(60f, WatermarkConfig(text = "KYC", angleDegrees = 95f).clampedAngleDegrees, 0.0001f)
        assertEquals(30f, WatermarkConfig(text = "KYC", angleDegrees = 30f).clampedAngleDegrees, 0.0001f)
    }

    @Test
    fun `parsePageIndices handles blank, ranges, reversed ranges, smart dashes, and bounds`() {
        assertEquals(setOf(0, 1, 2, 3), PdfOverlayEngine.parsePageIndices("", totalPages = 4))
        assertEquals(setOf(0, 1, 2, 3), PdfOverlayEngine.parsePageIndices("   ", totalPages = 4))
        assertEquals(setOf(0, 1, 2, 4), PdfOverlayEngine.parsePageIndices("1-3, 5", totalPages = 5))
        assertEquals(setOf(0, 1, 2), PdfOverlayEngine.parsePageIndices("3-1", totalPages = 5))
        assertEquals(setOf(1, 2), PdfOverlayEngine.parsePageIndices("2–3", totalPages = 5))
        assertEquals(setOf(0, 1, 2), PdfOverlayEngine.parsePageIndices("1-99", totalPages = 3))
        assertEquals(emptySet<Int>(), PdfOverlayEngine.parsePageIndices("99", totalPages = 3))
        assertEquals(emptySet<Int>(), PdfOverlayEngine.parsePageIndices("abc", totalPages = 3))
        assertEquals(emptySet<Int>(), PdfOverlayEngine.parsePageIndices("1-2", totalPages = 0))
    }

    @Test
    fun `sanitizeWatermarkText normalizes smart punctuation and strips unsupported chars`() {
        assertEquals(
            "FOR BANK KYC - 19 DEC 2026",
            PdfOverlayEngine.sanitizeWatermarkText("FOR BANK KYC \u2013 19 DEC 2026")
        )
        assertEquals(
            "\"Self-Attested\" 'Copy'...",
            PdfOverlayEngine.sanitizeWatermarkText("\u201CSelf\u2014Attested\u201D \u2018Copy\u2019\u2026")
        )
        assertEquals(
            "CONFIDENTIAL",
            PdfOverlayEngine.sanitizeWatermarkText("  CONFIDENTIAL \uD83D\uDD12\n\t  ")
        )
        assertEquals(
            "A - B",
            PdfOverlayEngine.sanitizeWatermarkText("A \u2022 B")
        )
    }

    @Test
    fun `visualPageDimensions swaps axes on 90 and 270 degree rotations`() {
        assertEquals(595f to 842f, PdfOverlayEngine.visualPageDimensions(595f, 842f, 0))
        assertEquals(842f to 595f, PdfOverlayEngine.visualPageDimensions(595f, 842f, 90))
        assertEquals(595f to 842f, PdfOverlayEngine.visualPageDimensions(595f, 842f, 180))
        assertEquals(842f to 595f, PdfOverlayEngine.visualPageDimensions(595f, 842f, 270))
        assertEquals(842f to 595f, PdfOverlayEngine.visualPageDimensions(595f, 842f, -90))
    }
}
