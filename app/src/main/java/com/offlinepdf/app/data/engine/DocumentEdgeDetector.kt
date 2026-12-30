package com.offlinepdf.app.data.engine

import android.graphics.Bitmap
import androidx.core.graphics.scale
import com.offlinepdf.app.domain.model.NormalizedPoint
import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * 100% pure-Kotlin offline document edge detector.
 *
 * Pipeline on a downscaled grayscale image (`<= 320px` live preview, `<= 480px` captured still):
 * 1. Luma extraction (supports both [Bitmap] and CameraX Y-plane bytes / [ByteBuffer] without YUV->RGB).
 * 2. 3×3 Gaussian smoothing to suppress paper grain and sensor noise.
 * 3. Sobel gradient magnitude (`|Gx| + |Gy|`) + adaptive Otsu/noise-floor threshold.
 * 4. Outer border margin suppression (`max(3, min(w, h) / 40)`) when seeding edges so vignette
 *    and frame boundaries never seed fake document borders.
 * 5. Independent candidate generation (no global edge merge):
 *    - Path A: top-5 4-connected dilated edge components (`bbox in 0.08..=0.90`, `< 3` borders).
 *    - Path B: Otsu bright & dark masks with 3×3 morphological close (top-3 each,
 *      `area in 0.10..=0.88`, `< 3` borders, not spanning `>= 92%` W & H).
 * 6. Exact monotone-chain convex hull (row min/max extrema) + 4-corner quad fitting
 *    (picking whichever of Visvalingam-Whyatt or coordinate ascent achieves the higher score).
 * 7. Strict frame-hugging rejection + 4-side gradient edge-support + inside/outside contrast
 *    scoring + canonical TL/TR/BR/BL ordering.
 */
object DocumentEdgeDetector {

    const val DEFAULT_CAPTURE_MAX_EDGE = 480
    const val DEFAULT_PREVIEW_MAX_EDGE = 320

    private const val MIN_ANALYSIS_EDGE = 16
    private const val MIN_ALLOWED_MAX_EDGE = 64
    private const val MAX_ALLOWED_MAX_EDGE = 640

    private const val MIN_GRADIENT_MAX = 24
    private const val MIN_GRADIENT_THRESHOLD = 40
    private const val MIN_LUMA_RANGE = 25

    private const val BORDER_MARGIN_MIN = 3
    private const val BORDER_MARGIN_DIVISOR = 40

    private const val MIN_QUAD_AREA_FRACTION = 0.10f
    private const val MAX_QUAD_AREA_FRACTION = 0.88f
    private const val MIN_PATH_A_BBOX_AREA = 0.08f
    private const val MAX_PATH_A_BBOX_AREA = 0.90f
    private const val MAX_PATH_B_SPAN_FRACTION = 0.92f
    private const val TOP_EDGE_COMPONENTS = 5
    private const val TOP_REGION_COMPONENTS = 3

    private const val CORNER_HUG_MARGIN = 0.025f
    private const val EDGE_HUG_MARGIN = 0.03f
    private const val EDGE_SUPPORT_SAMPLES = 24
    private const val EDGE_SUPPORT_WINDOW = 2
    private const val MIN_EDGE_SUPPORT_THRESHOLD = 28f
    private const val EDGE_SUPPORT_THRESH_SCALE = 0.65f
    private const val MIN_SINGLE_EDGE_SUPPORT = 0.25f
    private const val STRONG_EDGE_SUPPORT = 0.45f
    private const val MIN_STRONG_EDGES = 3
    private const val MIN_MEAN_EDGE_SUPPORT = 0.48f
    private const val HIGH_CONFIDENCE_EDGE_SUPPORT = 0.68f
    private const val MIN_CONTRAST_DELTA = 14f
    private const val CONTRAST_EDGE_SAMPLES = 12
    private const val STRONG_PATH_A_SCORE = 0.72f

    private const val MIN_EDGE_SPAN_NORMALIZED = 0.15f
    private const val MIN_INTERIOR_ANGLE_DEG = 45.0
    private const val MAX_INTERIOR_ANGLE_DEG = 135.0
    private const val MAX_HULL_SIMPLIFY_VERTICES = 48

    private val DX4 = intArrayOf(1, -1, 0, 0)
    private val DY4 = intArrayOf(0, 0, 1, -1)

    private fun borderMargin(width: Int, height: Int): Int =
        max(BORDER_MARGIN_MIN, min(width, height) / BORDER_MARGIN_DIVISOR)

    @Volatile
    internal var lastDetectUsedRust: Boolean = false
        private set

    private val threadLocalOutCorners = object : ThreadLocal<FloatArray>() {
        override fun initialValue(): FloatArray = FloatArray(8)
    }

    internal fun isRustBackendAvailable(): Boolean = NativeEdgeBridge.isAvailable()

    private fun borrowOutCorners(): FloatArray = threadLocalOutCorners.get() ?: FloatArray(8)

    private fun cornersFromArray(out: FloatArray): ScanCorners? {
        if (out.size != 8) return null
        for (v in out) {
            if (!v.isFinite()) return null
        }
        return ScanCorners(
            topLeft = NormalizedPoint(out[0], out[1]),
            topRight = NormalizedPoint(out[2], out[3]),
            bottomRight = NormalizedPoint(out[4], out[5]),
            bottomLeft = NormalizedPoint(out[6], out[7])
        ).clamped().takeIf { it.isValidConvexQuad() }
    }

