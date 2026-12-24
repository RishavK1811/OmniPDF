package com.offlinepdf.app.ui.viewer

import com.offlinepdf.app.data.engine.EditableTextSpan
import com.offlinepdf.app.data.engine.NormalizedRect
import com.offlinepdf.app.data.engine.PdfRect

/**
 * Pixel-space bounding box for rendering and hit-testing a direct-edit text span overlay.
 */
data class EditOverlayBox(
    val spanId: String,
    val leftPx: Float,
    val topPx: Float,
    val rightPx: Float,
    val bottomPx: Float
) {
    val widthPx: Float
        get() = (rightPx - leftPx).coerceAtLeast(0f)

    val heightPx: Float
        get() = (bottomPx - topPx).coerceAtLeast(0f)

    val areaPx: Float
        get() = widthPx * heightPx

    fun contains(x: Float, y: Float, paddingPx: Float = 0f): Boolean {
        if (!x.isFinite() || !y.isFinite()) return false
        val safePadding = if (paddingPx.isFinite()) paddingPx.coerceAtLeast(0f) else 0f
        val minX = minOf(leftPx, rightPx) - safePadding
        val maxX = maxOf(leftPx, rightPx) + safePadding
        val minY = minOf(topPx, bottomPx) - safePadding
        val maxY = maxOf(topPx, bottomPx) + safePadding
        return x in minX..maxX && y in minY..maxY
    }
}

/**
 * Pure Kotlin coordinate conversion and hit-testing utilities for direct PDF text editing.
 *
 * Keeps zero Android/Compose View imports so geometry math can be exercised directly on the JVM.
 */
object DirectTextEditGeometry {
    private const val EDGE_EPSILON = 1e-5f

    /**
     * Converts unrotated PDF user-space bounds (bottom-left Y-up origin, optional non-zero
     * MediaBox/CropBox origin) into normalized visual page bounds (`0f..1f`, top-left Y-down).
     *
     * Matches the exact inverse of `PdfAnnotationEngine.mapNormalizedToPdfPoint` for
     * 0° / 90° / 180° / 270° clockwise page rotations.
     */
    fun pdfBoundsToNormalized(
        pdfBounds: PdfRect,
        mediaBoxWidth: Float,
        mediaBoxHeight: Float,
        mediaBoxLowerX: Float = 0f,
        mediaBoxLowerY: Float = 0f,
        rotationDegrees: Int = 0
    ): NormalizedRect {
        if (!mediaBoxWidth.isFinite() ||
            !mediaBoxHeight.isFinite() ||
            mediaBoxWidth <= 0f ||
            mediaBoxHeight <= 0f ||
            !mediaBoxLowerX.isFinite() ||
            !mediaBoxLowerY.isFinite() ||
            !pdfBounds.left.isFinite() ||
            !pdfBounds.bottom.isFinite() ||
            !pdfBounds.right.isFinite() ||
            !pdfBounds.top.isFinite()
        ) {
            return NormalizedRect(left = 0f, top = 0f, right = 0f, bottom = 0f)
        }

        val u0 = (pdfBounds.left - mediaBoxLowerX) / mediaBoxWidth
        val v0 = (pdfBounds.bottom - mediaBoxLowerY) / mediaBoxHeight
        val u1 = (pdfBounds.right - mediaBoxLowerX) / mediaBoxWidth
        val v1 = (pdfBounds.top - mediaBoxLowerY) / mediaBoxHeight

        val p0 = pdfUnitToNormalized(u0, v0, rotationDegrees)
        val p1 = pdfUnitToNormalized(u1, v1, rotationDegrees)

        return NormalizedRect(
            left = minOf(p0.first, p1.first).safeCoerce01(),
            top = minOf(p0.second, p1.second).safeCoerce01(),
            right = maxOf(p0.first, p1.first).safeCoerce01(),
            bottom = maxOf(p0.second, p1.second).safeCoerce01()
        )
    }

    /**
     * Maps normalized visual page coordinates (`0f..1f`) to pixel coordinates inside a rendered
     * page surface of size ([pageWidthPx], [pageHeightPx]).
     */
    fun normalizedToPagePixels(
        rect: NormalizedRect,
        pageWidthPx: Float,
        pageHeightPx: Float,
        spanId: String = ""
    ): EditOverlayBox {
        if (!pageWidthPx.isFinite() ||
            !pageHeightPx.isFinite() ||
            pageWidthPx <= 0f ||
            pageHeightPx <= 0f
        ) {
            return EditOverlayBox(spanId = spanId, leftPx = 0f, topPx = 0f, rightPx = 0f, bottomPx = 0f)
        }

        val safeLeft = rect.left.safeCoerce01()
        val safeTop = rect.top.safeCoerce01()
        val safeRight = rect.right.safeCoerce01()
        val safeBottom = rect.bottom.safeCoerce01()

        return EditOverlayBox(
            spanId = spanId,
            leftPx = minOf(safeLeft, safeRight) * pageWidthPx,
            topPx = minOf(safeTop, safeBottom) * pageHeightPx,
            rightPx = maxOf(safeLeft, safeRight) * pageWidthPx,
            bottomPx = maxOf(safeTop, safeBottom) * pageHeightPx
        )
    }

