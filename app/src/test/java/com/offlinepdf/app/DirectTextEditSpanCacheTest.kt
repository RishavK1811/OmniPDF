package com.offlinepdf.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.offlinepdf.app.data.engine.PdfDirectTextEditEngine
import com.offlinepdf.app.ui.viewer.DirectTextEditSnapshotManager
import com.offlinepdf.app.ui.viewer.DirectTextEditViewModel
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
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

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DirectTextEditSpanCacheTest {

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var context: Context
    private lateinit var tempRoot: File

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        context = ApplicationProvider.getApplicationContext()
        PDFBoxResourceLoader.init(context)
        tempRoot = File(context.cacheDir, "span_cache_test").apply {
            deleteRecursively()
            mkdirs()
        }
    }

    @After
    fun tearDown() {
        tempRoot.deleteRecursively()
        Dispatchers.resetMain()
    }

    @Test
    fun `revisiting a page serves cached spans without reparsing working PDF`() = runTest(testDispatcher) {
        val pdfFile = createMultiPagePdf("revisit.pdf", pageCount = 3)
        val vm = createViewModel()

        vm.enterEditMode(
            sourcePdfFile = pdfFile,
            sourceUri = null,
            sourceDisplayName = "revisit.pdf",
            password = null,
            currentPage = 0,
            pageCount = 3
        )
        advanceUntilIdle()
        assertEquals("Page 1 Text", vm.uiState.value.spans.single().text)
        assertTrue(vm.isPageSpanCachedForTest(0))

        // Navigate away to page 1.
        vm.onPageChanged(1)
        advanceUntilIdle()
        assertEquals("Page 2 Text", vm.uiState.value.spans.single().text)
        assertTrue(vm.isPageSpanCachedForTest(1))
        assertEquals(2, vm.cachedSpanPageCountForTest())

        // Mutate page 0 directly on disk behind the ViewModel's back.
        val workingFile = vm.uiState.value.workingPdfFile!!
        overwriteSinglePageText(workingFile, pageIndex = 0, newText = "Disk Mutated")

        // Revisiting page 0 must hit the span cache synchronously (no re-parse).
        vm.onPageChanged(0)
        assertFalse(vm.uiState.value.isAnalyzing)
        assertEquals("Page 1 Text", vm.uiState.value.spans.single().text)
        assertEquals(2, vm.cachedSpanPageCountForTest())
        vm.confirmExitEditMode()
        advanceUntilIdle()
        assertEquals(0, vm.cachedSpanPageCountForTest())
    }

    @Test
    fun `edit invalidates only edited page while undo and redo clear entire span cache`() = runTest(testDispatcher) {
        val pdfFile = createMultiPagePdf("invalidate.pdf", pageCount = 3)
        val vm = createViewModel()

        vm.enterEditMode(
            sourcePdfFile = pdfFile,
            sourceUri = null,
            sourceDisplayName = "invalidate.pdf",
            password = null,
            currentPage = 0,
            pageCount = 3
        )
        advanceUntilIdle()
        vm.onPageChanged(1)
        advanceUntilIdle()
        vm.onPageChanged(2)
        advanceUntilIdle()
        assertEquals(3, vm.cachedSpanPageCountForTest())

        // Edit page 1; pages 0 and 2 must remain cached.
        vm.onPageChanged(1)
        val page1Span = vm.uiState.value.spans.single()
        vm.onSpanSelected(page1Span.id)
        vm.applySpanEdit("Page 2 Edited")
        advanceUntilIdle()

        assertEquals("Page 2 Edited", vm.uiState.value.spans.single().text)
        assertTrue(vm.isPageSpanCachedForTest(0))
        assertTrue(vm.isPageSpanCachedForTest(1))
        assertTrue(vm.isPageSpanCachedForTest(2))
        assertEquals(3, vm.cachedSpanPageCountForTest())

        // Undo must clear the entire span cache and only re-cache current page 1.
        vm.undo()
        advanceUntilIdle()
        assertEquals("Page 2 Text", vm.uiState.value.spans.single().text)
        assertFalse(vm.isPageSpanCachedForTest(0))
        assertTrue(vm.isPageSpanCachedForTest(1))
        assertFalse(vm.isPageSpanCachedForTest(2))
        assertEquals(1, vm.cachedSpanPageCountForTest())

        // Populate page 0 again, then verify redo also clears the entire span cache.
        vm.onPageChanged(0)
        advanceUntilIdle()
        assertTrue(vm.isPageSpanCachedForTest(0))
        assertEquals(2, vm.cachedSpanPageCountForTest())

        vm.redo()
        advanceUntilIdle()
        assertTrue(vm.isPageSpanCachedForTest(0))
        assertFalse(vm.isPageSpanCachedForTest(1))
        assertEquals(1, vm.cachedSpanPageCountForTest())

        vm.confirmExitEditMode()
        advanceUntilIdle()
    }

    @Test
    fun `span cache is bounded to MAX_CACHED_SPAN_PAGES using LRU eviction`() = runTest(testDispatcher) {
        val pageCount = DirectTextEditViewModel.MAX_CACHED_SPAN_PAGES + 2
        val pdfFile = createMultiPagePdf("lru.pdf", pageCount = pageCount)
        val vm = createViewModel()

        vm.enterEditMode(
            sourcePdfFile = pdfFile,
            sourceUri = null,
            sourceDisplayName = "lru.pdf",
            password = null,
            currentPage = 0,
            pageCount = pageCount
        )
        advanceUntilIdle()

        for (page in 1 until pageCount) {
            vm.onPageChanged(page)
            advanceUntilIdle()
        }

        assertEquals(DirectTextEditViewModel.MAX_CACHED_SPAN_PAGES, vm.cachedSpanPageCountForTest())
        assertFalse("Oldest page 0 should be evicted", vm.isPageSpanCachedForTest(0))
        assertFalse("Oldest page 1 should be evicted", vm.isPageSpanCachedForTest(1))
        assertTrue("Most recent page should remain cached", vm.isPageSpanCachedForTest(pageCount - 1))

        // Re-entering edit mode (switching/reloading PDF) must clear the entire cache.
        vm.enterEditMode(
            sourcePdfFile = pdfFile,
            sourceUri = null,
            sourceDisplayName = "lru.pdf",
            password = null,
            currentPage = 0,
            pageCount = pageCount
        )
        advanceUntilIdle()
        assertEquals(1, vm.cachedSpanPageCountForTest())
        assertTrue(vm.isPageSpanCachedForTest(0))
        vm.confirmExitEditMode()
        advanceUntilIdle()
    }

    private fun createViewModel(): DirectTextEditViewModel {
        return DirectTextEditViewModel(
            engine = PdfDirectTextEditEngine(defaultDispatcher = testDispatcher),
            snapshotManager = DirectTextEditSnapshotManager(
                workRootDir = File(tempRoot, "work_temp")
            ),
            ioDispatcher = testDispatcher
        )
    }

    private fun createMultiPagePdf(name: String, pageCount: Int): File {
        val file = File(tempRoot, name)
        PDDocument().use { doc ->
            repeat(pageCount) { index ->
                val page = PDPage(PDRectangle.LETTER)
                doc.addPage(page)
                PDPageContentStream(doc, page).use { cs ->
                    cs.beginText()
                    cs.setFont(PDType1Font.HELVETICA, 14f)
                    cs.newLineAtOffset(72f, 700f)
                    cs.showText("Page ${index + 1} Text")
                    cs.endText()
                }
            }
            doc.save(file)
        }
        return file
    }

    private fun overwriteSinglePageText(pdfFile: File, pageIndex: Int, newText: String) {
        val tmp = File(pdfFile.parentFile, "${pdfFile.name}.tmp")
        PDDocument.load(pdfFile, MemoryUsageSetting.setupTempFileOnly()).use { doc ->
            val page = doc.getPage(pageIndex)
            PDPageContentStream(doc, page, PDPageContentStream.AppendMode.OVERWRITE, false).use { cs ->
                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA, 14f)
                cs.newLineAtOffset(72f, 700f)
                cs.showText(newText)
                cs.endText()
            }
            doc.save(tmp)
        }
        tmp.copyTo(pdfFile, overwrite = true)
        tmp.delete()
    }
}
