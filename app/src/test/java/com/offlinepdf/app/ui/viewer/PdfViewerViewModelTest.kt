package com.offlinepdf.app.ui.viewer

import android.content.ClipboardManager
import android.content.ComponentCallbacks2
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import androidx.core.graphics.createBitmap
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.SavedStateHandle
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.offlinepdf.app.data.engine.ImageToPdfEngine
import com.offlinepdf.app.data.engine.NativePdfRenderEngine
import com.offlinepdf.app.data.engine.NormalizedPageRect
import com.offlinepdf.app.data.engine.PdfAnnotationEngine
import com.offlinepdf.app.data.engine.PdfBoxEngine
import com.offlinepdf.app.data.engine.PdfCompressionEngine
import com.offlinepdf.app.data.engine.PdfOutlineEngine
import com.offlinepdf.app.data.engine.PdfOverlayEngine
import com.offlinepdf.app.data.engine.PdfRedactionEngine
import com.offlinepdf.app.data.engine.PdfSecurityEngine
import com.offlinepdf.app.data.engine.PdfSignatureEngine
import com.offlinepdf.app.data.engine.PdfTextSearchEngine
import com.offlinepdf.app.data.engine.ZoomTileState
import com.offlinepdf.app.data.local.AppLockPreferences
import com.offlinepdf.app.data.local.BookmarkDao
import com.offlinepdf.app.data.local.PdfAllDatabase
import com.offlinepdf.app.data.local.ThemePreferences
import com.offlinepdf.app.data.performance.DeviceMemoryProfile
import com.offlinepdf.app.data.performance.MemoryTuningConfig
import com.offlinepdf.app.data.repository.FileStorageHelper
import com.offlinepdf.app.data.repository.PdfRepositoryImpl
import com.offlinepdf.app.data.repository.SessionPdfCache
import com.offlinepdf.app.data.security.SecureClipboardHelper
import com.offlinepdf.app.data.security.SignatureVaultManager
import com.offlinepdf.app.domain.model.AnnotationTool
import com.offlinepdf.app.domain.model.NormalizedPoint
import com.offlinepdf.app.domain.model.PdfAnnotation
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
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PdfViewerViewModelTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var context: Context
    private lateinit var fileStorageHelper: FileStorageHelper
    private lateinit var inspectPdfUseCase: InspectPdfUseCase
    private lateinit var securityEngine: PdfSecurityEngine
    private lateinit var annotationEngine: PdfAnnotationEngine
    private lateinit var redactionEngine: PdfRedactionEngine
    private lateinit var signatureVaultManager: SignatureVaultManager
    private lateinit var signatureEngine: PdfSignatureEngine
    private lateinit var textSearchEngine: PdfTextSearchEngine
    private lateinit var outlineEngine: PdfOutlineEngine
    private lateinit var database: PdfAllDatabase
    private lateinit var bookmarkDao: BookmarkDao
    private lateinit var appLockPreferences: AppLockPreferences
    private lateinit var themePreferences: ThemePreferences
    private lateinit var secureClipboardHelper: SecureClipboardHelper
    private lateinit var dataStoreScope: CoroutineScope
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
        annotationEngine = PdfAnnotationEngine(fileStorageHelper, testDispatcher)
        redactionEngine = PdfRedactionEngine(fileStorageHelper)
        signatureVaultManager = SignatureVaultManager(context, testDispatcher)
        signatureEngine = PdfSignatureEngine(fileStorageHelper, signatureVaultManager)
        textSearchEngine = PdfTextSearchEngine(fileStorageHelper)
        outlineEngine = PdfOutlineEngine(fileStorageHelper)
        database = Room.inMemoryDatabaseBuilder(context, PdfAllDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        bookmarkDao = database.bookmarkDao()
        dataStoreScope = CoroutineScope(SupervisorJob() + testDispatcher)
        val dataStore = PreferenceDataStoreFactory.create(
            scope = dataStoreScope,
            produceFile = { File(tempFolder.root, "viewer_lock_prefs.preferences_pb") }
        )
        appLockPreferences = AppLockPreferences(dataStore)
        val themeDataStore = PreferenceDataStoreFactory.create(
            scope = dataStoreScope,
            produceFile = { File(tempFolder.root, "viewer_theme_prefs.preferences_pb") }
        )
        themePreferences = ThemePreferences(themeDataStore)
        secureClipboardHelper = SecureClipboardHelper(
            clipboardManager = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager,
            isAutoClearEnabled = { true },
            appScope = dataStoreScope,
            mainDispatcher = testDispatcher
        )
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
        database.close()
        dataStoreScope.cancel()
        Dispatchers.resetMain()
        fileStorageHelper.clearTempCache()
        fixturesDir.deleteRecursively()
    }

    private fun createViewModel(
        savedStateHandle: SavedStateHandle = SavedStateHandle(),
        ioDispatcher: CoroutineDispatcher = testDispatcher,
        memoryConfig: MemoryTuningConfig = DeviceMemoryProfile.DEFAULT_CONFIG
    ): PdfViewerViewModel {
        return PdfViewerViewModel(
            savedStateHandle = savedStateHandle,
            inspectPdfUseCase = inspectPdfUseCase,
            pdfSecurityEngine = securityEngine,
            pdfAnnotationEngine = annotationEngine,
            pdfRedactionEngine = redactionEngine,
            pdfSignatureEngine = signatureEngine,
            signatureVaultManager = signatureVaultManager,
            pdfTextSearchEngine = textSearchEngine,
            pdfOutlineEngine = outlineEngine,
            bookmarkDao = bookmarkDao,
            secureClipboardHelper = secureClipboardHelper,
            appLockPreferences = appLockPreferences,
            themePreferences = themePreferences,
            fileStorageHelper = fileStorageHelper,
            sessionPdfCache = SessionPdfCache(context, fileStorageHelper, memoryConfig),
            memoryConfig = memoryConfig,
            recentFilesRepository = fakeRecentFilesRepo,
            context = context,
            ioDispatcher = ioDispatcher
        )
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
        val viewModel = createViewModel()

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

        val viewModel = createViewModel(
            SavedStateHandle(mapOf(AppRoutes.VIEWER_ARG_URI to lockedUri.toString()))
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

    @Test
    fun `computeDoubleTapTarget zooms to 2_5x at or below 1_1x and resets to 1x above 1_1x`() {
        val viewport = IntSize(1000, 2000)

        val (zoomInScale, zoomInOffset) = computeDoubleTapTarget(
            currentScale = 1.0f,
            currentOffset = Offset.Zero,
            tapOffset = Offset(200f, 400f),
            viewport = viewport
        )
        assertEquals(2.5f, zoomInScale, 0.001f)
        // Expected: (500 - 200) * 1.5 = 450, (1000 - 400) * 1.5 = 900
        assertEquals(450f, zoomInOffset.x, 0.01f)
        assertEquals(900f, zoomInOffset.y, 0.01f)

        val (thresholdScale, _) = computeDoubleTapTarget(
            currentScale = 1.1f,
            currentOffset = Offset.Zero,
            tapOffset = Offset(500f, 1000f),
            viewport = viewport
        )
        assertEquals(2.5f, thresholdScale, 0.001f)

        val (zoomOutScale, zoomOutOffset) = computeDoubleTapTarget(
            currentScale = 1.15f,
            currentOffset = Offset(300f, -400f),
            tapOffset = Offset(250f, 500f),
            viewport = viewport
        )
        assertEquals(1.0f, zoomOutScale, 0.001f)
        assertEquals(Offset.Zero, zoomOutOffset)
    }

    @Test
    fun `clampPanOffset clamps cleanly up to 5x zoom`() {
        val viewport = IntSize(1000, 2000)
        assertEquals(Offset.Zero, clampPanOffset(Offset(100f, 100f), 1.0f, viewport))

        // At 5.0f: maxX = 1000 * 4 / 2 = 2000, maxY = 2000 * 4 / 2 = 4000
        val clamped = clampPanOffset(Offset(2500f, -5000f), 5.0f, viewport)
        assertEquals(2000f, clamped.x, 0.01f)
        assertEquals(-4000f, clamped.y, 0.01f)
    }

    @Test
    fun `annotation undo redo and tool state updates cleanly`() = runTest(testDispatcher) {
        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.toggleAnnotationMode()
        assertTrue(viewModel.uiState.value.isAnnotationMode)

        viewModel.selectAnnotationTool(AnnotationTool.HIGHLIGHTER)
        viewModel.setActiveToolColor(0xFF00FFAA.toInt())
        viewModel.setHighlighterStrokeWidthDp(28f)

        viewModel.addStrokeAnnotation(
            pageIndex = 0,
            points = listOf(NormalizedPoint(0.1f, 0.2f), NormalizedPoint(0.5f, 0.2f)),
            strokeWidthNormalized = 0.04f
        )
        assertEquals(1, viewModel.uiState.value.annotations.size)
        val firstStroke = viewModel.uiState.value.annotations.first() as PdfAnnotation.StrokeAnnotation
        assertTrue(firstStroke.isHighlighter)
        assertEquals(PdfAnnotation.HIGHLIGHTER_ALPHA, firstStroke.alpha, 0.001f)
        assertTrue(viewModel.uiState.value.canUndo)
        assertFalse(viewModel.uiState.value.canRedo)

        viewModel.selectAnnotationTool(AnnotationTool.TEXT)
        viewModel.addTextAnnotation(
            pageIndex = 0,
            xNormalized = 0.25f,
            yNormalized = 0.4f,
            text = "Approved",
            colorArgb = 0xFF112233.toInt(),
            fontSizeSp = 18f,
            fontSizeNormalized = 0.04f
        )
        assertEquals(2, viewModel.uiState.value.annotations.size)

        val textId = viewModel.uiState.value.annotations.last().id
        viewModel.moveTextAnnotation(textId, 0.6f, 0.7f)
        val moved = viewModel.uiState.value.annotations.last() as PdfAnnotation.TextAnnotation
        assertEquals(0.6f, moved.xNormalized, 0.001f)

        viewModel.undoAnnotation()
        val unmoved = viewModel.uiState.value.annotations.last() as PdfAnnotation.TextAnnotation
        assertEquals(0.25f, unmoved.xNormalized, 0.001f)
        assertTrue(viewModel.uiState.value.canRedo)

        viewModel.redoAnnotation()
        val redone = viewModel.uiState.value.annotations.last() as PdfAnnotation.TextAnnotation
        assertEquals(0.6f, redone.xNormalized, 0.001f)

        viewModel.eraseAnnotationsByIds(setOf(firstStroke.id))
        assertEquals(1, viewModel.uiState.value.annotations.size)

        viewModel.undoAnnotation()
        assertEquals(2, viewModel.uiState.value.annotations.size)
    }

    @Test
    fun `clearZoomTile keeps base page bitmap intact without recycling tile or base`() {
        val viewModel = createViewModel()
        val base0 = createBitmap(200, 280, Bitmap.Config.RGB_565)
        val tile0 = createBitmap(400, 560, Bitmap.Config.RGB_565)
        viewModel.putBaseBitmapForTest(0, base0)
        viewModel.putZoomTileForTest(
            ZoomTileState(
                pageIndex = 0,
                region = NormalizedPageRect(0.2f, 0.2f, 0.8f, 0.8f),
                scale = 3.0f,
                bitmap = tile0
            )
        )

        assertTrue(viewModel.hasActiveZoomTileForTest())
        assertEquals(base0, viewModel.getCachedBitmap(0))

        // Clearing zoom tile below 1.5x keeps base bitmap intact and never recycles exposed bitmaps.
        viewModel.requestZoomTile(
            pageIndex = 0,
            scale = 1.2f,
            visibleRegion = NormalizedPageRect.FULL
        )
        assertFalse(viewModel.hasActiveZoomTileForTest())
        assertEquals(base0, viewModel.getCachedBitmap(0))
        assertFalse(base0.isRecycled)
        assertFalse(tile0.isRecycled)
    }

    @Test
    fun `renderOpaqueRgb565Copy halves allocation size and recycles temp ARGB bitmap`() {
        val tempArgb = createBitmap(200, 300, Bitmap.Config.ARGB_8888)
        Canvas(tempArgb).drawColor(Color.WHITE)
        val argbBytes = tempArgb.allocationByteCount

        val compact = NativePdfRenderEngine.renderOpaqueRgb565Copy(tempArgb)

        assertEquals(Bitmap.Config.RGB_565, compact.config)
        assertEquals(200, compact.width)
        assertEquals(300, compact.height)
        assertEquals(argbBytes / 2, compact.allocationByteCount)
        assertTrue(tempArgb.isRecycled)
        assertFalse(compact.isRecycled)

        // Passing an already RGB_565 bitmap is a safe no-op.
        val same = NativePdfRenderEngine.renderOpaqueRgb565Copy(compact)
        assertEquals(compact, same)
        assertFalse(compact.isRecycled)
    }

    @Test
    fun `cancelStaleRenderJobs cancels only pages farther than radius 2 without corrupting cache`() {
        val viewModel = createViewModel()
        val cached5 = createBitmap(100, 140, Bitmap.Config.RGB_565)
        viewModel.putBaseBitmapForTest(5, cached5)

        val jobFarLeft = Job()
        val jobNearLeft = Job()
        val jobCenter = Job()
        val jobNearRight = Job()
        val jobFarRight = Job()
        viewModel.trackRenderJobForTest(2, jobFarLeft, isPrefetch = true)
        viewModel.trackRenderJobForTest(3, jobNearLeft, isPrefetch = true)
        viewModel.trackRenderJobForTest(5, jobCenter, isPrefetch = false)
        viewModel.trackRenderJobForTest(7, jobNearRight, isPrefetch = true)
        viewModel.trackRenderJobForTest(8, jobFarRight, isPrefetch = true)

        assertEquals(2, PdfViewerViewModel.RENDER_PREFETCH_RADIUS)
        viewModel.cancelStaleRenderJobs(anchorPage = 5)

        assertTrue(jobFarLeft.isCancelled)
        assertTrue(jobFarRight.isCancelled)
        assertFalse(jobNearLeft.isCancelled)
        assertFalse(jobCenter.isCancelled)
        assertFalse(jobNearRight.isCancelled)
        assertEquals(setOf(3, 5, 7), viewModel.activeRenderJobPagesForTest())
        assertEquals(cached5, viewModel.getCachedBitmap(5))
    }

    @Suppress("DEPRECATION")
    @Test
    fun `handleTrimMemory clears zoom tile and trims or evicts cache without recycling drawn bitmaps`() {
        val highVm = createViewModel(memoryConfig = DeviceMemoryProfile.HIGH_CONFIG)
        val base0 = createBitmap(100, 140, Bitmap.Config.RGB_565)
        val tileBmp = createBitmap(300, 420, Bitmap.Config.RGB_565)
        val tile = ZoomTileState(
            pageIndex = 0,
            region = NormalizedPageRect(0.2f, 0.2f, 0.8f, 0.8f),
            scale = 3.0f,
            bitmap = tileBmp
        )
        highVm.putBaseBitmapForTest(0, base0)
        highVm.putZoomTileForTest(tile)

        // UI_HIDDEN & BACKGROUND trim cache to 25% and clear zoom tile without recycling.
        highVm.trimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
        assertFalse(highVm.hasActiveZoomTileForTest())
        assertFalse(tileBmp.isRecycled)
        assertFalse(base0.isRecycled)

        highVm.putZoomTileForTest(tile)
        highVm.trimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
        assertFalse(highVm.hasActiveZoomTileForTest())
        assertFalse(tileBmp.isRecycled)
        assertFalse(base0.isRecycled)

        // RUNNING_LOW, RUNNING_CRITICAL, MODERATE, and COMPLETE evict all cached pages safely.
        highVm.putZoomTileForTest(tile)
        highVm.trimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
        assertFalse(highVm.hasActiveZoomTileForTest())
        assertEquals(0, highVm.cachedBasePageCountForTest())
        assertFalse(tileBmp.isRecycled)
        assertFalse(base0.isRecycled)

        highVm.putBaseBitmapForTest(0, base0)
        highVm.putZoomTileForTest(tile)
        highVm.trimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL)
        assertFalse(highVm.hasActiveZoomTileForTest())
        assertEquals(0, highVm.cachedBasePageCountForTest())
        assertFalse(tileBmp.isRecycled)
        assertFalse(base0.isRecycled)

        highVm.putBaseBitmapForTest(0, base0)
        highVm.putZoomTileForTest(tile)
        highVm.trimMemory(ComponentCallbacks2.TRIM_MEMORY_MODERATE)
        assertFalse(highVm.hasActiveZoomTileForTest())
        assertEquals(0, highVm.cachedBasePageCountForTest())
        assertFalse(tileBmp.isRecycled)
        assertFalse(base0.isRecycled)

        highVm.putBaseBitmapForTest(0, base0)
        highVm.putZoomTileForTest(tile)
        highVm.trimMemory(ComponentCallbacks2.TRIM_MEMORY_COMPLETE)
        assertFalse(highVm.hasActiveZoomTileForTest())
        assertEquals(0, highVm.cachedBasePageCountForTest())
        assertFalse(tileBmp.isRecycled)
        assertFalse(base0.isRecycled)

        // LOW_4GB: BACKGROUND trims to 25% without recycling; RUNNING_LOW evicts all.
        val lowVm = createViewModel(memoryConfig = DeviceMemoryProfile.LOW_CONFIG)
        lowVm.putBaseBitmapForTest(0, base0)
        lowVm.putZoomTileForTest(tile)
        lowVm.trimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
        assertFalse(lowVm.hasActiveZoomTileForTest())
        assertEquals(base0, lowVm.getCachedBitmap(0))
        assertFalse(tileBmp.isRecycled)
        assertFalse(base0.isRecycled)

        lowVm.putZoomTileForTest(tile)
        lowVm.trimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
        assertFalse(lowVm.hasActiveZoomTileForTest())
        assertEquals(0, lowVm.cachedBasePageCountForTest())
        assertFalse(tileBmp.isRecycled)
        assertFalse(base0.isRecycled)
    }

    @Test
    fun `rapid concurrent page render and zoom cancellations on IO never throw lateinit or CME`() {
        val caughtErrors = CopyOnWriteArrayList<Throwable>()
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            caughtErrors.add(throwable)
            previousHandler?.uncaughtException(thread, throwable)
        }

        val viewModel = createViewModel(ioDispatcher = Dispatchers.IO)
        val totalPages = 64
        viewModel.setPageCountForTest(totalPages)

        val workerPool = Executors.newFixedThreadPool(4)
        val startGate = CountDownLatch(1)
        val doneGate = CountDownLatch(4)

        try {
            repeat(4) { workerId ->
                workerPool.execute {
                    try {
                        startGate.await()
                        for (round in 0 until 6) {
                            for (step in 0 until totalPages) {
                                val page = (step + workerId * 13 + round * 7) % totalPages
                                viewModel.onCurrentPageChanged(page)
                                viewModel.requestPageRender(
                                    pageIndex = page,
                                    targetWidthPx = 800 + (step % 3) * 160,
                                    isPrefetch = (step % 4 == 0)
                                )
                                viewModel.requestPageRender(
                                    pageIndex = (page + 1).coerceAtMost(totalPages - 1),
                                    targetWidthPx = 800,
                                    isPrefetch = true
                                )
                                viewModel.requestZoomTile(
                                    pageIndex = page,
                                    scale = if (step % 2 == 0) 2.5f else 5.0f,
                                    visibleRegion = NormalizedPageRect(0.2f, 0.2f, 0.8f, 0.8f)
                                )
                                viewModel.cancelStaleRenderJobs(anchorPage = page)
                                if (step % 5 == 0) {
                                    viewModel.clearZoomTile()
                                }
                            }
                        }
                    } catch (t: Throwable) {
                        caughtErrors.add(t)
                    } finally {
                        doneGate.countDown()
                    }
                }
            }

            startGate.countDown()
            assertTrue("Stress workers timed out", doneGate.await(15, TimeUnit.SECONDS))

            runBlocking {
                withTimeout(5_000L) {
                    while (viewModel.activeRenderJobPagesForTest().isNotEmpty()) {
                        yield()
                    }
                }
            }

            assertTrue(
                "Unexpected concurrent errors: ${caughtErrors.joinToString("\n---\n") { it.stackTraceToString() }}",
                caughtErrors.isEmpty()
            )
            assertEquals(null, viewModel.uiState.value.errorMessage)
        } finally {
            workerPool.shutdownNow()
            Thread.setDefaultUncaughtExceptionHandler(previousHandler)
        }
    }

    @Test
    fun `closeDocument is idempotent clears external inbox file and guards late open after clear`() = runTest(testDispatcher) {
        val inboxItemDir = File(context.cacheDir, "external_inbox/test_close_uuid").apply { mkdirs() }
        val stagedFile = File(inboxItemDir, "shared.pdf").apply {
            writeText("%PDF-1.4\n%%EOF")
        }
        fileStorageHelper.registerExternalInboxFile(stagedFile)
        val stagedUri = Uri.fromFile(stagedFile)

        val vm = createViewModel()
        vm.openDocument(stagedUri)
        advanceUntilIdle()

        // Calling closeDocument twice must be safe and immediately remove the staged external_inbox copy.
        vm.closeDocument()
        advanceUntilIdle()
        vm.closeDocument()
        advanceUntilIdle()

        assertEquals(null, vm.uiState.value.documentUri)
        assertEquals(0, vm.uiState.value.pageCount)
        assertFalse(stagedFile.exists())
        assertFalse(inboxItemDir.exists())

        // Late onCleared() after closeDocument() is a safe no-op.
        val clearMethod = androidx.lifecycle.ViewModel::class.java.getDeclaredMethod("onCleared")
        clearMethod.isAccessible = true
        clearMethod.invoke(vm)
        advanceUntilIdle()

        // Attempting to open after clear leaves state cleared with no crash.
        val freshFile = File(fixturesDir, "after_clear.pdf").apply {
            writeText("%PDF-1.4\n%%EOF")
        }
        val contentUri = safProvider.register("late_open", "late.pdf", freshFile)
        vm.openDocument(contentUri)
        advanceUntilIdle()
        assertEquals(0, vm.uiState.value.pageCount)
    }

    @Test
    fun `stale submitPassword for PDF A is cancelled and rejected after switching to PDF B`() = runTest(testDispatcher) {
        val pdfA = File(fixturesDir, "encrypted_a.pdf")
        PDDocument().use { doc ->
            doc.addPage(PDPage(PDRectangle.A4))
            val policy = com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy(
                "ownerA",
                "secretA",
                com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission()
            ).apply {
                encryptionKeyLength = 256
                isPreferAES = true
            }
            doc.protect(policy)
            doc.save(pdfA)
        }
        val pdfB = File(fixturesDir, "plain_b.pdf")
        PDDocument().use { doc ->
            doc.addPage(PDPage(PDRectangle.A4))
            doc.save(pdfB)
        }

        val uriA = safProvider.register("enc_a", "encrypted_a.pdf", pdfA)
        val uriB = safProvider.register("plain_b", "plain_b.pdf", pdfB)

        val vm = createViewModel()
        vm.openDocument(uriA)
        advanceUntilIdle()

        // Fire submitPassword for PDF A, then immediately switch to PDF B before it executes.
        vm.submitPassword("secretA")
        vm.openDocument(uriB)
        advanceUntilIdle()

        assertEquals(uriB, vm.uiState.value.documentUri)
        assertEquals(null, vm.getUnlockedPasswordForDirectEdit())
        assertFalse(vm.uiState.value.requiresPassword)
        assertEquals("plain_b.pdf", vm.uiState.value.fileName)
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
