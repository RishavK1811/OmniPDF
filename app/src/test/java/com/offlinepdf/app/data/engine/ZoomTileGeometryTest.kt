package com.offlinepdf.app.data.engine

import android.graphics.Bitmap
import androidx.core.graphics.createBitmap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ZoomTileGeometryTest {

    @Test
    fun `computeVisiblePageRegion stays strictly clamped in 0 to 1 across 1x to 6x and edge panning`() {
        val viewportW = 1080f
        val viewportH = 2200f
        val pageW = 1032f
        val pageH = 1460f
        val scales = listOf(1.0f, 2.0f, 4.0f, 6.0f)

        for (scale in scales) {
            val maxX = ((viewportW * (scale - 1f)) / 2f).coerceAtLeast(0f)
            val maxY = ((viewportH * (scale - 1f)) / 2f).coerceAtLeast(0f)
            val offsets = listOf(
                0f to 0f,
                maxX to maxY,
                -maxX to maxY,
                maxX to -maxY,
                -maxX to -maxY,
                (maxX * 2f) to (-maxY * 2f)
            )
            for ((ox, oy) in offsets) {
                val region = ZoomTileGeometry.computeVisiblePageRegion(
                    scale = scale,
                    offsetX = ox,
                    offsetY = oy,
                    viewportWidthPx = viewportW,
                    viewportHeightPx = viewportH,
                    pageDisplayWidthPx = pageW,
                    pageDisplayHeightPx = pageH,
                    overscanFraction = 0.12f
                )
                assertTrue("left out of bounds: $region", region.left in 0f..1f)
                assertTrue("top out of bounds: $region", region.top in 0f..1f)
                assertTrue("right out of bounds: $region", region.right in 0f..1f)
                assertTrue("bottom out of bounds: $region", region.bottom in 0f..1f)
                assertTrue("right <= left: $region", region.right > region.left)
                assertTrue("bottom <= top: $region", region.bottom > region.top)
            }
        }

        val fullAt1x = ZoomTileGeometry.computeVisiblePageRegion(
            scale = 1.0f,
            offsetX = 0f,
            offsetY = 0f,
            viewportWidthPx = viewportW,
            viewportHeightPx = viewportH,
            pageDisplayWidthPx = pageW,
            pageDisplayHeightPx = pageH,
            overscanFraction = 0f
        )
        assertEquals(0f, fullAt1x.left, 1e-4f)
        assertEquals(0f, fullAt1x.top, 1e-4f)
        assertEquals(1f, fullAt1x.right, 1e-4f)
        assertEquals(1f, fullAt1x.bottom, 1e-4f)

        // Centered 4x zoom narrows visible span accurately around center.
        val centerAt4x = ZoomTileGeometry.computeVisiblePageRegion(
            scale = 4.0f,
            offsetX = 0f,
            offsetY = 0f,
            viewportWidthPx = 1000f,
            viewportHeightPx = 1000f,
            pageDisplayWidthPx = 1000f,
            pageDisplayHeightPx = 1000f,
            overscanFraction = 0f
        )
        assertEquals(0.375f, centerAt4x.left, 1e-4f)
        assertEquals(0.375f, centerAt4x.top, 1e-4f)
        assertEquals(0.625f, centerAt4x.right, 1e-4f)
        assertEquals(0.625f, centerAt4x.bottom, 1e-4f)
    }

    @Test
    fun `buildTileRenderMatrix maps region corners accurately with zero aspect distortion`() {
        val pageWidthPt = 595
        val pageHeightPt = 842
        val region = NormalizedPageRect(left = 0.25f, top = 0.20f, right = 0.75f, bottom = 0.60f)
        val (outW, outH) = ZoomTileGeometry.computeTileBitmapDimensions(
            pageWidthPt = pageWidthPt,
            pageHeightPt = pageHeightPt,
            region = region,
            maxTileDimensionPx = 1920
        )
        assertTrue(maxOf(outW, outH) == 1920)
        assertTrue(minOf(outW, outH) >= ZoomTileGeometry.MIN_TILE_DIMENSION_PX)

        val matrix = ZoomTileGeometry.buildTileRenderMatrix(
            pageWidthPt = pageWidthPt,
            pageHeightPt = pageHeightPt,
            region = region,
            outputWidthPx = outW,
            outputHeightPx = outH
        )

        val pts = floatArrayOf(
            region.left * pageWidthPt, region.top * pageHeightPt,
            region.right * pageWidthPt, region.bottom * pageHeightPt,
            region.right * pageWidthPt, region.top * pageHeightPt,
            region.left * pageWidthPt, region.bottom * pageHeightPt
        )
        matrix.mapPoints(pts)

        assertEquals(0f, pts[0], 0.5f)
        assertEquals(0f, pts[1], 0.5f)
        assertEquals(outW.toFloat(), pts[2], 0.5f)
        assertEquals(outH.toFloat(), pts[3], 0.5f)
        assertEquals(outW.toFloat(), pts[4], 0.5f)
        assertEquals(0f, pts[5], 0.5f)
        assertEquals(0f, pts[6], 0.5f)
        assertEquals(outH.toFloat(), pts[7], 0.5f)

        val regionAspect = (region.width * pageWidthPt) / (region.height * pageHeightPt)
        val outputAspect = outW.toFloat() / outH.toFloat()
        assertEquals(regionAspect, outputAspect, 0.01f)
    }

    @Test
    fun `shouldRefreshZoomTile prevents reload loops inside overscan and refreshes outside`() {
        val tileBitmap = createBitmap(256, 256, Bitmap.Config.RGB_565)
        val tile = ZoomTileState(
            pageIndex = 2,
            region = NormalizedPageRect(left = 0.20f, top = 0.20f, right = 0.80f, bottom = 0.80f),
            scale = 3.0f,
            bitmap = tileBitmap
        )

        // Null tile always triggers render.
        assertTrue(
            ZoomTileGeometry.shouldRefreshZoomTile(
                currentTile = null,
                targetPage = 2,
                targetScale = 3.0f,
                visibleRegion = NormalizedPageRect(0.30f, 0.30f, 0.70f, 0.70f)
            )
        )

        // Panning within overscan with small scale jitter (< 12%) MUST return false.
        assertFalse(
            ZoomTileGeometry.shouldRefreshZoomTile(
                currentTile = tile,
                targetPage = 2,
                targetScale = 3.30f, // 10% delta
                visibleRegion = NormalizedPageRect(0.24f, 0.25f, 0.76f, 0.78f)
            )
        )

        // Exact same region/scale MUST return false (mathematically blocks infinite loops).
        assertFalse(
            ZoomTileGeometry.shouldRefreshZoomTile(
                currentTile = tile,
                targetPage = 2,
                targetScale = 3.0f,
                visibleRegion = tile.region
            )
        )

        // Panning outside overscan MUST return true.
        assertTrue(
            ZoomTileGeometry.shouldRefreshZoomTile(
                currentTile = tile,
                targetPage = 2,
                targetScale = 3.0f,
                visibleRegion = NormalizedPageRect(0.10f, 0.25f, 0.65f, 0.75f)
            )
        )

        // Significant zoom change (>= 12%) MUST return true.
        assertTrue(
            ZoomTileGeometry.shouldRefreshZoomTile(
                currentTile = tile,
                targetPage = 2,
                targetScale = 3.40f, // 13.3% delta
                visibleRegion = NormalizedPageRect(0.30f, 0.30f, 0.70f, 0.70f)
            )
        )

        // Page change MUST return true.
        assertTrue(
            ZoomTileGeometry.shouldRefreshZoomTile(
                currentTile = tile,
                targetPage = 3,
                targetScale = 3.0f,
                visibleRegion = NormalizedPageRect(0.30f, 0.30f, 0.70f, 0.70f)
            )
        )
    }
}