    /**
     * Detects the dominant document quadrilateral in [bitmap].
     * Routes to Rust (`AndroidBitmap_lockPixels` zero-copy on Android `ARGB_8888`, or packed
     * `ARGB` slice on host/fallback), falling back to [detectDocumentCornersKotlin] only on
     * [UnsatisfiedLinkError].
     */
    fun detectDocumentCorners(
        bitmap: Bitmap,
        maxAnalysisEdge: Int = DEFAULT_CAPTURE_MAX_EDGE
    ): ScanCorners? {
        if (bitmap.isRecycled) return null
        val srcW = bitmap.width
        val srcH = bitmap.height
        if (srcW < MIN_ANALYSIS_EDGE || srcH < MIN_ANALYSIS_EDGE) return null

        lastDetectUsedRust = false
        if (NativeEdgeBridge.isAvailable()) {
            val out = borrowOutCorners()
            try {
                if (bitmap.config == Bitmap.Config.ARGB_8888 && NativeEdgeBridge.isAndroidBitmapLockSupported()) {
                    val found = NativeEdgeBridge.nativeDetectFromAndroidBitmap(
                        bitmap = bitmap,
                        maxAnalysisEdge = maxAnalysisEdge,
                        outCorners = out
                    )
                    lastDetectUsedRust = true
                    return if (found) cornersFromArray(out) else null
                }

                val targetMax = maxAnalysisEdge.coerceIn(MIN_ALLOWED_MAX_EDGE, MAX_ALLOWED_MAX_EDGE)
                val longest = max(srcW, srcH)
                val scale = if (longest > targetMax) targetMax.toFloat() / longest.toFloat() else 1f
                val dstW = (srcW * scale).roundToInt().coerceIn(MIN_ANALYSIS_EDGE, targetMax)
                val dstH = (srcH * scale).roundToInt().coerceIn(MIN_ANALYSIS_EDGE, targetMax)
                var scaled: Bitmap? = null
                return try {
                    val work = if (dstW != srcW || dstH != srcH) {
                        bitmap.scale(dstW, dstH, true).also { scaled = it }
                    } else {
                        bitmap
                    }
                    val w = work.width
                    val h = work.height
                    if (w < MIN_ANALYSIS_EDGE || h < MIN_ANALYSIS_EDGE) return null
                    val pixels = IntArray(w * h)
                    work.getPixels(pixels, 0, w, 0, 0, w, h)
                    val found = NativeEdgeBridge.nativeDetectFromArgbPixels(
                        pixels = pixels,
                        width = w,
                        height = h,
                        maxAnalysisEdge = maxAnalysisEdge,
                        outCorners = out
                    )
                    lastDetectUsedRust = true
                    if (found) cornersFromArray(out) else null
                } catch (_: UnsatisfiedLinkError) {
                    lastDetectUsedRust = false
                    detectDocumentCornersKotlin(bitmap, maxAnalysisEdge)
                } finally {
                    scaled?.let {
                        if (it !== bitmap && !it.isRecycled) it.recycle()
                    }
                }
            } catch (_: UnsatisfiedLinkError) {
                lastDetectUsedRust = false
                // Fall through to Kotlin reference below.
            } catch (_: Throwable) {
                return null
            }
        }

        return detectDocumentCornersKotlin(bitmap, maxAnalysisEdge)
    }

    /**
     * Pure-Kotlin reference implementation retained for `UnsatisfiedLinkError` fallback,
     * parity tests, and benchmarks.
     */
    internal fun detectDocumentCornersKotlin(
        bitmap: Bitmap,
        maxAnalysisEdge: Int = DEFAULT_CAPTURE_MAX_EDGE
    ): ScanCorners? {
        if (bitmap.isRecycled) return null
        val srcW = bitmap.width
        val srcH = bitmap.height
        if (srcW < MIN_ANALYSIS_EDGE || srcH < MIN_ANALYSIS_EDGE) return null

        val targetMax = maxAnalysisEdge.coerceIn(MIN_ALLOWED_MAX_EDGE, MAX_ALLOWED_MAX_EDGE)
        val longest = max(srcW, srcH)
        val scale = if (longest > targetMax) targetMax.toFloat() / longest.toFloat() else 1f
        val dstW = (srcW * scale).roundToInt().coerceIn(MIN_ANALYSIS_EDGE, targetMax)
        val dstH = (srcH * scale).roundToInt().coerceIn(MIN_ANALYSIS_EDGE, targetMax)

        var scaled: Bitmap? = null
        return try {
            val work = if (dstW != srcW || dstH != srcH) {
                bitmap.scale(dstW, dstH, true).also { scaled = it }
            } else {
                bitmap
            }
            val w = work.width
            val h = work.height
            if (w < MIN_ANALYSIS_EDGE || h < MIN_ANALYSIS_EDGE) return null
            val pixels = IntArray(w * h)
            work.getPixels(pixels, 0, w, 0, 0, w, h)
            val luma = IntArray(w * h)
            for (i in pixels.indices) {
                val p = pixels[i]
                val r = (p ushr 16) and 0xFF
                val g = (p ushr 8) and 0xFF
                val b = p and 0xFF
                // ITU-R BT.601 integer luma approximation
                luma[i] = (77 * r + 150 * g + 29 * b) ushr 8
            }
            detectDocumentCornersFromLuma(luma, w, h)
        } catch (_: Throwable) {
            null
        } finally {
            scaled?.let {
                if (it !== bitmap && !it.isRecycled) it.recycle()
            }
        }
    }

    /**
     * Lightweight CameraX Y-plane detector operating directly on a [ByteArray] without YUV->RGB conversion.
     * Coordinates are rotated by [rotationDegrees] (`0`, `90`, `180`, `270`) into upright display space.
     * Routes to Rust via [NativeEdgeBridge], falling back to [detectDocumentCornersFromYPlaneKotlin]
     * only on [UnsatisfiedLinkError].
     */
    fun detectDocumentCornersFromYPlane(
        yPlane: ByteArray,
        width: Int,
        height: Int,
        rowStride: Int,
        pixelStride: Int,
        rotationDegrees: Int = 0,
        maxAnalysisEdge: Int = DEFAULT_PREVIEW_MAX_EDGE
    ): ScanCorners? {
        if (width < MIN_ANALYSIS_EDGE || height < MIN_ANALYSIS_EDGE) return null
        if (rowStride < width || pixelStride < 1 || yPlane.isEmpty()) return null

        lastDetectUsedRust = false
        if (NativeEdgeBridge.isAvailable()) {
            val out = borrowOutCorners()
            return try {
                val found = NativeEdgeBridge.nativeDetectFromYPlane(
                    yPlane = yPlane,
                    width = width,
                    height = height,
                    rowStride = rowStride,
                    pixelStride = pixelStride,
                    rotationDegrees = rotationDegrees,
                    maxAnalysisEdge = maxAnalysisEdge,
                    outCorners = out
                )
                lastDetectUsedRust = true
                if (found) cornersFromArray(out) else null
            } catch (_: UnsatisfiedLinkError) {
                lastDetectUsedRust = false
                detectDocumentCornersFromYPlaneKotlin(
                    yPlane, width, height, rowStride, pixelStride, rotationDegrees, maxAnalysisEdge
                )
            } catch (_: Throwable) {
                null
            }
        }

        return detectDocumentCornersFromYPlaneKotlin(
            yPlane, width, height, rowStride, pixelStride, rotationDegrees, maxAnalysisEdge
        )
    }

