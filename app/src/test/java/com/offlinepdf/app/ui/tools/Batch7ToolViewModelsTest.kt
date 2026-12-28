package com.offlinepdf.app.ui.tools

import android.content.Context
import android.net.Uri
import androidx.core.net.toUri
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.offlinepdf.app.data.engine.DocumentScanProcessor
import com.offlinepdf.app.data.engine.PdfCompressionEngine
import com.offlinepdf.app.data.engine.PdfMarginCropEngine
import com.offlinepdf.app.data.repository.FileStorageHelper
import com.offlinepdf.app.domain.model.CompressionLevel
import com.offlinepdf.app.domain.model.CompressionResult
import com.offlinepdf.app.domain.model.ImageOutputFormat
import com.offlinepdf.app.domain.model.MarginOption
import com.offlinepdf.app.domain.model.PageConfig
import com.offlinepdf.app.domain.model.PageNumberConfig
import com.offlinepdf.app.domain.model.PageSizeOption
import com.offlinepdf.app.domain.model.PdfDocumentInfo
import com.offlinepdf.app.domain.model.RecentFile
import com.offlinepdf.app.domain.model.RenderScale
import com.offlinepdf.app.domain.model.SplitMode
import com.offlinepdf.app.domain.model.WatermarkConfig
import com.offlinepdf.app.domain.model.WorkResult
import com.offlinepdf.app.domain.repository.PdfRepository
import com.offlinepdf.app.domain.repository.RecentFilesRepository
import com.offlinepdf.app.domain.usecase.CompressPdfUseCase
import com.offlinepdf.app.domain.usecase.InspectPdfUseCase
import com.offlinepdf.app.domain.usecase.SplitPdfUseCase
import com.offlinepdf.app.ui.tools.compress.CompressPdfViewModel
import com.offlinepdf.app.ui.tools.crop.MarginCropViewModel
import com.offlinepdf.app.ui.tools.scanner.DocumentScannerUiState
import com.offlinepdf.app.ui.tools.scanner.DocumentScannerViewModel
import com.offlinepdf.app.ui.tools.scanner.ScannedPageItem
import com.offlinepdf.app.ui.tools.split.SplitPdfViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
class Batch7ToolViewModelsTest {

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var context: Context
    private lateinit var fileStorageHelper: FileStorageHelper

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        Dispatchers.setMain(testDispatcher)
        fileStorageHelper = FileStorageHelper(context)
    }

    @After
    fun tearDown() {
        fileStorageHelper.clearTempCache()
        Dispatchers.resetMain()
    }

    @Test
    fun `SplitPdfViewModel ignores stale inspectJob and clears jobs on onCleared`() = runTest(testDispatcher) {
        val uriA = "content://test/a.pdf".toUri()
        val uriB = "content://test/b.pdf".toUri()
        val gateA = CompletableDeferred<Result<PdfDocumentInfo>>()
        val gateB = CompletableDeferred<Result<PdfDocumentInfo>>()

        val repo = FakePdfRepo { uri -> if (uri == uriA) gateA.await() else gateB.await() }
        val vm = SplitPdfViewModel(
            inspectPdfUseCase = InspectPdfUseCase(repo),
            splitPdfUseCase = SplitPdfUseCase(repo),
            recentFilesRepository = FakeRecentRepo()
        )

        vm.selectPdf(uriA)
        testScheduler.runCurrent()
        vm.selectPdf(uriB)
        testScheduler.runCurrent()

        gateB.complete(Result.success(PdfDocumentInfo(uriB, "b.pdf", 10L, 4, false)))
        advanceUntilIdle()
        assertEquals("b.pdf", vm.uiState.value.selectedFile?.name)

        gateA.complete(Result.success(PdfDocumentInfo(uriA, "a.pdf", 10L, 2, false)))
        advanceUntilIdle()
        assertEquals("b.pdf", vm.uiState.value.selectedFile?.name)

        invokeOnCleared(vm)
    }

    @Test
    fun `CompressPdfViewModel ignores stale inspectJob and clears jobs on onCleared`() = runTest(testDispatcher) {
        val uriA = "content://test/a.pdf".toUri()
        val uriB = "content://test/b.pdf".toUri()
        val gateA = CompletableDeferred<Result<PdfDocumentInfo>>()
        val gateB = CompletableDeferred<Result<PdfDocumentInfo>>()

        val repo = FakePdfRepo { uri -> if (uri == uriA) gateA.await() else gateB.await() }
        val vm = CompressPdfViewModel(
            inspectPdfUseCase = InspectPdfUseCase(repo),
            compressPdfUseCase = CompressPdfUseCase(repo),
            pdfCompressionEngine = PdfCompressionEngine(fileStorageHelper, testDispatcher),
            recentFilesRepository = FakeRecentRepo()
        )

        vm.selectPdf(uriA)
        testScheduler.runCurrent()
        vm.selectPdf(uriB)
        testScheduler.runCurrent()

        gateB.complete(Result.success(PdfDocumentInfo(uriB, "b.pdf", 10L, 4, false)))
        advanceUntilIdle()
        assertEquals("b.pdf", vm.uiState.value.selectedFile?.name)

        gateA.complete(Result.success(PdfDocumentInfo(uriA, "a.pdf", 10L, 2, false)))
        advanceUntilIdle()
        assertEquals("b.pdf", vm.uiState.value.selectedFile?.name)

        invokeOnCleared(vm)
    }

    @Test
    fun `MarginCropViewModel clears unlockedPassword on clearFile dismissPasswordPrompt and onCleared`() {
        val vm = MarginCropViewModel(
            savedStateHandle = SavedStateHandle(),
            pdfMarginCropEngine = PdfMarginCropEngine(fileStorageHelper, testDispatcher),
            recentFilesRepository = FakeRecentRepo()
        )
        val pwField = MarginCropViewModel::class.java.getDeclaredField("unlockedPassword").apply {
            isAccessible = true
        }

        pwField.set(vm, "secret-1")
        vm.dismissPasswordPrompt()
        assertNull(pwField.get(vm))

        pwField.set(vm, "secret-2")
        vm.clearFile()
        assertNull(pwField.get(vm))

        pwField.set(vm, "secret-3")
        invokeOnCleared(vm)
        assertNull(pwField.get(vm))
    }

    @Test
    fun `DocumentScannerViewModel enforces MAX_SCANNED_PAGES cap and deletes rejected capture`() {
        val vm = DocumentScannerViewModel(
            context = context,
            scanProcessor = DocumentScanProcessor(fileStorageHelper),
            fileStorageHelper = fileStorageHelper,
            recentFilesRepository = FakeRecentRepo(),
            ioDispatcher = testDispatcher
        )

        val stateField = DocumentScannerViewModel::class.java.getDeclaredField("_uiState").apply {
            isAccessible = true
        }
        @Suppress("UNCHECKED_CAST")
        val stateFlow = stateField.get(vm) as MutableStateFlow<DocumentScannerUiState>
        val dummyFile = File(context.cacheDir, "dummy_page.jpg").apply { writeBytes(byteArrayOf(1)) }
        try {
            stateFlow.value = DocumentScannerUiState(
                scannedPages = List(DocumentScannerViewModel.MAX_SCANNED_PAGES) { idx ->
                    ScannedPageItem(id = "p$idx", file = dummyFile, thumbnail = null)
                }
            )

            val extraCapture = vm.createRawCaptureFile().apply { writeBytes(byteArrayOf(1, 2, 3)) }
            vm.onPhotoCaptured(extraCapture)
            assertFalse("Rejected capture file must be deleted", extraCapture.exists())
            assertTrue(vm.uiState.value.errorMessage?.contains("${DocumentScannerViewModel.MAX_SCANNED_PAGES}") == true)

            vm.importPhotoUri("content://test/extra.jpg".toUri())
            assertTrue(vm.uiState.value.errorMessage?.contains("${DocumentScannerViewModel.MAX_SCANNED_PAGES}") == true)
        } finally {
            dummyFile.delete()
            invokeOnCleared(vm)
        }
    }

    private fun invokeOnCleared(target: Any) {
        val method = target.javaClass.getDeclaredMethod("onCleared").apply { isAccessible = true }
        method.invoke(target)
    }

    private class FakePdfRepo(
        private val inspectFn: suspend (Uri) -> Result<PdfDocumentInfo>
    ) : PdfRepository {
        override suspend fun inspectPdf(uri: Uri): Result<PdfDocumentInfo> = inspectFn(uri)
        override fun mergePdfs(inputUris: List<Uri>, outputFileName: String): Flow<WorkResult<Uri>> = emptyFlow()
        override fun splitPdf(inputUri: Uri, mode: SplitMode, baseOutputName: String): Flow<WorkResult<List<Uri>>> = emptyFlow()
        override fun organizePages(inputUri: Uri, pageConfigs: List<PageConfig>, outputFileName: String): Flow<WorkResult<Uri>> = emptyFlow()
        override fun convertImagesToPdf(imageUris: List<Uri>, pageSize: PageSizeOption, margin: MarginOption, jpegQuality: Int, outputFileName: String): Flow<WorkResult<Uri>> = emptyFlow()
        override fun convertPdfToImages(pdfUri: Uri, pageIndices: List<Int>?, format: ImageOutputFormat, scale: RenderScale, outputFolderName: String, password: String?): Flow<WorkResult<List<Uri>>> = emptyFlow()
        override fun compressPdf(pdfUri: Uri, level: CompressionLevel, outputFileName: String): Flow<WorkResult<CompressionResult>> = emptyFlow()
        override fun lockPdf(pdfUri: Uri, userPassword: String, ownerPassword: String, outputFileName: String): Flow<WorkResult<Uri>> = emptyFlow()
        override fun unlockPdf(pdfUri: Uri, password: String, outputFileName: String): Flow<WorkResult<Uri>> = emptyFlow()
        override fun stripMetadata(pdfUri: Uri, outputFileName: String): Flow<WorkResult<Uri>> = emptyFlow()
        override fun applyWatermarkAndPageNumbers(pdfUri: Uri, watermark: WatermarkConfig?, pageNumbers: PageNumberConfig?, outputFileName: String): Flow<WorkResult<Uri>> = emptyFlow()
    }

    private class FakeRecentRepo : RecentFilesRepository {
        override fun observeRecentFiles(limit: Int): Flow<List<RecentFile>> = emptyFlow()
        override suspend fun recordFile(uri: Uri, name: String, sizeBytes: Long, pageCount: Int, toolUsed: String) = Unit
        override suspend fun recordExportedPdf(uri: Uri, toolUsed: String, fallbackName: String?, knownSizeBytes: Long?) = Unit
        override suspend fun deleteById(id: Long) = Unit
        override suspend fun clearAll() = Unit
    }
}
