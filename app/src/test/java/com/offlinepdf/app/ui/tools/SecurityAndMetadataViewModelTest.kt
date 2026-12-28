package com.offlinepdf.app.ui.tools

import android.content.Context
import android.net.Uri
import androidx.core.net.toUri
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.offlinepdf.app.data.engine.MetadataInspectResult
import com.offlinepdf.app.data.engine.PdfMetadataEngine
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
import com.offlinepdf.app.domain.usecase.LockPdfUseCase
import com.offlinepdf.app.domain.usecase.StripMetadataUseCase
import com.offlinepdf.app.domain.usecase.UnlockPdfUseCase
import com.offlinepdf.app.ui.navigation.AppRoutes
import com.offlinepdf.app.ui.tools.metadata.MetadataInspectorViewModel
import com.offlinepdf.app.ui.tools.security.SecurityToolMode
import com.offlinepdf.app.ui.tools.security.SecurityToolViewModel
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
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
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SecurityAndMetadataViewModelTest {

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        PDFBoxResourceLoader.init(context)
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `SecurityToolViewModel passes blank ownerPassword clears passwords on success clearFile and onCleared`() =
        runTest(testDispatcher) {
            val pdfRepo = FakePdfRepository()
            val recentRepo = FakeRecentFilesRepository()
            val vm = SecurityToolViewModel(
                savedStateHandle = SavedStateHandle(mapOf(AppRoutes.SECURITY_ARG_MODE to SecurityToolMode.LOCK.name)),
                inspectPdfUseCase = InspectPdfUseCase(pdfRepo),
                lockPdfUseCase = LockPdfUseCase(pdfRepo),
                unlockPdfUseCase = UnlockPdfUseCase(pdfRepo),
                stripMetadataUseCase = StripMetadataUseCase(pdfRepo),
                recentFilesRepository = recentRepo
            )

            val uri = "content://test/doc.pdf".toUri()
            vm.selectPdf(uri)
            advanceUntilIdle()

            vm.updatePassword("StrongPass!1")
            vm.updateConfirmPassword("StrongPass!1")
            vm.executeAction()
            advanceUntilIdle()

            assertEquals("", pdfRepo.lastLockOwnerPassword)
            assertEquals("StrongPass!1", pdfRepo.lastLockUserPassword)
            assertEquals("", vm.uiState.value.password)
            assertEquals("", vm.uiState.value.confirmPassword)

            vm.updatePassword("SecondPass!2")
            vm.updateConfirmPassword("SecondPass!2")
            vm.dismissSuccess()
            assertEquals("", vm.uiState.value.password)
            assertEquals("", vm.uiState.value.confirmPassword)

            vm.updatePassword("ThirdPass!3")
            vm.updateConfirmPassword("ThirdPass!3")
            vm.clearFile()
            assertEquals("", vm.uiState.value.password)
            assertEquals("", vm.uiState.value.confirmPassword)

            vm.updatePassword("FourthPass!4")
            vm.updateConfirmPassword("FourthPass!4")
            val onCleared = SecurityToolViewModel::class.java.getDeclaredMethod("onCleared")
            onCleared.isAccessible = true
            onCleared.invoke(vm)
            assertEquals("", vm.uiState.value.password)
            assertEquals("", vm.uiState.value.confirmPassword)
        }

    @Test
    fun `SecurityToolViewModel ignores stale inspectJob when switching PDFs`() = runTest(testDispatcher) {
        val uriA = "content://test/a.pdf".toUri()
        val uriB = "content://test/b.pdf".toUri()
        val gateA = CompletableDeferred<Result<PdfDocumentInfo>>()
        val gateB = CompletableDeferred<Result<PdfDocumentInfo>>()

        val pdfRepo = FakePdfRepository(
            inspectHandler = { uri ->
                if (uri == uriA) gateA.await() else gateB.await()
            }
        )
        val vm = SecurityToolViewModel(
            savedStateHandle = SavedStateHandle(mapOf(AppRoutes.SECURITY_ARG_MODE to SecurityToolMode.LOCK.name)),
            inspectPdfUseCase = InspectPdfUseCase(pdfRepo),
            lockPdfUseCase = LockPdfUseCase(pdfRepo),
            unlockPdfUseCase = UnlockPdfUseCase(pdfRepo),
            stripMetadataUseCase = StripMetadataUseCase(pdfRepo),
            recentFilesRepository = FakeRecentFilesRepository()
        )

        vm.selectPdf(uriA)
        testScheduler.runCurrent()
        vm.selectPdf(uriB)
        testScheduler.runCurrent()

        gateB.complete(
            Result.success(
                PdfDocumentInfo(uri = uriB, name = "b.pdf", sizeBytes = 100L, pageCount = 2, isEncrypted = false)
            )
        )
        advanceUntilIdle()
        assertEquals("b.pdf", vm.uiState.value.selectedFile?.name)

        // Late completion from A must not overwrite B
        gateA.complete(
            Result.success(
                PdfDocumentInfo(uri = uriA, name = "a.pdf", sizeBytes = 100L, pageCount = 1, isEncrypted = false)
            )
        )
        advanceUntilIdle()
        assertEquals("b.pdf", vm.uiState.value.selectedFile?.name)
    }

    @Test
    fun `MetadataInspectorViewModel clears unlockedPassword on error clearFile and onCleared`() =
        runTest(testDispatcher) {
            val fileStorageHelper = FileStorageHelper(context)
            val metadataEngine = PdfMetadataEngine(fileStorageHelper)
            val vm = MetadataInspectorViewModel(
                savedStateHandle = SavedStateHandle(),
                context = context,
                pdfMetadataEngine = metadataEngine,
                recentFilesRepository = FakeRecentFilesRepository(),
                ioDispatcher = testDispatcher
            )
            val passwordField = MetadataInspectorViewModel::class.java.getDeclaredField("unlockedPassword")
            passwordField.isAccessible = true

            // Trigger Error via nonexistent URI after setting a password
            val missingUri = "content://nonexistent.provider/missing.pdf".toUri()
            vm.selectPdf(missingUri)
            vm.submitPassword("secret-123")
            assertEquals("secret-123", passwordField.get(vm))

            // Allow real inspectMetadata call to fail with MetadataInspectResult.Error
            val deadline = System.currentTimeMillis() + 5_000L
            while (vm.uiState.value.isInspecting && System.currentTimeMillis() < deadline) {
                Thread.sleep(20L)
                advanceUntilIdle()
            }
            assertNull("Expected unlockedPassword cleared on MetadataInspectResult.Error", passwordField.get(vm))

            // clearFile() clears password
            passwordField.set(vm, "secret-456")
            vm.clearFile()
            assertNull(passwordField.get(vm))

            // onCleared() clears password
            passwordField.set(vm, "secret-789")
            val onCleared = MetadataInspectorViewModel::class.java.getDeclaredMethod("onCleared")
            onCleared.isAccessible = true
            onCleared.invoke(vm)
            assertNull(passwordField.get(vm))
        }

    private class FakePdfRepository(
        private val inspectHandler: suspend (Uri) -> Result<PdfDocumentInfo> = { uri ->
            Result.success(
                PdfDocumentInfo(
                    uri = uri,
                    name = "sample.pdf",
                    sizeBytes = 512L,
                    pageCount = 1,
                    isEncrypted = false
                )
            )
        }
    ) : PdfRepository {
        var lastLockUserPassword: String? = null
        var lastLockOwnerPassword: String? = null

        override suspend fun inspectPdf(uri: Uri): Result<PdfDocumentInfo> = inspectHandler(uri)

        override fun lockPdf(
            pdfUri: Uri,
            userPassword: String,
            ownerPassword: String,
            outputFileName: String
        ): Flow<WorkResult<Uri>> = flow {
            lastLockUserPassword = userPassword
            lastLockOwnerPassword = ownerPassword
            emit(WorkResult.Success("content://test/out_locked.pdf".toUri()))
        }

        override fun unlockPdf(pdfUri: Uri, password: String, outputFileName: String): Flow<WorkResult<Uri>> =
            emptyFlow()

        override fun stripMetadata(pdfUri: Uri, outputFileName: String): Flow<WorkResult<Uri>> = emptyFlow()

        override fun mergePdfs(inputUris: List<Uri>, outputFileName: String): Flow<WorkResult<Uri>> = emptyFlow()

        override fun splitPdf(inputUri: Uri, mode: SplitMode, baseOutputName: String): Flow<WorkResult<List<Uri>>> =
            emptyFlow()

        override fun organizePages(
            inputUri: Uri,
            pageConfigs: List<PageConfig>,
            outputFileName: String
        ): Flow<WorkResult<Uri>> = emptyFlow()

        override fun convertImagesToPdf(
            imageUris: List<Uri>,
            pageSize: PageSizeOption,
            margin: MarginOption,
            jpegQuality: Int,
            outputFileName: String
        ): Flow<WorkResult<Uri>> = emptyFlow()

        override fun convertPdfToImages(
            pdfUri: Uri,
            pageIndices: List<Int>?,
            format: ImageOutputFormat,
            scale: RenderScale,
            outputFolderName: String,
            password: String?
        ): Flow<WorkResult<List<Uri>>> = emptyFlow()

        override fun compressPdf(
            pdfUri: Uri,
            level: CompressionLevel,
            outputFileName: String
        ): Flow<WorkResult<CompressionResult>> = emptyFlow()

        override fun applyWatermarkAndPageNumbers(
            pdfUri: Uri,
            watermark: WatermarkConfig?,
            pageNumbers: PageNumberConfig?,
            outputFileName: String
        ): Flow<WorkResult<Uri>> = emptyFlow()
    }

    private class FakeRecentFilesRepository : RecentFilesRepository {
        override fun observeRecentFiles(limit: Int): Flow<List<RecentFile>> = emptyFlow()
        override suspend fun recordFile(
            uri: Uri,
            name: String,
            sizeBytes: Long,
            pageCount: Int,
            toolUsed: String
        ) = Unit

        override suspend fun recordExportedPdf(
            uri: Uri,
            toolUsed: String,
            fallbackName: String?,
            knownSizeBytes: Long?
        ) = Unit

        override suspend fun deleteById(id: Long) = Unit
        override suspend fun clearAll() = Unit
    }
}
