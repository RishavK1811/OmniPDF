package com.offlinepdf.app

import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.offlinepdf.app.data.engine.PageEditabilityStatus
import com.offlinepdf.app.data.engine.PdfDirectTextEditEngine
import com.offlinepdf.app.data.engine.PdfSecurityEngine
import com.offlinepdf.app.ui.viewer.DirectTextEditEvent
import com.offlinepdf.app.ui.viewer.DirectTextEditSnapshotManager
import com.offlinepdf.app.ui.viewer.DirectTextEditViewModel
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.common.PDStream
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDDeviceRGB
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class DirectTextEditViewModelTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var testDispatcher: TestDispatcher
    private lateinit var workRootDir: File
    private lateinit var engine: PdfDirectTextEditEngine

    @Before
    fun setUp() {
        PDFBoxResourceLoader.init(ApplicationProvider.getApplicationContext())
        testDispatcher = StandardTestDispatcher()
        Dispatchers.setMain(testDispatcher)
        workRootDir = File(tempFolder.root, "work_temp").apply { mkdirs() }
        engine = PdfDirectTextEditEngine(defaultDispatcher = testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `entering edit mode creates isolated working copy and leaves original untouched`() = runTest(testDispatcher) {
        val original = createSingleLinePdf("source_doc.pdf", "Original Content")
        val originalBytes = original.readBytes()
        val vm = createViewModel()

        vm.enterEditMode(
            sourcePdfFile = original,
            sourceUri = null,
            sourceDisplayName = "source_doc.pdf",
            password = null,
            currentPage = 0,
            pageCount = 1
        )
        advanceUntilIdle()

        val state = vm.uiState.value
        assertTrue(state.isActive)
        assertFalse(state.isAnalyzing)
        assertEquals(PageEditabilityStatus.EDITABLE, state.pageStatus)
        assertEquals(1, state.spans.size)
        assertEquals("Original Content", state.spans.single().text)

        val workingFile = state.workingPdfFile
        assertNotNull(workingFile)
        assertTrue(workingFile!!.exists())
        assertFalse("Working copy must be separate from original", workingFile.canonicalPath == original.canonicalPath)
        assertTrue(
            "Working copy must reside under workRootDir",
            workingFile.canonicalPath.startsWith(workRootDir.canonicalPath + File.separator)
        )
        assertTrue("Original PDF bytes must be untouched", original.readBytes().contentEquals(originalBytes))
        assertFalse(state.canUndo)
        assertFalse(state.canRedo)
        assertFalse(state.hasUnsavedChanges)
    }

    @Test
    fun `empty and image-only scanned pages set SCANNED_NO_TEXT without crash`() = runTest(testDispatcher) {
        val emptyPdf = createEmptyPdf("empty.pdf")
        val vmEmpty = createViewModel()
        vmEmpty.enterEditMode(emptyPdf, null, "empty.pdf", null, 0, 1)
        advanceUntilIdle()

        assertEquals(PageEditabilityStatus.SCANNED_NO_TEXT, vmEmpty.uiState.value.pageStatus)
        assertTrue(vmEmpty.uiState.value.spans.isEmpty())
        assertNull(vmEmpty.uiState.value.errorMessage)
        assertFalse(vmEmpty.uiState.value.isAnalyzing)

        val scannedPdf = createImageOnlyPdf("scanned.pdf")
        val vmScanned = createViewModel()
        vmScanned.enterEditMode(scannedPdf, null, "scanned.pdf", null, 0, 1)
        advanceUntilIdle()

        assertEquals(PageEditabilityStatus.SCANNED_NO_TEXT, vmScanned.uiState.value.pageStatus)
        assertTrue(vmScanned.uiState.value.spans.isEmpty())
        assertNull(vmScanned.uiState.value.errorMessage)
        assertFalse(vmScanned.uiState.value.isAnalyzing)
    }

    @Test
    fun `full edit flow updates working copy increments render version refreshes spans and marks dirty`() =
        runTest(testDispatcher) {
            val original = createSingleLinePdf("edit_flow.pdf", "Before Direct Edit")
            val originalBytes = original.readBytes()
            val vm = createViewModel()
            val events = mutableListOf<DirectTextEditEvent>()
            val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                vm.events.toList(events)
            }

            vm.enterEditMode(original, null, "edit_flow.pdf", null, 0, 1)
            advanceUntilIdle()

            val initialVersion = vm.uiState.value.workingRenderVersion
            val targetSpan = vm.uiState.value.spans.single()
            vm.onSpanSelected(targetSpan.id)
            assertTrue(vm.uiState.value.showEditSheet)
            assertEquals(targetSpan.id, vm.uiState.value.selectedSpanId)

            vm.applySpanEdit("After Direct Edit")
            advanceUntilIdle()

            val state = vm.uiState.value
            assertFalse(state.isApplyingEdit)
            assertFalse(state.showEditSheet)
            assertNull(state.selectedSpanId)
            assertEquals(initialVersion + 1, state.workingRenderVersion)
            assertEquals(1, state.editCount)
            assertTrue(state.canUndo)
            assertFalse(state.canRedo)
            assertEquals(1, state.undoDepth)
            assertEquals(0, state.redoDepth)
            assertTrue(state.hasUnsavedChanges)
            assertEquals("After Direct Edit", state.spans.single().text)

            val workingText = extractText(state.workingPdfFile!!)
            assertTrue("Expected new text in: $workingText", workingText.contains("After Direct Edit"))
            assertFalse("Old text must be removed from: $workingText", workingText.contains("Before Direct Edit"))
            assertTrue("Original must remain untouched", original.readBytes().contentEquals(originalBytes))

            val pageUpdated = events.filterIsInstance<DirectTextEditEvent.PageUpdated>()
            assertEquals(1, pageUpdated.size)
            assertEquals(0, pageUpdated.single().pageIndex)
            assertEquals(state.workingRenderVersion, pageUpdated.single().renderVersion)
            collector.cancel()
        }

    @Test
    fun `multi-step undo redo restores snapshots and new edit clears redo stack`() = runTest(testDispatcher) {
        val original = createSingleLinePdf("undo_redo.pdf", "Version Zero")
        val vm = createViewModel()
        val events = mutableListOf<DirectTextEditEvent>()
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            vm.events.toList(events)
        }

        vm.enterEditMode(original, null, "undo_redo.pdf", null, 0, 1)
        advanceUntilIdle()
        val workingFile = vm.uiState.value.workingPdfFile!!

        // Edit 1: Version Zero -> Version One
        applyEdit(vm, "Version One")
        val v1RenderVersion = vm.uiState.value.workingRenderVersion
        assertTrue(extractText(workingFile).contains("Version One"))
        assertEquals(1, vm.uiState.value.undoDepth)
        assertEquals(0, vm.uiState.value.redoDepth)

        // Edit 2: Version One -> Version Two
        applyEdit(vm, "Version Two")
        val v2RenderVersion = vm.uiState.value.workingRenderVersion
        assertTrue(v2RenderVersion > v1RenderVersion)
        assertTrue(extractText(workingFile).contains("Version Two"))
        assertEquals(2, vm.uiState.value.undoDepth)
        assertEquals(0, vm.uiState.value.redoDepth)

        // Undo 1: Version Two -> Version One
        vm.undo()
        advanceUntilIdle()
        val undo1State = vm.uiState.value
        assertTrue(undo1State.workingRenderVersion > v2RenderVersion)
        assertEquals("Version One", undo1State.spans.single().text)
        assertTrue(extractText(workingFile).contains("Version One"))
        assertFalse(extractText(workingFile).contains("Version Two"))
        assertEquals(1, undo1State.undoDepth)
        assertEquals(1, undo1State.redoDepth)
        assertTrue(undo1State.canUndo)
        assertTrue(undo1State.canRedo)

        // Undo 2: Version One -> Version Zero
        vm.undo()
        advanceUntilIdle()
        val undo2State = vm.uiState.value
        assertTrue(undo2State.workingRenderVersion > undo1State.workingRenderVersion)
        assertEquals("Version Zero", undo2State.spans.single().text)
        assertTrue(extractText(workingFile).contains("Version Zero"))
        assertFalse(extractText(workingFile).contains("Version One"))
        assertEquals(0, undo2State.undoDepth)
        assertEquals(2, undo2State.redoDepth)
        assertFalse(undo2State.canUndo)
        assertTrue(undo2State.canRedo)
        assertFalse(undo2State.hasUnsavedChanges)

        // Redo 1: Version Zero -> Version One
        vm.redo()
        advanceUntilIdle()
        assertEquals("Version One", vm.uiState.value.spans.single().text)
        assertTrue(extractText(workingFile).contains("Version One"))
        assertEquals(1, vm.uiState.value.undoDepth)
        assertEquals(1, vm.uiState.value.redoDepth)
        assertTrue(vm.uiState.value.hasUnsavedChanges)

        // Redo 2: Version One -> Version Two
        vm.redo()
        advanceUntilIdle()
        assertEquals("Version Two", vm.uiState.value.spans.single().text)
        assertTrue(extractText(workingFile).contains("Version Two"))
        assertEquals(2, vm.uiState.value.undoDepth)
        assertEquals(0, vm.uiState.value.redoDepth)

        // Undo once to Version One, then apply new edit -> redo stack must be cleared
        vm.undo()
        advanceUntilIdle()
        assertEquals(1, vm.uiState.value.redoDepth)
        assertTrue(vm.uiState.value.canRedo)

        applyEdit(vm, "Version Branch")
        val branchState = vm.uiState.value
        assertEquals("Version Branch", branchState.spans.single().text)
        assertEquals(2, branchState.undoDepth)
        assertEquals(0, branchState.redoDepth)
        assertFalse(branchState.canRedo)
        assertEquals(8, events.filterIsInstance<DirectTextEditEvent.PageUpdated>().size)
        collector.cancel()
    }

    @Test
    fun `undo stack cap evicts oldest snapshot from disk and keeps hasUnsavedChanges true`() =
        runTest(testDispatcher) {
            val original = createSingleLinePdf("undo_cap.pdf", "Edit 0")
            val vm = createViewModel(maxUndoSteps = 3)

            vm.enterEditMode(original, null, "undo_cap.pdf", null, 0, 1)
            advanceUntilIdle()
            val workingFile = vm.uiState.value.workingPdfFile!!
            val sessionDir = workingFile.parentFile!!

            for (i in 1..5) {
                applyEdit(vm, "Edit $i")
            }

            val afterFive = vm.uiState.value
            assertEquals(3, afterFive.undoDepth)
            assertTrue(afterFive.canUndo)
            assertFalse(afterFive.canRedo)
            assertTrue(afterFive.hasUnsavedChanges)
            assertEquals("Edit 5", afterFive.spans.single().text)

            val undoFiles = sessionDir.listFiles { f -> f.name.startsWith("undo_") && f.name.endsWith(".pdf") }
                ?.map { it.name }
                ?.sorted()
                ?: emptyList()
            assertEquals("Only 3 retained undo snapshots should remain on disk", 3, undoFiles.size)
            assertFalse("Oldest evicted snapshot undo_0.pdf must be deleted", undoFiles.contains("undo_0.pdf"))
            assertFalse("Second evicted snapshot undo_1.pdf must be deleted", undoFiles.contains("undo_1.pdf"))
            assertEquals(listOf("undo_2.pdf", "undo_3.pdf", "undo_4.pdf"), undoFiles)

            // Undo all 3 retained steps (Edit 5 -> Edit 4 -> Edit 3 -> Edit 2)
            vm.undo(); advanceUntilIdle()
            assertTrue(extractText(workingFile).contains("Edit 4"))
            vm.undo(); advanceUntilIdle()
            assertTrue(extractText(workingFile).contains("Edit 3"))
            vm.undo(); advanceUntilIdle()
            assertTrue(extractText(workingFile).contains("Edit 2"))

            val oldestRetainedState = vm.uiState.value
            assertEquals(0, oldestRetainedState.undoDepth)
            assertFalse(oldestRetainedState.canUndo)
            assertEquals(3, oldestRetainedState.redoDepth)
            assertTrue(
                "hasUnsavedChanges must remain true after undoing only to oldest retained snapshot",
                oldestRetainedState.hasUnsavedChanges
            )
        }

    @Test
    fun `editing SYMBOL font span emits FontFallbackNotice and saves valid PDF`() = runTest(testDispatcher) {
        val original = createSymbolFallbackPdf("symbol_doc.pdf")
        var exportedFile: File? = null
        val vm = createViewModel(
            saveCopyToDownloads = { working, fileName ->
                val dest = File(tempFolder.root, "downloads_$fileName")
                working.copyTo(dest, overwrite = true)
                exportedFile = dest
                Uri.fromFile(dest)
            }
        )
        val events = mutableListOf<DirectTextEditEvent>()
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            vm.events.toList(events)
        }

        vm.enterEditMode(original, null, "symbol_doc.pdf", null, 0, 1)
        advanceUntilIdle()

        val symbolSpan = vm.uiState.value.spans.first { it.fontResourceName == "F2" }
        vm.onSpanSelected(symbolSpan.id)
        vm.applySpanEdit("Latin Fallback")
        advanceUntilIdle()

        assertTrue(
            "Expected FontFallbackNotice event, got $events",
            events.any { it is DirectTextEditEvent.FontFallbackNotice }
        )
        assertTrue(extractText(vm.uiState.value.workingPdfFile!!).contains("Latin Fallback"))

        vm.saveCopyToDownloads()
        advanceUntilIdle()

        assertNotNull(exportedFile)
        assertTrue(exportedFile!!.exists())
        val exportedText = extractText(exportedFile!!)
        assertTrue(exportedText.contains("Latin Fallback"))
        assertTrue(exportedText.contains("Header Keep Times"))
        assertTrue(exportedText.contains("Footer Keep Times"))
        assertTrue(events.any { it is DirectTextEditEvent.SavedCopy })
        assertTrue(events.any { it is DirectTextEditEvent.ExitedEditMode })
        assertTrue("work_temp must be completely cleaned up after save", allFilesUnder(workRootDir).isEmpty())
        collector.cancel()
    }

    @Test
    fun `failed edit with unencodable text rolls back snapshot without leaking input`() = runTest(testDispatcher) {
        val original = createSingleLinePdf("fail_edit.pdf", "Stable Baseline")
        val vm = createViewModel()
        val events = mutableListOf<DirectTextEditEvent>()
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            vm.events.toList(events)
        }

        vm.enterEditMode(original, null, "fail_edit.pdf", null, 0, 1)
        advanceUntilIdle()
        val workingFile = vm.uiState.value.workingPdfFile!!
        val sessionDir = workingFile.parentFile!!

        // Apply one valid edit first so undoDepth starts at 1
        applyEdit(vm, "Valid Revision")
        val versionBeforeFail = vm.uiState.value.workingRenderVersion
        assertEquals(1, vm.uiState.value.undoDepth)

        val secretInput = "SecretUserPayload_\uD83D\uDE00_\u65E5\u672C\u8A9E"
        vm.onSpanSelected(vm.uiState.value.spans.single().id)
        vm.applySpanEdit(secretInput)
        advanceUntilIdle()

        val state = vm.uiState.value
        assertFalse(state.isApplyingEdit)
        assertTrue("Edit sheet stays open on error", state.showEditSheet)
        assertEquals(1, state.undoDepth)
        assertEquals(0, state.redoDepth)
        assertEquals(versionBeforeFail, state.workingRenderVersion)
        assertNotNull(state.errorMessage)
        assertFalse(
            "Error message must not leak user input",
            state.errorMessage!!.contains("SecretUserPayload_")
        )

        val errEvent = events.filterIsInstance<DirectTextEditEvent.Error>().single()
        assertFalse(
            "Error event must not leak user input",
            errEvent.message.contains("SecretUserPayload_")
        )

        val undoFiles = sessionDir.listFiles { f -> f.name.startsWith("undo_") && f.name.endsWith(".pdf") }
            ?: emptyArray()
        assertEquals("Pre-edit snapshot for failed edit must be discarded", 1, undoFiles.size)

        val workingText = extractText(workingFile)
        assertTrue("Working copy must remain valid with prior text", workingText.contains("Valid Revision"))
        assertFalse(workingText.contains("SecretUserPayload_"))
        collector.cancel()
    }

    @Test
    fun `saveCopyToDownloads exports edited PDF cleans temp files and emits SavedCopy and ExitedEditMode`() =
        runTest(testDispatcher) {
            val original = createSingleLinePdf("Contract.pdf", "Draft Clause")
            val originalBytes = original.readBytes()
            val exported = File(tempFolder.root, "downloads_export.pdf")
            var capturedFileName: String? = null
            val savedUri = Uri.fromFile(exported)

            val vm = createViewModel(
                saveCopyToDownloads = { working, fileName ->
                    capturedFileName = fileName
                    working.copyTo(exported, overwrite = true)
                    savedUri
                }
            )
            val events = mutableListOf<DirectTextEditEvent>()
            val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                vm.events.toList(events)
            }

            vm.enterEditMode(original, null, "Contract.pdf", null, 0, 1)
            advanceUntilIdle()
            applyEdit(vm, "Final Clause")

            vm.saveCopyToDownloads()
            advanceUntilIdle()

            assertEquals("Contract_edited.pdf", capturedFileName)
            assertTrue(exported.exists())
            assertTrue(extractText(exported).contains("Final Clause"))
            assertFalse(extractText(exported).contains("Draft Clause"))
            assertTrue("Original PDF must remain untouched", original.readBytes().contentEquals(originalBytes))

            val state = vm.uiState.value
            assertFalse(state.isActive)
            assertNull(state.workingPdfFile)
            assertEquals(savedUri, state.savedDocumentUri)
            assertEquals("Contract_edited.pdf", state.savedDocumentName)
            assertTrue("All temp files/snapshots must be deleted", allFilesUnder(workRootDir).isEmpty())

            assertEquals(
                listOf(
                    DirectTextEditEvent.SavedCopy(savedUri, "Contract_edited.pdf"),
                    DirectTextEditEvent.ExitedEditMode
                ),
                events.takeLast(2)
            )
            collector.cancel()
        }

    @Test
    fun `saveCopyToUri exports edited PDF cleans temp files and emits SavedCopy and ExitedEditMode`() =
        runTest(testDispatcher) {
            val original = createSingleLinePdf("Invoice.pdf", "Amount Due: 100")
            val originalBytes = original.readBytes()
            val safTarget = File(tempFolder.root, "saf_export.pdf")
            val safUri = Uri.fromFile(safTarget)

            val vm = createViewModel(
                saveCopyToUri = { working, destinationUri ->
                    assertEquals(safUri, destinationUri)
                    working.copyTo(safTarget, overwrite = true)
                }
            )
            val events = mutableListOf<DirectTextEditEvent>()
            val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                vm.events.toList(events)
            }

            vm.enterEditMode(original, null, "Invoice.pdf", null, 0, 1)
            advanceUntilIdle()
            applyEdit(vm, "Amount Due: 250")

            vm.saveCopyToUri(safUri, "Invoice_final.pdf")
            advanceUntilIdle()

            assertTrue(safTarget.exists())
            assertTrue(extractText(safTarget).contains("Amount Due: 250"))
            assertFalse(extractText(safTarget).contains("Amount Due: 100"))
            assertTrue("Original PDF must remain untouched", original.readBytes().contentEquals(originalBytes))

            val state = vm.uiState.value
            assertFalse(state.isActive)
            assertNull(state.workingPdfFile)
            assertEquals(safUri, state.savedDocumentUri)
            assertEquals("Invoice_final.pdf", state.savedDocumentName)
            assertTrue("All temp files/snapshots must be deleted", allFilesUnder(workRootDir).isEmpty())

            assertEquals(
                listOf(
                    DirectTextEditEvent.SavedCopy(safUri, "Invoice_final.pdf"),
                    DirectTextEditEvent.ExitedEditMode
                ),
                events.takeLast(2)
            )
            collector.cancel()
        }

    @Test
    fun `requestExitEditMode shows discard dialog when dirty and confirmExitEditMode deletes all temp files`() =
        runTest(testDispatcher) {
            val original = createSingleLinePdf("ExitTest.pdf", "Initial")
            val vm = createViewModel()
            val events = mutableListOf<DirectTextEditEvent>()
            val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                vm.events.toList(events)
            }

            // Clean exit without edits closes immediately without showing dialog
            vm.enterEditMode(original, null, "ExitTest.pdf", null, 0, 1)
            advanceUntilIdle()
            assertTrue(allFilesUnder(workRootDir).isNotEmpty())

            vm.requestExitEditMode()
            assertFalse(vm.uiState.value.showDiscardDialog)
            advanceUntilIdle()
            assertFalse(vm.uiState.value.isActive)
            assertTrue(allFilesUnder(workRootDir).isEmpty())
            assertTrue(events.any { it is DirectTextEditEvent.ExitedEditMode })

            events.clear()

            // Dirty session shows discard dialog and only cleans up after confirmExitEditMode
            vm.enterEditMode(original, null, "ExitTest.pdf", null, 0, 1)
            advanceUntilIdle()
            applyEdit(vm, "Modified")
            assertTrue(vm.uiState.value.hasUnsavedChanges)
            assertTrue(allFilesUnder(workRootDir).size >= 2)

            vm.requestExitEditMode()
            assertTrue(vm.uiState.value.showDiscardDialog)
            assertTrue(vm.uiState.value.isActive)
            assertTrue(allFilesUnder(workRootDir).isNotEmpty())

            vm.confirmExitEditMode()
            advanceUntilIdle()

            val afterExit = vm.uiState.value
            assertFalse(afterExit.isActive)
            assertFalse(afterExit.showDiscardDialog)
            assertNull(afterExit.workingPdfFile)
            assertEquals(0, afterExit.undoDepth)
            assertEquals(0, afterExit.redoDepth)
            assertFalse(afterExit.hasUnsavedChanges)
            assertTrue(afterExit.spans.isEmpty())
            assertTrue("All temp working copies and snapshots must be deleted", allFilesUnder(workRootDir).isEmpty())
            assertTrue(events.any { it is DirectTextEditEvent.ExitedEditMode })
            collector.cancel()
        }

    private fun createViewModel(
        maxUndoSteps: Int = DirectTextEditSnapshotManager.DEFAULT_MAX_UNDO_STEPS,
        saveCopyToDownloads: suspend (File, String) -> Uri = { file, _ -> Uri.fromFile(file) },
        saveCopyToUri: suspend (File, Uri) -> Unit = { _, _ -> }
    ): DirectTextEditViewModel {
        return DirectTextEditViewModel(
            engine = engine,
            snapshotManager = DirectTextEditSnapshotManager(
                workRootDir = workRootDir,
                maxUndoSteps = maxUndoSteps
            ),
            ioDispatcher = testDispatcher,
            saveCopyToDownloads = saveCopyToDownloads,
            saveCopyToUri = saveCopyToUri
        )
    }

    private fun applyEdit(vm: DirectTextEditViewModel, newText: String) {
        val span = vm.uiState.value.spans.single()
        vm.onSpanSelected(span.id)
        vm.applySpanEdit(newText)
        testDispatcher.scheduler.advanceUntilIdle()
    }

    private fun allFilesUnder(root: File): List<File> {
        if (!root.exists()) return emptyList()
        return root.walkTopDown().filter { it != root }.toList()
    }

    private fun createSingleLinePdf(fileName: String, text: String): File {
        val file = File(tempFolder.root, fileName)
        PDDocument().use { doc ->
            val page = PDPage(PDRectangle.LETTER)
            doc.addPage(page)
            PDPageContentStream(doc, page).use { cs ->
                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA, 14f)
                cs.newLineAtOffset(72f, 700f)
                cs.showText(text)
                cs.endText()
            }
            doc.save(file)
        }
        return file
    }

    private fun createEmptyPdf(fileName: String): File {
        val file = File(tempFolder.root, fileName)
        PDDocument().use { doc ->
            doc.addPage(PDPage(PDRectangle.LETTER))
            doc.save(file)
        }
        return file
    }

    private fun createImageOnlyPdf(fileName: String): File {
        val file = File(tempFolder.root, fileName)
        PDDocument().use { doc ->
            val page = PDPage(PDRectangle.LETTER)
            doc.addPage(page)
            val rawRgb = byteArrayOf(
                0xFF.toByte(), 0x00, 0x00,
                0x00, 0xFF.toByte(), 0x00,
                0x00, 0x00, 0xFF.toByte(),
                0xFF.toByte(), 0xFF.toByte(), 0x00
            )
            val image = PDImageXObject(
                doc,
                ByteArrayInputStream(rawRgb),
                null,
                2,
                2,
                8,
                PDDeviceRGB.INSTANCE
            )
            PDPageContentStream(doc, page).use { cs ->
                cs.drawImage(image, 72f, 500f, 200f, 200f)
            }
            doc.save(file)
        }
        return file
    }

    private fun createSymbolFallbackPdf(fileName: String): File {
        val file = File(tempFolder.root, fileName)
        PDDocument().use { doc ->
            val page = PDPage(PDRectangle.LETTER)
            doc.addPage(page)
            val resources = PDResources()
            resources.put(COSName.getPDFName("F1"), PDType1Font.TIMES_BOLD)
            resources.put(COSName.getPDFName("F2"), PDType1Font.SYMBOL)
            page.resources = resources

            val stream = PDStream(doc)
            stream.createOutputStream(COSName.FLATE_DECODE).use { out ->
                out.write(
                    """
                    BT
                    /F1 16 Tf
                    72 720 Td
                    (Header Keep Times) Tj
                    /F2 15 Tf
                    0 -30 Td
                    (\141\142\147) Tj
                    /F1 16 Tf
                    0 -30 Td
                    (Footer Keep Times) Tj
                    ET
                    """.trimIndent().toByteArray(Charsets.ISO_8859_1)
                )
            }
            page.setContents(stream)
            doc.save(file)
        }
        return file
    }

    private fun extractText(file: File): String {
        return PDDocument.load(file).use { doc ->
            PDFTextStripper().getText(doc)
        }
    }

    @Test
    fun `editing encrypted PDF keeps working copy unencrypted and re-encrypts exported copy`() =
        runTest(testDispatcher) {
            val encryptedSource = File(tempFolder.root, "vm_encrypted_src.pdf")
            PDDocument().use { doc ->
                val page = PDPage(PDRectangle.LETTER)
                doc.addPage(page)
                PDPageContentStream(doc, page).use { cs ->
                    cs.beginText()
                    cs.setFont(PDType1Font.HELVETICA, 14f)
                    cs.newLineAtOffset(72f, 700f)
                    cs.showText("Private Line")
                    cs.endText()
                }
                PdfSecurityEngine.protectDocumentAes256(doc, userPassword = "vm-secret")
                doc.save(encryptedSource)
            }

            val exportedFile = File(tempFolder.root, "vm_encrypted_export.pdf")
            val vm = DirectTextEditViewModel(
                engine = engine,
                snapshotManager = DirectTextEditSnapshotManager(workRootDir),
                ioDispatcher = testDispatcher,
                saveCopyToDownloads = { source, _ ->
                    source.copyTo(exportedFile, overwrite = true)
                    Uri.fromFile(exportedFile)
                }
            )

            vm.enterEditMode(
                sourcePdfFile = encryptedSource,
                sourceUri = null,
                sourceDisplayName = "vm_encrypted_src.pdf",
                password = "vm-secret",
                currentPage = 0,
                pageCount = 1
            )
            advanceUntilIdle()

            val span = vm.uiState.value.spans.single()
            vm.onSpanSelected(span.id)
            vm.applySpanEdit("Updated Private Line")
            advanceUntilIdle()

            val workingFile = vm.uiState.value.workingPdfFile!!
            PDDocument.load(workingFile).use { doc ->
                assertFalse("Ephemeral working.pdf must stay unencrypted for live PdfRenderer", doc.isEncrypted)
                assertTrue(PDFTextStripper().getText(doc).contains("Updated Private Line"))
            }

            vm.saveCopyToDownloads("vm_encrypted_export.pdf")
            advanceUntilIdle()

            try {
                PDDocument.load(exportedFile).use {
                    fail("Expected exported copy to reject empty password")
                }
            } catch (_: InvalidPasswordException) {
                // Expected
            }
            PDDocument.load(exportedFile, "vm-secret").use { doc ->
                assertTrue(doc.isEncrypted)
                assertEquals(256, doc.encryption.length)
                assertTrue(PDFTextStripper().getText(doc).contains("Updated Private Line"))
            }
        }
}
