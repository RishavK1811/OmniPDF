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
 * 4. 3×3 morphological dilation to bridge thin border gaps.
 * 5. Dominant boundary extraction (largest closed/outer edge component, with Otsu bright/dark
 *    region fallback when a border has glare gaps).
 * 6. Exact monotone-chain convex hull (row min/max extrema) + 4-corner quad fitting
 *    (comparing cyclic coordinate-ascent max-area 4-gon and Visvalingam-Whyatt simplification).
 * 7. Strict geometric validation (finite `[0..1]`, strict convexity, `15%..96%` area,
 *    edge span `>= 0.15f`, pixel-space interior angles in `45°..135°`) + canonical TL/TR/BR/BL ordering.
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

    private const val MIN_QUAD_AREA_FRACTION = 0.15f
    private const val MAX_QUAD_AREA_FRACTION = 0.96f
    private const val MIN_EDGE_SPAN_NORMALIZED = 0.15f
    private const val MIN_INTERIOR_ANGLE_DEG = 45.0
    private const val MAX_INTERIOR_ANGLE_DEG = 135.0
    private const val MAX_HULL_SIMPLIFY_VERTICES = 48

    private val DX4 = intArrayOf(1, -1, 0, 0)
    private val DY4 = intArrayOf(0, 0, 1, -1)

    /**
     * Detects the dominant document quadrilateral in [bitmap].
     * Returns `null` cleanly if the bitmap is invalid, uniform, or has no reliable page border.
     */
    fun detectDocumentCorners(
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
     * Zero-full-copy variant for CameraX `imageProxy.planes[0].buffer`.
     * Reads only downsampled pixels directly from a duplicated [ByteBuffer] view.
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

        // 2. Sobel gradient magnitude (|Gx| + |Gy|) + adaptive Otsu threshold
        val mag = IntArray(width * height)
        val gradHist = IntArray(256)
        var maxMag = 0
        for (y in 1 until height - 1) {
            val row = y * width
            val prev = row - width
            val next = row + width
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
                if (g > maxMag) maxMag = g
                gradHist[(g ushr 3).coerceIn(0, 255)]++
            }
        }
        if (maxMag < MIN_GRADIENT_MAX) return null

        val innerPixels = (width - 2) * (height - 2)
        val otsuGradBin = computeOtsuThreshold(gradHist, innerPixels)
        val threshold = max(otsuGradBin shl 3, MIN_GRADIENT_THRESHOLD)
        val rawEdges = BooleanArray(width * height)
        var edgeCount = 0
        for (i in mag.indices) {
            if (mag[i] >= threshold) {
                rawEdges[i] = true
                edgeCount++
            }
        }
        if (edgeCount < (width + height)) return null

        // 3. 3×3 morphological dilation to bridge thin gaps along page borders
        val dilated = dilate3x3(rawEdges, width, height)

        // 4a. Primary candidate: largest connected edge component (mapped back to undilated edge points)
        val edgeCandidate = extractFromLargestEdgeComponent(dilated, rawEdges, width, height)
        if (edgeCandidate != null) return edgeCandidate

        // 4b. Secondary candidate: all non-isolated raw edge pixels (handles broken corner glare)
        val filteredEdgePts = collectFilteredEdgePoints(dilated, rawEdges, width, height)
        if (filteredEdgePts != null) {
            val hull = convexHullFromRowExtrema(filteredEdgePts.first, filteredEdgePts.second, width, height)
            val quad = fitAndValidateQuad(hull, width, height)
            if (quad != null) return quad
        }

        // 4c. Fallback candidate: Otsu luma foreground blob (handles bright paper on darker desk
        //     or dark paper on bright surface when border edges are faint or partially occluded).
        return extractFromOtsuRegion(blurred, width, height)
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

    private fun extractFromLargestEdgeComponent(
        dilated: BooleanArray,
        rawEdges: BooleanArray,
        width: Int,
        height: Int
    ): ScanCorners? {
        val size = width * height
        val visited = BooleanArray(size)
        val queue = IntArray(size)
        val frameArea = width.toFloat() * height.toFloat()

        data class CompStats(
            val startIdx: Int,
            val pixelCount: Int,
            val bboxAreaFraction: Float,
            val minX: Int,
            val maxX: Int,
            val minY: Int,
            val maxY: Int
        )

        val candidates = ArrayList<CompStats>(8)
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
            while (head < tail) {
                val idx = queue[head++]
                val y = idx / width
                val x = idx - y * width
                if (rawEdges[idx]) rawCount++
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
            val bboxArea = ((maxX - minX + 1).toFloat() * (maxY - minY + 1).toFloat()) / frameArea
            if (rawCount >= 24 && bboxArea >= MIN_QUAD_AREA_FRACTION && bboxArea <= 0.99f) {
                candidates.add(CompStats(start, rawCount, bboxArea, minX, maxX, minY, maxY))
            }
        }
        if (candidates.isEmpty()) return null

        // Prefer the dominant component by raw edge pixels * sqrt(bboxArea) so the outer page loop
        // wins over small dense text blocks inside the page.
        candidates.sortByDescending { it.pixelCount.toFloat() * sqrt(it.bboxAreaFraction) }

        val topLimit = min(3, candidates.size)
        val compVisited = BooleanArray(size)
        for (c in 0 until topLimit) {
            val comp = candidates[c]
            val rowMinX = IntArray(height) { width }
            val rowMaxX = IntArray(height) { -1 }

            var head = 0
            var tail = 0
            compVisited[comp.startIdx] = true
            queue[tail++] = comp.startIdx
            while (head < tail) {
                val idx = queue[head++]
                val y = idx / width
                val x = idx - y * width
                if (rawEdges[idx]) {
                    if (x < rowMinX[y]) rowMinX[y] = x
                    if (x > rowMaxX[y]) rowMaxX[y] = x
                }
                for (d in 0 until 4) {
                    val nx = x + DX4[d]
                    val ny = y + DY4[d]
                    if (nx in 0 until width && ny in 0 until height) {
                        val nIdx = ny * width + nx
                        if (dilated[nIdx] && !compVisited[nIdx]) {
                            compVisited[nIdx] = true
                            queue[tail++] = nIdx
                        }
                    }
                }
            }

            val hull = convexHullFromRowExtrema(rowMinX, rowMaxX, width, height)
            val quad = fitAndValidateQuad(hull, width, height)
            if (quad != null) return quad
        }
        return null
    }

    private fun collectFilteredEdgePoints(
        dilated: BooleanArray,
        rawEdges: BooleanArray,
        width: Int,
        height: Int
    ): Pair<IntArray, IntArray>? {
        val size = width * height
        val visited = BooleanArray(size)
        val queue = IntArray(size)
        val rowMinX = IntArray(height) { width }
        val rowMaxX = IntArray(height) { -1 }
        var kept = 0

        for (start in 0 until size) {
            if (!dilated[start] || visited[start]) continue
            var head = 0
            var tail = 0
            visited[start] = true
            queue[tail++] = start
            while (head < tail) {
                val idx = queue[head++]
                val y = idx / width
                val x = idx - y * width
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
            // Discard small isolated specks/noise blobs
            if (tail >= max(24, min(width, height) / 3)) {
                for (k in 0 until tail) {
                    val idx = queue[k]
                    if (rawEdges[idx]) {
                        val y = idx / width
                        val x = idx - y * width
                        if (x < rowMinX[y]) rowMinX[y] = x
                        if (x > rowMaxX[y]) rowMaxX[y] = x
                        kept++
                    }
                }
            }
        }
        return if (kept >= 24) rowMinX to rowMaxX else null
    }

    private fun extractFromOtsuRegion(blurred: IntArray, width: Int, height: Int): ScanCorners? {
        val hist = IntArray(256)
        for (v in blurred) hist[v.coerceIn(0, 255)]++
        val otsu = computeOtsuThreshold(hist, blurred.size)

        // Try bright foreground (white paper on darker desk) first, then dark foreground.
        val brightMask = BooleanArray(blurred.size) { blurred[it] >= otsu }
        detectQuadFromForegroundMask(brightMask, width, height)?.let { return it }

        val darkMask = BooleanArray(blurred.size) { blurred[it] < otsu }
        return detectQuadFromForegroundMask(darkMask, width, height)
    }

    private fun detectQuadFromForegroundMask(
        mask: BooleanArray,
        width: Int,
        height: Int
    ): ScanCorners? {
        val size = width * height
        val visited = BooleanArray(size)
        val queue = IntArray(size)
        val frameArea = width.toFloat() * height.toFloat()
        val minAreaPx = (frameArea * MIN_QUAD_AREA_FRACTION).toInt()
        val maxAreaPx = (frameArea * MAX_QUAD_AREA_FRACTION).toInt()

        var bestStart = -1
        var bestCount = 0
        var bestTouchesAllEdges = true

        for (start in 0 until size) {
            if (!mask[start] || visited[start]) continue
            var head = 0
            var tail = 0
            visited[start] = true
            queue[tail++] = start
            var tTop = false; var tBot = false; var tLeft = false; var tRight = false
            while (head < tail) {
                val idx = queue[head++]
                val y = idx / width
                val x = idx - y * width
                if (y == 0) tTop = true
                if (y == height - 1) tBot = true
                if (x == 0) tLeft = true
                if (x == width - 1) tRight = true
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
            val touchesAll = tTop && tBot && tLeft && tRight
            if (tail in minAreaPx..maxAreaPx && !touchesAll) {
                if (tail > bestCount || bestTouchesAllEdges) {
                    bestCount = tail
                    bestStart = start
                    bestTouchesAllEdges = false
                }
            }
        }
        if (bestStart < 0) return null

        val rowMinX = IntArray(height) { width }
        val rowMaxX = IntArray(height) { -1 }
        val compVisited = BooleanArray(size)
        var head = 0
        var tail = 0
        compVisited[bestStart] = true
        queue[tail++] = bestStart
        while (head < tail) {
            val idx = queue[head++]
            val y = idx / width
            val x = idx - y * width
            if (x < rowMinX[y]) rowMinX[y] = x
            if (x > rowMaxX[y]) rowMaxX[y] = x
            for (d in 0 until 4) {
                val nx = x + DX4[d]
                val ny = y + DY4[d]
                if (nx in 0 until width && ny in 0 until height) {
                    val nIdx = ny * width + nx
                    if (mask[nIdx] && !compVisited[nIdx]) {
                        compVisited[nIdx] = true
                        queue[tail++] = nIdx
                    }
                }
            }
        }

        val hull = convexHullFromRowExtrema(rowMinX, rowMaxX, width, height)
        return fitAndValidateQuad(hull, width, height)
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

    private fun fitAndValidateQuad(
        hull: List<IntPoint>,
        width: Int,
        height: Int
    ): ScanCorners? {
        if (hull.size < 4) return null

        val workingHull = if (hull.size > MAX_HULL_SIMPLIFY_VERTICES) {
            simplifyByMinArea(hull, MAX_HULL_SIMPLIFY_VERTICES)
        } else {
            hull
        }

        val vwQuad = simplifyByMinArea(workingHull, 4)
        val ascentQuad = maxAreaQuadCoordinateAscent(workingHull)

        val chosen = when {
            ascentQuad == null && vwQuad.size == 4 -> vwQuad
            ascentQuad != null && vwQuad.size != 4 -> ascentQuad
            ascentQuad != null && vwQuad.size == 4 -> {
                val areaVw = quadArea2(vwQuad[0], vwQuad[1], vwQuad[2], vwQuad[3])
                val areaAsc = quadArea2(ascentQuad[0], ascentQuad[1], ascentQuad[2], ascentQuad[3])
                if (areaAsc >= areaVw) ascentQuad else vwQuad
            }
            else -> return null
        }

        val wDenom = (width - 1).coerceAtLeast(1).toFloat()
        val hDenom = (height - 1).coerceAtLeast(1).toFloat()
        val normalized = chosen.map {
            NormalizedPoint(
                x = (it.x / wDenom).coerceIn(0f, 1f),
                y = (it.y / hDenom).coerceIn(0f, 1f)
            )
        }
        return orderAndValidateQuad(normalized, width, height)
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
     * in clockwise screen order and validates finiteness, strict convexity, area (`15%..96%`),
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

        // Quad area fraction in [0.15f, 0.96f]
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