    /**
     * Pure-Kotlin reference implementation retained for `UnsatisfiedLinkError` fallback,
     * parity tests, and benchmarks.
     */
    internal fun detectDocumentCornersFromYPlaneKotlin(
        yPlane: ByteArray,
        width: Int,
        height: Int,
        rowStride: Int,
        pixelStride: Int,
        rotationDegrees: Int = 0,
        maxAnalysisEdge: Int = DEFAULT_PREVIEW_MAX_EDGE
    ): ScanCorners? {
        if (width < MIN_ANALYSIS_EDGE || height < MIN_ANALYSIS_EDGE) return null
        if (rowStride < width || pixelStride < 1 || yPlane.isEmpty()) return null
        val minRequired = (height - 1).toLong() * rowStride.toLong() +
            (width - 1).toLong() * pixelStride.toLong() + 1L
        if (minRequired <= 0L || yPlane.size.toLong() < minRequired) return null

        val targetMax = maxAnalysisEdge.coerceIn(MIN_ALLOWED_MAX_EDGE, MAX_ALLOWED_MAX_EDGE)
        val longest = max(width, height)
        val factor = if (longest > targetMax) targetMax.toFloat() / longest.toFloat() else 1f
        val dstW = (width * factor).roundToInt().coerceIn(MIN_ANALYSIS_EDGE, targetMax)
        val dstH = (height * factor).roundToInt().coerceIn(MIN_ANALYSIS_EDGE, targetMax)

        val luma = IntArray(dstW * dstH)
        for (dy in 0 until dstH) {
            val sy = ((dy.toLong() * (height - 1)) / (dstH - 1).coerceAtLeast(1)).toInt()
            val rowOffset = sy * rowStride
            val dstRow = dy * dstW
            for (dx in 0 until dstW) {
                val sx = ((dx.toLong() * (width - 1)) / (dstW - 1).coerceAtLeast(1)).toInt()
                val idx = rowOffset + sx * pixelStride
                if (idx !in yPlane.indices) return null
                luma[dstRow + dx] = yPlane[idx].toInt() and 0xFF
            }
        }

        val raw = detectDocumentCornersFromLuma(luma, dstW, dstH) ?: return null
        return rotateAndOrderCorners(raw, rotationDegrees, dstW, dstH)
    }

    /**
     * Zero-copy variant for CameraX `imageProxy.planes[0].buffer`.
     * Reads direct [ByteBuffer] memory in Rust without copying frames onto the JVM heap;
     * falls back to [detectDocumentCornersFromYBufferKotlin] only on [UnsatisfiedLinkError].
     */
    fun detectDocumentCornersFromYBuffer(
        yBuffer: ByteBuffer,
        width: Int,
        height: Int,
        rowStride: Int,
        pixelStride: Int,
        rotationDegrees: Int = 0,
        maxAnalysisEdge: Int = DEFAULT_PREVIEW_MAX_EDGE
    ): ScanCorners? {
        if (width < MIN_ANALYSIS_EDGE || height < MIN_ANALYSIS_EDGE) return null
        if (rowStride < width || pixelStride < 1) return null

        lastDetectUsedRust = false
        if (NativeEdgeBridge.isAvailable()) {
            val out = borrowOutCorners()
            return try {
                val found = if (yBuffer.isDirect) {
                    NativeEdgeBridge.nativeDetectFromDirectYBuffer(
                        yBuffer = yBuffer,
                        position = yBuffer.position(),
                        limit = yBuffer.limit(),
                        width = width,
                        height = height,
                        rowStride = rowStride,
                        pixelStride = pixelStride,
                        rotationDegrees = rotationDegrees,
                        maxAnalysisEdge = maxAnalysisEdge,
                        outCorners = out
                    )
                } else {
                    val dup = yBuffer.duplicate()
                    val remaining = dup.remaining()
                    if (remaining <= 0) return null
                    val bytes = ByteArray(remaining)
                    dup.get(bytes)
                    NativeEdgeBridge.nativeDetectFromYPlane(
                        yPlane = bytes,
                        width = width,
                        height = height,
                        rowStride = rowStride,
                        pixelStride = pixelStride,
                        rotationDegrees = rotationDegrees,
                        maxAnalysisEdge = maxAnalysisEdge,
                        outCorners = out
                    )
                }
                lastDetectUsedRust = true
                if (found) cornersFromArray(out) else null
            } catch (_: UnsatisfiedLinkError) {
                lastDetectUsedRust = false
                detectDocumentCornersFromYBufferKotlin(
                    yBuffer, width, height, rowStride, pixelStride, rotationDegrees, maxAnalysisEdge
                )
            } catch (_: Throwable) {
                null
            }
        }

        return detectDocumentCornersFromYBufferKotlin(
            yBuffer, width, height, rowStride, pixelStride, rotationDegrees, maxAnalysisEdge
        )
    }

