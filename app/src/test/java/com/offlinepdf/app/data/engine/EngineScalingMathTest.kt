package com.offlinepdf.app.data.engine

import com.offlinepdf.app.domain.model.RenderScale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EngineScalingMathTest {

    @Test
    fun `calculateRenderDimensions scales A4 and clamps oversized pages to 3000px`() {
        val (stdW, stdH) = NativePdfRenderEngine.calculateRenderDimensions(
            pageWidthPt = 595,
            pageHeightPt = 842,
            scaleMultiplier = RenderScale.STANDARD.multiplier
        )
        assertEquals(1653, stdW)
        assertEquals(2339, stdH)

        val (clampedW, clampedH) = NativePdfRenderEngine.calculateRenderDimensions(
            pageWidthPt = 1200,
            pageHeightPt = 1600,
            scaleMultiplier = RenderScale.HIGH_HD.multiplier
        )
        assertEquals(2250, clampedW)
        assertEquals(3000, clampedH)
        assertTrue(maxOf(clampedW, clampedH) <= NativePdfRenderEngine.MAX_RENDER_EDGE_PX)
    }

    @Test
    fun `calculateScaledDimensions preserves aspect ratio and skips small images`() {
        assertNull(PdfCompressionEngine.calculateScaledDimensions(800, 600, 900))
        assertNull(PdfCompressionEngine.calculateScaledDimensions(900, 900, 900))

        val scaled = PdfCompressionEngine.calculateScaledDimensions(4000, 3000, 1280)
        assertEquals(1280 to 960, scaled)
    }
}
