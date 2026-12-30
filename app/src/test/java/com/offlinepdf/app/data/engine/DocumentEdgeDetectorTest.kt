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
import org.junit.BeforeClass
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

    companion object {
        @JvmStatic
        @BeforeClass
        fun ensureNativeLoadedInSystemClassLoader() {
            // Load libomnipdf_core.so in the system AppClassLoader before Robolectric's
            // SdkSandboxClassLoader tries to load it, so pure-JVM tests (BaselineTiffEncoderTest)
            // never fail with UnsatisfiedLinkError regardless of Gradle test order.
            runCatching {
                val cls = ClassLoader.getSystemClassLoader()
                    .loadClass("com.offlinepdf.app.data.engine.NativeEdgeBridge")
                val inst = cls.getField("INSTANCE").get(null)
                cls.getMethod("isAvailable").invoke(inst)
            }
        }
    }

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

        // Too-small (< 10% area) quad rejected cleanly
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

        // Extreme angle sliver rejected cleanly (area ~0.14 in [0.10, 0.88], acute angle ~38.7° < 45°)
        val sliver = DocumentEdgeDetector.orderAndValidateQuad(
            listOf(
                NormalizedPoint(0.10f, 0.80f),
                NormalizedPoint(0.90f, 0.05f),
                NormalizedPoint(0.90f, 0.30f),
                NormalizedPoint(0.10f, 0.90f)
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

    @Test
    fun `rust backend is active and matches Kotlin reference on page, trapezoid, rotated buffer, and blank frames`() {
        // On full `./gradlew testDebugUnitTest`, pure-JVM BaselineTiffEncoderTest loads
        // libomnipdf_core.so in the system AppClassLoader before Robolectric's SdkSandboxClassLoader.
        // Fall back to invoking NativeEdgeBridge in the system ClassLoader so parity ALWAYS executes
        // against the real compiled Rust .so instead of skipping or failing on loader isolation.
        val sysBridge = runCatching {
            ClassLoader.getSystemClassLoader()
                .loadClass("com.offlinepdf.app.data.engine.NativeEdgeBridge")
        }.getOrNull()?.takeIf { cls ->
            cls.getMethod("isAvailable").invoke(cls.getField("INSTANCE").get(null)) == true
        }
        val useDirectBridge = sysBridge == null && DocumentEdgeDetector.isRustBackendAvailable()
        val sysBridgeClass = if (!useDirectBridge) sysBridge else null
        assertTrue(
            "Expected Rust edge-detector backend to be available on host JVM",
            useDirectBridge || sysBridgeClass != null
        )

        fun rustFromBitmap(bmp: android.graphics.Bitmap, maxEdge: Int): ScanCorners? {
            if (useDirectBridge) {
                val res = DocumentEdgeDetector.detectDocumentCorners(bmp, maxAnalysisEdge = maxEdge)
                assertTrue("Expected Rust backend used for bitmap", DocumentEdgeDetector.lastDetectUsedRust)
                return res
            }
            val w = bmp.width
            val h = bmp.height
            val pixels = IntArray(w * h)
            bmp.getPixels(pixels, 0, w, 0, 0, w, h)
            val out = FloatArray(8)
            val method = sysBridgeClass!!.getMethod(
                "nativeDetectFromArgbPixels",
                IntArray::class.java,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                FloatArray::class.java
            )
            val found = method.invoke(null, pixels, w, h, maxEdge, out) as Boolean
            return if (found) {
                ScanCorners(
                    NormalizedPoint(out[0], out[1]),
                    NormalizedPoint(out[2], out[3]),
                    NormalizedPoint(out[4], out[5]),
                    NormalizedPoint(out[6], out[7])
                )
            } else {
                null
            }
        }

        fun rustFromDirectYBuf(
            buf: ByteBuffer,
            w: Int,
            h: Int,
            rowStride: Int,
            pixelStride: Int,
            rot: Int,
            maxEdge: Int
        ): ScanCorners? {
            if (useDirectBridge) {
                val res = DocumentEdgeDetector.detectDocumentCornersFromYBuffer(
                    buf, w, h, rowStride, pixelStride, rot, maxEdge
                )
                assertTrue("Expected Rust backend used for rot=$rot", DocumentEdgeDetector.lastDetectUsedRust)
                return res
            }
            val out = FloatArray(8)
            val method = sysBridgeClass!!.getMethod(
                "nativeDetectFromDirectYBuffer",
                ByteBuffer::class.java,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                FloatArray::class.java
            )
            val found = method.invoke(
                null, buf, buf.position(), buf.limit(), w, h, rowStride, pixelStride, rot, maxEdge, out
            ) as Boolean
            return if (found) {
                ScanCorners(
                    NormalizedPoint(out[0], out[1]),
                    NormalizedPoint(out[2], out[3]),
                    NormalizedPoint(out[4], out[5]),
                    NormalizedPoint(out[6], out[7])
                )
            } else {
                null
            }
        }

        // 1. Centered white page with simulated text lines
        val w1 = 800
        val h1 = 1000
        val centeredBmp = createBitmap(w1, h1)
        try {
            Canvas(centeredBmp).apply {
                drawColor(Color.rgb(32, 34, 38))
                drawRect(120f, 140f, 680f, 860f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(245, 245, 242) })
                val textPaint = Paint().apply { color = Color.rgb(40, 40, 45) }
                for (i in 0 until 8) {
                    val y = 240f + i * 65f
                    drawRect(170f, y, 630f, y + 10f, textPaint)
                }
            }
            val ktCentered = DocumentEdgeDetector.detectDocumentCornersKotlin(centeredBmp, maxAnalysisEdge = 480)
            val rsCentered = rustFromBitmap(centeredBmp, 480)
            assertNotNull(ktCentered)
            assertNotNull(rsCentered)
            assertCornersParity("centered", ktCentered!!, rsCentered!!, 0.01f)
        } finally {
            centeredBmp.recycle()
        }

        // 2. Tilted trapezoid page
        val trapBmp = createBitmap(800, 1000)
        try {
            val path = Path().apply {
                moveTo(0.20f * 800, 0.16f * 1000)
                lineTo(0.82f * 800, 0.21f * 1000)
                lineTo(0.90f * 800, 0.84f * 1000)
                lineTo(0.10f * 800, 0.81f * 1000)
                close()
            }
            Canvas(trapBmp).apply {
                drawColor(Color.rgb(28, 30, 34))
                drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(242, 240, 236) })
            }
            val ktTrap = DocumentEdgeDetector.detectDocumentCornersKotlin(trapBmp, maxAnalysisEdge = 480)
            val rsTrap = rustFromBitmap(trapBmp, 480)
            assertNotNull(ktTrap)
            assertNotNull(rsTrap)
            assertCornersParity("trapezoid", ktTrap!!, rsTrap!!, 0.01f)
        } finally {
            trapBmp.recycle()
        }

        // 3. Rotated DirectByteBuffer with rowStride padding & pixelStride = 2
        val yw = 320
        val yh = 240
        val pixelStride = 2
        val rowStride = yw * pixelStride + 16
        val yBytes = ByteArray(yh * rowStride)
        val x0 = (yw * 0.20f).toInt()
        val x1 = (yw * 0.80f).toInt()
        val y0 = (yh * 0.15f).toInt()
        val y1 = (yh * 0.85f).toInt()
        for (y in 0 until yh) {
            for (x in 0 until yw) {
                val idx = y * rowStride + x * pixelStride
                yBytes[idx] = (if (x in x0..x1 && y in y0..y1) 240 else 30).toByte()
                yBytes[idx + 1] = ((x * 37 + y * 13) and 0xFF).toByte()
            }
        }
        val directBuf = ByteBuffer.allocateDirect(yBytes.size).apply {
            put(yBytes)
            flip()
        }
        for (rot in listOf(0, 90, 180, 270)) {
            val ktRot = DocumentEdgeDetector.detectDocumentCornersFromYBufferKotlin(
                directBuf, yw, yh, rowStride, pixelStride, rot, 320
            )
            val rsRot = rustFromDirectYBuf(directBuf, yw, yh, rowStride, pixelStride, rot, 320)
            assertNotNull("Expected Kotlin result for rot=$rot", ktRot)
            assertNotNull("Expected Rust result for rot=$rot", rsRot)
            assertCornersParity("ybuf_rot_$rot", ktRot!!, rsRot!!, 0.01f)
        }

        // 4. Blank & invalid frames produce identical null decisions
        val blankBmp = createBitmap(400, 500)
        try {
            Canvas(blankBmp).drawColor(Color.rgb(120, 122, 124))
            assertNull(DocumentEdgeDetector.detectDocumentCornersKotlin(blankBmp))
            assertNull(rustFromBitmap(blankBmp, 480))
        } finally {
            blankBmp.recycle()
        }
        assertNull(DocumentEdgeDetector.detectDocumentCornersFromYPlane(ByteArray(100), 64, 64, 64, 1))
        assertNull(DocumentEdgeDetector.detectDocumentCornersFromYBuffer(ByteBuffer.allocateDirect(100), 64, 64, 64, 1))
    }

    @Test
    fun `cluttered desk without document returns null in both Kotlin and Rust`() {
        val w = 480
        val h = 640
        val yBytes = ByteArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val grain = (((x * 17 + y * 5) % 23) - 11) * 2
                val border = x < 10 || x >= w - 10 || y < 12 || y >= h - 12
                yBytes[y * w + x] = (if (border) 18 else (82 + grain).coerceIn(0, 255)).toByte()
            }
        }
        // High-contrast objects in corners + scattered lines across desk (no document).
        for (y in 16 until 96) for (x in 18 until 102) yBytes[y * w + x] = 235.toByte()
        for (y in 540 until 624) for (x in 360 until 462) yBytes[y * w + x] = 228.toByte()
        for (y in 26 until 90) for (x in 390 until 460) yBytes[y * w + x] = 20.toByte()
        for (i in 0 until 220) {
            val x = 80 + i
            val y = 180 + (i * 3) / 4
            for (dy in 0..2) yBytes[(y + dy) * w + x] = 215.toByte()
        }
        for (x in 120 until 360) for (dy in 0..2) yBytes[(410 + dy) * w + x] = 15.toByte()

        val ktRes = DocumentEdgeDetector.detectDocumentCornersFromYPlaneKotlin(yBytes, w, h, w, 1, 0, 480)
        val rsRes = detectRustFromYPlaneOrSystemBridge(yBytes, w, h, w, 1, 0, 480)
        assertNull("Expected Kotlin null on cluttered desk, got $ktRes", ktRes)
        assertNull("Expected Rust null on cluttered desk, got $rsRes", rsRes)
    }

    @Test
    fun `dense text white page on noisy desk with border lines locks onto inner page with Rust parity`() {
        val w = 480
        val h = 640
        val yBytes = ByteArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val noise = (((x * 13 + y * 29) % 19) - 9) * 2
                val border = x < 9 || x >= w - 9 || y < 10 || y >= h - 10
                yBytes[y * w + x] = (if (border) 16 else (66 + noise).coerceIn(0, 255)).toByte()
            }
        }
        val x0 = 86; val x1 = 398; val y0 = 112; val y1 = 516
        for (y in y0..y1) for (x in x0..x1) yBytes[y * w + x] = 242.toByte()
        for (row in 0 until 16) {
            val ty = y0 + 28 + row * 22
            if (ty + 6 < y1 - 18) {
                for (y in ty until ty + 6) {
                    for (x in (x0 + 24) until (x1 - 24)) {
                        if ((x + row * 11) % 17 < 13) yBytes[y * w + x] = 32.toByte()
                    }
                }
            }
        }

        val ktRes = DocumentEdgeDetector.detectDocumentCornersFromYPlaneKotlin(yBytes, w, h, w, 1, 0, 480)
        val rsRes = detectRustFromYPlaneOrSystemBridge(yBytes, w, h, w, 1, 0, 480)
        assertNotNull("Expected Kotlin inner page detection", ktRes)
        assertNotNull("Expected Rust inner page detection", rsRes)
        assertCornersParity("noisy_desk_page", ktRes!!, rsRes!!, 0.02f)
        assertCornerClose("TL", NormalizedPoint(x0.toFloat() / (w - 1), y0.toFloat() / (h - 1)), rsRes.topLeft, 0.06f)
        assertCornerClose("TR", NormalizedPoint(x1.toFloat() / (w - 1), y0.toFloat() / (h - 1)), rsRes.topRight, 0.06f)
        assertCornerClose("BR", NormalizedPoint(x1.toFloat() / (w - 1), y1.toFloat() / (h - 1)), rsRes.bottomRight, 0.06f)
        assertCornerClose("BL", NormalizedPoint(x0.toFloat() / (w - 1), y1.toFloat() / (h - 1)), rsRes.bottomLeft, 0.06f)
    }

    @Test
    fun `off-center smaller page around 20 percent area is detected accurately with Rust parity`() {
        val w = 480
        val h = 640
        val yBytes = ByteArray(w * h) { 122.toByte() }
        val x0 = 202; val x1 = 422; val y0 = 192; val y1 = 474
        for (y in y0..y1) for (x in x0..x1) yBytes[y * w + x] = 246.toByte()
        for (row in 0 until 8) {
            val ty = y0 + 24 + row * 28
            for (y in ty until ty + 6) {
                for (x in (x0 + 20) until (x1 - 20)) yBytes[y * w + x] = 38.toByte()
            }
        }

        val ktRes = DocumentEdgeDetector.detectDocumentCornersFromYPlaneKotlin(yBytes, w, h, w, 1, 0, 480)
        val rsRes = detectRustFromYPlaneOrSystemBridge(yBytes, w, h, w, 1, 0, 480)
        assertNotNull("Expected Kotlin smaller page detection", ktRes)
        assertNotNull("Expected Rust smaller page detection", rsRes)
        assertCornersParity("small_offcenter_page", ktRes!!, rsRes!!, 0.02f)
        assertCornerClose("TL", NormalizedPoint(x0.toFloat() / (w - 1), y0.toFloat() / (h - 1)), rsRes.topLeft, 0.06f)
        assertCornerClose("TR", NormalizedPoint(x1.toFloat() / (w - 1), y0.toFloat() / (h - 1)), rsRes.topRight, 0.06f)
        assertCornerClose("BR", NormalizedPoint(x1.toFloat() / (w - 1), y1.toFloat() / (h - 1)), rsRes.bottomRight, 0.06f)
        assertCornerClose("BL", NormalizedPoint(x0.toFloat() / (w - 1), y1.toFloat() / (h - 1)), rsRes.bottomLeft, 0.06f)
    }

    @Test
    fun `LiveCornerStabilizer requires 2 agreeing frames, smooths jitter, and holds 2 missed frames`() {
        val stabilizer = com.offlinepdf.app.ui.tools.scanner.LiveCornerStabilizer()
        val pageA = ScanCorners(
            NormalizedPoint(0.20f, 0.20f),
            NormalizedPoint(0.80f, 0.20f),
            NormalizedPoint(0.80f, 0.80f),
            NormalizedPoint(0.20f, 0.80f)
        )
        val pageA2 = ScanCorners(
            NormalizedPoint(0.22f, 0.20f),
            NormalizedPoint(0.80f, 0.21f),
            NormalizedPoint(0.80f, 0.80f),
            NormalizedPoint(0.21f, 0.80f)
        )
        val flashJump = ScanCorners(
            NormalizedPoint(0.05f, 0.05f),
            NormalizedPoint(0.95f, 0.05f),
            NormalizedPoint(0.95f, 0.95f),
            NormalizedPoint(0.05f, 0.95f)
        )

        // 1st frame alone must NOT show overlay
        assertNull(stabilizer.onFrame(pageA))
        // 2nd agreeing frame (within 0.08f) shows stabilized quad
        val shown = stabilizer.onFrame(pageA2)
        assertNotNull(shown)
        // Single-frame jump must NOT snap immediately
        val held = stabilizer.onFrame(flashJump)
        assertEquals(shown, held)
        // Up to 2 missed frames keep showing last smooth quad; 3rd miss clears to null
        assertNotNull(stabilizer.onFrame(null))
        assertNotNull(stabilizer.onFrame(null))
        assertNull(stabilizer.onFrame(null))
    }

    private fun detectRustFromYPlaneOrSystemBridge(
        yBytes: ByteArray,
        w: Int,
        h: Int,
        rowStride: Int,
        pixelStride: Int,
        rot: Int,
        maxEdge: Int
    ): ScanCorners? {
        val sysBridge = runCatching {
            ClassLoader.getSystemClassLoader()
                .loadClass("com.offlinepdf.app.data.engine.NativeEdgeBridge")
        }.getOrNull()?.takeIf { cls ->
            cls.getMethod("isAvailable").invoke(cls.getField("INSTANCE").get(null)) == true
        }
        if (sysBridge == null) {
            assertTrue("Expected Rust backend available", DocumentEdgeDetector.isRustBackendAvailable())
            val res = DocumentEdgeDetector.detectDocumentCornersFromYPlane(
                yBytes, w, h, rowStride, pixelStride, rot, maxEdge
            )
            assertTrue("Expected Rust backend active", DocumentEdgeDetector.lastDetectUsedRust)
            return res
        }
        val out = FloatArray(8)
        val method = sysBridge.getMethod(
            "nativeDetectFromYPlane",
            ByteArray::class.java,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            FloatArray::class.java
        )
        val found = method.invoke(null, yBytes, w, h, rowStride, pixelStride, rot, maxEdge, out) as Boolean
        return if (found) {
            ScanCorners(
                NormalizedPoint(out[0], out[1]),
                NormalizedPoint(out[2], out[3]),
                NormalizedPoint(out[4], out[5]),
                NormalizedPoint(out[6], out[7])
            )
        } else {
            null
        }
    }

    private fun assertCornersParity(
        label: String,
        kotlin: ScanCorners,
        rust: ScanCorners,
        tolerance: Float
    ) {
        assertCornerClose("$label.topLeft", kotlin.topLeft, rust.topLeft, tolerance)
        assertCornerClose("$label.topRight", kotlin.topRight, rust.topRight, tolerance)
        assertCornerClose("$label.bottomRight", kotlin.bottomRight, rust.bottomRight, tolerance)
        assertCornerClose("$label.bottomLeft", kotlin.bottomLeft, rust.bottomLeft, tolerance)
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
