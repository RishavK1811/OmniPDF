package com.offlinepdf.app.ui.tools.organize

import android.content.ComponentCallbacks2
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.util.LruCache
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.offlinepdf.app.OfflinePdfApp
import com.offlinepdf.app.data.engine.NativePdfRenderEngine
import com.offlinepdf.app.data.performance.DeviceRamTier
import com.offlinepdf.app.data.performance.MemoryTuningConfig
import com.offlinepdf.app.data.repository.FileStorageHelper
import com.offlinepdf.app.di.IoDispatcher
import com.offlinepdf.app.domain.model.PageConfig
import com.offlinepdf.app.domain.model.PdfDocumentInfo
import com.offlinepdf.app.domain.model.WorkResult
import com.offlinepdf.app.domain.repository.RecentFilesRepository
import com.offlinepdf.app.domain.usecase.InspectPdfUseCase
import com.offlinepdf.app.domain.usecase.OrganizePagesUseCase
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject

@Immutable
data class OrganizePagesUiState(
    val selectedFile: PdfDocumentInfo? = null,
    val pageConfigs: List<PageConfig> = emptyList(),
    val outputFileName: String = "organized_document.pdf",
    val isInspecting: Boolean = false,
    val thumbnailVersion: Long = 0L,
    val progressPercent: Int? = null,
    val progressMessage: String = "",
    val errorMessage: String? = null,
    val successOutputUri: Uri? = null,
    val successSummary: String = ""
)

