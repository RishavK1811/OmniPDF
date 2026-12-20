package com.offlinepdf.app.data.engine

import android.graphics.Bitmap
import android.graphics.Matrix
import androidx.compose.runtime.Immutable
import kotlin.math.abs
import kotlin.math.roundToInt

@Immutable
data class NormalizedPageRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
) {
    val width: Float get() = (right - left).coerceAtLeast(0f)
    val height: Float get() = (bottom - top).coerceAtLeast(0f)

    fun contains(other: NormalizedPageRect, epsilon: Float = CONTAINMENT_EPSILON): Boolean {
        return left <= other.left + epsilon &&
            top <= other.top + epsilon &&
            right >= other.right - epsilon &&
            bottom >= other.bottom - epsilon
    }

    fun clamped(minSpan: Float = ZoomTileGeometry.MIN_REGION_SPAN): NormalizedPageRect {
        val safeSpan = minSpan.coerceIn(0.001f, 1f)
        var l = if (left.isFinite()) left.coerceIn(0f, 1f) else 0f
        var t = if (top.isFinite()) top.coerceIn(0f, 1f) else 0f
        var r = if (right.isFinite()) right.coerceIn(0f, 1f) else 1f
        var b = if (bottom.isFinite()) bottom.coerceIn(0f, 1f) else 1f

        if (r < l) {
            val mid = (l + r) / 2f
            l = mid
            r = mid
        }
        if (b < t) {
            val mid = (t + b) / 2f
            t = mid
            b = mid
        }

        if (r - l < safeSpan) {
            if (l + safeSpan <= 1f) {
                r = l + safeSpan
            } else {
                r = 1f
                l = (1f - safeSpan).coerceAtLeast(0f)
            }
        }
        if (b - t < safeSpan) {
            if (t + safeSpan <= 1f) {
                b = t + safeSpan
            } else {
                b = 1f
                t = (1f - safeSpan).coerceAtLeast(0f)
            }
        }

        return NormalizedPageRect(
            left = l.coerceIn(0f, 1f),
            top = t.coerceIn(0f, 1f),
            right = r.coerceIn(0f, 1f),
            bottom = b.coerceIn(0f, 1f)
        )
    }

    companion object {
        const val CONTAINMENT_EPSILON = 1e-4f
        val FULL = NormalizedPageRect(0f, 0f, 1f, 1f)
    }
}

@Immutable
data class ZoomTileState(
    val pageIndex: Int,
    val region: NormalizedPageRect,
    val scale: Float,
    val bitmap: Bitmap
)

/**
 * Pure viewport-region geometry and `PdfRenderer` matrix math for deep-zoom (2x–8x) tile rendering.
 */
object ZoomTileGeometry {

    const val MIN_ZOOM_TILE_SCALE = 1.5f
    const val DEFAULT_OVERSCAN_FRACTION = 0.12f
    const val SCALE_REFRESH_THRESHOLD = 0.12f
    const val MIN_REGION_SPAN = 0.01f
    const val MIN_TILE_DIMENSION_PX = 64

    /**
     * Computes the visible normalized page rect in `0f..1f` for a viewport transformed around
     * its center by [scale], [offsetX], and [offsetY], optionally expanded by [overscanFraction].
     */
    fun computeVisiblePageRegion(
        scale: Float,
        offsetX: Float,
        offsetY: Float,
        viewportWidthPx: Float,
        viewportHeightPx: Float,
        pageDisplayWidthPx: Float,
        pageDisplayHeightPx: Float,
        overscanFraction: Float = DEFAULT_OVERSCAN_FRACTION,
        pageOriginXInViewportPx: Float = (viewportWidthPx - pageDisplayWidthPx) / 2f,
        pageOriginYInViewportPx: Float = (viewportHeightPx - pageDisplayHeightPx) / 2f
    ): NormalizedPageRect {
        if (viewportWidthPx <= 0f ||
            viewportHeightPx <= 0f ||
            pageDisplayWidthPx <= 0f ||
            pageDisplayHeightPx <= 0f
        ) {
            return NormalizedPageRect.FULL
        }

        val safeScale = scale.coerceAtLeast(1f)
        val halfVw = viewportWidthPx / 2f
        val halfVh = viewportHeightPx / 2f

        val viewLeftInUnscaled = halfVw + (-halfVw - offsetX) / safeScale
        val viewRightInUnscaled = halfVw + (halfVw - offsetX) / safeScale
        val viewTopInUnscaled = halfVh + (-halfVh - offsetY) / safeScale
        val viewBottomInUnscaled = halfVh + (halfVh - offsetY) / safeScale

        val rawLeft = (viewLeftInUnscaled - pageOriginXInViewportPx) / pageDisplayWidthPx
        val rawRight = (viewRightInUnscaled - pageOriginXInViewportPx) / pageDisplayWidthPx
        val rawTop = (viewTopInUnscaled - pageOriginYInViewportPx) / pageDisplayHeightPx
        val rawBottom = (viewBottomInUnscaled - pageOriginYInViewportPx) / pageDisplayHeightPx

        val visible = NormalizedPageRect(
            left = rawLeft,
            top = rawTop,
            right = rawRight,
            bottom = rawBottom
        ).clamped()

        return expandWithOverscan(visible, overscanFraction)
    }

