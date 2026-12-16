package com.offlinepdf.app.ui.viewer

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.offlinepdf.app.data.engine.ImageToPdfEngine
import com.offlinepdf.app.data.engine.NativePdfRenderEngine
import com.offlinepdf.app.data.engine.PdfBoxEngine
import com.offlinepdf.app.data.engine.PdfCompressionEngine
import com.offlinepdf.app.data.engine.PdfOverlayEngine
import com.offlinepdf.app.data.engine.PdfSecurityEngine
import com.offlinepdf.app.data.repository.FileStorageHelper
import com.offlinepdf.app.data.repository.PdfRepositoryImpl
import com.offlinepdf.app.domain.model.RecentFile
import com.offlinepdf.app.domain.repository.RecentFilesRepository
import com.offlinepdf.app.domain.usecase.InspectPdfUseCase
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import com.offlinepdf.app.ui.navigation.AppRoutes
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PdfViewerViewModelTest {

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var context: Context
    private lateinit var fileStorageHelper: FileStorageHelper
    private lateinit var inspectPdfUseCase: InspectPdfUseCase
    private lateinit var securityEngine: PdfSecurityEngine
    private lateinit var safProvider: ViewerTestSafProvider
    private lateinit var fixturesDir: File

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        context = ApplicationProvider.getApplicationContext()
        PDFBoxResourceLoader.init(context)
        fileStorageHelper = FileStorageHelper(context)
        val pdfBoxEngine = PdfBoxEngine(fileStorageHelper, testDispatcher)
        securityEngine = PdfSecurityEngine(fileStorageHelper, testDispatcher)
        val repository = PdfRepositoryImpl(
            pdfBoxEngine = pdfBoxEngine,
            imageToPdfEngine = ImageToPdfEngine(fileStorageHelper, testDispatcher),
            nativePdfRenderEngine = NativePdfRenderEngine(fileStorageHelper, testDispatcher),
            pdfCompressionEngine = PdfCompressionEngine(fileStorageHelper, testDispatcher),
            pdfSecurityEngine = securityEngine,
            pdfOverlayEngine = PdfOverlayEngine(fileStorageHelper, testDispatcher)
        )
        inspectPdfUseCase = InspectPdfUseCase(repository)

        fixturesDir = File(context.filesDir, "viewer_fixtures").apply {
            deleteRecursively()
            mkdirs()
        }
        safProvider = Robolectric.buildContentProvider(ViewerTestSafProvider::class.java)
            .create(ProviderInfo().apply { authority = ViewerTestSafProvider.AUTHORITY })
            .get()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        fileStorageHelper.clearTempCache()
        fixturesDir.deleteRecursively()
    }

    private val fakeRecentFilesRepo = object : RecentFilesRepository {
        override fun observeRecentFiles(limit: Int): Flow<List<RecentFile>> = flowOf(emptyList())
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

    @Test
    fun `missing uri shows clear error state`() = runTest(testDispatcher) {
        val viewModel = PdfViewerViewModel(
            savedStateHandle = SavedStateHandle(),
            inspectPdfUseCase = inspectPdfUseCase,
            pdfSecurityEngine = securityEngine,
            fileStorageHelper = fileStorageHelper,
            recentFilesRepository = fakeRecentFilesRepo,
            ioDispatcher = testDispatcher
        )

        advanceUntilIdle()

        assertFalse(viewModel.uiState.value.isLoading)
        assertNotNull(viewModel.uiState.value.errorMessage)
    }

    @Test
    fun `encrypted pdf prompts for password and handles wrong password cleanly`() = runTest(testDispatcher) {
        val lockedFile = File(fixturesDir, "locked_view.pdf")
        PDDocument().use { doc ->
            doc.addPage(PDPage(PDRectangle.A4))
            doc.protect(StandardProtectionPolicy("owner", "secret", AccessPermission()))
            doc.save(lockedFile)
        }
        val lockedUri = safProvider.register("locked_view", "locked_view.pdf", lockedFile)

        val viewModel = PdfViewerViewModel(
            savedStateHandle = SavedStateHandle(mapOf(AppRoutes.VIEWER_ARG_URI to lockedUri.toString())),
            inspectPdfUseCase = inspectPdfUseCase,
            pdfSecurityEngine = securityEngine,
            fileStorageHelper = fileStorageHelper,
            recentFilesRepository = fakeRecentFilesRepo,
            ioDispatcher = testDispatcher
        )

        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.requiresPassword)
        assertEquals("locked_view.pdf", viewModel.uiState.value.fileName)

        viewModel.submitPassword("wrong")
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.requiresPassword)
        assertFalse(viewModel.uiState.value.isUnlocking)
        assertTrue(viewModel.uiState.value.passwordError?.contains("Incorrect password", ignoreCase = true) == true)

        viewModel.toggleNightMode()
        assertTrue(viewModel.uiState.value.isNightMode)
    }

    class ViewerTestSafProvider : ContentProvider() {
        companion object {
            const val AUTHORITY = "com.offlinepdf.app.test.viewer.saf"
        }

        private val files = mutableMapOf<String, Pair<String, File>>()

        fun register(id: String, displayName: String, file: File): Uri {
            files[id] = displayName to file
            return Uri.parse("content://$AUTHORITY/files/$id")
        }

        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?
        ): Cursor? {
            val id = uri.lastPathSegment ?: return null
            val (name, file) = files[id] ?: return null
            return MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)).apply {
                addRow(arrayOf<Any?>(name, file.length()))
            }
        }

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            val id = uri.lastPathSegment ?: throw IOException("Missing id")
            val (_, file) = files[id] ?: throw IOException("Missing file for $uri")
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        }

        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?
        ): Int = 0
    }
}
