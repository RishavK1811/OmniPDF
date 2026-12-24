package com.offlinepdf.app.ui.viewer

import kotlin.math.abs

const val PDF_PAGE_KEY_PREFIX = "pdf_page_"

/**
 * Pure JVM snapshot of a visible item in the vertical PDF `LazyColumn`.
 *
 * Kept free of Android/Compose imports so [resolveActivePageIndex] can be unit-tested directly
 * on the JVM.
 */
data class ViewportPageItem(
    val index: Int,
    val offset: Int,
    val size: Int,
    val key: Any? = null
)

/**
 * Builds the stable `LazyColumn` item key for a 0-based PDF [pageIndex].
 */
fun pdfPageItemKey(pageIndex: Int): String = "$PDF_PAGE_KEY_PREFIX$pageIndex"

/**
 * Extracts the 0-based PDF `pageIndex` from an explicit `LazyColumn` item [key], or returns
 * `null` for non-page items such as headers, banners, or spacers.
 */
fun parsePdfPageItemKey(key: Any?): Int? {
    if (key !is String || !key.startsWith(PDF_PAGE_KEY_PREFIX)) return null
    val suffix = key.removePrefix(PDF_PAGE_KEY_PREFIX)
    if (suffix.isEmpty() || !suffix.all { it in '0'..'9' }) return null
    return suffix.toIntOrNull()?.takeIf { it >= 0 }
}

/**
 * Resolves the 0-based `pageIndex` of the PDF page occupying the largest visible vertical height
 * in `[viewportStartOffset, viewportEndOffset]`.
 *
 * - Identifies PDF pages strictly via explicit `"pdf_page_<pageIndex>"` keys so non-page items
 *   (e.g., headers, spacers, or banners at index `0`) never shift page resolution.
 * - Breaks equal visible-height ties by choosing the page whose vertical center is closest to the
 *   viewport center, then by lowest `pageIndex`.
 * - Falls back to [fallbackPageIndex] (clamped to `0 until pageCount` when [pageCount] > 0) when
 *   no valid PDF page item is currently visible or the viewport has zero height.
 */
fun resolveActivePageIndex(
    visibleItems: List<ViewportPageItem>,
    viewportStartOffset: Int,
    viewportEndOffset: Int,
    pageCount: Int = Int.MAX_VALUE,
    fallbackPageIndex: Int = 0
): Int {
    val clampedFallback = if (pageCount > 0 && pageCount != Int.MAX_VALUE) {
        fallbackPageIndex.coerceIn(0, pageCount - 1)
    } else {
        fallbackPageIndex.coerceAtLeast(0)
    }

    if (visibleItems.isEmpty() || viewportEndOffset <= viewportStartOffset || pageCount <= 0) {
        return clampedFallback
    }

    val vpStart = viewportStartOffset.toLong()
    val vpEnd = viewportEndOffset.toLong()
    val vpCenter = (vpStart + vpEnd) / 2.0

    var bestPageIndex: Int? = null
    var bestVisibleHeight = -1L
    var bestCenterDistance = Double.POSITIVE_INFINITY

    for (item in visibleItems) {
        val pageIndex = parsePdfPageItemKey(item.key) ?: continue
        if (pageIndex >= pageCount) continue

        val itemStart = item.offset.toLong()
        val itemSize = item.size.toLong().coerceAtLeast(0L)
        val itemEnd = itemStart + itemSize
        val visibleTop = maxOf(itemStart, vpStart)
        val visibleBottom = minOf(itemEnd, vpEnd)
        val visibleHeight = (visibleBottom - visibleTop).coerceAtLeast(0L)
        val itemCenter = (itemStart + itemEnd) / 2.0
        val centerDistance = abs(itemCenter - vpCenter)

        val isBetter = when {
            bestPageIndex == null -> true
            visibleHeight > bestVisibleHeight -> true
            visibleHeight == bestVisibleHeight && centerDistance < bestCenterDistance -> true
            visibleHeight == bestVisibleHeight &&
                centerDistance == bestCenterDistance &&
                pageIndex < bestPageIndex -> true
            else -> false
        }

        if (isBetter) {
            bestPageIndex = pageIndex
            bestVisibleHeight = visibleHeight
            bestCenterDistance = centerDistance
        }
    }

    return bestPageIndex ?: clampedFallback
}
