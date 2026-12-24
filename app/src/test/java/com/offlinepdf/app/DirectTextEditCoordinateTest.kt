package com.offlinepdf.app

import com.offlinepdf.app.data.engine.EditableTextSpan
import com.offlinepdf.app.data.engine.NormalizedRect
import com.offlinepdf.app.data.engine.PdfRect
import com.offlinepdf.app.ui.viewer.DirectTextEditGeometry
import com.offlinepdf.app.ui.viewer.EditOverlayBox
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DirectTextEditCoordinateTest {

    private companion object {
        const val LETTER_WIDTH = 612f
        const val LETTER_HEIGHT = 792f
        const val EPS = 1e-4f
    }

    @Test
    fun `pdfBoundsToNormalized maps standard Letter 0 degrees with Y inversion`() {
        // Box near top-left in PDF space (high Y = near top of page)
        val pdfBounds = PdfRect(left = 72f, bottom = 700f, right = 306f, top = 720f)

        val norm = DirectTextEditGeometry.pdfBoundsToNormalized(
            pdfBounds = pdfBounds,
            mediaBoxWidth = LETTER_WIDTH,
            mediaBoxHeight = LETTER_HEIGHT,
            rotationDegrees = 0
        )

        assertEquals(72f / LETTER_WIDTH, norm.left, EPS)
        assertEquals(306f / LETTER_WIDTH, norm.right, EPS)
        assertEquals(1f - (720f / LETTER_HEIGHT), norm.top, EPS)
        assertEquals(1f - (700f / LETTER_HEIGHT), norm.bottom, EPS)
        assertTrue(norm.top < norm.bottom)
        assertTrue(norm.left < norm.right)
    }

    @Test
    fun `pdfBoundsToNormalized inverts bottom-left and top-left Y accurately`() {
        val bottomEdgePdf = PdfRect(left = 0f, bottom = 0f, right = 612f, top = 79.2f)
        val bottomNorm = DirectTextEditGeometry.pdfBoundsToNormalized(
            pdfBounds = bottomEdgePdf,
            mediaBoxWidth = LETTER_WIDTH,
            mediaBoxHeight = LETTER_HEIGHT
        )
        assertEquals(0.9f, bottomNorm.top, EPS)
        assertEquals(1.0f, bottomNorm.bottom, EPS)

        val topEdgePdf = PdfRect(left = 0f, bottom = 712.8f, right = 612f, top = 792f)
        val topNorm = DirectTextEditGeometry.pdfBoundsToNormalized(
            pdfBounds = topEdgePdf,
            mediaBoxWidth = LETTER_WIDTH,
            mediaBoxHeight = LETTER_HEIGHT
        )
        assertEquals(0.0f, topNorm.top, EPS)
        assertEquals(0.1f, topNorm.bottom, EPS)
    }

    @Test
    fun `pdfBoundsToNormalized handles 90 180 and 270 degree clockwise rotations`() {
        val pdfBounds = PdfRect(left = 100f, bottom = 200f, right = 250f, top = 300f)
        val width = 500f
        val height = 1000f
        val u0 = 100f / width   // 0.2
        val v0 = 200f / height  // 0.2
        val u1 = 250f / width   // 0.5
        val v1 = 300f / height  // 0.3

        // 90° clockwise: inverse of (u=ny, v=nx) -> nx=v, ny=u
        val rot90 = DirectTextEditGeometry.pdfBoundsToNormalized(
            pdfBounds = pdfBounds,
            mediaBoxWidth = width,
            mediaBoxHeight = height,
            rotationDegrees = 90
        )
        assertEquals(v0, rot90.left, EPS)
        assertEquals(u0, rot90.top, EPS)
        assertEquals(v1, rot90.right, EPS)
        assertEquals(u1, rot90.bottom, EPS)

        // 180° clockwise: inverse of (u=1-nx, v=ny) -> nx=1-u, ny=v
        val rot180 = DirectTextEditGeometry.pdfBoundsToNormalized(
            pdfBounds = pdfBounds,
            mediaBoxWidth = width,
            mediaBoxHeight = height,
            rotationDegrees = 180
        )
        assertEquals(1f - u1, rot180.left, EPS)
        assertEquals(v0, rot180.top, EPS)
        assertEquals(1f - u0, rot180.right, EPS)
        assertEquals(v1, rot180.bottom, EPS)

        // 270° clockwise: inverse of (u=1-ny, v=1-nx) -> nx=1-v, ny=1-u
        val rot270 = DirectTextEditGeometry.pdfBoundsToNormalized(
            pdfBounds = pdfBounds,
            mediaBoxWidth = width,
            mediaBoxHeight = height,
            rotationDegrees = 270
        )
        assertEquals(1f - v1, rot270.left, EPS)
        assertEquals(1f - u1, rot270.top, EPS)
        assertEquals(1f - v0, rot270.right, EPS)
        assertEquals(1f - u0, rot270.bottom, EPS)

        // Negative rotation -90° wraps to 270°, 450° wraps to 90°
        val rotNeg90 = DirectTextEditGeometry.pdfBoundsToNormalized(
            pdfBounds = pdfBounds,
            mediaBoxWidth = width,
            mediaBoxHeight = height,
            rotationDegrees = -90
        )
        assertEquals(rot270.left, rotNeg90.left, EPS)
        assertEquals(rot270.top, rotNeg90.top, EPS)
        assertEquals(rot270.right, rotNeg90.right, EPS)
        assertEquals(rot270.bottom, rotNeg90.bottom, EPS)

        val rot450 = DirectTextEditGeometry.pdfBoundsToNormalized(
            pdfBounds = pdfBounds,
            mediaBoxWidth = width,
            mediaBoxHeight = height,
            rotationDegrees = 450
        )
        assertEquals(rot90.left, rot450.left, EPS)
        assertEquals(rot90.top, rot450.top, EPS)
        assertEquals(rot90.right, rot450.right, EPS)
        assertEquals(rot90.bottom, rot450.bottom, EPS)
    }

    @Test
    fun `pdfBoundsToNormalized accounts for non-zero MediaBox and CropBox origin`() {
        val norm = DirectTextEditGeometry.pdfBoundsToNormalized(
            pdfBounds = PdfRect(left = 150f, bottom = 300f, right = 350f, top = 500f),
            mediaBoxWidth = 400f,
            mediaBoxHeight = 800f,
            mediaBoxLowerX = 50f,
            mediaBoxLowerY = 100f,
            rotationDegrees = 0
        )

        assertEquals(0.25f, norm.left, EPS)
        assertEquals(0.75f, norm.right, EPS)
        assertEquals(0.50f, norm.top, EPS)
        assertEquals(0.75f, norm.bottom, EPS)
    }

    @Test
    fun `pdfBoundsToNormalized clamps out-of-range bounds and guards invalid dimensions`() {
        val clamped = DirectTextEditGeometry.pdfBoundsToNormalized(
            pdfBounds = PdfRect(left = -100f, bottom = -50f, right = 900f, top = 1200f),
            mediaBoxWidth = LETTER_WIDTH,
            mediaBoxHeight = LETTER_HEIGHT
        )
        assertEquals(0f, clamped.left, EPS)
        assertEquals(0f, clamped.top, EPS)
        assertEquals(1f, clamped.right, EPS)
        assertEquals(1f, clamped.bottom, EPS)

        val zeroWidth = DirectTextEditGeometry.pdfBoundsToNormalized(
            pdfBounds = PdfRect(10f, 10f, 20f, 20f),
            mediaBoxWidth = 0f,
            mediaBoxHeight = LETTER_HEIGHT
        )
        assertEquals(NormalizedRect(0f, 0f, 0f, 0f), zeroWidth)

        val negativeHeight = DirectTextEditGeometry.pdfBoundsToNormalized(
            pdfBounds = PdfRect(10f, 10f, 20f, 20f),
            mediaBoxWidth = LETTER_WIDTH,
            mediaBoxHeight = -10f
        )
        assertEquals(NormalizedRect(0f, 0f, 0f, 0f), negativeHeight)

        val nanInput = DirectTextEditGeometry.pdfBoundsToNormalized(
            pdfBounds = PdfRect(Float.NaN, 10f, 20f, 20f),
            mediaBoxWidth = LETTER_WIDTH,
            mediaBoxHeight = LETTER_HEIGHT
        )
        assertEquals(NormalizedRect(0f, 0f, 0f, 0f), nanInput)

        val infOrigin = DirectTextEditGeometry.pdfBoundsToNormalized(
            pdfBounds = PdfRect(10f, 10f, 20f, 20f),
            mediaBoxWidth = LETTER_WIDTH,
            mediaBoxHeight = LETTER_HEIGHT,
            mediaBoxLowerX = Float.POSITIVE_INFINITY
        )
        assertEquals(NormalizedRect(0f, 0f, 0f, 0f), infOrigin)
    }

    @Test
    fun `normalizedToPagePixels scales exactly and clamps invalid coordinates`() {
        val box = DirectTextEditGeometry.normalizedToPagePixels(
            rect = NormalizedRect(left = 0.1f, top = 0.2f, right = 0.6f, bottom = 0.5f),
            pageWidthPx = 1000f,
            pageHeightPx = 2000f,
            spanId = "s1"
        )
        assertEquals("s1", box.spanId)
        assertEquals(100f, box.leftPx, EPS)
        assertEquals(400f, box.topPx, EPS)
        assertEquals(600f, box.rightPx, EPS)
        assertEquals(1000f, box.bottomPx, EPS)
        assertEquals(500f, box.widthPx, EPS)
        assertEquals(600f, box.heightPx, EPS)
        assertEquals(300_000f, box.areaPx, EPS)

        val clamped = DirectTextEditGeometry.normalizedToPagePixels(
            rect = NormalizedRect(left = -0.5f, top = 1.4f, right = 1.2f, bottom = 0.3f),
            pageWidthPx = 800f,
            pageHeightPx = 1000f
        )
        assertEquals(0f, clamped.leftPx, EPS)
        assertEquals(800f, clamped.rightPx, EPS)
        assertEquals(300f, clamped.topPx, EPS)
        assertEquals(1000f, clamped.bottomPx, EPS)

        val invalidPage = DirectTextEditGeometry.normalizedToPagePixels(
            rect = NormalizedRect(0.2f, 0.2f, 0.5f, 0.5f),
            pageWidthPx = 0f,
            pageHeightPx = 1000f
        )
        assertEquals(0f, invalidPage.areaPx, EPS)
    }

    @Test
    fun `transformed screen box and inverse match for identity exact-fit container`() {
        val rect = NormalizedRect(left = 0.2f, top = 0.25f, right = 0.7f, bottom = 0.5f)
        val screenBox = DirectTextEditGeometry.normalizedToTransformedScreenBox(
            rect = rect,
            containerWidthPx = 600f,
            containerHeightPx = 800f,
            pageWidthPx = 600f,
            pageHeightPx = 800f,
            scale = 1f,
            panOffsetX = 0f,
            panOffsetY = 0f,
            spanId = "id_span"
        )

        assertEquals("id_span", screenBox.spanId)
        assertEquals(120f, screenBox.leftPx, EPS)
        assertEquals(200f, screenBox.topPx, EPS)
        assertEquals(420f, screenBox.rightPx, EPS)
        assertEquals(400f, screenBox.bottomPx, EPS)

        val topLeftNorm = DirectTextEditGeometry.screenToPageNormalized(
            tapX = screenBox.leftPx,
            tapY = screenBox.topPx,
            containerWidthPx = 600f,
            containerHeightPx = 800f,
            pageWidthPx = 600f,
            pageHeightPx = 800f,
            scale = 1f,
            panOffsetX = 0f,
            panOffsetY = 0f
        )
        assertNotNull(topLeftNorm)
        assertEquals(rect.left, topLeftNorm!!.first, EPS)
        assertEquals(rect.top, topLeftNorm.second, EPS)

        val bottomRightNorm = DirectTextEditGeometry.screenToPageNormalized(
            tapX = screenBox.rightPx,
            tapY = screenBox.bottomPx,
            containerWidthPx = 600f,
            containerHeightPx = 800f,
            pageWidthPx = 600f,
            pageHeightPx = 800f,
            scale = 1f,
            panOffsetX = 0f,
            panOffsetY = 0f
        )
        assertNotNull(bottomRightNorm)
        assertEquals(rect.right, bottomRightNorm!!.first, EPS)
        assertEquals(rect.bottom, bottomRightNorm.second, EPS)
    }

    @Test
    fun `aspect-fit letterboxing inside portrait and landscape containers maps accurately`() {
        val rect = NormalizedRect(left = 0.0f, top = 0.0f, right = 1.0f, bottom = 1.0f)

        // Wide landscape page (1000x500) inside portrait container (1000x2000) -> top/bottom bars of 750px
        val portraitBox = DirectTextEditGeometry.normalizedToTransformedScreenBox(
            rect = rect,
            containerWidthPx = 1000f,
            containerHeightPx = 2000f,
            pageWidthPx = 1000f,
            pageHeightPx = 500f,
            scale = 1f,
            panOffsetX = 0f,
            panOffsetY = 0f
        )
        assertEquals(0f, portraitBox.leftPx, EPS)
        assertEquals(1000f, portraitBox.rightPx, EPS)
        assertEquals(750f, portraitBox.topPx, EPS)
        assertEquals(1250f, portraitBox.bottomPx, EPS)

        // Tap inside top letterbox bar returns null
        assertNull(
            DirectTextEditGeometry.screenToPageNormalized(
                tapX = 500f,
                tapY = 200f,
                containerWidthPx = 1000f,
                containerHeightPx = 2000f,
                pageWidthPx = 1000f,
                pageHeightPx = 500f,
                scale = 1f,
                panOffsetX = 0f,
                panOffsetY = 0f
            )
        )
        // Tap inside bottom letterbox bar returns null
        assertNull(
            DirectTextEditGeometry.screenToPageNormalized(
                tapX = 500f,
                tapY = 1400f,
                containerWidthPx = 1000f,
                containerHeightPx = 2000f,
                pageWidthPx = 1000f,
                pageHeightPx = 500f,
                scale = 1f,
                panOffsetX = 0f,
                panOffsetY = 0f
            )
        )

        // Tall portrait page (500x1000) inside landscape container (2000x1000) -> left/right bars of 750px
        val landscapeBox = DirectTextEditGeometry.normalizedToTransformedScreenBox(
            rect = rect,
            containerWidthPx = 2000f,
            containerHeightPx = 1000f,
            pageWidthPx = 500f,
            pageHeightPx = 1000f,
            scale = 1f,
            panOffsetX = 0f,
            panOffsetY = 0f
        )
        assertEquals(750f, landscapeBox.leftPx, EPS)
        assertEquals(1250f, landscapeBox.rightPx, EPS)
        assertEquals(0f, landscapeBox.topPx, EPS)
        assertEquals(1000f, landscapeBox.bottomPx, EPS)

        // Tap inside left pillarbox bar returns null
        assertNull(
            DirectTextEditGeometry.screenToPageNormalized(
                tapX = 100f,
                tapY = 500f,
                containerWidthPx = 2000f,
                containerHeightPx = 1000f,
                pageWidthPx = 500f,
                pageHeightPx = 1000f,
                scale = 1f,
                panOffsetX = 0f,
                panOffsetY = 0f
            )
        )
    }

    @Test
    fun `zoomed and panned screen transform round-trips accurately`() {
        val rect = NormalizedRect(left = 0.15f, top = 0.30f, right = 0.65f, bottom = 0.42f)
        val containerW = 1080f
        val containerH = 1920f
        val pageW = 612f
        val pageH = 792f
        val scale = 2.5f
        val panX = -140f
        val panY = 220f

        val screenBox = DirectTextEditGeometry.normalizedToTransformedScreenBox(
            rect = rect,
            containerWidthPx = containerW,
            containerHeightPx = containerH,
            pageWidthPx = pageW,
            pageHeightPx = pageH,
            scale = scale,
            panOffsetX = panX,
            panOffsetY = panY
        )

        val centerTapX = (screenBox.leftPx + screenBox.rightPx) / 2f
        val centerTapY = (screenBox.topPx + screenBox.bottomPx) / 2f
        val roundTrippedCenter = DirectTextEditGeometry.screenToPageNormalized(
            tapX = centerTapX,
            tapY = centerTapY,
            containerWidthPx = containerW,
            containerHeightPx = containerH,
            pageWidthPx = pageW,
            pageHeightPx = pageH,
            scale = scale,
            panOffsetX = panX,
            panOffsetY = panY
        )
        assertNotNull(roundTrippedCenter)
        assertEquals((rect.left + rect.right) / 2f, roundTrippedCenter!!.first, EPS)
        assertEquals((rect.top + rect.bottom) / 2f, roundTrippedCenter.second, EPS)

        val roundTrippedCorner = DirectTextEditGeometry.screenToPageNormalized(
            tapX = screenBox.leftPx,
            tapY = screenBox.topPx,
            containerWidthPx = containerW,
            containerHeightPx = containerH,
            pageWidthPx = pageW,
            pageHeightPx = pageH,
            scale = scale,
            panOffsetX = panX,
            panOffsetY = panY
        )
        assertNotNull(roundTrippedCorner)
        assertEquals(rect.left, roundTrippedCorner!!.first, EPS)
        assertEquals(rect.top, roundTrippedCorner.second, EPS)

        // Invalid scale or NaN pan returns null
        assertNull(
            DirectTextEditGeometry.screenToPageNormalized(
                tapX = centerTapX,
                tapY = centerTapY,
                containerWidthPx = containerW,
                containerHeightPx = containerH,
                pageWidthPx = pageW,
                pageHeightPx = pageH,
                scale = 0f,
                panOffsetX = panX,
                panOffsetY = panY
            )
        )
        assertNull(
            DirectTextEditGeometry.screenToPageNormalized(
                tapX = centerTapX,
                tapY = centerTapY,
                containerWidthPx = containerW,
                containerHeightPx = containerH,
                pageWidthPx = pageW,
                pageHeightPx = pageH,
                scale = scale,
                panOffsetX = Float.NaN,
                panOffsetY = panY
            )
        )
    }

    @Test
    fun `findHitSpan handles exact hit padding smallest overlap miss and empty list`() {
        assertNull(DirectTextEditGeometry.findHitSpan(emptyList(), 0.5f, 0.5f))

        val outer = makeSpan("outer", NormalizedRect(0.10f, 0.10f, 0.60f, 0.50f))
        val inner = makeSpan("inner", NormalizedRect(0.20f, 0.20f, 0.35f, 0.28f))
        val separate = makeSpan("separate", NormalizedRect(0.70f, 0.70f, 0.80f, 0.75f))
        val spans = listOf(outer, inner, separate)

        // Exact hit on isolated span
        assertEquals(
            "separate",
            DirectTextEditGeometry.findHitSpan(spans, 0.75f, 0.72f, touchPaddingNormalized = 0.0f)?.id
        )

        // Edge hit within touch padding
        assertEquals(
            "separate",
            DirectTextEditGeometry.findHitSpan(spans, 0.695f, 0.72f, touchPaddingNormalized = 0.008f)?.id
        )
        // Miss outside touch padding
        assertNull(
            DirectTextEditGeometry.findHitSpan(spans, 0.68f, 0.72f, touchPaddingNormalized = 0.008f)
        )

        // Overlapping hit returns smallest-area span
        assertEquals(
            "inner",
            DirectTextEditGeometry.findHitSpan(spans, 0.25f, 0.24f, touchPaddingNormalized = 0.0f)?.id
        )

        // Inside outer only
        assertEquals(
            "outer",
            DirectTextEditGeometry.findHitSpan(spans, 0.55f, 0.45f, touchPaddingNormalized = 0.0f)?.id
        )

        // Total miss
        assertNull(DirectTextEditGeometry.findHitSpan(spans, 0.02f, 0.95f))
    }

    @Test
    fun `findHitSpanInPixels handles exact hit touch padding smallest overlap miss and empty list`() {
        assertNull(
            DirectTextEditGeometry.findHitSpanInPixels(emptyList(), 100f, 100f, 1000f, 1000f)
        )

        val large = makeSpan("large", NormalizedRect(0.10f, 0.10f, 0.50f, 0.50f))   // 400x400 px
        val small = makeSpan("small", NormalizedRect(0.20f, 0.20f, 0.30f, 0.25f))   // 100x50 px
        val edge = makeSpan("edge", NormalizedRect(0.70f, 0.70f, 0.80f, 0.75f))     // 700..800 x 700..750
        val spans = listOf(large, small, edge)

        // Exact hit inside edge box
        assertEquals(
            "edge",
            DirectTextEditGeometry.findHitSpanInPixels(spans, 750f, 725f, 1000f, 1000f, touchPaddingPx = 8f)?.id
        )

        // Edge hit 6px outside left border with 8px touch padding
        assertEquals(
            "edge",
            DirectTextEditGeometry.findHitSpanInPixels(spans, 694f, 725f, 1000f, 1000f, touchPaddingPx = 8f)?.id
        )

        // Miss 10px outside left border with 8px touch padding
        assertNull(
            DirectTextEditGeometry.findHitSpanInPixels(spans, 690f, 725f, 1000f, 1000f, touchPaddingPx = 8f)
        )

        // Overlap returns smallest-area span
        assertEquals(
            "small",
            DirectTextEditGeometry.findHitSpanInPixels(spans, 250f, 225f, 1000f, 1000f, touchPaddingPx = 8f)?.id
        )

        // Miss returns null
        assertNull(
            DirectTextEditGeometry.findHitSpanInPixels(spans, 950f, 950f, 1000f, 1000f, touchPaddingPx = 8f)
        )

        // Invalid page dimensions return null
        assertNull(
            DirectTextEditGeometry.findHitSpanInPixels(spans, 250f, 225f, 0f, 1000f, touchPaddingPx = 8f)
        )
    }

    @Test
    fun `EditOverlayBox contains honors padding and guards non-finite inputs`() {
        val box = EditOverlayBox("b1", leftPx = 100f, topPx = 200f, rightPx = 300f, bottomPx = 260f)
        assertEquals(200f, box.widthPx, EPS)
        assertEquals(60f, box.heightPx, EPS)
        assertEquals(12_000f, box.areaPx, EPS)

        assertTrue(box.contains(150f, 230f))
        assertTrue(box.contains(92f, 268f, paddingPx = 8f))
        assertFalse(box.contains(91f, 268f, paddingPx = 8f))
        assertFalse(box.contains(Float.NaN, 230f, paddingPx = 8f))
    }

    private fun makeSpan(id: String, normalizedBounds: NormalizedRect): EditableTextSpan {
        return EditableTextSpan(
            id = id,
            pageIndex = 0,
            text = "Sample",
            pdfBounds = PdfRect(0f, 0f, 10f, 10f),
            normalizedBounds = normalizedBounds,
            fontName = "Helvetica",
            fontSize = 12f,
            streamOperatorIndex = 0
        )
    }
}
