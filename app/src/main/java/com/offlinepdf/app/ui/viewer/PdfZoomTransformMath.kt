package com.offlinepdf.app.ui.viewer

/**
 * Pure JVM snapshot of the PDF viewer zoom scale and translation offset (in viewport pixels).
 */
data class ZoomTransformState(
    val scale: Float,
    val offsetX: Float,
    val offsetY: Float
)

/**
 * Pure Kotlin math helpers for focal-point pinch zoom, pan clamping, double-tap zoom targets,
 * and post-gesture settling.
 *
 * Kept free of Android/Compose imports so zoom behavior can be unit-tested directly on the JVM.
 */
object PdfZoomTransformMath {
    const val MIN_ZOOM_SCALE = 1.0f
    const val MAX_ZOOM_SCALE = 8.0f
    const val ZOOM_ACTIVE_THRESHOLD = 1.01f
    const val DOUBLE_TAP_ZOOM_THRESHOLD = 1.1f
    const val DOUBLE_TAP_TARGET_SCALE = 2.5f

    /**
     * Applies a pinch/pan step anchored at ([centroidX], [centroidY]) in viewport coordinates.
     *
     * - Preserves continuous scale increases from [minScale] (never snaps a small pinch-out like
     *   `1.005f` back down to `1.0f`).
     * - Resets translation offset to `(0f, 0f)` whenever scale is at or below [activeThreshold].
     * - Clamps translation offset to the zoomed viewport bounds when zoomed in.
     */
    fun applyTransform(
        currentScale: Float,
        currentOffsetX: Float,
        currentOffsetY: Float,
        zoomChange: Float,
        panChangeX: Float,
        panChangeY: Float,
        centroidX: Float,
        centroidY: Float,
        viewportWidth: Int,
        viewportHeight: Int,
        minScale: Float = MIN_ZOOM_SCALE,
        maxScale: Float = MAX_ZOOM_SCALE,
        activeThreshold: Float = ZOOM_ACTIVE_THRESHOLD
    ): ZoomTransformState {
        val safeOldScale = currentScale.takeIf { it.isFinite() && it > 0f }
            ?.coerceIn(minScale, maxScale)
            ?: minScale
        val safeOffsetX = currentOffsetX.takeIf { it.isFinite() } ?: 0f
        val safeOffsetY = currentOffsetY.takeIf { it.isFinite() } ?: 0f
        val safeZoom = zoomChange.takeIf { it.isFinite() && it > 0f } ?: 1f
        val safePanX = panChangeX.takeIf { it.isFinite() } ?: 0f
        val safePanY = panChangeY.takeIf { it.isFinite() } ?: 0f

        val nextScale = (safeOldScale * safeZoom).coerceIn(minScale, maxScale)
        if (nextScale <= activeThreshold) {
            return ZoomTransformState(scale = nextScale, offsetX = 0f, offsetY = 0f)
        }

        val zoomRatio = nextScale / safeOldScale
        val hasValidCentroid = centroidX.isFinite() && centroidY.isFinite() &&
            viewportWidth > 0 && viewportHeight > 0
        val focalDeltaX = if (hasValidCentroid && zoomRatio != 1f) {
            (centroidX - viewportWidth / 2f) * (1f - zoomRatio)
        } else {
            0f
        }
        val focalDeltaY = if (hasValidCentroid && zoomRatio != 1f) {
            (centroidY - viewportHeight / 2f) * (1f - zoomRatio)
        } else {
            0f
        }

        val rawOffsetX = safeOffsetX * zoomRatio + focalDeltaX + safePanX
        val rawOffsetY = safeOffsetY * zoomRatio + focalDeltaY + safePanY
        val (clampedX, clampedY) = clampPanOffset(
            offsetX = rawOffsetX,
            offsetY = rawOffsetY,
            scale = nextScale,
            viewportWidth = viewportWidth,
            viewportHeight = viewportHeight,
            minScale = minScale
        )
        return ZoomTransformState(
            scale = nextScale,
            offsetX = clampedX,
            offsetY = clampedY
        )
    }