    /**
     * Expands [region] on each side by [overscanFraction] of its current span, clamped to `0f..1f`.
     */
    fun expandWithOverscan(
        region: NormalizedPageRect,
        overscanFraction: Float = DEFAULT_OVERSCAN_FRACTION
    ): NormalizedPageRect {
        val base = region.clamped()
        val safeOverscan = overscanFraction.coerceIn(0f, 0.5f)
        if (safeOverscan <= 0f) return base
        val padX = base.width * safeOverscan
        val padY = base.height * safeOverscan
        return NormalizedPageRect(
            left = (base.left - padX).coerceIn(0f, 1f),
            top = (base.top - padY).coerceIn(0f, 1f),
            right = (base.right + padX).coerceIn(0f, 1f),
            bottom = (base.bottom + padY).coerceIn(0f, 1f)
        ).clamped()
    }

    /**
     * Computes exact output tile dimensions preserving the PDF sub-region's aspect ratio
     * within `[MIN_TILE_DIMENSION_PX, maxTileDimensionPx]`.
     */
    fun computeTileBitmapDimensions(
        pageWidthPt: Int,
        pageHeightPt: Int,
        region: NormalizedPageRect,
        maxTileDimensionPx: Int
    ): Pair<Int, Int> {
        val safeMax = maxTileDimensionPx.coerceAtLeast(MIN_TILE_DIMENSION_PX)
        val safeRegion = region.clamped()
        val srcW = (pageWidthPt.coerceAtLeast(1).toFloat() * safeRegion.width).coerceAtLeast(1f)
        val srcH = (pageHeightPt.coerceAtLeast(1).toFloat() * safeRegion.height).coerceAtLeast(1f)
        val aspect = srcW / srcH

        val outW: Int
        val outH: Int
        if (aspect >= 1f) {
            outW = safeMax
            outH = (safeMax / aspect).roundToInt().coerceIn(MIN_TILE_DIMENSION_PX, safeMax)
        } else {
            outH = safeMax
            outW = (safeMax * aspect).roundToInt().coerceIn(MIN_TILE_DIMENSION_PX, safeMax)
        }
        return outW to outH
    }

    /**
     * Builds the `PdfRenderer` matrix mapping the normalized sub-region of the PDF page
     * `(region.left * pageWidthPt .. region.right * pageWidthPt, ...)` onto
     * `(0 .. outputWidthPx, 0 .. outputHeightPx)` without aspect distortion.
     */
    fun buildTileRenderMatrix(
        pageWidthPt: Int,
        pageHeightPt: Int,
        region: NormalizedPageRect,
        outputWidthPx: Int,
        outputHeightPx: Int
    ): Matrix {
        val safePageW = pageWidthPt.coerceAtLeast(1).toFloat()
        val safePageH = pageHeightPt.coerceAtLeast(1).toFloat()
        val safeRegion = region.clamped()
        val srcLeft = safeRegion.left * safePageW
        val srcTop = safeRegion.top * safePageH
        val srcWidth = (safeRegion.width * safePageW).coerceAtLeast(1f)
        val srcHeight = (safeRegion.height * safePageH).coerceAtLeast(1f)
        val scaleX = outputWidthPx.coerceAtLeast(1).toFloat() / srcWidth
        val scaleY = outputHeightPx.coerceAtLeast(1).toFloat() / srcHeight

        return Matrix().apply {
            postTranslate(-srcLeft, -srcTop)
            postScale(scaleX, scaleY)
        }
    }

    /**
     * Returns `false` when [currentTile] already covers [visibleRegion] within its overscan
     * for [targetPage] and scale differs by less than [SCALE_REFRESH_THRESHOLD] (12%),
     * mathematically preventing infinite reload loops.
     */
    fun shouldRefreshZoomTile(
        currentTile: ZoomTileState?,
        targetPage: Int,
        targetScale: Float,
        visibleRegion: NormalizedPageRect
    ): Boolean {
        if (currentTile == null) return true
        if (currentTile.pageIndex != targetPage) return true
        if (currentTile.scale <= 0f || targetScale <= 0f) return true
        if (currentTile.bitmap.isRecycled) return true
        val scaleDeltaRatio = abs(currentTile.scale - targetScale) / currentTile.scale
        if (scaleDeltaRatio >= SCALE_REFRESH_THRESHOLD) return true
        return !currentTile.region.contains(visibleRegion.clamped())
    }
}
