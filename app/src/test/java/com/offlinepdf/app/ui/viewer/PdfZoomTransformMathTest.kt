package com.offlinepdf.app.ui.viewer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfZoomTransformMathTest {

    @Test
    fun `pinching out from 1x smoothly increases scale without clamping back to 1x`() {
        val smallStep = PdfZoomTransformMath.applyTransform(
            currentScale = 1.0f,
            currentOffsetX = 0f,
            currentOffsetY = 0f,
            zoomChange = 1.005f,
            panChangeX = 0f,
            panChangeY = 0f,
            centroidX = 500f,
            centroidY = 1000f,
            viewportWidth = 1000,
            viewportHeight = 2000
        )
        assertEquals(1.005f, smallStep.scale, 1e-4f)
        assertEquals(0f, smallStep.offsetX, 1e-4f)
        assertEquals(0f, smallStep.offsetY, 1e-4f)

        val continuedPinch = PdfZoomTransformMath.applyTransform(
            currentScale = smallStep.scale,
            currentOffsetX = smallStep.offsetX,
            currentOffsetY = smallStep.offsetY,
            zoomChange = 1.25f,
            panChangeX = 0f,
            panChangeY = 0f,
            centroidX = 300f,
            centroidY = 600f,
            viewportWidth = 1000,
            viewportHeight = 2000
        )
        assertTrue(continuedPinch.scale > 1.25f)
        assertEquals(1.005f * 1.25f, continuedPinch.scale, 1e-4f)
        // Off-center centroid (300, 600) relative to center (500, 1000) shifts content down-right.
        assertTrue(continuedPinch.offsetX > 0f)
        assertTrue(continuedPinch.offsetY > 0f)
    }

    @Test
    fun `zooming back to 1x resets offset to zero and settleAfterGesture snaps lingering scale`() {
        val zoomedOut = PdfZoomTransformMath.applyTransform(
            currentScale = 2.0f,
            currentOffsetX = 350f,
            currentOffsetY = -600f,
            zoomChange = 0.4f, // 0.8 -> clamped to 1.0
            panChangeX = 40f,
            panChangeY = -80f,
            centroidX = 200f,
            centroidY = 400f,
            viewportWidth = 1000,
            viewportHeight = 2000
        )
        assertEquals(1.0f, zoomedOut.scale, 1e-4f)
        assertEquals(0f, zoomedOut.offsetX, 1e-4f)
        assertEquals(0f, zoomedOut.offsetY, 1e-4f)

        val settled = PdfZoomTransformMath.settleAfterGesture(
            scale = 1.005f,
            offsetX = 12f,
            offsetY = -24f
        )
        assertEquals(1.0f, settled.scale, 1e-4f)
        assertEquals(0f, settled.offsetX, 1e-4f)
        assertEquals(0f, settled.offsetY, 1e-4f)

        val kept = PdfZoomTransformMath.settleAfterGesture(
            scale = 1.8f,
            offsetX = 120f,
            offsetY = -240f
        )
        assertEquals(1.8f, kept.scale, 1e-4f)
        assertEquals(120f, kept.offsetX, 1e-4f)
        assertEquals(-240f, kept.offsetY, 1e-4f)
    }

    @Test
    fun `focal point zoom keeps content point under centroid stationary`() {
        val viewportW = 1000
        val viewportH = 2000
        val centerX = viewportW / 2f
        val centerY = viewportH / 2f
        val centroidX = 250f
        val centroidY = 1400f
        val oldScale = 1.5f
        val oldOffsetX = -100f
        val oldOffsetY = 80f

        val next = PdfZoomTransformMath.applyTransform(
            currentScale = oldScale,
            currentOffsetX = oldOffsetX,
            currentOffsetY = oldOffsetY,
            zoomChange = 2.0f,
            panChangeX = 0f,
            panChangeY = 0f,
            centroidX = centroidX,
            centroidY = centroidY,
            viewportWidth = viewportW,
            viewportHeight = viewportH
        )

        val localX = (centroidX - centerX - oldOffsetX) / oldScale + centerX
        val localY = (centroidY - centerY - oldOffsetY) / oldScale + centerY
        val screenAfterX = centerX + (localX - centerX) * next.scale + next.offsetX
        val screenAfterY = centerY + (localY - centerY) * next.scale + next.offsetY
        assertEquals(centroidX, screenAfterX, 0.01f)
        assertEquals(centroidY, screenAfterY, 0.01f)
    }

    @Test
    fun `pan offsets stay strictly within valid bounds for zoomed pages`() {
        val viewportW = 1000
        val viewportH = 2000

        // At 2x zoom: maxX = 1000 * 1 / 2 = 500, maxY = 2000 * 1 / 2 = 1000
        val clamped2x = PdfZoomTransformMath.applyTransform(
            currentScale = 2.0f,
            currentOffsetX = 450f,
            currentOffsetY = -900f,
            zoomChange = 1.0f,
            panChangeX = 300f,
            panChangeY = -500f,
            centroidX = Float.NaN,
            centroidY = Float.NaN,
            viewportWidth = viewportW,
            viewportHeight = viewportH
        )
        assertEquals(2.0f, clamped2x.scale, 1e-4f)
        assertEquals(500f, clamped2x.offsetX, 1e-4f)
        assertEquals(-1000f, clamped2x.offsetY, 1e-4f)

        // At 5x zoom: maxX = 2000, maxY = 4000
        val (x5, y5) = PdfZoomTransformMath.clampPanOffset(
            offsetX = -9999f,
            offsetY = 9999f,
            scale = 5.0f,
            viewportWidth = viewportW,
            viewportHeight = viewportH
        )
        assertEquals(-2000f, x5, 1e-4f)
        assertEquals(4000f, y5, 1e-4f)

        // Clamps max scale cleanly and rejects NaN/Infinite inputs without crashing.
        val maxAndNan = PdfZoomTransformMath.applyTransform(
            currentScale = 4.0f,
            currentOffsetX = Float.NaN,
            currentOffsetY = Float.POSITIVE_INFINITY,
            zoomChange = 10.0f,
            panChangeX = Float.NaN,
            panChangeY = 100f,
            centroidX = Float.NaN,
            centroidY = Float.NaN,
            viewportWidth = viewportW,
            viewportHeight = viewportH
        )
        assertEquals(PdfZoomTransformMath.MAX_ZOOM_SCALE, maxAndNan.scale, 1e-4f)
        assertTrue(maxAndNan.offsetX.isFinite() && maxAndNan.offsetY.isFinite())
    }
}