    /**
     * Pure-Kotlin reference implementation retained for `UnsatisfiedLinkError` fallback,
     * parity tests, and benchmarks.
     */
    internal fun detectDocumentCornersFromYBufferKotlin(
        yBuffer: ByteBuffer,
        width: Int,
        height: Int,
        rowStride: Int,
        pixelStride: Int,
        rotationDegrees: Int = 0,
        maxAnalysisEdge: Int = DEFAULT_PREVIEW_MAX_EDGE
    ): ScanCorners? {
        if (width < MIN_ANALYSIS_EDGE || height < MIN_ANALYSIS_EDGE) return null
        if (rowStride < width || pixelStride < 1) return null
        val buf = yBuffer.duplicate()
        val capacity = buf.remaining().toLong()
        val minRequired = (height - 1).toLong() * rowStride.toLong() +
            (width - 1).toLong() * pixelStride.toLong() + 1L
        if (minRequired <= 0L || capacity < minRequired) return null

        val targetMax = maxAnalysisEdge.coerceIn(MIN_ALLOWED_MAX_EDGE, MAX_ALLOWED_MAX_EDGE)
        val longest = max(width, height)
        val factor = if (longest > targetMax) targetMax.toFloat() / longest.toFloat() else 1f
        val dstW = (width * factor).roundToInt().coerceIn(MIN_ANALYSIS_EDGE, targetMax)
        val dstH = (height * factor).roundToInt().coerceIn(MIN_ANALYSIS_EDGE, targetMax)
        val basePos = buf.position()

        val luma = IntArray(dstW * dstH)
        return try {
            for (dy in 0 until dstH) {
                val sy = ((dy.toLong() * (height - 1)) / (dstH - 1).coerceAtLeast(1)).toInt()
                val rowOffset = basePos + sy * rowStride
                val dstRow = dy * dstW
                for (dx in 0 until dstW) {
                    val sx = ((dx.toLong() * (width - 1)) / (dstW - 1).coerceAtLeast(1)).toInt()
                    val idx = rowOffset + sx * pixelStride
                    if (idx < basePos || idx >= buf.limit()) return null
                    luma[dstRow + dx] = buf.get(idx).toInt() and 0xFF
                }
            }
            val raw = detectDocumentCornersFromLuma(luma, dstW, dstH) ?: return null
            rotateAndOrderCorners(raw, rotationDegrees, dstW, dstH)
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Core pure-JVM edge/region detector operating on row-major grayscale values `[0..255]`.
     */
    internal fun detectDocumentCornersFromLuma(
        luma: IntArray,
        width: Int,
        height: Int
    ): ScanCorners? {
        if (width < MIN_ANALYSIS_EDGE || height < MIN_ANALYSIS_EDGE) return null
        val total = width.toLong() * height.toLong()
        if (total <= 0L || luma.size.toLong() != total) return null

        var minL = 255
        var maxL = 0
        for (v in luma) {
            val c = v.coerceIn(0, 255)
            if (c < minL) minL = c
            if (c > maxL) maxL = c
        }
        if (maxL - minL < MIN_LUMA_RANGE) return null

        // 1. 3×3 Gaussian blur ([1,2,1; 2,4,2; 1,2,1] / 16)
        val blurred = gaussianBlur3x3(luma, width, height)

        // 2. Sobel gradient magnitude (|Gx| + |Gy|); suppress outer border margin when building
        //    histogram and seeding edges so vignette/frame edges never seed borders.
        val margin = borderMargin(width, height)
        val mag = IntArray(width * height)
        val gradHist = IntArray(256)
        var maxMag = 0
        var seededPixels = 0
        for (y in 1 until height - 1) {
            val row = y * width
            val prev = row - width
            val next = row + width
            val rowInMargin = y >= margin && y < height - margin
            for (x in 1 until width - 1) {
                val p00 = blurred[prev + x - 1]
                val p01 = blurred[prev + x]
                val p02 = blurred[prev + x + 1]
                val p10 = blurred[row + x - 1]
                val p12 = blurred[row + x + 1]
                val p20 = blurred[next + x - 1]
                val p21 = blurred[next + x]
                val p22 = blurred[next + x + 1]

                val gx = -p00 + p02 - (p10 shl 1) + (p12 shl 1) - p20 + p22
                val gy = -p00 - (p01 shl 1) - p02 + p20 + (p21 shl 1) + p22
                val g = abs(gx) + abs(gy)
                mag[row + x] = g
                if (rowInMargin && x >= margin && x < width - margin) {
                    if (g > maxMag) maxMag = g
                    gradHist[(g ushr 3).coerceIn(0, 255)]++
                    seededPixels++
                }
            }
        }
        if (maxMag < MIN_GRADIENT_MAX || seededPixels == 0) return null

        val otsuGradBin = computeOtsuThreshold(gradHist, seededPixels)
        val threshold = max(otsuGradBin shl 3, MIN_GRADIENT_THRESHOLD)
        val rawEdges = BooleanArray(width * height)
        var edgeCount = 0
        val yEnd = max(margin, height - margin)
        val xEnd = max(margin, width - margin)
        for (y in margin until yEnd) {
            val row = y * width
            for (x in margin until xEnd) {
                if (mag[row + x] >= threshold) {
                    rawEdges[row + x] = true
                    edgeCount++
                }
            }
        }
        if (edgeCount < (width + height)) return null

        // 3. 3×3 morphological dilation to bridge thin gaps along page borders
        val dilated = dilate3x3(rawEdges, width, height)

        // 4a. Path A: score top-5 independent edge components (no global merge).
        var best = extractPathABest(dilated, rawEdges, mag, threshold, blurred, width, height, margin)
        if (best != null && best.second >= STRONG_PATH_A_SCORE) {
            return best.first
        }

        // 4b. Path B: Otsu bright & dark masks with 3×3 morphological close (top-3 each).
        val pathB = extractPathBBest(blurred, mag, threshold, width, height)
        if (pathB != null && (best == null || pathB.second > best.second)) {
            best = pathB
        }

        return best?.first
    }

    /**
     * Rotates normalized corners clockwise by [rotationDegrees] (`0`, `90`, `180`, `270`) and
     * reorders them canonically as `(topLeft, topRight, bottomRight, bottomLeft)`.
     */
    internal fun rotateAndOrderCorners(
        corners: ScanCorners,
        rotationDegrees: Int,
        srcWidth: Int,
        srcHeight: Int
    ): ScanCorners? {
        val normRot = ((rotationDegrees % 360) + 360) % 360
        fun rot(p: NormalizedPoint): NormalizedPoint = when (normRot) {
            90 -> NormalizedPoint(1f - p.y, p.x)
            180 -> NormalizedPoint(1f - p.x, 1f - p.y)
            270 -> NormalizedPoint(p.y, 1f - p.x)
            else -> p
        }
        val pts = listOf(
            rot(corners.topLeft),
            rot(corners.topRight),
            rot(corners.bottomRight),
            rot(corners.bottomLeft)
        )
        val outW = if (normRot == 90 || normRot == 270) srcHeight else srcWidth
        val outH = if (normRot == 90 || normRot == 270) srcWidth else srcHeight
        return orderAndValidateQuad(pts, outW, outH)
    }

    private fun gaussianBlur3x3(src: IntArray, width: Int, height: Int): IntArray {
        val dst = IntArray(width * height)
        for (y in 0 until height) {
            val ym = max(0, y - 1) * width
            val y0 = y * width
            val yp = min(height - 1, y + 1) * width
            for (x in 0 until width) {
                val xm = max(0, x - 1)
                val xp = min(width - 1, x + 1)
                val sum = src[ym + xm] + (src[ym + x] shl 1) + src[ym + xp] +
                    (src[y0 + xm] shl 1) + (src[y0 + x] shl 2) + (src[y0 + xp] shl 1) +
                    src[yp + xm] + (src[yp + x] shl 1) + src[yp + xp]
                dst[y0 + x] = sum ushr 4
            }
        }
        return dst
    }

    private fun dilate3x3(src: BooleanArray, width: Int, height: Int): BooleanArray {
        val dst = BooleanArray(width * height)
        for (y in 1 until height - 1) {
            val row = y * width
            val prev = row - width
            val next = row + width
            for (x in 1 until width - 1) {
                if (src[row + x]) {
                    dst[prev + x - 1] = true; dst[prev + x] = true; dst[prev + x + 1] = true
                    dst[row + x - 1] = true; dst[row + x] = true; dst[row + x + 1] = true
                    dst[next + x - 1] = true; dst[next + x] = true; dst[next + x + 1] = true
                }
            }
        }
        return dst
    }

    private fun computeOtsuThreshold(hist: IntArray, total: Int): Int {
        if (total <= 0) return 0
        var sumAll = 0.0
        for (i in 0..255) sumAll += i * hist[i]

        var sumB = 0.0
        var wB = 0
        var maxVar = -1.0
        var bestT = 0
        for (t in 0..255) {
            wB += hist[t]
            if (wB == 0) continue
            val wF = total - wB
            if (wF == 0) break
            sumB += t * hist[t]
            val mB = sumB / wB
            val mF = (sumAll - sumB) / wF
            val diff = mB - mF
            val between = wB.toDouble() * wF.toDouble() * diff * diff
            if (between > maxVar) {
                maxVar = between
                bestT = t
            }
        }
        return bestT
    }

    private fun extractPathABest(
        dilated: BooleanArray,
        rawEdges: BooleanArray,
        gradMag: IntArray,
        gradThresh: Int,
        luma: IntArray,
        width: Int,
        height: Int,
        margin: Int
    ): Pair<ScanCorners, Float>? {
        val size = width * height
        val visited = BooleanArray(size)
        val queue = IntArray(size)
        val frameArea = width.toFloat() * height.toFloat()
        val rightBorder = max(0, width - 1 - margin)
        val bottomBorder = max(0, height - 1 - margin)

        class CompCandidate(
            val rankScore: Float,
            val rowMinX: IntArray,
            val rowMaxX: IntArray
        )

        val top5 = ArrayList<CompCandidate>(TOP_EDGE_COMPONENTS + 1)
        val compMinX = IntArray(height) { width }
        val compMaxX = IntArray(height) { -1 }

        for (start in 0 until size) {
            if (!dilated[start] || visited[start]) continue
            var head = 0
            var tail = 0
            visited[start] = true
            queue[tail++] = start
            var minX = width
            var maxX = 0
            var minY = height
            var maxY = 0
            var rawCount = 0
            var tTop = false
            var tBot = false
            var tLeft = false
            var tRight = false
            while (head < tail) {
                val idx = queue[head++]
                val y = idx / width
                val x = idx - y * width
                if (rawEdges[idx]) {
                    rawCount++
                    if (x < compMinX[y]) compMinX[y] = x
                    if (x > compMaxX[y]) compMaxX[y] = x
                    if (y <= margin) tTop = true
                    if (y >= bottomBorder) tBot = true
                    if (x <= margin) tLeft = true
                    if (x >= rightBorder) tRight = true
                }
                if (x < minX) minX = x
                if (x > maxX) maxX = x
                if (y < minY) minY = y
                if (y > maxY) maxY = y

                for (d in 0 until 4) {
                    val nx = x + DX4[d]
                    val ny = y + DY4[d]
                    if (nx in 0 until width && ny in 0 until height) {
                        val nIdx = ny * width + nx
                        if (dilated[nIdx] && !visited[nIdx]) {
                            visited[nIdx] = true
                            queue[tail++] = nIdx
                        }
                    }
                }
            }
            val borderTouches = (if (tTop) 1 else 0) + (if (tBot) 1 else 0) +
                (if (tLeft) 1 else 0) + (if (tRight) 1 else 0)
            val bboxArea = ((maxX - minX + 1).toFloat() * (maxY - minY + 1).toFloat()) / frameArea
            if (rawCount >= 24 &&
                borderTouches < 3 &&
                bboxArea in MIN_PATH_A_BBOX_AREA..MAX_PATH_A_BBOX_AREA
            ) {
                val rankScore = rawCount.toFloat() * sqrt(bboxArea)
                val dominates = top5.size < TOP_EDGE_COMPONENTS || rankScore > top5.last().rankScore
                if (dominates) {
                    top5.add(CompCandidate(rankScore, compMinX.clone(), compMaxX.clone()))
                    top5.sortByDescending { it.rankScore }
                    if (top5.size > TOP_EDGE_COMPONENTS) {
                        top5.removeAt(top5.lastIndex)
                    }
                }
            }
            for (y in minY..maxY) {
                compMinX[y] = width
                compMaxX[y] = -1
            }
        }

        var best: Pair<ScanCorners, Float>? = null
        for (comp in top5) {
            val hull = convexHullFromRowExtrema(comp.rowMinX, comp.rowMaxX, width, height)
            val candidate = fitAndScoreQuad(hull, gradMag, gradThresh, luma, width, height)
            if (candidate != null && (best == null || candidate.second > best.second)) {
                best = candidate
            }
        }
        return best
    }

    private fun morphologicalClose3x3(mask: BooleanArray, width: Int, height: Int): BooleanArray {
        val size = width * height
        val dilated = BooleanArray(size)
        for (y in 0 until height) {
            val row = y * width
            val y0 = max(0, y - 1)
            val y1 = min(height - 1, y + 1)
            for (x in 0 until width) {
                if (mask[row + x]) {
                    val x0 = max(0, x - 1)
                    val x1 = min(width - 1, x + 1)
                    for (ny in y0..y1) {
                        val nrow = ny * width
                        for (nx in x0..x1) {
                            dilated[nrow + nx] = true
                        }
                    }
                }
            }
        }
        val closed = BooleanArray(size)
        for (y in 1 until height - 1) {
            val prev = (y - 1) * width
            val row = y * width
            val next = (y + 1) * width
            for (x in 1 until width - 1) {
                closed[row + x] = dilated[prev + x - 1] && dilated[prev + x] && dilated[prev + x + 1] &&
                    dilated[row + x - 1] && dilated[row + x] && dilated[row + x + 1] &&
                    dilated[next + x - 1] && dilated[next + x] && dilated[next + x + 1]
            }
        }
        return closed
    }

    private fun extractPathBBest(
        blurred: IntArray,
        gradMag: IntArray,
        gradThresh: Int,
        width: Int,
        height: Int
    ): Pair<ScanCorners, Float>? {
        val hist = IntArray(256)
        for (v in blurred) hist[v.coerceIn(0, 255)]++
        val otsu = computeOtsuThreshold(hist, blurred.size)

        val brightRaw = BooleanArray(blurred.size) { blurred[it] >= otsu }
        val darkRaw = BooleanArray(blurred.size) { blurred[it] < otsu }

        var best: Pair<ScanCorners, Float>? = null
        for (rawMask in arrayOf(brightRaw, darkRaw)) {
            val closed = morphologicalClose3x3(rawMask, width, height)
            val candidate = scoreTopRegions(closed, gradMag, gradThresh, blurred, width, height)
            if (candidate != null && (best == null || candidate.second > best.second)) {
                best = candidate
            }
        }
        return best
    }

    private fun scoreTopRegions(
        mask: BooleanArray,
        gradMag: IntArray,
        gradThresh: Int,
        luma: IntArray,
        width: Int,
        height: Int
    ): Pair<ScanCorners, Float>? {
        val size = width * height
        val visited = BooleanArray(size)
        val queue = IntArray(size)
        val frameArea = width.toFloat() * height.toFloat()
        val minAreaPx = (frameArea * MIN_QUAD_AREA_FRACTION).toInt()
        val maxAreaPx = (frameArea * MAX_QUAD_AREA_FRACTION).toInt()
        val maxSpanW = width.toFloat() * MAX_PATH_B_SPAN_FRACTION
        val maxSpanH = height.toFloat() * MAX_PATH_B_SPAN_FRACTION

        class CompCandidate(
            val rankScore: Float,
            val rowMinX: IntArray,
            val rowMaxX: IntArray
        )

        val top3 = ArrayList<CompCandidate>(TOP_REGION_COMPONENTS + 1)
        val compMinX = IntArray(height) { width }
        val compMaxX = IntArray(height) { -1 }

        for (start in 0 until size) {
            if (!mask[start] || visited[start]) continue
            var head = 0
            var tail = 0
            visited[start] = true
            queue[tail++] = start
            var minX = width
            var maxX = 0
            var minY = height
            var maxY = 0
            var tTop = false
            var tBot = false
            var tLeft = false
            var tRight = false
            while (head < tail) {
                val idx = queue[head++]
                val y = idx / width
                val x = idx - y * width
                if (x < compMinX[y]) compMinX[y] = x
                if (x > compMaxX[y]) compMaxX[y] = x
                if (x < minX) minX = x
                if (x > maxX) maxX = x
                if (y < minY) minY = y
                if (y > maxY) maxY = y
                if (y <= 1) tTop = true
                if (y >= height - 2) tBot = true
                if (x <= 1) tLeft = true
                if (x >= width - 2) tRight = true
                for (d in 0 until 4) {
                    val nx = x + DX4[d]
                    val ny = y + DY4[d]
                    if (nx in 0 until width && ny in 0 until height) {
                        val nIdx = ny * width + nx
                        if (mask[nIdx] && !visited[nIdx]) {
                            visited[nIdx] = true
                            queue[tail++] = nIdx
                        }
                    }
                }
            }
            val borderTouches = (if (tTop) 1 else 0) + (if (tBot) 1 else 0) +
                (if (tLeft) 1 else 0) + (if (tRight) 1 else 0)
            val spanW = (maxX - minX + 1).toFloat()
            val spanH = (maxY - minY + 1).toFloat()
            val spansFullFrame = spanW >= maxSpanW && spanH >= maxSpanH
            if (tail in minAreaPx..maxAreaPx && borderTouches < 3 && !spansFullFrame) {
                val rankScore = tail.toFloat()
                val dominates = top3.size < TOP_REGION_COMPONENTS || rankScore > top3.last().rankScore
                if (dominates) {
                    top3.add(CompCandidate(rankScore, compMinX.clone(), compMaxX.clone()))
                    top3.sortByDescending { it.rankScore }
                    if (top3.size > TOP_REGION_COMPONENTS) {
                        top3.removeAt(top3.lastIndex)
                    }
                }
            }
            for (y in minY..maxY) {
                compMinX[y] = width
                compMaxX[y] = -1
            }
        }

        var best: Pair<ScanCorners, Float>? = null
        for (comp in top3) {
            val hull = convexHullFromRowExtrema(comp.rowMinX, comp.rowMaxX, width, height)
            val candidate = fitAndScoreQuad(hull, gradMag, gradThresh, luma, width, height)
            if (candidate != null && (best == null || candidate.second > best.second)) {
                best = candidate
            }
        }
        return best
    }

    private data class IntPoint(val x: Int, val y: Int)

    /**
     * Exact Andrew's monotone-chain convex hull built strictly from each row's leftmost and rightmost
     * occupied pixel (exact for integer-grid silhouettes while capping input to `<= 2 * height`).
     */
    private fun convexHullFromRowExtrema(
        rowMinX: IntArray,
        rowMaxX: IntArray,
        width: Int,
        height: Int
    ): List<IntPoint> {
        val pts = ArrayList<IntPoint>(height * 2)
        for (y in 0 until height) {
            val minX = rowMinX[y]
            val maxX = rowMaxX[y]
            if (maxX >= minX && minX in 0 until width && maxX in 0 until width) {
                pts.add(IntPoint(minX, y))
                if (maxX != minX) pts.add(IntPoint(maxX, y))
            }
        }
        if (pts.size < 4) return emptyList()

        pts.sortWith(compareBy<IntPoint> { it.x }.thenBy { it.y })

        val lower = ArrayList<IntPoint>(pts.size)
        for (p in pts) {
            while (lower.size >= 2 && cross(lower[lower.size - 2], lower[lower.size - 1], p) <= 0L) {
                lower.removeAt(lower.size - 1)
            }
            lower.add(p)
        }
        val upper = ArrayList<IntPoint>(pts.size)
        for (i in pts.lastIndex downTo 0) {
            val p = pts[i]
            while (upper.size >= 2 && cross(upper[upper.size - 2], upper[upper.size - 1], p) <= 0L) {
                upper.removeAt(upper.size - 1)
            }
            upper.add(p)
        }
        lower.removeAt(lower.lastIndex)
        upper.removeAt(upper.lastIndex)
        lower.addAll(upper)
        return lower
    }

    private fun cross(a: IntPoint, b: IntPoint, c: IntPoint): Long {
        return (b.x - a.x).toLong() * (c.y - a.y).toLong() -
            (b.y - a.y).toLong() * (c.x - a.x).toLong()
    }

    private fun triangleArea2(a: IntPoint, b: IntPoint, c: IntPoint): Long {
        return abs(cross(a, b, c))
    }

    private fun quadArea2(a: IntPoint, b: IntPoint, c: IntPoint, d: IntPoint): Long {
        val s1 = a.x.toLong() * b.y - b.x.toLong() * a.y
        val s2 = b.x.toLong() * c.y - c.x.toLong() * b.y
        val s3 = c.x.toLong() * d.y - d.x.toLong() * c.y
        val s4 = d.x.toLong() * a.y - a.x.toLong() * d.y
        return abs(s1 + s2 + s3 + s4)
    }

    private fun fitAndScoreQuad(
        hull: List<IntPoint>,
        gradMag: IntArray,
        gradThresh: Int,
        luma: IntArray,
        width: Int,
        height: Int
    ): Pair<ScanCorners, Float>? {
        if (hull.size < 4) return null

        val workingHull = if (hull.size > MAX_HULL_SIMPLIFY_VERTICES) {
            simplifyByMinArea(hull, MAX_HULL_SIMPLIFY_VERTICES)
        } else {
            hull
        }

        val wDenom = (width - 1).coerceAtLeast(1).toFloat()
        val hDenom = (height - 1).coerceAtLeast(1).toFloat()
        fun eval(pts: List<IntPoint>): Pair<ScanCorners, Float>? {
            val normalized = pts.map {
                NormalizedPoint(
                    x = (it.x / wDenom).coerceIn(0f, 1f),
                    y = (it.y / hDenom).coerceIn(0f, 1f)
                )
            }
            val ordered = orderAndValidateQuad(normalized, width, height) ?: return null
            val score = scoreQuadCandidate(ordered, gradMag, gradThresh, luma, width, height) ?: return null
            return ordered to score
        }

        val vwQuad = simplifyByMinArea(workingHull, 4)
        val ascentQuad = maxAreaQuadCoordinateAscent(workingHull)

        val vwRes = if (vwQuad.size == 4) eval(vwQuad) else null
        val ascRes = ascentQuad?.let { eval(it) }

        return when {
            vwRes != null && ascRes != null -> if (ascRes.second >= vwRes.second) ascRes else vwRes
            vwRes != null -> vwRes
            ascRes != null -> ascRes
            else -> null
        }
    }

    /**
     * Validates frame-hugging bounds, 4-side Sobel gradient edge support, and inside-vs-outside
     * luma contrast, returning a composite quality score (`> 0`) or `null` if rejected.
     */
    internal fun scoreQuadCandidate(
        quad: ScanCorners,
        gradMag: IntArray,
        gradThresh: Int,
        luma: IntArray,
        width: Int,
        height: Int
    ): Float? {
        val total = width.toLong() * height.toLong()
        if (width < MIN_ANALYSIS_EDGE || height < MIN_ANALYSIS_EDGE ||
            gradMag.size.toLong() != total || luma.size.toLong() != total
        ) {
            return null
        }

        val pts = arrayOf(quad.topLeft, quad.topRight, quad.bottomRight, quad.bottomLeft)

        var huggingCorners = 0
        for (p in pts) {
            if (p.x <= CORNER_HUG_MARGIN || p.x >= 1f - CORNER_HUG_MARGIN ||
                p.y <= CORNER_HUG_MARGIN || p.y >= 1f - CORNER_HUG_MARGIN
            ) {
                huggingCorners++
            }
        }
        if (huggingCorners >= 3) return null

        var huggingEdges = 0
        for (i in 0 until 4) {
            val a = pts[i]
            val b = pts[(i + 1) % 4]
            val sameLeft = a.x <= EDGE_HUG_MARGIN && b.x <= EDGE_HUG_MARGIN
            val sameRight = a.x >= 1f - EDGE_HUG_MARGIN && b.x >= 1f - EDGE_HUG_MARGIN
            val sameTop = a.y <= EDGE_HUG_MARGIN && b.y <= EDGE_HUG_MARGIN
            val sameBottom = a.y >= 1f - EDGE_HUG_MARGIN && b.y >= 1f - EDGE_HUG_MARGIN
            if (sameLeft || sameRight || sameTop || sameBottom) {
                huggingEdges++
            }
        }
        if (huggingEdges >= 2) return null

        val wDenom = (width - 1).coerceAtLeast(1).toFloat()
        val hDenom = (height - 1).coerceAtLeast(1).toFloat()
        val maxXi = width - 1
        val maxYi = height - 1
        val supportThresh = max(gradThresh.toFloat() * EDGE_SUPPORT_THRESH_SCALE, MIN_EDGE_SUPPORT_THRESHOLD)

        val edgeSupports = FloatArray(4)
        var inSum = 0f
        var inCount = 0
        var outSum = 0f
        var outCount = 0

        for (i in 0 until 4) {
            val a = pts[i]
            val b = pts[(i + 1) % 4]
            val ax = a.x * wDenom
            val ay = a.y * hDenom
            val bx = b.x * wDenom
            val by = b.y * hDenom
            val dx = bx - ax
            val dy = by - ay
            val len = hypot(dx, dy)
            if (!len.isFinite() || len < 1f) return null
            // Outward unit normal for clockwise screen-space polygon (+y downward).
            val nx = dy / len
            val ny = -dx / len

            var hits = 0
            val denomS = (EDGE_SUPPORT_SAMPLES - 1).coerceAtLeast(1).toFloat()
            for (s in 0 until EDGE_SUPPORT_SAMPLES) {
                val t = 0.10f + 0.80f * (s.toFloat() / denomS)
                val px = ax + dx * t
                val py = ay + dy * t
                var found = false
                for (d in -EDGE_SUPPORT_WINDOW..EDGE_SUPPORT_WINDOW) {
                    val df = d.toFloat()
                    val sx = (px + nx * df).roundToInt()
                    val sy = (py + ny * df).roundToInt()
                    if (sx in 0..maxXi && sy in 0..maxYi) {
                        if (gradMag[sy * width + sx].toFloat() >= supportThresh) {
                            found = true
                            break
                        }
                    }
                }
                if (found) hits++
            }
            edgeSupports[i] = hits.toFloat() / EDGE_SUPPORT_SAMPLES.toFloat()

            val denomC = (CONTRAST_EDGE_SAMPLES - 1).coerceAtLeast(1).toFloat()
            for (s in 0 until CONTRAST_EDGE_SAMPLES) {
                val t = 0.15f + 0.70f * (s.toFloat() / denomC)
                val px = ax + dx * t
                val py = ay + dy * t
                for (d in floatArrayOf(4f, 6f)) {
                    val ix = (px - nx * d).roundToInt().coerceIn(0, maxXi)
                    val iy = (py - ny * d).roundToInt().coerceIn(0, maxYi)
                    inSum += luma[iy * width + ix].toFloat()
                    inCount++
                }
                for (d in floatArrayOf(4f, 6f, 8f)) {
                    val ox = (px + nx * d).roundToInt().coerceIn(0, maxXi)
                    val oy = (py + ny * d).roundToInt().coerceIn(0, maxYi)
                    outSum += luma[oy * width + ox].toFloat()
                    outCount++
                }
            }
        }

        val minSupport = min(min(edgeSupports[0], edgeSupports[1]), min(edgeSupports[2], edgeSupports[3]))
        val strongEdges = edgeSupports.count { it >= STRONG_EDGE_SUPPORT }
        val meanSupport = (edgeSupports[0] + edgeSupports[1] + edgeSupports[2] + edgeSupports[3]) * 0.25f

        if (minSupport < MIN_SINGLE_EDGE_SUPPORT ||
            strongEdges < MIN_STRONG_EDGES ||
            meanSupport < MIN_MEAN_EDGE_SUPPORT
        ) {
            return null
        }

        if (inCount == 0 || outCount == 0) return null
        val contrast = abs((inSum / inCount) - (outSum / outCount))
        if (contrast < MIN_CONTRAST_DELTA && meanSupport < HIGH_CONFIDENCE_EDGE_SUPPORT) {
            return null
        }

        val contrastFactor = (contrast / 48f).coerceIn(0.45f, 1.35f)

        val wF = width.toDouble()
        val hF = height.toDouble()
        var angleErrSum = 0.0
        for (i in 0 until 4) {
            val prev = pts[(i + 3) % 4]
            val curr = pts[i]
            val next = pts[(i + 1) % 4]
            val ux = (prev.x - curr.x) * wF
            val uy = (prev.y - curr.y) * hF
            val vx = (next.x - curr.x) * wF
            val vy = (next.y - curr.y) * hF
            val denom = hypot(ux, uy) * hypot(vx, vy)
            if (denom <= 1e-6) return null
            val deg = acos(((ux * vx + uy * vy) / denom).coerceIn(-1.0, 1.0)) * (180.0 / PI)
            angleErrSum += abs(deg - 90.0)
        }
        val avgAngleErr = (angleErrSum * 0.25).toFloat()
        val rectangularityFactor = (1f - (avgAngleErr / 90f) * 0.5f).coerceIn(0.5f, 1f)

        val score = meanSupport * (0.6f + 0.4f * minSupport) * contrastFactor * rectangularityFactor
        return if (score.isFinite() && score > 0f) score else null
    }

    /**
     * Repeatedly removes the vertex forming the smallest triangle with its two neighbors
     * (exact area-preserving simplification for convex hulls).
     */
    private fun simplifyByMinArea(hull: List<IntPoint>, targetVertices: Int): List<IntPoint> {
        if (hull.size <= targetVertices) return hull
        val poly = hull.toMutableList()
        while (poly.size > targetVertices) {
            var minIdx = 0
            var minArea = Long.MAX_VALUE
            val n = poly.size
            for (i in 0 until n) {
                val a = poly[(i - 1 + n) % n]
                val b = poly[i]
                val c = poly[(i + 1) % n]
                val area = triangleArea2(a, b, c)
                if (area < minArea) {
                    minArea = area
                    minIdx = i
                }
            }
            poly.removeAt(minIdx)
        }
        return poly
    }

    /**
     * Initializes 4 extreme vertices on the convex hull and refines each index along its arc
     * via cyclic coordinate ascent to maximize inscribed quadrilateral area.
     */
    private fun maxAreaQuadCoordinateAscent(hull: List<IntPoint>): List<IntPoint>? {
        val n = hull.size
        if (n < 4) return null
        if (n == 4) return hull

        val seedIndices = intArrayOf(
            hull.indices.minByOrNull { hull[it].x + hull[it].y } ?: 0,
            hull.indices.maxByOrNull { hull[it].x - hull[it].y } ?: 1,
            hull.indices.maxByOrNull { hull[it].x + hull[it].y } ?: 2,
            hull.indices.minByOrNull { hull[it].x - hull[it].y } ?: 3
        ).distinct().sorted().toMutableList()

        val idx = if (seedIndices.size == 4) {
            seedIndices.toIntArray()
        } else {
            intArrayOf(0, n / 4, n / 2, (3 * n) / 4)
        }

        var bestArea = quadArea2(hull[idx[0]], hull[idx[1]], hull[idx[2]], hull[idx[3]])
        repeat(4) {
            var improved = false
            for (k in 0 until 4) {
                val prev = idx[(k + 3) % 4]
                val next = idx[(k + 1) % 4]
                var cur = (prev + 1) % n
                var bestIdx = idx[k]
                while (cur != next) {
                    val area = when (k) {
                        0 -> quadArea2(hull[cur], hull[idx[1]], hull[idx[2]], hull[idx[3]])
                        1 -> quadArea2(hull[idx[0]], hull[cur], hull[idx[2]], hull[idx[3]])
                        2 -> quadArea2(hull[idx[0]], hull[idx[1]], hull[cur], hull[idx[3]])
                        else -> quadArea2(hull[idx[0]], hull[idx[1]], hull[idx[2]], hull[cur])
                    }
                    if (area > bestArea) {
                        bestArea = area
                        bestIdx = cur
                        improved = true
                    }
                    cur = (cur + 1) % n
                }
                idx[k] = bestIdx
            }
            if (!improved) return@repeat
        }
        return listOf(hull[idx[0]], hull[idx[1]], hull[idx[2]], hull[idx[3]])
    }

    /**
     * Canonically orders 4 normalized points as `(topLeft, topRight, bottomRight, bottomLeft)`
     * in clockwise screen order and validates finiteness, strict convexity, area (`10%..88%`),
     * minimum edge span (`>= 0.15f`), and pixel-space interior angles (`45°..135°`).
     */
    internal fun orderAndValidateQuad(
        points: List<NormalizedPoint>,
        pixelWidth: Int,
        pixelHeight: Int
    ): ScanCorners? {
        if (points.size != 4) return null
        if (points.any { !it.x.isFinite() || !it.y.isFinite() }) return null
        if (pixelWidth <= 0 || pixelHeight <= 0) return null

        val clamped = points.map {
            NormalizedPoint(it.x.coerceIn(0f, 1f), it.y.coerceIn(0f, 1f))
        }
        val cx = clamped.sumOf { it.x.toDouble() } / 4.0
        val cy = clamped.sumOf { it.y.toDouble() } / 4.0

        // Sort clockwise around centroid in screen coordinates (+y downward)
        val sorted = clamped.sortedBy { atan2(it.y.toDouble() - cy, it.x.toDouble() - cx) }

        // Rotate cycle so vertex with smallest (x + y) sits at index 0 (top-left)
        val tlIndex = sorted.indices.minByOrNull { sorted[it].x + sorted[it].y } ?: return null
        val ordered = List(4) { i -> sorted[(tlIndex + i) % 4] }

        val corners = ScanCorners(
            topLeft = ordered[0],
            topRight = ordered[1],
            bottomRight = ordered[2],
            bottomLeft = ordered[3]
        )
        if (!corners.isValidConvexQuad()) return null

        // Quad area fraction in [0.10f, 0.88f]
        var shoelace = 0.0
        for (i in 0 until 4) {
            val a = ordered[i]
            val b = ordered[(i + 1) % 4]
            shoelace += a.x.toDouble() * b.y.toDouble() - b.x.toDouble() * a.y.toDouble()
        }
        val areaFraction = (abs(shoelace) * 0.5).toFloat()
        if (!areaFraction.isFinite() ||
            areaFraction < MIN_QUAD_AREA_FRACTION ||
            areaFraction > MAX_QUAD_AREA_FRACTION
        ) {
            return null
        }

        // Minimum normalized edge span >= 0.15f
        for (i in 0 until 4) {
            val a = ordered[i]
            val b = ordered[(i + 1) % 4]
            val edgeLen = hypot(b.x - a.x, b.y - a.y)
            if (!edgeLen.isFinite() || edgeLen < MIN_EDGE_SPAN_NORMALIZED) return null
        }

        // Interior angles in pixel space within [45°, 135°]
        val wF = pixelWidth.toDouble()
        val hF = pixelHeight.toDouble()
        for (i in 0 until 4) {
            val prev = ordered[(i + 3) % 4]
            val curr = ordered[i]
            val next = ordered[(i + 1) % 4]
            val ux = (prev.x - curr.x) * wF
            val uy = (prev.y - curr.y) * hF
            val vx = (next.x - curr.x) * wF
            val vy = (next.y - curr.y) * hF
            val uLen = hypot(ux, uy)
            val vLen = hypot(vx, vy)
            if (uLen <= 1e-6 || vLen <= 1e-6) return null
            val cosTheta = ((ux * vx + uy * vy) / (uLen * vLen)).coerceIn(-1.0, 1.0)
            val deg = acos(cosTheta) * (180.0 / PI)
            if (!deg.isFinite() || deg < MIN_INTERIOR_ANGLE_DEG || deg > MAX_INTERIOR_ANGLE_DEG) {
                return null
            }
        }

        return corners
    }
}
