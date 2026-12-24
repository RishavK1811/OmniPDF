package com.offlinepdf.app

import com.offlinepdf.app.ui.viewer.ViewportPageItem
import com.offlinepdf.app.ui.viewer.parsePdfPageItemKey
import com.offlinepdf.app.ui.viewer.pdfPageItemKey
import com.offlinepdf.app.ui.viewer.resolveActivePageIndex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PdfViewerPageResolverTest {

    @Test
    fun `resolveActivePageIndex picks page 7 when page 6 has only 15 percent visible at top`() {
        // Viewport height = 1000px. Page 6 (pageIndex = 5) shows 150px (15%) at the top;
        // Page 7 (pageIndex = 6) shows 850px (85%) below it.
        val visibleItems = listOf(
            ViewportPageItem(index = 5, offset = -850, size = 1000, key = pdfPageItemKey(5)),
            ViewportPageItem(index = 6, offset = 150, size = 1000, key = pdfPageItemKey(6))
        )

        val resolved = resolveActivePageIndex(
            visibleItems = visibleItems,
            viewportStartOffset = 0,
            viewportEndOffset = 1000,
            pageCount = 12,
            fallbackPageIndex = 0
        )

        assertEquals(6, resolved)
    }

    @Test
    fun `resolveActivePageIndex ignores top banner item at index 0 and avoids list index shift`() {
        // Banner/header occupies list index 0, shifting every PDF page's raw list index by +1.
        // Page 6 (pageIndex = 5) is at list index 6 with 15% visible;
        // Page 7 (pageIndex = 6) is at list index 7 with 85% visible.
        val shiftedItems = listOf(
            ViewportPageItem(index = 0, offset = -50, size = 100, key = "header_banner"),
            ViewportPageItem(index = 6, offset = -850, size = 1000, key = pdfPageItemKey(5)),
            ViewportPageItem(index = 7, offset = 150, size = 1000, key = pdfPageItemKey(6))
        )

        val resolved = resolveActivePageIndex(
            visibleItems = shiftedItems,
            viewportStartOffset = 0,
            viewportEndOffset = 1000,
            pageCount = 12,
            fallbackPageIndex = 0
        )

        assertEquals(6, resolved)
        // Verify banner at index 0 doesn't shift page 0 either.
        val firstPageWithBanner = listOf(
            ViewportPageItem(index = 0, offset = 0, size = 200, key = "header_banner"),
            ViewportPageItem(index = 1, offset = 200, size = 800, key = pdfPageItemKey(0))
        )
        assertEquals(
            0,
            resolveActivePageIndex(
                visibleItems = firstPageWithBanner,
                viewportStartOffset = 0,
                viewportEndOffset = 1000,
                pageCount = 12,
                fallbackPageIndex = 3
            )
        )
    }

    @Test
    fun `resolveActivePageIndex handles negative viewportStartOffset from top content padding`() {
        // Simulates LazyColumn(contentPadding = PaddingValues(top = 96.dp)) after scrollToItem(6):
        // viewportStartOffset = -240, viewportEndOffset = 1760.
        // Page 6 ends at -25 (215px visible behind top bar); Page 7 spans 0..1300 (1300px visible).
        val visibleItems = listOf(
            ViewportPageItem(index = 5, offset = -1325, size = 1300, key = pdfPageItemKey(5)),
            ViewportPageItem(index = 6, offset = 0, size = 1300, key = pdfPageItemKey(6))
        )

        val resolved = resolveActivePageIndex(
            visibleItems = visibleItems,
            viewportStartOffset = -240,
            viewportEndOffset = 1760,
            pageCount = 12,
            fallbackPageIndex = 0
        )

        assertEquals(6, resolved)
    }

    @Test
    fun `resolveActivePageIndex switches from page 7 to page 8 when page 8 becomes most visible`() {
        val visibleItems = listOf(
            ViewportPageItem(index = 6, offset = -600, size = 1000, key = pdfPageItemKey(6)),
            ViewportPageItem(index = 7, offset = 400, size = 1000, key = pdfPageItemKey(7))
        )

        val resolved = resolveActivePageIndex(
            visibleItems = visibleItems,
            viewportStartOffset = 0,
            viewportEndOffset = 1000,
            pageCount = 12,
            fallbackPageIndex = 6
        )

        assertEquals(7, resolved)
    }

    @Test
    fun `resolveActivePageIndex breaks equal visible height ties by viewport center distance`() {
        // Both pages show 500px in [0, 1000]; viewport center is 500.
        // Page 6 center = 250 (dist 250); Page 7 center = 750 (dist 250) -> deterministic lower index 5.
        val symmetric = listOf(
            ViewportPageItem(index = 5, offset = 0, size = 500, key = pdfPageItemKey(5)),
            ViewportPageItem(index = 6, offset = 500, size = 500, key = pdfPageItemKey(6))
        )
        assertEquals(
            5,
            resolveActivePageIndex(
                visibleItems = symmetric,
                viewportStartOffset = 0,
                viewportEndOffset = 1000,
                pageCount = 12,
                fallbackPageIndex = 0
            )
        )

        // Page 6 shows 400px in [0, 1000] (item bounds -200..400, center 100, dist 400).
        // Page 7 shows 400px in [0, 1000] (item bounds 300..700, center 500, dist 0) -> Page 7 wins tie.
        val centeredTie = listOf(
            ViewportPageItem(index = 5, offset = -200, size = 600, key = pdfPageItemKey(5)),
            ViewportPageItem(index = 6, offset = 300, size = 400, key = pdfPageItemKey(6))
        )
        assertEquals(
            6,
            resolveActivePageIndex(
                visibleItems = centeredTie,
                viewportStartOffset = 0,
                viewportEndOffset = 1000,
                pageCount = 12,
                fallbackPageIndex = 0
            )
        )
    }

    @Test
    fun `resolveActivePageIndex returns clamped fallback when no valid pdf page item is visible`() {
        val bannerOnly = listOf(
            ViewportPageItem(index = 0, offset = 0, size = 300, key = "header_banner")
        )
        assertEquals(
            4,
            resolveActivePageIndex(
                visibleItems = bannerOnly,
                viewportStartOffset = 0,
                viewportEndOffset = 1000,
                pageCount = 5,
                fallbackPageIndex = 9
            )
        )
        assertEquals(
            2,
            resolveActivePageIndex(
                visibleItems = emptyList(),
                viewportStartOffset = 0,
                viewportEndOffset = 1000,
                pageCount = 5,
                fallbackPageIndex = 2
            )
        )
        assertEquals(
            1,
            resolveActivePageIndex(
                visibleItems = listOf(
                    ViewportPageItem(index = 0, offset = 0, size = 500, key = pdfPageItemKey(10))
                ),
                viewportStartOffset = 0,
                viewportEndOffset = 1000,
                pageCount = 5,
                fallbackPageIndex = 1
            )
        )
    }

    @Test
    fun `parsePdfPageItemKey accepts only explicit non-negative pdf_page keys`() {
        assertEquals(0, parsePdfPageItemKey("pdf_page_0"))
        assertEquals(6, parsePdfPageItemKey("pdf_page_6"))
        assertNull(parsePdfPageItemKey("pdf_page_-1"))
        assertNull(parsePdfPageItemKey("pdf_page_+1"))
        assertNull(parsePdfPageItemKey("pdf_page_"))
        assertNull(parsePdfPageItemKey("pdf_page_abc"))
        assertNull(parsePdfPageItemKey("header_banner"))
        assertNull(parsePdfPageItemKey(6))
        assertNull(parsePdfPageItemKey(null))
    }
}
