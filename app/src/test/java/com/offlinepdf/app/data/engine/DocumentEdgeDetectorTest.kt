package com.offlinepdf.app.data.engine

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import androidx.core.graphics.createBitmap
import com.offlinepdf.app.domain.model.NormalizedPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.nio.ByteBuffer
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DocumentEdgeDetectorTest {

    @Test
    fun `detectDocumentCorners locates centered white page within tolerance`() {
        val width = 800
        val height = 1000
        val bmp = createBitmap(width, height)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.rgb(32, 34, 38))

        val left = 120f
        val top = 140f
        val right = 680f
        val bottom = 860f
        val pagePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(245, 245, 242) }
        canvas.drawRect(left, top, right, bottom, pagePaint)

        // Add subtle simulated text lines inside the page to verify internal edges don't break detection
        val textPaint = Paint().apply { color = Color.rgb(40, 40, 45) }
        for (i in 0 until 8) {
            val y = 240f + i * 65f
            canvas.drawRect(170f, y, 630f, y + 10f, textPaint)
        }

        val detected = try {
            DocumentEdgeDetector.detectDocumentCorners(bmp, maxAnalysisEdge = 480)
        } finally {
            bmp.recycle()
        }

        assertNotNull("Expected white page corners to be detected", detected)
        detected!!
        assertTrue("Expected strictly convex quad, got $detected", detected.isValidConvexQuad())

        val expectedTl = NormalizedPoint(left / (width - 1), top / (height - 1))
        val expectedTr = NormalizedPoint(right / (width - 1), top / (height - 1))
        val expectedBr = NormalizedPoint(right / (width - 1), bottom / (height - 1))
        val expectedBl = NormalizedPoint(left / (width - 1), bottom / (height - 1))

        assertCornerClose("topLeft", expectedTl, detected.topLeft, 0.06f)
        assertCornerClose("topRight", expectedTr, detected.topRight, 0.06f)
        assertCornerClose("bottomRight", expectedBr, detected.bottomRight, 0.06f)
        assertCornerClose("bottomLeft", expectedBl, detected.bottomLeft, 0.06f)
    }

    @Test
    fun `detectDocumentCorners locates tilted trapezoidal white page on dark background`() {
        val width = 800
        val height = 1000
        val bmp = createBitmap(width, height)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.rgb(28, 30, 34))

        val tl = NormalizedPoint(0.20f, 0.16f)
        val tr = NormalizedPoint(0.82f, 0.21f)
        val br = NormalizedPoint(0.90f, 0.84f)
        val bl = NormalizedPoint(0.10f, 0.81f)

        val path = Path().apply {
            moveTo(tl.x * width, tl.y * height)
            lineTo(tr.x * width, tr.y * height)
            lineTo(br.x * width, br.y * height)
            lineTo(bl.x * width, bl.y * height)
            close()
        }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(242, 240, 236) }
        canvas.drawPath(path, paint)

        val detected = try {
            DocumentEdgeDetector.detectDocumentCorners(bmp, maxAnalysisEdge = 480)
        } finally {
            bmp.recycle()
        }

        assertNotNull("Expected tilted trapezoid corners to be detected", detected)
        detected!!
        assertTrue("Expected strictly convex quad, got $detected", detected.isValidConvexQuad())
        assertCornerClose("topLeft", tl, detected.topLeft, 0.06f)
        assertCornerClose("topRight", tr, detected.topRight, 0.06f)
        assertCornerClose("bottomRight", br, detected.bottomRight, 0.06f)
        assertCornerClose("bottomLeft", bl, detected.bottomLeft, 0.06f)
    }

    @Test
    fun `detectDocumentCorners returns null on uniform blank frames`() {
        for (color in listOf(Color.WHITE, Color.BLACK, Color.rgb(128, 128, 128))) {
            val bmp = createBitmap(400, 500)
            Canvas(bmp).drawColor(color)
            val detected = try {
                DocumentEdgeDetector.detectDocumentCorners(bmp)
            } finally {
                bmp.recycle()
            }
            assertNull("Expected null for uniform color $color", detected)
        }
    }

    @Test
    fun `detectDocumentCorners and Y-plane helpers safely handle tiny, recycled, and invalid inputs`() {
        // Tiny bitmaps
        val oneByOne = createBitmap(1, 1)
        assertNull(DocumentEdgeDetector.detectDocumentCorners(oneByOne))
        oneByOne.recycle()

        // Recycled bitmap
        assertNull(DocumentEdgeDetector.detectDocumentCorners(oneByOne))

        val small = createBitmap(10, 12)
        assertNull(DocumentEdgeDetector.detectDocumentCorners(small))
        small.recycle()

        // Invalid Y-plane inputs
        assertNull(DocumentEdgeDetector.detectDocumentCornersFromYPlane(byteArrayOf(), 0, 0, 0, 1))
        assertNull(DocumentEdgeDetector.detectDocumentCornersFromYPlane(ByteArray(100), 64, 64, 64, 1))
        assertNull(DocumentEdgeDetector.detectDocumentCornersFromYPlane(ByteArray(10000), 64, 64, 32, 1))
        assertNull(DocumentEdgeDetector.detectDocumentCornersFromYPlane(ByteArray(10000), 64, 64, 64, 0))

        // Non-finite points rejected cleanly
        val nanResult = DocumentEdgeDetector.orderAndValidateQuad(
            listOf(
                NormalizedPoint(Float.NaN, 0.1f),
                NormalizedPoint(0.9f, 0.1f),
                NormalizedPoint(0.9f, 0.9f),
                NormalizedPoint(0.1f, Float.POSITIVE_INFINITY)
            ),
            pixelWidth = 480,
            pixelHeight = 640
        )
        assertNull(nanResult)

        // Too-small (< 15% area) quad rejected cleanly
        val tinyQuad = DocumentEdgeDetector.orderAndValidateQuad(
            listOf(
                NormalizedPoint(0.4f, 0.4f),
                NormalizedPoint(0.6f, 0.4f),
                NormalizedPoint(0.6f, 0.6f),
                NormalizedPoint(0.4f, 0.6f)
            ),
            pixelWidth = 480,
            pixelHeight = 640
        )
        assertNull(tinyQuad)

        // Extreme angle sliver rejected cleanly
        val sliver = DocumentEdgeDetector.orderAndValidateQuad(
            listOf(
                NormalizedPoint(0.10f, 0.45f),
                NormalizedPoint(0.90f, 0.10f),
                NormalizedPoint(0.90f, 0.25f),
                NormalizedPoint(0.10f, 0.60f)
            ),
            pixelWidth = 480,
            pixelHeight = 640
        )
        assertNull(sliver)
    }

    @Test
    fun `detectDocumentCornersFromYPlane and ByteBuffer handle rowStride padding, pixelStride, and rotation 90`() {
        val width = 320
        val height = 240
        val pixelStride = 2
        val rowStride = width * pixelStride + 16
        val yBytes = ByteArray(height * rowStride)
        val buffer = ByteBuffer.allocateDirect(yBytes.size)

        // Unrotated rectangle in [0.20..0.80] x [0.15..0.85]
        val x0 = (width * 0.20f).toInt()
        val x1 = (width * 0.80f).toInt()
        val y0 = (height * 0.15f).toInt()
        val y1 = (height * 0.85f).toInt()
        for (y in 0 until height) {
            for (x in 0 until width) {
                val lum = if (x in x0..x1 && y in y0..y1) 240 else 30
                val idx = y * rowStride + x * pixelStride
                yBytes[idx] = lum.toByte()
                // Fill unused interleaved byte with noise to ensure pixelStride is honored
                yBytes[idx + 1] = ((x * 37 + y * 13) and 0xFF).toByte()
            }
        }
        buffer.put(yBytes)
        buffer.flip()

        val detectedArr = DocumentEdgeDetector.detectDocumentCornersFromYPlane(
            yPlane = yBytes,
            width = width,
            height = height,
            rowStride = rowStride,
            pixelStride = pixelStride,
            rotationDegrees = 90,
            maxAnalysisEdge = 320
        )
        val detectedBuf = DocumentEdgeDetector.detectDocumentCornersFromYBuffer(
            yBuffer = buffer,
            width = width,
            height = height,
            rowStride = rowStride,
            pixelStride = pixelStride,
            rotationDegrees = 90,
            maxAnalysisEdge = 320
        )

        assertNotNull(detectedArr)
        assertNotNull(detectedBuf)
        assertEquals(detectedArr, detectedBuf)
        detectedArr!!
        assertTrue(detectedArr.isValidConvexQuad())

        // Rotating 90° CW maps x in [0.20..0.80], y in [0.15..0.85] -> x' in [0.15..0.85], y' in [0.20..0.80]
        assertCornerClose("topLeft", NormalizedPoint(0.15f, 0.20f), detectedArr.topLeft, 0.06f)
        assertCornerClose("topRight", NormalizedPoint(0.85f, 0.20f), detectedArr.topRight, 0.06f)
        assertCornerClose("bottomRight", NormalizedPoint(0.85f, 0.80f), detectedArr.bottomRight, 0.06f)
        assertCornerClose("bottomLeft", NormalizedPoint(0.15f, 0.80f), detectedArr.bottomLeft, 0.06f)
    }

    private fun assertCornerClose(
        label: String,
        expected: NormalizedPoint,
        actual: NormalizedPoint,
        tolerance: Float
    ) {
        val dx = abs(expected.x - actual.x)
        val dy = abs(expected.y - actual.y)
        assertTrue(
            "$label mismatch: expected=$expected actual=$actual (dx=$dx, dy=$dy, tol=$tolerance)",
            dx <= tolerance && dy <= tolerance
        )
    }
}
