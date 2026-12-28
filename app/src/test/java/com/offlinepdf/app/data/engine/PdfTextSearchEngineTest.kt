package com.offlinepdf.app.data.engine

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.offlinepdf.app.data.repository.FileStorageHelper
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PdfTextSearchEngineTest {

    private lateinit var context: Context
    private lateinit var fileStorageHelper: FileStorageHelper
    private lateinit var searchEngine: PdfTextSearchEngine
    private lateinit var fixturesDir: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        PDFBoxResourceLoader.init(context)
        fileStorageHelper = FileStorageHelper(context)
        searchEngine = PdfTextSearchEngine(fileStorageHelper)

        fixturesDir = File(context.filesDir, "search_fixtures").apply {
            deleteRecursively()
            mkdirs()
        }
    }

    @After
    fun tearDown() {
        fileStorageHelper.clearTempCache()
        fixturesDir.deleteRecursively()
    }

    @Test
    fun `searchDocument finds multi-page case-insensitive matches with normalized rects`() = runTest {
        val pdfFile = File(fixturesDir, "multi_page_search.pdf")
        PDDocument().use { doc ->
            val p1 = PDPage(PDRectangle.A4)
            doc.addPage(p1)
            PDPageContentStream(doc, p1).use { cs ->
                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA, 14f)
                cs.newLineAtOffset(72f, 720f)
                cs.showText("OmniPDF keeps every Document private and offline.")
                cs.endText()
            }

            val p2 = PDPage(PDRectangle.A4)
            doc.addPage(p2)
            PDPageContentStream(doc, p2).use { cs ->
                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA, 14f)
                cs.newLineAtOffset(72f, 680f)
                cs.showText("This document supports fast offline search and DOCUMENT copy.")
                cs.endText()
            }

            doc.save(pdfFile)
        }

        val result = searchEngine.searchDocument(
            sourcePdfFile = pdfFile,
            sourceUri = null,
            password = null,
            query = "document"
        )

        assertTrue(result.hasAnySearchableText)
        assertEquals(3, result.matches.size)
        assertEquals(0, result.matches[0].pageIndex)
        assertEquals(0, result.matches[0].matchIndexOnPage)
        assertEquals(1, result.matches[1].pageIndex)
        assertEquals(0, result.matches[1].matchIndexOnPage)
        assertEquals(1, result.matches[2].pageIndex)
        assertEquals(1, result.matches[2].matchIndexOnPage)

        result.matches.forEach { match ->
            assertTrue("Expected non-empty rects for $match", match.rects.isNotEmpty())
            match.rects.forEach { r ->
                assertTrue(r.left in 0f..1f)
                assertTrue(r.right in 0f..1f)
                assertTrue(r.top in 0f..1f)
                assertTrue(r.bottom in 0f..1f)
                assertTrue(r.right > r.left)
                assertTrue(r.bottom > r.top)
            }
        }
    }

    @Test
    fun `searchDocument skips blank or whitespace queries cleanly`() = runTest {
        val pdfFile = File(fixturesDir, "blank_query.pdf")
        PDDocument().use { doc ->
            val p1 = PDPage(PDRectangle.A4)
            doc.addPage(p1)
            PDPageContentStream(doc, p1).use { cs ->
                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA, 12f)
                cs.newLineAtOffset(50f, 700f)
                cs.showText("Sample PDF content")
                cs.endText()
            }
            doc.save(pdfFile)
        }

        val blankResult = searchEngine.searchDocument(pdfFile, null, null, "   \n\t ")
        assertTrue(blankResult.matches.isEmpty())
    }

    @Test
    fun `extractPageText returns page text and handles scanned empty pages safely`() = runTest {
        val pdfFile = File(fixturesDir, "extract_text.pdf")
        PDDocument().use { doc ->
            val textPage = PDPage(PDRectangle.A4)
            doc.addPage(textPage)
            PDPageContentStream(doc, textPage).use { cs ->
                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA, 12f)
                cs.newLineAtOffset(60f, 740f)
                cs.showText("Selectable line on page one.")
                cs.endText()
            }

            // Second page has no text operators (simulates scanned image-only page)
            val scannedPage = PDPage(PDRectangle.A4)
            doc.addPage(scannedPage)
            doc.save(pdfFile)
        }

        val p0Text = searchEngine.extractPageText(pdfFile, null, null, pageIndex = 0)
        val p1Text = searchEngine.extractPageText(pdfFile, null, null, pageIndex = 1)

        assertTrue(p0Text.contains("Selectable line on page one."))
        assertEquals("", p1Text)

        val noTextSearch = searchEngine.searchDocument(pdfFile, null, null, "missing")
        assertTrue(noTextSearch.hasAnySearchableText)
        assertTrue(noTextSearch.matches.isEmpty())

        val scannedOnlyFile = File(fixturesDir, "scanned_only.pdf")
        PDDocument().use { doc ->
            doc.addPage(PDPage(PDRectangle.A4))
            doc.save(scannedOnlyFile)
        }
        val scannedSearch = searchEngine.searchDocument(scannedOnlyFile, null, null, "hello")
        assertFalse(scannedSearch.hasAnySearchableText)
        assertTrue(scannedSearch.matches.isEmpty())
        assertFalse(scannedSearch.truncated)
    }

    @Test
    fun `searchDocument enforces MAX_TOTAL_MATCHES and reports truncated`() = runTest {
        assertEquals(1_000, PdfTextSearchEngine.MAX_TOTAL_MATCHES)
        assertEquals(200, PdfTextSearchEngine.MAX_MATCHES_PER_PAGE)
        assertEquals(1_000, PdfTextSearchEngine.MAX_SEARCH_PAGES)

        val pdfFile = File(fixturesDir, "many_matches.pdf")
        PDDocument().use { doc ->
            // 6 pages * 200 matches per page = 1200 potential matches > 1000 cap.
            val repeatedLine = "a ".repeat(40).trim()
            repeat(6) {
                val page = PDPage(PDRectangle.A4)
                doc.addPage(page)
                PDPageContentStream(doc, page).use { cs ->
                    cs.beginText()
                    cs.setFont(PDType1Font.HELVETICA, 10f)
                    cs.newLineAtOffset(36f, 780f)
                    repeat(6) {
                        cs.showText(repeatedLine)
                        cs.newLineAtOffset(0f, -14f)
                    }
                    cs.endText()
                }
            }
            doc.save(pdfFile)
        }

        val result = searchEngine.searchDocument(pdfFile, null, null, "a")
        assertTrue(result.hasAnySearchableText)
        assertTrue(result.truncated)
        assertEquals(PdfTextSearchEngine.MAX_TOTAL_MATCHES, result.matches.size)
        // Each page must respect MAX_MATCHES_PER_PAGE (200).
        val maxPerPage = result.matches.groupBy { it.pageIndex }.maxOf { it.value.size }
        assertTrue(maxPerPage <= PdfTextSearchEngine.MAX_MATCHES_PER_PAGE)
    }
}
