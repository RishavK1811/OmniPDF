package com.offlinepdf.app.data.engine

import com.offlinepdf.app.domain.model.MarginOption
import com.offlinepdf.app.domain.model.PageSizeOption
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageToPdfMathTest {

    @Test
    fun `calculateInSampleSize caps 12MP camera photo at or below 2480px`() {
        val sampleSize = ImageToPdfEngine.calculateInSampleSize(width = 4000, height = 3000)

        assertEquals(2, sampleSize)
        assertTrue(4000 / sampleSize <= 2480)
        assertTrue(3000 / sampleSize <= 2480)
    }

    @Test
    fun `calculateInSampleSize returns power-of-2 across boundary and ultra-high resolutions`() {
        assertEquals(1, ImageToPdfEngine.calculateInSampleSize(2480, 1860))
        assertEquals(2, ImageToPdfEngine.calculateInSampleSize(2481, 1860))
        assertEquals(4, ImageToPdfEngine.calculateInSampleSize(4961, 3508))
        assertEquals(4, ImageToPdfEngine.calculateInSampleSize(5000, 4000))
        assertEquals(8, ImageToPdfEngine.calculateInSampleSize(12000, 9000))
        assertEquals(1, ImageToPdfEngine.calculateInSampleSize(0, 1000))
        assertEquals(1, ImageToPdfEngine.calculateInSampleSize(1000, -5))
    }

    @Test
    fun `A4 draw rect preserves aspect ratio and respects margins`() {
        val page = ImageToPdfEngine.calculatePageDimensions(4000, 3000, PageSizeOption.A4)
        assertEquals(595f, page.width, 0.01f)
        assertEquals(842f, page.height, 0.01f)

        val rectNoMargin = ImageToPdfEngine.calculateDrawRect(
            imageWidth = 4000,
            imageHeight = 3000,
            pageWidth = page.width,
            pageHeight = page.height,
            marginPoints = MarginOption.NONE.points
        )
        assertEquals(595f, rectNoMargin.width, 0.01f)
        assertEquals(595f * 0.75f, rectNoMargin.height, 0.01f)
        assertEquals(0f, rectNoMargin.x, 0.01f)
        assertEquals((842f - rectNoMargin.height) / 2f, rectNoMargin.y, 0.01f)

        val rectMediumMargin = ImageToPdfEngine.calculateDrawRect(
            imageWidth = 4000,
            imageHeight = 3000,
            pageWidth = page.width,
            pageHeight = page.height,
            marginPoints = MarginOption.MEDIUM.points
        )
        val expectedWidth = 595f - (2f * 36f)
        assertEquals(expectedWidth, rectMediumMargin.width, 0.01f)
        assertEquals(expectedWidth * 0.75f, rectMediumMargin.height, 0.01f)
        assertEquals(36f, rectMediumMargin.x, 0.01f)
        assertTrue(rectMediumMargin.y >= 36f)
    }

    @Test
    fun `Letter draw rect fits portrait tall image with small margin`() {
        val page = ImageToPdfEngine.calculatePageDimensions(1000, 4000, PageSizeOption.LETTER)
        assertEquals(612f, page.width, 0.01f)
        assertEquals(792f, page.height, 0.01f)

        val rect = ImageToPdfEngine.calculateDrawRect(
            imageWidth = 1000,
            imageHeight = 4000,
            pageWidth = page.width,
            pageHeight = page.height,
            marginPoints = MarginOption.SMALL.points
        )
        val expectedHeight = 792f - (2f * 18f)
        val expectedWidth = expectedHeight / 4f
        assertEquals(expectedHeight, rect.height, 0.01f)
        assertEquals(expectedWidth, rect.width, 0.01f)
        assertEquals(18f, rect.y, 0.01f)
        assertEquals((612f - expectedWidth) / 2f, rect.x, 0.01f)
        assertTrue(rect.x >= 18f)
    }

    @Test
    fun `FIT_TO_IMAGE scales page to image aspect ratio and fills edge to edge without margin`() {
        val landscapePage = ImageToPdfEngine.calculatePageDimensions(
            imageWidth = 4000,
            imageHeight = 3000,
            pageSize = PageSizeOption.FIT_TO_IMAGE
        )
        assertEquals(842f, landscapePage.width, 0.01f)
        assertEquals(631.5f, landscapePage.height, 0.01f)
        assertEquals(4f / 3f, landscapePage.width / landscapePage.height, 0.001f)

        val noMarginRect = ImageToPdfEngine.calculateDrawRect(
            imageWidth = 4000,
            imageHeight = 3000,
            pageWidth = landscapePage.width,
            pageHeight = landscapePage.height,
            marginPoints = MarginOption.NONE.points
        )
        assertEquals(0f, noMarginRect.x, 0.01f)
        assertEquals(0f, noMarginRect.y, 0.01f)
        assertEquals(landscapePage.width, noMarginRect.width, 0.01f)
        assertEquals(landscapePage.height, noMarginRect.height, 0.01f)

        val withMarginRect = ImageToPdfEngine.calculateDrawRect(
            imageWidth = 4000,
            imageHeight = 3000,
            pageWidth = landscapePage.width,
            pageHeight = landscapePage.height,
            marginPoints = MarginOption.MEDIUM.points
        )
        assertTrue(withMarginRect.x >= 36f - 0.01f)
        assertTrue(withMarginRect.y >= 36f - 0.01f)
        assertEquals(4f / 3f, withMarginRect.width / withMarginRect.height, 0.001f)
    }
}
