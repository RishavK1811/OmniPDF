package com.offlinepdf.app.ui.viewer

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.LruCache
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.offlinepdf.app.data.engine.PdfSecurityEngine
import com.offlinepdf.app.data.repository.FileStorageHelper
import com.offlinepdf.app.di.IoDispatcher
import com.offlinepdf.app.domain.repository.RecentFilesRepository
import com.offlinepdf.app.domain.usecase.InspectPdfUseCase
import com.offlinepdf.app.ui.navigation.AppRoutes
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import kotlin.math.roundToInt

data class PdfViewerUiState(
    val fileName: String = "Document.pdf",
    val pageCount: Int = 0,
    val currentPage: Int = 0,
    val isLoading: Boolean = true,
    val requiresPassword: Boolean = false,
    val isUnlocking: Boolean = false,
    val passwordError: String? = null,
    val errorMessage: String? = null,
    val isNightMode: Boolean = false,
    val renderVersion: Long = 0L,
    val pageAspectRatios: Map<Int, Float> = emptyMap()
)

@HiltViewModel
class PdfViewerViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val inspectPdfUseCase: InspectPdfUseCase,
    private val pdfSecurityEngine: PdfSecurityEngine,
    private val fileStorageHelper: FileStorageHelper,
    private val recentFilesRepository: RecentFilesRepository,
    @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher
) : ViewModel() {

    private val _uiState = MutableStateFlow(PdfViewerUiState())
    val uiState: StateFlow<PdfViewerUiState> = _uiState.asStateFlow()

    private val maxMemoryKb = (Runtime.getRuntime().maxMemory() / 1024L)
        .toInt()
        .coerceAtLeast(1024)
    private val cacheSizeKb = (maxMemoryKb / 8).coerceAtLeast(1024)
    private val bitmapCache = object : LruCache<Int, Bitmap>(cacheSizeKb) {
        override fun sizeOf(key: Int, value: Bitmap): Int {
            return (value.allocationByteCount / 1024).coerceAtLeast(1)
        }
    }

    private val renderMutex = Mutex()
    private val activeRenderJobs = ConcurrentHashMap<Int, Job>()

    private var documentUri: Uri? = null
    private var documentSizeBytes: Long = 0L
    private var tempPdfFile: File? = null
    private var parcelFileDescriptor: ParcelFileDescriptor? = null
    private var pdfRenderer: PdfRenderer? = null
    private var openJob: Job? = null

    @Volatile
    private var isCleared = false

    init {
        val rawUri = savedStateHandle.get<String>(AppRoutes.VIEWER_ARG_URI)
        if (!rawUri.isNullOrBlank()) {
            val decodedUri = if (!rawUri.contains("://") && rawUri.contains("%3A", ignoreCase = true)) {
                Uri.decode(rawUri)
            } else {
                rawUri
            }
            openDocument(Uri.parse(decodedUri))
        } else {
            _uiState.update {
                it.copy(
                    isLoading = false,
                    errorMessage = "No PDF document was selected."
                )
            }
        }
    }

    fun openDocument(uri: Uri) {
        documentUri = uri
        openJob?.cancel()
        openJob = viewModelScope.launch {
            closeSessionAsync()
            _uiState.update {
                PdfViewerUiState(
                    fileName = "Loading...",
                    isLoading = true,
                    isNightMode = it.isNightMode
                )
            }

            val inspectResult = inspectPdfUseCase(uri)
            inspectResult.fold(
                onSuccess = { info ->
                    documentSizeBytes = info.sizeBytes
                    if (info.isEncrypted) {
                        _uiState.update {
                            it.copy(
                                fileName = info.name,
                                isLoading = false,
                                requiresPassword = true,
                                passwordError = null,
                                errorMessage = null
                            )
                        }
                    } else {
                        openUnencryptedUri(uri, info.name)
                    }
                },
                onFailure = { error ->
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            errorMessage = error.message ?: "Unable to open PDF document."
                        )
                    }
                }
            )
        }
    }

    fun submitPassword(password: String) {
        val uri = documentUri ?: return
        if (password.isBlank()) {
            _uiState.update { it.copy(passwordError = "Enter the PDF password.") }
            return
        }

        viewModelScope.launch {
            _uiState.update { it.copy(isUnlocking = true, passwordError = null) }
            val decryptResult = pdfSecurityEngine.decryptToTempFile(uri, password)
            decryptResult.fold(
                onSuccess = { decryptedFile ->
                    if (isCleared) {
                        decryptedFile.delete()
                        return@fold
                    }
                    openRendererFromTempFile(decryptedFile)
                },
                onFailure = { error ->
                    _uiState.update {
                        it.copy(
                            isUnlocking = false,
                            passwordError = error.message ?: "Incorrect password. Please try again."
                        )
                    }
                }
            )
        }
    }

    fun toggleNightMode() {
        _uiState.update { it.copy(isNightMode = !it.isNightMode) }
    }

    fun onCurrentPageChanged(pageIndex: Int) {
        val count = _uiState.value.pageCount
        if (count <= 0) return
        val clamped = pageIndex.coerceIn(0, count - 1)
        if (_uiState.value.currentPage != clamped) {
            _uiState.update { it.copy(currentPage = clamped) }
        }
    }

    fun getCachedBitmap(pageIndex: Int): Bitmap? {
        val bmp = bitmapCache.get(pageIndex) ?: return null
        return if (bmp.isRecycled) {
            bitmapCache.remove(pageIndex)
            null
        } else {
            bmp
        }
    }

    fun requestPageRender(pageIndex: Int, targetWidthPx: Int) {
        if (isCleared) return
        if (pageIndex < 0 || pageIndex >= _uiState.value.pageCount) return
        if (getCachedBitmap(pageIndex) != null) return
        if (activeRenderJobs[pageIndex]?.isActive == true) return

        val clampedWidth = targetWidthPx.coerceIn(MIN_RENDER_WIDTH_PX, MAX_RENDER_WIDTH_PX)
        val job = viewModelScope.launch(ioDispatcher) {
            try {
                val rendered = renderMutex.withLock {
                    if (isCleared) return@withLock null
                    getCachedBitmap(pageIndex)?.let { return@withLock it to (it.width.toFloat() / it.height.toFloat()) }

                    val renderer = pdfRenderer ?: return@withLock null
                    if (pageIndex >= renderer.pageCount) return@withLock null

                    renderer.openPage(pageIndex).use { page ->
                        val pageW = page.width.coerceAtLeast(1)
                        val pageH = page.height.coerceAtLeast(1)
                        val aspectRatio = pageW.toFloat() / pageH.toFloat()
                        val targetHeight = (clampedWidth / aspectRatio)
                            .roundToInt()
                            .coerceIn(1, MAX_RENDER_HEIGHT_PX)

                        val bitmap = Bitmap.createBitmap(
                            clampedWidth,
                            targetHeight,
                            Bitmap.Config.ARGB_8888
                        )
                        Canvas(bitmap).drawColor(Color.WHITE)
                        page.render(
                            bitmap,
                            null,
                            null,
                            PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY
                        )
                        bitmapCache.put(pageIndex, bitmap)
                        bitmap to aspectRatio
                    }
                }

                if (rendered != null && !isCleared) {
                    val aspect = rendered.second
                    _uiState.update { state ->
                        val updatedRatios = if (state.pageAspectRatios[pageIndex] == aspect) {
                            state.pageAspectRatios
                        } else {
                            state.pageAspectRatios + (pageIndex to aspect)
                        }
                        state.copy(
                            renderVersion = state.renderVersion + 1L,
                            pageAspectRatios = updatedRatios
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                // Keep placeholder for individual failed page without crashing viewer.
            } finally {
                activeRenderJobs.remove(pageIndex)
            }
        }
        activeRenderJobs[pageIndex] = job
    }

    private suspend fun openUnencryptedUri(uri: Uri, displayName: String) {
        try {
            val copiedFile = withContext(ioDispatcher) {
                fileStorageHelper.copyUriToTempFile(uri, prefix = "view_")
            }
            if (isCleared) {
                copiedFile.delete()
                return
            }
            _uiState.update { it.copy(fileName = displayName) }
            openRendererFromTempFile(copiedFile)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            _uiState.update {
                it.copy(
                    isLoading = false,
                    errorMessage = t.message ?: "Failed to load PDF for viewing."
                )
            }
        }
    }

    private suspend fun openRendererFromTempFile(pdfFile: File) {
        try {
            val pageCount = withContext(ioDispatcher) {
                renderMutex.withLock {
                    closeCurrentRendererLocked()
                    tempPdfFile = pdfFile
                    val pfd = ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY)
                    parcelFileDescriptor = pfd
                    val renderer = PdfRenderer(pfd)
                    pdfRenderer = renderer
                    renderer.pageCount
                }
            }

            if (pageCount <= 0) {
                closeSessionAsync()
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        isUnlocking = false,
                        requiresPassword = false,
                        errorMessage = "This PDF contains no pages."
                    )
                }
                return
            }

            _uiState.update {
                it.copy(
                    pageCount = pageCount,
                    currentPage = 0,
                    isLoading = false,
                    requiresPassword = false,
                    isUnlocking = false,
                    passwordError = null,
                    errorMessage = null,
                    renderVersion = it.renderVersion + 1L
                )
            }

            val activeUri = documentUri
            if (activeUri != null) {
                viewModelScope.launch {
                    recentFilesRepository.recordFile(
                        uri = activeUri,
                        name = _uiState.value.fileName,
                        sizeBytes = documentSizeBytes,
                        pageCount = pageCount,
                        toolUsed = "Viewed"
                    )
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            pdfFile.delete()
            closeSessionAsync()
            _uiState.update {
                it.copy(
                    isLoading = false,
                    isUnlocking = false,
                    errorMessage = t.message ?: "Unable to render PDF pages."
                )
            }
        }
    }

    private suspend fun closeSessionAsync() {
        activeRenderJobs.values.forEach { it.cancel() }
        activeRenderJobs.clear()
        bitmapCache.evictAll()
        withContext(ioDispatcher) {
            renderMutex.withLock {
                closeCurrentRendererLocked()
            }
        }
    }

    private fun closeCurrentRendererLocked() {
        runCatching { pdfRenderer?.close() }
        pdfRenderer = null
        runCatching { parcelFileDescriptor?.close() }
        parcelFileDescriptor = null
        tempPdfFile?.delete()
        tempPdfFile = null
    }

    override fun onCleared() {
        isCleared = true
        openJob?.cancel()
        activeRenderJobs.values.forEach { it.cancel() }
        activeRenderJobs.clear()
        bitmapCache.evictAll()

        if (renderMutex.tryLock()) {
            try {
                closeCurrentRendererLocked()
            } finally {
                renderMutex.unlock()
            }
        } else {
            val rendererToClose = pdfRenderer
            val pfdToClose = parcelFileDescriptor
            val fileToDelete = tempPdfFile
            pdfRenderer = null
            parcelFileDescriptor = null
            tempPdfFile = null
            CoroutineScope(ioDispatcher).launch {
                renderMutex.withLock {
                    runCatching { rendererToClose?.close() }
                    runCatching { pfdToClose?.close() }
                    fileToDelete?.delete()
                }
            }
        }
        super.onCleared()
    }

    companion object {
        const val DEFAULT_PAGE_ASPECT_RATIO = 595f / 842f
        private const val MIN_RENDER_WIDTH_PX = 320
        private const val MAX_RENDER_WIDTH_PX = 1600
        private const val MAX_RENDER_HEIGHT_PX = 2800
    }
}
