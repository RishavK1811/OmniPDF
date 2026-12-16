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
}