@HiltViewModel
class OrganizePagesViewModel @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val inspectPdfUseCase: InspectPdfUseCase,
    private val organizePagesUseCase: OrganizePagesUseCase,
    private val nativePdfRenderEngine: NativePdfRenderEngine,
    private val fileStorageHelper: FileStorageHelper,
    private val memoryConfig: MemoryTuningConfig,
    private val recentFilesRepository: RecentFilesRepository,
    @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher
) : ViewModel() {

    private val _uiState = MutableStateFlow(OrganizePagesUiState())
    val uiState: StateFlow<OrganizePagesUiState> = _uiState.asStateFlow()

    private val memoryClassKb = (fileStorageHelper.getAppMemoryClassBytes() / 1024L)
        .toInt()
        .coerceAtLeast(16 * 1024)
    private val maxHeapKb = (Runtime.getRuntime().maxMemory() / 1024L)
        .toInt()
        .coerceAtLeast(1024)
    private val cacheSizeKb = minOf(
        memoryClassKb / 8,
        maxHeapKb / 6,
        memoryConfig.pageCacheBudgetKb / 4
    ).coerceAtLeast(2048)

    private val thumbnails = object : LruCache<Int, Bitmap>(cacheSizeKb) {
        override fun sizeOf(key: Int, value: Bitmap): Int {
            return (value.allocationByteCount / 1024).coerceAtLeast(1)
        }
    }
    private val activeThumbnailJobs = ConcurrentHashMap<Int, Job>()
    private val thumbnailMutex = Mutex()
    @Volatile
    private var activeDocumentUri: Uri? = null
    private var inspectJob: Job? = null
    private var activeWorkJob: Job? = null
    private var inspectRequestId: Long = 0L
    private var pendingInspectUri: Uri? = null

    init {
        viewModelScope.launch {
            OfflinePdfApp.trimMemoryEvents.collect { level ->
                trimMemory(level)
            }
        }
    }

    /**
     * Thread-safe memory trim handler wired to [OfflinePdfApp.onTrimMemory].
     * Never calls `recycle()` so Compose cannot encounter a recycled bitmap on resume.
     */
    @Suppress("DEPRECATION")
    fun trimMemory(level: Int) {
        when (level) {
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW,
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL,
            ComponentCallbacks2.TRIM_MEMORY_MODERATE,
            ComponentCallbacks2.TRIM_MEMORY_COMPLETE -> {
                thumbnails.evictAll()
                _uiState.update { it.copy(thumbnailVersion = it.thumbnailVersion + 1L) }
            }

            ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN,
            ComponentCallbacks2.TRIM_MEMORY_BACKGROUND -> {
                thumbnails.trimToSize((thumbnails.maxSize() / 4).coerceAtLeast(1))
                _uiState.update { it.copy(thumbnailVersion = it.thumbnailVersion + 1L) }
            }
        }
    }

    fun selectPdf(uri: Uri) {
        inspectJob?.cancel()
        activeWorkJob?.cancel()
        activeWorkJob = null
        val requestId = ++inspectRequestId
        pendingInspectUri = uri
        inspectJob = viewModelScope.launch {
            cleanupTempState()
            _uiState.update {
                it.copy(
                    isInspecting = true,
                    progressPercent = null,
                    progressMessage = "",
                    errorMessage = null,
                    pageConfigs = emptyList(),
                    selectedFile = null
                )
            }

            inspectPdfUseCase(uri).fold(
                onSuccess = { info ->
                    if (requestId != inspectRequestId || pendingInspectUri != uri) return@fold
                    if (info.isEncrypted) {
                        _uiState.update {
                            it.copy(
                                isInspecting = false,
                                errorMessage = "This PDF is password-protected. Unlock it first."
                            )
                        }
                        return@fold
                    }

                    activeDocumentUri = uri
                    val baseName = info.name
                        .removeSuffix(".pdf")
                        .removeSuffix(".PDF")
                        .ifBlank { "organized" }
                    val configs = List(info.pageCount) { index -> PageConfig(originalPageIndex = index) }

                    _uiState.update {
                        it.copy(
                            selectedFile = info,
                            pageConfigs = configs,
                            outputFileName = "${baseName}_organized.pdf",
                            isInspecting = false,
                            thumbnailVersion = it.thumbnailVersion + 1L
                        )
                    }
                },
                onFailure = { error ->
                    if (requestId != inspectRequestId || pendingInspectUri != uri) return@fold
                    _uiState.update {
                        it.copy(
                            isInspecting = false,
                            errorMessage = error.message ?: "Failed to inspect PDF."
                        )
                    }
                }
            )
        }
    }

    fun clearFile() {
        inspectJob?.cancel()
        inspectJob = null
        activeWorkJob?.cancel()
        activeWorkJob = null
        inspectRequestId++
        pendingInspectUri = null
        cleanupTempState()
        _uiState.update {
            OrganizePagesUiState()
        }
    }

    fun getThumbnail(originalPageIndex: Int): Bitmap? {
        val bmp = thumbnails.get(originalPageIndex) ?: return null
        return if (bmp.isRecycled) {
            thumbnails.remove(originalPageIndex)
            null
        } else {
            bmp
        }
    }

    fun requestThumbnail(originalPageIndex: Int) {
        val uri = activeDocumentUri ?: return
        if (getThumbnail(originalPageIndex) != null) return
        if (activeThumbnailJobs[originalPageIndex]?.isActive == true) return

        val job = viewModelScope.launch(ioDispatcher, start = CoroutineStart.LAZY) {
            val self = coroutineContext[Job]
            try {
                val bmp = thumbnailMutex.withLock {
                    if (activeDocumentUri != uri || getThumbnail(originalPageIndex) != null) {
                        return@withLock null
                    }
                    nativePdfRenderEngine.renderPageThumbnailFromUri(
                        context = context,
                        uri = uri,
                        pageIndex = originalPageIndex,
                        targetWidthPx = memoryConfig.thumbnailMaxWidthPx
                    )
                }
                if (bmp != null && activeDocumentUri == uri) {
                    thumbnails.put(originalPageIndex, bmp)
                    _uiState.update { it.copy(thumbnailVersion = it.thumbnailVersion + 1L) }
                }
            } catch (e: CancellationException) {
                throw e
            } finally {
                if (self != null) {
                    activeThumbnailJobs.remove(originalPageIndex, self)
                }
            }
        }
        val previousJob = activeThumbnailJobs.put(originalPageIndex, job)
        previousJob?.cancel()
        job.start()
    }

    fun rotatePage(gridIndex: Int) {
        _uiState.update { state ->
            val list = state.pageConfigs.toMutableList()
            if (gridIndex !in list.indices) return@update state
            list[gridIndex] = list[gridIndex].rotatedClockwise(90)
            state.copy(pageConfigs = list)
        }
    }

    fun movePage(fromIndex: Int, toIndex: Int) {
        _uiState.update { state ->
            val list = state.pageConfigs.toMutableList()
            if (fromIndex !in list.indices || toIndex !in list.indices || fromIndex == toIndex) {
                return@update state
            }
            val item = list.removeAt(fromIndex)
            list.add(toIndex, item)
            state.copy(pageConfigs = list)
        }
    }

    fun toggleDeletePage(gridIndex: Int) {
        _uiState.update { state ->
            val list = state.pageConfigs.toMutableList()
            if (gridIndex !in list.indices) return@update state
            val target = list[gridIndex]
            list[gridIndex] = target.copy(isDeleted = !target.isDeleted)
            state.copy(pageConfigs = list, errorMessage = null)
        }
    }

    fun updateOutputFileName(name: String) {
        _uiState.update { it.copy(outputFileName = name) }
    }

    fun dismissError() {
        _uiState.update { it.copy(errorMessage = null) }
    }

    fun dismissSuccess() {
        _uiState.update { it.copy(successOutputUri = null, successSummary = "") }
    }

    fun saveOrganizedPdf() {
        val file = _uiState.value.selectedFile ?: return
        val configs = _uiState.value.pageConfigs
        val activeCount = configs.count { !it.isDeleted }
        if (activeCount == 0) {
            _uiState.update { it.copy(errorMessage = "Keep at least one page in the PDF.") }
            return
        }
        val outputName = _uiState.value.outputFileName.trim().ifBlank { "organized_document.pdf" }

        activeWorkJob?.cancel()
        activeWorkJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    errorMessage = null,
                    progressPercent = 0,
                    progressMessage = "Applying page changes..."
                )
            }
            try {
                organizePagesUseCase(
                    inputUri = file.uri,
                    pageConfigs = configs,
                    outputFileName = outputName
                ).collect { result ->
                    when (result) {
                        is WorkResult.Progress -> {
                            _uiState.update {
                                it.copy(
                                    progressPercent = result.percent,
                                    progressMessage = result.message
                                )
                            }
                        }

                        is WorkResult.Success -> {
                            recentFilesRepository.recordExportedPdf(
                                uri = result.data,
                                toolUsed = "Organized",
                                fallbackName = outputName
                            )
                            _uiState.update {
                                it.copy(
                                    progressPercent = null,
                                    progressMessage = "",
                                    successOutputUri = result.data,
                                    successSummary = "Saved $activeCount page(s) to $outputName."
                                )
                            }
                        }

                        is WorkResult.Error -> {
                            _uiState.update {
                                it.copy(
                                    progressPercent = null,
                                    progressMessage = "",
                                    errorMessage = result.message
                                )
                            }
                        }
                    }
                }
            } catch (e: CancellationException) {
                _uiState.update { it.copy(progressPercent = null, progressMessage = "") }
                throw e
            }
        }
    }

    fun cancelWork() {
        activeWorkJob?.cancel()
        activeWorkJob = null
        _uiState.update { it.copy(progressPercent = null, progressMessage = "") }
    }

    private fun cleanupTempState() {
        activeThumbnailJobs.values.forEach { it.cancel() }
        activeThumbnailJobs.clear()
        thumbnails.evictAll()
        activeDocumentUri = null
    }

    override fun onCleared() {
        inspectJob?.cancel()
        activeWorkJob?.cancel()
        inspectRequestId++
        pendingInspectUri = null
        cleanupTempState()
        super.onCleared()
    }
}