    /**
     * Snaps a lingering near-1x scale (e.g., `1.004f`) cleanly back to [minScale] with zero
     * offset when a gesture ends so normal scrolling re-engages deterministically.
     */
    fun settleAfterGesture(
        scale: Float,
        offsetX: Float,
        offsetY: Float,
        minScale: Float = MIN_ZOOM_SCALE,
        maxScale: Float = MAX_ZOOM_SCALE,
        activeThreshold: Float = ZOOM_ACTIVE_THRESHOLD
    ): ZoomTransformState {
        if (!scale.isFinite() || scale <= activeThreshold) {
            return ZoomTransformState(scale = minScale, offsetX = 0f, offsetY = 0f)
        }
        val safeScale = scale.coerceIn(minScale, maxScale)
        val safeX = offsetX.takeIf { it.isFinite() } ?: 0f
        val safeY = offsetY.takeIf { it.isFinite() } ?: 0f
        return ZoomTransformState(scale = safeScale, offsetX = safeX, offsetY = safeY)
    }

    /**
     * Computes the target zoom state for a double-tap at ([tapX], [tapY]) in viewport pixels.
     */
    fun computeDoubleTapTarget(
        currentScale: Float,
        currentOffsetX: Float,
        currentOffsetY: Float,
        tapX: Float,
        tapY: Float,
        viewportWidth: Int,
        viewportHeight: Int,
        minScale: Float = MIN_ZOOM_SCALE,
        zoomThreshold: Float = DOUBLE_TAP_ZOOM_THRESHOLD,
        targetZoomScale: Float = DOUBLE_TAP_TARGET_SCALE
    ): ZoomTransformState {
        if (!currentScale.isFinite() || currentScale > zoomThreshold) {
            return ZoomTransformState(scale = minScale, offsetX = 0f, offsetY = 0f)
        }
        val safeScale = currentScale.coerceAtLeast(minScale)
        val ratio = targetZoomScale / safeScale
        val centerX = viewportWidth / 2f
        val centerY = viewportHeight / 2f
        val safeOffsetX = currentOffsetX.takeIf { it.isFinite() } ?: 0f
        val safeOffsetY = currentOffsetY.takeIf { it.isFinite() } ?: 0f
        val safeTapX = tapX.takeIf { it.isFinite() } ?: centerX
        val safeTapY = tapY.takeIf { it.isFinite() } ?: centerY
        val rawOffsetX = safeOffsetX * ratio + (safeTapX - centerX) * (1f - ratio)
        val rawOffsetY = safeOffsetY * ratio + (safeTapY - centerY) * (1f - ratio)
        val (clampedX, clampedY) = clampPanOffset(
            offsetX = rawOffsetX,
            offsetY = rawOffsetY,
            scale = targetZoomScale,
            viewportWidth = viewportWidth,
            viewportHeight = viewportHeight,
            minScale = minScale
        )
        return ZoomTransformState(
            scale = targetZoomScale,
            offsetX = clampedX,
            offsetY = clampedY
        )
    }

    /**
     * Clamps translation offset strictly inside the zoomed content bounds for a centered
     * `graphicsLayer` scale transform.
     */
    fun clampPanOffset(
        offsetX: Float,
        offsetY: Float,
        scale: Float,
        viewportWidth: Int,
        viewportHeight: Int,
        minScale: Float = MIN_ZOOM_SCALE
    ): Pair<Float, Float> {
        if (!scale.isFinite() || scale <= minScale || viewportWidth <= 0 || viewportHeight <= 0) {
            return 0f to 0f
        }
        val maxX = ((viewportWidth * (scale - minScale)) / 2f).coerceAtLeast(0f)
        val maxY = ((viewportHeight * (scale - minScale)) / 2f).coerceAtLeast(0f)
        val safeX = offsetX.takeIf { it.isFinite() } ?: 0f
        val safeY = offsetY.takeIf { it.isFinite() } ?: 0f
        return safeX.coerceIn(-maxX, maxX) to safeY.coerceIn(-maxY, maxY)
    }
}
