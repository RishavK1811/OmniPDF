package com.offlinepdf.app.ui.tools.scanner

import com.offlinepdf.app.data.engine.ScanCorners
import com.offlinepdf.app.domain.model.NormalizedPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DocumentScannerCropMathTest {

    @Test
    fun `computeFitRectBounds handles portrait pillarbox, landscape letterbox, and invalid inputs`() {
        // Portrait image (1000x2000) inside square container (1000x1000) -> width 500 centered horizontally
        val pillar = computeFitRectBounds(1000f, 1000f, 1000f, 2000f)
        assertEquals(250f, pillar.left, 0.01f)
        assertEquals(0f, pillar.top, 0.01f)
        assertEquals(750f, pillar.right, 0.01f)
        assertEquals(1000f, pillar.bottom, 0.01f)

        // Landscape image (2000x1000) inside square container (1000x1000) -> height 500 centered vertically
        val letter = computeFitRectBounds(1000f, 1000f, 2000f, 1000f)
        assertEquals(0f, letter.left, 0.01f)
        assertEquals(250f, letter.top, 0.01f)
        assertEquals(1000f, letter.right, 0.01f)
        assertEquals(750f, letter.bottom, 0.01f)

        // Invalid / non-finite dimensions remain finite and positive
        val fallback = computeFitRectBounds(Float.NaN, 500f, 0f, Float.POSITIVE_INFINITY)
        assertTrue(fallback.left.isFinite() && fallback.top.isFinite())
        assertTrue(fallback.width >= 1f && fallback.height >= 1f)
    }

    @Test
    fun `mapTouchToNormalizedPoint maps relative to letterboxed rect and clamps finite edges`() {
        val rect = computeFitRectBounds(1000f, 1000f, 2000f, 1000f) // y in [250..750]
        val center = mapTouchToNormalizedPoint(500f, 500f, rect)
        assertEquals(0.5f, center.x, 0.001f)
        assertEquals(0.5f, center.y, 0.001f)

        // Touch in top letterbox bar clamps cleanly to y=0f
        val topOut = mapTouchToNormalizedPoint(200f, 100f, rect)
        assertEquals(0.2f, topOut.x, 0.001f)
        assertEquals(0f, topOut.y, 0.001f)

        // Touch past bottom-right clamps cleanly to (1f, 1f)
        val brOut = mapTouchToNormalizedPoint(1400f, 950f, rect)
        assertEquals(1f, brOut.x, 0.001f)
        assertEquals(1f, brOut.y, 0.001f)

        // Non-finite touches map safely to finite values in [0..1]
        val nanPt = mapTouchToNormalizedPoint(Float.NaN, Float.POSITIVE_INFINITY, rect)
        assertTrue(nanPt.x.isFinite() && nanPt.y.isFinite())
        assertEquals(0f, nanPt.x, 0.001f)
        assertEquals(0f, nanPt.y, 0.001f)
    }

    @Test
    fun `moveCornerSmoothly slides along axis instead of freezing or crossing opposite corners`() {
        val start = ScanCorners(
            topLeft = NormalizedPoint(0.10f, 0.10f),
            topRight = NormalizedPoint(0.90f, 0.10f),
            bottomRight = NormalizedPoint(0.90f, 0.90f),
            bottomLeft = NormalizedPoint(0.10f, 0.90f)
        )

        // Drag top-left far past top-right X while moving Y within the convex region -> X clamps, Y still moves!
        val tlMoved = moveCornerSmoothly(start, cornerIndex = 0, rawX = 0.98f, rawY = 0.15f)
        assertTrue(tlMoved.isValidConvexQuad())
        assertEquals(0.90f - MIN_CROP_SPAN, tlMoved.topLeft.x, 0.001f)
        assertEquals(0.15f, tlMoved.topLeft.y, 0.001f)

        // Drag top-left across the BL-TR diagonal (x + y >= 1.0 would be concave) -> stays convex and slides on X axis
        val tlDiagonal = moveCornerSmoothly(start, cornerIndex = 0, rawX = 0.98f, rawY = 0.30f)
        assertTrue(tlDiagonal.isValidConvexQuad())
        assertEquals(0.90f - MIN_CROP_SPAN, tlDiagonal.topLeft.x, 0.001f)
        assertEquals(0.10f, tlDiagonal.topLeft.y, 0.001f)

        // Drag bottom-right left of bottom-left X while staying outside TR-BL diagonal -> X clamps, Y still moves!
        val brMoved = moveCornerSmoothly(start, cornerIndex = 2, rawX = 0.01f, rawY = 0.85f)
        assertTrue(brMoved.isValidConvexQuad())
        assertEquals(0.10f + MIN_CROP_SPAN, brMoved.bottomRight.x, 0.001f)
        assertEquals(0.85f, brMoved.bottomRight.y, 0.001f)

        // Drag bottom-right across TR-BL diagonal into concave region -> stays convex and slides on X axis
        val brDiagonal = moveCornerSmoothly(start, cornerIndex = 2, rawX = 0.01f, rawY = 0.02f)
        assertTrue(brDiagonal.isValidConvexQuad())
        assertEquals(0.10f + MIN_CROP_SPAN, brDiagonal.bottomRight.x, 0.001f)
        assertEquals(0.90f, brDiagonal.bottomRight.y, 0.001f)

        // Drag top-right with NaN/Infinity stays finite and valid
        val nanMove = moveCornerSmoothly(start, cornerIndex = 1, rawX = Float.NaN, rawY = Float.NEGATIVE_INFINITY)
        assertTrue(nanMove.isValidConvexQuad())
        assertTrue(nanMove.topRight.x.isFinite() && nanMove.topRight.y.isFinite())

        // Drag bottom-left to outer edge reaches (0f, 1f) cleanly
        val blEdge = moveCornerSmoothly(start, cornerIndex = 3, rawX = -0.2f, rawY = 1.3f)
        assertTrue(blEdge.isValidConvexQuad())
        assertEquals(0f, blEdge.bottomLeft.x, 0.001f)
        assertEquals(1f, blEdge.bottomLeft.y, 0.001f)
    }
}
