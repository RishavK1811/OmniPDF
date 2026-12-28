package com.offlinepdf.app.ui.tools.pdftoimages

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import androidx.core.net.toUri
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.offlinepdf.app.data.engine.NativePdfRenderEngine
import com.offlinepdf.app.data.engine.PdfSecurityEngine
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
import com.offlinepdf.app.domain.usecase.InspectPdfUseCase
import com.offlinepdf.app.domain.usecase.PdfToImagesUseCase
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PdfToImagesViewModelTest {

    private val mainDispatcher = StandardTestDispatcher()
    private val securityIoDispatcher = StandardTestDispatcher()
    private lateinit var context: Context
    private lateinit var fileStorageHelper: FileStorageHelper
    private lateinit var safProvider: PdfToImgTestSafProvider
    private lateinit var fixturesDir: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        PDFBoxResourceLoader.init(context)
        Dispatchers.setMain(mainDispatcher)
        fileStorageHelper = FileStorageHelper(context)
        fixturesDir = File(context.filesDir, "pdftoimg_vm_fixtures").apply {
            deleteRecursively()
            mkdirs()
        }
        safProvider = Robolectric.buildContentProvider(PdfToImgTestSafProvider::class.java)
            .create(ProviderInfo().apply { authority = PdfToImgTestSafProvider.AUTHORITY })
            .get()
    }

    @After
    fun tearDown() {
        fileStorageHelper.clearTempCache()
        fixturesDir.deleteRecursively()
        Dispatchers.resetMain()
    }

    @Test
    fun `switching PDFs cancels stale inspect and prevents late unlock from hijacking selection`() =
        runTest(mainDispatcher) {
            val encFileA = File(fixturesDir, "a_enc.pdf")
            PDDocument().use { doc ->
                doc.addPage(PDPage(PDRectangle.A4))
                PdfSecurityEngine.protectDocumentAes256(doc, userPassword = "pw-a")
                doc.save(encFileA)
            }
            val uriA = safProvider.register("a_enc", "a_enc.pdf", encFileA)
            val uriB = "content://${PdfToImgTestSafProvider.AUTHORITY}/b_plain.pdf".toUri()

            val gateA = CompletableDeferred<Result<PdfDocumentInfo>>()
            val gateB = CompletableDeferred<Result<PdfDocumentInfo>>()
            val repo = FakePdfRepo { uri ->
                if (uri == uriA) gateA.await() else gateB.await()
            }
            val vm = createViewModel(repo)

            // 1. Stale inspect for A must not overwrite B
            vm.selectPdf(uriA)
            mainDispatcher.scheduler.runCurrent()
            vm.selectPdf(uriB)
            mainDispatcher.scheduler.runCurrent()

            gateB.complete(
                Result.success(PdfDocumentInfo(uriB, "b_plain.pdf", 200L, 3, isEncrypted = false))
            )
            advanceUntilIdle()
            assertEquals("b_plain.pdf", vm.uiState.value.selectedFile?.name)

            gateA.complete(
                Result.success(PdfDocumentInfo(uriA, "a_enc.pdf", 300L, 1, isEncrypted = true))
            )
            advanceUntilIdle()
            assertEquals("b_plain.pdf", vm.uiState.value.selectedFile?.name)

            // 2. Late submitPassword for A must not hijack B after switching
            val encInfoRepo = FakePdfRepo { uri ->
                if (uri == uriA) {
                    Result.success(PdfDocumentInfo(uriA, "a_enc.pdf", 300L, 1, isEncrypted = true))
                } else {
                    Result.success(PdfDocumentInfo(uriB, "b_plain.pdf", 200L, 3, isEncrypted = false))
                }
            }
            val vm2 = createViewModel(encInfoRepo)
            vm2.selectPdf(uriA)
            advanceUntilIdle()
            assertEquals(true, vm2.uiState.value.requiresPassword)

            vm2.submitPassword("pw-a")
            mainDispatcher.scheduler.runCurrent() // paused on securityIoDispatcher
            vm2.selectPdf(uriB)
            advanceUntilIdle()
            assertEquals("b_plain.pdf", vm2.uiState.value.selectedFile?.name)

            // Now let A's decrypt finish
            securityIoDispatcher.scheduler.advanceUntilIdle()
            advanceUntilIdle()

            val passwordField = PdfToImagesViewModel::class.java.getDeclaredField("unlockedPassword")
            passwordField.isAccessible = true
            assertEquals("b_plain.pdf", vm2.uiState.value.selectedFile?.name)
            assertNull("Stale unlock must not populate unlockedPassword", passwordField.get(vm2))
        }

    @Test
    fun `clearFile and onCleared null out unlockedPassword and pendingEncryptedInfo`() =
        runTest(mainDispatcher) {
            val vm = createViewModel(FakePdfRepo {
                Result.success(PdfDocumentInfo(it, "doc.pdf", 100L, 1, isEncrypted = false))
            })
            val pwField = PdfToImagesViewModel::class.java.getDeclaredField("unlockedPassword").apply {
                isAccessible = true
            }
            val pendingField = PdfToImagesViewModel::class.java.getDeclaredField("pendingEncryptedInfo").apply {
                isAccessible = true
            }

            pwField.set(vm, "secret-1")
            pendingField.set(vm, PdfDocumentInfo("content://x/a.pdf".toUri(), "a.pdf", 10L, 1, true))
            vm.clearFile()
            assertNull(pwField.get(vm))
            assertNull(pendingField.get(vm))

            pwField.set(vm, "secret-2")
            pendingField.set(vm, PdfDocumentInfo("content://x/b.pdf".toUri(), "b.pdf", 10L, 1, true))
            val onCleared = PdfToImagesViewModel::class.java.getDeclaredMethod("onCleared").apply {
                isAccessible = true
            }
            onCleared.invoke(vm)
            assertNull(pwField.get(vm))
            assertNull(pendingField.get(vm))
        }

    private fun createViewModel(repo: PdfRepository): PdfToImagesViewModel {
        return PdfToImagesViewModel(
            savedStateHandle = SavedStateHandle(),
            inspectPdfUseCase = InspectPdfUseCase(repo),
            pdfToImagesUseCase = PdfToImagesUseCase(repo),
            pdfSecurityEngine = PdfSecurityEngine(fileStorageHelper, securityIoDispatcher),
            fileStorageHelper = fileStorageHelper,
            recentFilesRepository = FakeRecentRepo()
        )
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

    class PdfToImgTestSafProvider : ContentProvider() {
        companion object {
            const val AUTHORITY = "com.offlinepdf.app.test.pdftoimgvm.saf"
        }

        private val files = mutableMapOf<String, Pair<String, File>>()

        fun register(id: String, name: String, file: File): Uri {
            files[id] = name to file
            return "content://$AUTHORITY/files/$id".toUri()
        }

        override fun onCreate(): Boolean = true
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? {
            val entry = files[uri.lastPathSegment] ?: return null
            return MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)).apply {
                addRow(arrayOf<Any?>(entry.first, entry.second.length()))
            }
        }
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
            val entry = files[uri.lastPathSegment] ?: return null
            return ParcelFileDescriptor.open(entry.second, ParcelFileDescriptor.MODE_READ_ONLY)
        }
        override fun getType(uri: Uri): String? = "application/pdf"
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
    }
}