    /**
     * Maps a normalized page rect into screen coordinates inside a container of size
     * ([containerWidthPx], [containerHeightPx]) where the page is centered aspect-fit and then
     * transformed by `graphicsLayer`-style [scale] around the container center plus
     * ([panOffsetX], [panOffsetY]) translation.
     */
    fun normalizedToTransformedScreenBox(
        rect: NormalizedRect,
        containerWidthPx: Float,
        containerHeightPx: Float,
        pageWidthPx: Float,
        pageHeightPx: Float,
        scale: Float,
        panOffsetX: Float,
        panOffsetY: Float,
        spanId: String = ""
    ): EditOverlayBox {
        val frame = computeAspectFitPageFrame(
            containerWidthPx = containerWidthPx,
            containerHeightPx = containerHeightPx,
            pageWidthPx = pageWidthPx,
            pageHeightPx = pageHeightPx
        )
        if (frame == null ||
            !scale.isFinite() ||
            scale <= 0f ||
            !panOffsetX.isFinite() ||
            !panOffsetY.isFinite()
        ) {
            return EditOverlayBox(spanId = spanId, leftPx = 0f, topPx = 0f, rightPx = 0f, bottomPx = 0f)
        }

        val safeLeft = rect.left.safeCoerce01()
        val safeTop = rect.top.safeCoerce01()
        val safeRight = rect.right.safeCoerce01()
        val safeBottom = rect.bottom.safeCoerce01()
        val normLeft = minOf(safeLeft, safeRight)
        val normRight = maxOf(safeLeft, safeRight)
        val normTop = minOf(safeTop, safeBottom)
        val normBottom = maxOf(safeTop, safeBottom)

        val centerX = containerWidthPx / 2f
        val centerY = containerHeightPx / 2f

        val pageLeft = frame.originX + normLeft * frame.fittedWidth
        val pageRight = frame.originX + normRight * frame.fittedWidth
        val pageTop = frame.originY + normTop * frame.fittedHeight
        val pageBottom = frame.originY + normBottom * frame.fittedHeight

        return EditOverlayBox(
            spanId = spanId,
            leftPx = centerX + (pageLeft - centerX) * scale + panOffsetX,
            topPx = centerY + (pageTop - centerY) * scale + panOffsetY,
            rightPx = centerX + (pageRight - centerX) * scale + panOffsetX,
            bottomPx = centerY + (pageBottom - centerY) * scale + panOffsetY
        )
    }

    /**
     * Exact inverse of [normalizedToTransformedScreenBox]. Returns `null` if the tap falls outside
     * the rendered page `[0f..1f]` or if any dimension, scale, or offset is invalid.
     */
    fun screenToPageNormalized(
        tapX: Float,
        tapY: Float,
        containerWidthPx: Float,
        containerHeightPx: Float,
        pageWidthPx: Float,
        pageHeightPx: Float,
        scale: Float,
        panOffsetX: Float,
        panOffsetY: Float
    ): Pair<Float, Float>? {
        val frame = computeAspectFitPageFrame(
            containerWidthPx = containerWidthPx,
            containerHeightPx = containerHeightPx,
            pageWidthPx = pageWidthPx,
            pageHeightPx = pageHeightPx
        ) ?: return null

        if (!tapX.isFinite() ||
            !tapY.isFinite() ||
            !scale.isFinite() ||
            scale <= 0f ||
            !panOffsetX.isFinite() ||
            !panOffsetY.isFinite()
        ) {
            return null
        }

        val centerX = containerWidthPx / 2f
        val centerY = containerHeightPx / 2f

        val untransformedX = centerX + (tapX - centerX - panOffsetX) / scale
        val untransformedY = centerY + (tapY - centerY - panOffsetY) / scale

        val normX = (untransformedX - frame.originX) / frame.fittedWidth
        val normY = (untransformedY - frame.originY) / frame.fittedHeight

        if (normX < -EDGE_EPSILON || normX > 1f + EDGE_EPSILON ||
            normY < -EDGE_EPSILON || normY > 1f + EDGE_EPSILON
        ) {
            return null
        }

        return normX.coerceIn(0f, 1f) to normY.coerceIn(0f, 1f)
    }

