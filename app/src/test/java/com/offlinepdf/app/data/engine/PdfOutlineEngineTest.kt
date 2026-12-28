package com.offlinepdf.app.data.engine

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.offlinepdf.app.data.repository.FileStorageHelper
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageFitDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PdfOutlineEngineTest {

    private lateinit var context: Context
    private lateinit var fileStorageHelper: FileStorageHelper
    private lateinit var outlineEngine: PdfOutlineEngine
    private lateinit var fixturesDir: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        PDFBoxResourceLoader.init(context)
        fileStorageHelper = FileStorageHelper(context)
        outlineEngine = PdfOutlineEngine(fileStorageHelper)

        fixturesDir = File(context.filesDir, "outline_fixtures").apply {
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
    fun `extractOutline extracts nested chapters with accurate 0-based page indices`() = runTest {
        val pdfFile = File(fixturesDir, "nested_toc.pdf")
        PDDocument().use { doc ->
            val pages = List(4) { PDPage(PDRectangle.A4).also { doc.addPage(it) } }
            val outline = PDDocumentOutline()
            doc.documentCatalog.documentOutline = outline

            val ch1 = PDOutlineItem().apply {
                title = "Chapter 1"
                destination = PDPageFitDestination().apply { page = pages[0] }
            }
            val sec11 = PDOutlineItem().apply {
                title = "Section 1.1"
                destination = PDPageFitDestination().apply { page = pages[1] }
            }
            val sub111 = PDOutlineItem().apply {
                title = "Subsection 1.1.1"
                destination = PDPageFitDestination().apply { page = pages[2] }
            }
            sec11.addLast(sub111)
            ch1.addLast(sec11)

            val brokenItem = PDOutlineItem().apply {
                title = "Broken Link"
                // No destination -> should be skipped gracefully
            }

            val ch2 = PDOutlineItem().apply {
                title = "Chapter 2"
                destination = PDPageFitDestination().apply { page = pages[3] }
            }

            outline.addLast(ch1)
            outline.addLast(brokenItem)
            outline.addLast(ch2)

            doc.save(pdfFile)
        }

        val nodes = outlineEngine.extractOutline(pdfFile, null, null)
        assertEquals(
            listOf(
                PdfOutlineNode("Chapter 1", pageIndex = 0, depth = 0),
                PdfOutlineNode("Section 1.1", pageIndex = 1, depth = 1),
                PdfOutlineNode("Subsection 1.1.1", pageIndex = 2, depth = 2),
                PdfOutlineNode("Chapter 2", pageIndex = 3, depth = 0)
            ),
            nodes
        )
    }

    @Test
    fun `extractOutline returns empty list when pdf has no outline`() = runTest {
        val pdfFile = File(fixturesDir, "no_toc.pdf")
        PDDocument().use { doc ->
            doc.addPage(PDPage(PDRectangle.A4))
            doc.save(pdfFile)
        }

        val nodes = outlineEngine.extractOutline(pdfFile, null, null)
        assertTrue(nodes.isEmpty())
    }

    @Test
    fun `traverseOutline blocks circular references and enforces max depth`() = runTest {
        PDDocument().use { doc ->
            val page0 = PDPage(PDRectangle.A4)
            doc.addPage(page0)

            val outline = PDDocumentOutline()
            doc.documentCatalog.documentOutline = outline

            // Build a chain deeper than MAX_OUTLINE_DEPTH (6) and introduce a cycle at the bottom
            val items = (0..10).map { level ->
                PDOutlineItem().apply {
                    title = "Level $level"
                    destination = PDPageFitDestination().apply { page = page0 }
                }
            }
            for (i in 0 until items.lastIndex) {
                items[i].addLast(items[i + 1])
            }
            outline.addLast(items[0])

            // Introduce circular COS pointers (sibling cycle and child cycle back to root)
            items[2].cosObject.setItem(COSName.NEXT, items[0].cosObject)
            items[6].cosObject.setItem(COSName.FIRST, items[0].cosObject)

            val nodes = outlineEngine.extractOutlineFromDocument(doc)
            assertEquals(PdfOutlineEngine.MAX_OUTLINE_DEPTH + 1, nodes.size)
            assertTrue(nodes.all { it.depth <= PdfOutlineEngine.MAX_OUTLINE_DEPTH })
        }
    }

    @Test
    fun `traverseOutline enforces MAX_VISITED_NODES across blank and unresolved nodes`() = runTest {
        assertEquals(5_000, PdfOutlineEngine.MAX_VISITED_NODES)
        PDDocument().use { doc ->
            val page0 = PDPage(PDRectangle.A4)
            doc.addPage(page0)

            val outline = PDDocumentOutline()
            doc.documentCatalog.documentOutline = outline

            // Create 40 blank/unresolved sibling items followed by a valid target item.
            repeat(40) {
                outline.addLast(PDOutlineItem().apply { title = "   " })
            }
            val validEnd = PDOutlineItem().apply {
                title = "Valid After Blank"
                destination = PDPageFitDestination().apply { page = page0 }
            }
            outline.addLast(validEnd)

            // With maxVisitedNodes = 10, traversal stops strictly after 10 visited items and never reaches validEnd.
            val capped = PdfOutlineEngine.traverseOutline(
                rootItem = outline.firstChild!!,
                document = doc,
                totalPages = 1,
                maxDepth = PdfOutlineEngine.MAX_OUTLINE_DEPTH,
                maxNodes = PdfOutlineEngine.MAX_OUTLINE_NODES,
                maxVisitedNodes = 10
            )
            assertTrue(capped.isEmpty())

            // With default cap, validEnd is resolved accurately via O(1) COSDictionary map.
            val full = PdfOutlineEngine.traverseOutline(
                rootItem = outline.firstChild!!,
                document = doc,
                totalPages = 1
            )
            assertEquals(listOf(PdfOutlineNode("Valid After Blank", pageIndex = 0, depth = 0)), full)
        }
    }
}
