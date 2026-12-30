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
import com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionGoTo
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PdfOutlineEngineTest {

    companion object {
        @JvmStatic
        @BeforeClass
        fun ensureNativeLoadedInSystemClassLoader() {
            runCatching {
                val cls = ClassLoader.getSystemClassLoader()
                    .loadClass("com.offlinepdf.app.data.engine.NativePdfMetaBridge")
                cls.getMethod("isAvailable").invoke(cls.getField("INSTANCE").get(null))
            }
        }
    }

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

    @Test
    fun `rust outline reader matches PDFBox across nested Hindi bookmarks, GoTo actions, empty TOC, and AES-256 fallback`() =
        runTest {
            val sysBridge = runCatching {
                ClassLoader.getSystemClassLoader()
                    .loadClass("com.offlinepdf.app.data.engine.NativePdfMetaBridge")
            }.getOrNull()?.takeIf { cls ->
                cls.getMethod("isAvailable").invoke(cls.getField("INSTANCE").get(null)) == true
            }
            val direct = sysBridge == null && PdfOutlineEngine.isRustBackendAvailable()
            assertTrue("Expected Rust outline backend available on host JVM", direct || sysBridge != null)

            fun rustReadOutlines(path: String): NativePdfMetaBridge.ReadOutlinesResponse {
                val raw = if (direct) {
                    NativePdfMetaBridge.nativeReadOutlines(
                        path,
                        PdfOutlineEngine.MAX_OUTLINE_DEPTH,
                        PdfOutlineEngine.MAX_OUTLINE_NODES,
                        PdfOutlineEngine.MAX_VISITED_NODES
                    )
                } else {
                    sysBridge!!.getMethod(
                        "nativeReadOutlines",
                        String::class.java,
                        Int::class.javaPrimitiveType,
                        Int::class.javaPrimitiveType,
                        Int::class.javaPrimitiveType
                    ).invoke(
                        null,
                        path,
                        PdfOutlineEngine.MAX_OUTLINE_DEPTH,
                        PdfOutlineEngine.MAX_OUTLINE_NODES,
                        PdfOutlineEngine.MAX_VISITED_NODES
                    ) as ByteArray?
                }
                return NativePdfMetaBridge.decodeOutlinesResponse(raw)
            }

            // 1. 3-level nested tree mixing direct /Dest and /A /GoTo actions + Hindi titles
            val nestedFile = File(fixturesDir, "nested_unicode_toc.pdf")
            PDDocument().use { doc ->
                val pages = List(5) { PDPage(PDRectangle.A4).also { doc.addPage(it) } }
                val outline = PDDocumentOutline()
                doc.documentCatalog.documentOutline = outline

                val ch1 = PDOutlineItem().apply {
                    title = "अध्याय 1 — परिचय"
                    destination = PDPageFitDestination().apply { page = pages[0] }
                }
                val sec11 = PDOutlineItem().apply {
                    title = "Section 1.1"
                    action = PDActionGoTo().apply {
                        destination = PDPageFitDestination().apply { page = pages[1] }
                    }
                }
                val sub111 = PDOutlineItem().apply {
                    title = "उप-अध्याय 1.1.1"
                    destination = PDPageFitDestination().apply { page = pages[2] }
                }
                val ch2 = PDOutlineItem().apply {
                    title = "Chapter 2"
                    action = PDActionGoTo().apply {
                        destination = PDPageFitDestination().apply { page = pages[4] }
                    }
                }
                sec11.addLast(sub111)
                ch1.addLast(sec11)
                outline.addLast(ch1)
                outline.addLast(PDOutlineItem().apply { title = "No Dest" })
                outline.addLast(ch2)
                doc.save(nestedFile)
            }

            val ktNodes = PdfOutlineEngine.readOutlinesPdfBox(nestedFile)
            val rsResp = rustReadOutlines(nestedFile.absolutePath)
            assertTrue("Expected Ok outlines response, got $rsResp", rsResp is NativePdfMetaBridge.ReadOutlinesResponse.Ok)
            assertEquals(ktNodes, (rsResp as NativePdfMetaBridge.ReadOutlinesResponse.Ok).nodes)

            // 2. Empty outline
            val emptyFile = File(fixturesDir, "empty_toc.pdf")
            PDDocument().use { doc ->
                doc.addPage(PDPage(PDRectangle.A4))
                doc.save(emptyFile)
            }
            val emptyResp = rustReadOutlines(emptyFile.absolutePath)
            assertEquals(NativePdfMetaBridge.ReadOutlinesResponse.Ok(emptyList()), emptyResp)

            // 3. AES-256 encrypted PDF triggers Fallback and succeeds via PDFBox fallback
            val encFile = File(fixturesDir, "enc_toc.pdf")
            PDDocument().use { doc ->
                val page = PDPage(PDRectangle.A4)
                doc.addPage(page)
                val outline = PDDocumentOutline()
                doc.documentCatalog.documentOutline = outline
                outline.addLast(
                    PDOutlineItem().apply {
                        title = "Secret Chapter"
                        destination = PDPageFitDestination().apply { this.page = page }
                    }
                )
                PdfSecurityEngine.protectDocumentAes256(doc, userPassword = "tocpw")
                doc.save(encFile)
            }
            assertEquals(NativePdfMetaBridge.ReadOutlinesResponse.Fallback, rustReadOutlines(encFile.absolutePath))
            val unlockedNodes = outlineEngine.extractOutline(encFile, null, password = "tocpw")
            assertEquals(listOf(PdfOutlineNode("Secret Chapter", pageIndex = 0, depth = 0)), unlockedNodes)
        }
}