    /**
     * Finds the span whose normalized bounds (expanded by [touchPaddingNormalized]) contain
     * ([normalizedX], [normalizedY]). When multiple spans overlap, returns the smallest-area span.
     */
    fun findHitSpan(
        spans: List<EditableTextSpan>,
        normalizedX: Float,
        normalizedY: Float,
        touchPaddingNormalized: Float = 0.008f
    ): EditableTextSpan? {
        if (spans.isEmpty() || !normalizedX.isFinite() || !normalizedY.isFinite()) {
            return null
        }
        val pad = if (touchPaddingNormalized.isFinite()) touchPaddingNormalized.coerceAtLeast(0f) else 0f

        var bestSpan: EditableTextSpan? = null
        var bestArea = Float.POSITIVE_INFINITY

        for (span in spans) {
            val rect = span.normalizedBounds
            if (!rect.left.isFinite() || !rect.top.isFinite() ||
                !rect.right.isFinite() || !rect.bottom.isFinite()
            ) {
                continue
            }
            val minX = minOf(rect.left, rect.right)
            val maxX = maxOf(rect.left, rect.right)
            val minY = minOf(rect.top, rect.bottom)
            val maxY = maxOf(rect.top, rect.bottom)
            if (normalizedX in (minX - pad)..(maxX + pad) &&
                normalizedY in (minY - pad)..(maxY + pad)
            ) {
                val area = (maxX - minX) * (maxY - minY)
                if (area < bestArea) {
                    bestArea = area
                    bestSpan = span
                }
            }
        }

        return bestSpan
    }

    /**
     * Finds the span whose pixel-space box on a page of size ([pageWidthPx], [pageHeightPx])
     * expanded by [touchPaddingPx] contains ([tapX], [tapY]). Returns the smallest-area hit or `null`.
     */
    fun findHitSpanInPixels(
        spans: List<EditableTextSpan>,
        tapX: Float,
        tapY: Float,
        pageWidthPx: Float,
        pageHeightPx: Float,
        touchPaddingPx: Float = 8f
    ): EditableTextSpan? {
        if (spans.isEmpty() ||
            !tapX.isFinite() ||
            !tapY.isFinite() ||
            !pageWidthPx.isFinite() ||
            !pageHeightPx.isFinite() ||
            pageWidthPx <= 0f ||
            pageHeightPx <= 0f
        ) {
            return null
        }

        var bestSpan: EditableTextSpan? = null
        var bestArea = Float.POSITIVE_INFINITY

        for (span in spans) {
            val box = normalizedToPagePixels(
                rect = span.normalizedBounds,
                pageWidthPx = pageWidthPx,
                pageHeightPx = pageHeightPx,
                spanId = span.id
            )
            if (box.contains(tapX, tapY, paddingPx = touchPaddingPx)) {
                val area = box.areaPx
                if (area < bestArea) {
                    bestArea = area
                    bestSpan = span
                }
            }
        }

        return bestSpan
    }

    private fun normalizeRotation(rotation: Int): Int {
        val deg = ((rotation % 360) + 360) % 360
        return when {
            deg in 45..134 -> 90
            deg in 135..224 -> 180
            deg in 225..314 -> 270
            else -> 0
        }
    }

    private fun pdfUnitToNormalized(u: Float, v: Float, rotationDegrees: Int): Pair<Float, Float> {
        return when (normalizeRotation(rotationDegrees)) {
            90 -> v to u
            180 -> (1f - u) to v
            270 -> (1f - v) to (1f - u)
            else -> u to (1f - v)
        }
    }

    private data class AspectFitFrame(
        val originX: Float,
        val originY: Float,
        val fittedWidth: Float,
        val fittedHeight: Float
    )

    private fun computeAspectFitPageFrame(
        containerWidthPx: Float,
        containerHeightPx: Float,
        pageWidthPx: Float,
        pageHeightPx: Float
    ): AspectFitFrame? {
        if (!containerWidthPx.isFinite() ||
            !containerHeightPx.isFinite() ||
            !pageWidthPx.isFinite() ||
            !pageHeightPx.isFinite() ||
            containerWidthPx <= 0f ||
            containerHeightPx <= 0f ||
            pageWidthPx <= 0f ||
            pageHeightPx <= 0f
        ) {
            return null
        }

        val fitScale = minOf(containerWidthPx / pageWidthPx, containerHeightPx / pageHeightPx)
        val fittedWidth = pageWidthPx * fitScale
        val fittedHeight = pageHeightPx * fitScale
        if (fittedWidth <= 0f || fittedHeight <= 0f) return null

        return AspectFitFrame(
            originX = (containerWidthPx - fittedWidth) / 2f,
            originY = (containerHeightPx - fittedHeight) / 2f,
            fittedWidth = fittedWidth,
            fittedHeight = fittedHeight
        )
    }

    private fun Float.safeCoerce01(): Float {
        return if (isFinite()) coerceIn(0f, 1f) else 0f
    }
}
