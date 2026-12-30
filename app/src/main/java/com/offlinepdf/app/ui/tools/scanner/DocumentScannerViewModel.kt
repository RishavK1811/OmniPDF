package com.offlinepdf.app.ui.tools.scanner

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.offlinepdf.app.data.engine.DocumentEdgeDetector
import com.offlinepdf.app.data.engine.DocumentScanProcessor
import com.offlinepdf.app.data.engine.ImageToPdfEngine
import com.offlinepdf.app.data.engine.ScanCorners
import com.offlinepdf.app.data.engine.ScanFilter
import com.offlinepdf.app.data.repository.FileStorageHelper
import com.offlinepdf.app.di.IoDispatcher
import com.offlinepdf.app.domain.model.WorkResult
import com.offlinepdf.app.domain.repository.RecentFilesRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import javax.inject.Inject
import kotlin.math.abs

enum class ScannerStage {
    CAPTURE,
    CROP_FILTER,
    REVIEW
}

enum class ScannerFlashMode {
    OFF,
    AUTO,
    ON
}

enum class ScanQuality(val label: String, val isHighQuality: Boolean) {
    BALANCED("Balanced", false),
    HIGH("High", true)
}

data class ScannedPageItem(
    val id: String,
    val file: File,
    val thumbnail: Bitmap?
)

data class DocumentScannerUiState(
    val stage: ScannerStage = ScannerStage.CAPTURE,
    val flashMode: ScannerFlashMode = ScannerFlashMode.AUTO,
    val torchEnabled: Boolean = false,
    val autoCropEnabled: Boolean = true,
    val liveDetectedCorners: ScanCorners? = null,
    val isCapturing: Boolean = false,
    val isProcessingPage: Boolean = false,
    val isAutoCroppedPreview: Boolean = false,
    val activeRawBitmap: Bitmap? = null,
    val filteredPreviewBitmap: Bitmap? = null,
    val cropCorners: ScanCorners = ScanCorners.DEFAULT,
    val selectedFilter: ScanFilter = ScanFilter.MAGIC_COLOR,
    val rotationSteps: Int = 0,
    val scannedPages: List<ScannedPageItem> = emptyList(),
    val scanQuality: ScanQuality = ScanQuality.BALANCED,
    val outputFileName: String = DocumentScanProcessor.defaultScanFileName(),
    val progressPercent: Int? = null,
    val progressMessage: String = "",
    val autoCropNotice: String? = null,
    val errorMessage: String? = null,
    val successOutputUri: Uri? = null,
    val successSummary: String = ""
)

@HiltViewModel
class DocumentScannerViewModel @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val scanProcessor: DocumentScanProcessor,
    private val fileStorageHelper: FileStorageHelper,
    private val recentFilesRepository: RecentFilesRepository,
    @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher
) : ViewModel() {

    private val _uiState = MutableStateFlow(DocumentScannerUiState())
    val uiState: StateFlow<DocumentScannerUiState> = _uiState.asStateFlow()

    private val workTempDir: File
        get() = File(context.cacheDir, "work_temp").apply {
            if (!exists()) mkdirs()
        }

    private var activeRawFile: File? = null
    private var basePreviewUnfiltered: Bitmap? = null
    private var croppedPreviewUnfiltered: Bitmap? = null
    private var lastLiveCorners: ScanCorners? = null
    private var lastLiveCornersAspectRatio: Float = 0f
    private var lastLiveCornersTimestampMs: Long = 0L
    private var filterJob: Job? = null
    private var processJob: Job? = null
    private var saveJob: Job? = null
    private val trackedScratchFiles = mutableSetOf<File>()

    fun createRawCaptureFile(): File {
        val file = File(workTempDir, "scan_raw_${UUID.randomUUID()}.jpg")
        fileStorageHelper.registerActiveTempPath(file)
        trackedScratchFiles.add(file)
        return file
    }

    fun setCapturing(capturing: Boolean) {
        _uiState.update { it.copy(isCapturing = capturing, errorMessage = null) }
    }

    fun cycleFlashMode() {
        _uiState.update { state ->
            val next = when (state.flashMode) {
                ScannerFlashMode.OFF -> ScannerFlashMode.AUTO
                ScannerFlashMode.AUTO -> ScannerFlashMode.ON
                ScannerFlashMode.ON -> ScannerFlashMode.OFF
            }
            state.copy(flashMode = next)
        }
    }

    fun toggleTorch() {
        _uiState.update { it.copy(torchEnabled = !it.torchEnabled) }
    }

    fun toggleAutoCrop() {
        _uiState.update { state ->
            val next = !state.autoCropEnabled
            if (!next) {
                lastLiveCorners = null
                lastLiveCornersAspectRatio = 0f
                lastLiveCornersTimestampMs = 0L
            }
            state.copy(
                autoCropEnabled = next,
                liveDetectedCorners = if (next) state.liveDetectedCorners else null
            )
        }
    }

    fun updateLiveCorners(corners: ScanCorners?, aspectRatio: Float = 0f) {
        val state = _uiState.value
        if (!state.autoCropEnabled || state.stage != ScannerStage.CAPTURE) return
        val valid = corners?.clamped()?.takeIf { it.isValidConvexQuad() }
        if (valid != null) {
            lastLiveCorners = valid
            lastLiveCornersAspectRatio = if (aspectRatio.isFinite() && aspectRatio > 0f) aspectRatio else 0f
            lastLiveCornersTimestampMs = System.currentTimeMillis()
        }
        if (state.liveDetectedCorners != valid) {
            _uiState.update { current ->
                if (!current.autoCropEnabled || current.stage != ScannerStage.CAPTURE) {
                    current
                } else {
                    current.copy(liveDetectedCorners = valid)
                }
            }
        }
    }

    fun dismissAutoCropNotice() {
        _uiState.update { it.copy(autoCropNotice = null) }
    }

    fun onCaptureFailed(message: String, rawFile: File?) {
        rawFile?.let(::deleteScratchFile)
        _uiState.update {
            it.copy(
                isCapturing = false,
                errorMessage = message.ifBlank { "Unable to capture photo." }
            )
        }
    }

    fun onPhotoCaptured(rawFile: File) {
        if (_uiState.value.scannedPages.size >= MAX_SCANNED_PAGES) {
            deleteScratchFile(rawFile)
            _uiState.update {
                it.copy(
                    isCapturing = false,
                    errorMessage = MAX_PAGES_ERROR
                )
            }
            return
        }
        val useAutoCrop = _uiState.value.autoCropEnabled
        val nowMs = System.currentTimeMillis()
        val freshLiveCorners = if (
            useAutoCrop &&
            lastLiveCorners != null &&
            (nowMs - lastLiveCornersTimestampMs) in 0L..LIVE_CORNERS_FRESH_MS
        ) {
            lastLiveCorners
        } else {
            null
        }
        val freshLiveCornersAspectRatio = if (freshLiveCorners != null) lastLiveCornersAspectRatio else 0f
        lastLiveCorners = null
        lastLiveCornersAspectRatio = 0f
        lastLiveCornersTimestampMs = 0L
        croppedPreviewUnfiltered = null

        activeRawFile?.let { if (it != rawFile) deleteScratchFile(it) }
        activeRawFile = rawFile
        fileStorageHelper.registerActiveTempPath(rawFile)
        trackedScratchFiles.add(rawFile)
        _uiState.update {
            it.copy(
                isCapturing = false,
                isProcessingPage = true,
                isAutoCroppedPreview = false,
                liveDetectedCorners = null,
                stage = ScannerStage.CROP_FILTER,
                cropCorners = ScanCorners.FULL,
                selectedFilter = ScanFilter.MAGIC_COLOR,
                rotationSteps = 0,
                activeRawBitmap = null,
                filteredPreviewBitmap = null,
                autoCropNotice = null,
                errorMessage = null
            )
        }
        loadRawPreviewAndApplyFilter(
            rawFile = rawFile,
            autoCropOnCapture = useAutoCrop,
            fallbackLiveCorners = freshLiveCorners,
            fallbackLiveCornersAspectRatio = freshLiveCornersAspectRatio
        )
    }

    fun importPhotoUri(uri: Uri) {
        if (_uiState.value.scannedPages.size >= MAX_SCANNED_PAGES) {
            _uiState.update { it.copy(errorMessage = MAX_PAGES_ERROR) }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isCapturing = true, errorMessage = null) }
            val copied = withContext(ioDispatcher) {
                var dest: File? = null
                runCatching {
                    val created = createRawCaptureFile()
                    dest = created
                    val input = context.contentResolver.openInputStream(uri)
                        ?: throw IllegalStateException("Unable to open selected image.")
                    FileStorageHelper.copyStreamBounded(
                        inputStream = input,
                        targetFile = created,
                        maxBytes = MAX_IMPORT_IMAGE_BYTES
                    )
                    created
                }.onFailure {
                    dest?.let(::deleteScratchFile)
                }
            }
            copied.fold(
                onSuccess = { onPhotoCaptured(it) },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            isCapturing = false,
                            errorMessage = err.message ?: "Unable to import selected image."
                        )
                    }
                }
            )
        }
    }

    private fun loadRawPreviewAndApplyFilter(
        rawFile: File,
        autoCropOnCapture: Boolean,
        fallbackLiveCorners: ScanCorners?,
        fallbackLiveCornersAspectRatio: Float = 0f
    ) {
        filterJob?.cancel()
        filterJob = viewModelScope.launch {
            val loaded = scanProcessor.loadPreviewBitmap(rawFile)
            if (loaded == null) {
                deleteScratchFile(rawFile)
                activeRawFile = null
                _uiState.update {
                    it.copy(
                        isProcessingPage = false,
                        isAutoCroppedPreview = false,
                        stage = ScannerStage.CAPTURE,
                        autoCropNotice = null,
                        errorMessage = "Unable to decode captured photo. Please retake."
                    )
                }
                return@launch
            }
            basePreviewUnfiltered = loaded

            if (autoCropOnCapture) {
                val capturedAspect = if (loaded.height > 0) loaded.width.toFloat() / loaded.height.toFloat() else 0f
                val aspectMatches = fallbackLiveCornersAspectRatio.isFinite() &&
                    fallbackLiveCornersAspectRatio > 0f &&
                    capturedAspect.isFinite() &&
                    capturedAspect > 0f &&
                    abs(fallbackLiveCornersAspectRatio - capturedAspect) / capturedAspect <= LIVE_ASPECT_TOLERANCE
                val detected = withContext(Dispatchers.Default) {
                    DocumentEdgeDetector.detectDocumentCorners(
                        bitmap = loaded,
                        maxAnalysisEdge = DocumentEdgeDetector.DEFAULT_CAPTURE_MAX_EDGE
                    )
                } ?: if (aspectMatches) {
                    fallbackLiveCorners?.clamped()?.takeIf { it.isValidConvexQuad() }
                } else {
                    null
                }

                if (detected != null && detected.isValidConvexQuad()) {
                    val cropped = withContext(Dispatchers.Default) {
                        DocumentScanProcessor.perspectiveCrop(loaded, detected)
                    }
                    croppedPreviewUnfiltered = cropped
                    val filtered = scanProcessor.renderFilteredPreview(cropped, _uiState.value.selectedFilter)
                    _uiState.update {
                        it.copy(
                            isProcessingPage = false,
                            isAutoCroppedPreview = true,
                            cropCorners = detected,
                            activeRawBitmap = cropped,
                            filteredPreviewBitmap = filtered,
                            autoCropNotice = null
                        )
                    }
                    return@launch
                }

                // Auto-detection found no clear rectangle: fall back cleanly to Manual Crop with hint.
                croppedPreviewUnfiltered = null
                val filtered = scanProcessor.renderFilteredPreview(loaded, _uiState.value.selectedFilter)
                _uiState.update {
                    it.copy(
                        isProcessingPage = false,
                        isAutoCroppedPreview = false,
                        cropCorners = ScanCorners.FULL,
                        activeRawBitmap = loaded,
                        filteredPreviewBitmap = filtered,
                        autoCropNotice = NO_EDGES_NOTICE
                    )
                }
                return@launch
            }

            croppedPreviewUnfiltered = null
            val filtered = scanProcessor.renderFilteredPreview(loaded, _uiState.value.selectedFilter)
            _uiState.update {
                it.copy(
                    isProcessingPage = false,
                    isAutoCroppedPreview = false,
                    cropCorners = ScanCorners.FULL,
                    activeRawBitmap = loaded,
                    filteredPreviewBitmap = filtered,
                    autoCropNotice = null
                )
            }
        }
    }

    fun adjustCropManually() {
        val base = basePreviewUnfiltered ?: return
        filterJob?.cancel()
        croppedPreviewUnfiltered = null
        filterJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isAutoCroppedPreview = false,
                    activeRawBitmap = base,
                    autoCropNotice = null
                )
            }
            val filtered = scanProcessor.renderFilteredPreview(base, _uiState.value.selectedFilter)
            _uiState.update { it.copy(filteredPreviewBitmap = filtered) }
        }
    }

    fun autoDetectCurrentPage() {
        val base = basePreviewUnfiltered ?: return
        if (_uiState.value.isProcessingPage) return
        filterJob?.cancel()
        filterJob = viewModelScope.launch {
            _uiState.update { it.copy(isProcessingPage = true, autoCropNotice = null) }
            val detected = withContext(Dispatchers.Default) {
                DocumentEdgeDetector.detectDocumentCorners(
                    bitmap = base,
                    maxAnalysisEdge = DocumentEdgeDetector.DEFAULT_CAPTURE_MAX_EDGE
                )
            }
            if (detected != null && detected.isValidConvexQuad()) {
                _uiState.update {
                    it.copy(
                        isProcessingPage = false,
                        cropCorners = detected,
                        autoCropNotice = null
                    )
                }
            } else {
                _uiState.update {
                    it.copy(
                        isProcessingPage = false,
                        autoCropNotice = NO_EDGES_NOTICE
                    )
                }
            }
        }
    }

    fun updateCorners(corners: ScanCorners) {
        _uiState.update { it.copy(cropCorners = corners.clamped()) }
    }

    fun selectFilter(filter: ScanFilter) {
        _uiState.update { it.copy(selectedFilter = filter) }
        val base = (if (_uiState.value.isAutoCroppedPreview) croppedPreviewUnfiltered else null)
            ?: basePreviewUnfiltered
            ?: return
        filterJob?.cancel()
        filterJob = viewModelScope.launch {
            val filtered = scanProcessor.renderFilteredPreview(base, filter)
            _uiState.update { it.copy(filteredPreviewBitmap = filtered) }
        }
    }

    fun rotateCropImage90() {
        val base = basePreviewUnfiltered ?: return
        val activeCropped = if (_uiState.value.isAutoCroppedPreview) croppedPreviewUnfiltered else null
        filterJob?.cancel()
        filterJob = viewModelScope.launch {
            val rotatedBase = withContext(ioDispatcher) { DocumentScanProcessor.rotate90(base) }
            val rotatedCropped = activeCropped?.let { cropped ->
                withContext(ioDispatcher) { DocumentScanProcessor.rotate90(cropped) }
            }
            basePreviewUnfiltered = rotatedBase
            croppedPreviewUnfiltered = rotatedCropped
            val nextCorners = _uiState.value.cropCorners.rotatedClockwise90()
            val nextRotationSteps = (_uiState.value.rotationSteps + 1) % 4
            val previewSource = rotatedCropped ?: rotatedBase
            val filtered = scanProcessor.renderFilteredPreview(previewSource, _uiState.value.selectedFilter)
            _uiState.update {
                it.copy(
                    activeRawBitmap = previewSource,
                    filteredPreviewBitmap = filtered,
                    cropCorners = nextCorners,
                    rotationSteps = nextRotationSteps
                )
            }
        }
    }

    fun retakeCurrentPage() {
        filterJob?.cancel()
        activeRawFile?.let(::deleteScratchFile)
        activeRawFile = null
        basePreviewUnfiltered = null
        croppedPreviewUnfiltered = null
        lastLiveCorners = null
        lastLiveCornersAspectRatio = 0f
        lastLiveCornersTimestampMs = 0L
        _uiState.update {
            it.copy(
                stage = ScannerStage.CAPTURE,
                activeRawBitmap = null,
                filteredPreviewBitmap = null,
                liveDetectedCorners = null,
                isAutoCroppedPreview = false,
                isProcessingPage = false,
                autoCropNotice = null,
                errorMessage = null
            )
        }
    }

    fun keepCurrentPage() {
        val rawFile = activeRawFile ?: return
        val state = _uiState.value
        if (state.isProcessingPage) return
        if (state.scannedPages.size >= MAX_SCANNED_PAGES) {
            deleteScratchFile(rawFile)
            activeRawFile = null
            basePreviewUnfiltered = null
            croppedPreviewUnfiltered = null
            lastLiveCorners = null
            lastLiveCornersAspectRatio = 0f
            lastLiveCornersTimestampMs = 0L
            _uiState.update {
                it.copy(
                    stage = ScannerStage.REVIEW,
                    activeRawBitmap = null,
                    filteredPreviewBitmap = null,
                    isAutoCroppedPreview = false,
                    autoCropNotice = null,
                    errorMessage = MAX_PAGES_ERROR
                )
            }
            return
        }

        processJob?.cancel()
        processJob = viewModelScope.launch {
            _uiState.update { it.copy(isProcessingPage = true, errorMessage = null) }
            val processedFile = File(workTempDir, "scan_page_${UUID.randomUUID()}.jpg")
            fileStorageHelper.registerActiveTempPath(processedFile)
            trackedScratchFiles.add(processedFile)

            val result = scanProcessor.processAndSavePage(
                rawFile = rawFile,
                corners = state.cropCorners,
                filter = state.selectedFilter,
                rotationSteps = state.rotationSteps,
                outputFile = processedFile
            )

            result.fold(
                onSuccess = { savedPageFile ->
                    val thumb = scanProcessor.loadPreviewBitmap(savedPageFile, maxDimension = 480)
                    deleteScratchFile(rawFile)
                    activeRawFile = null
                    basePreviewUnfiltered = null
                    croppedPreviewUnfiltered = null
                    lastLiveCorners = null
                    lastLiveCornersAspectRatio = 0f
                    lastLiveCornersTimestampMs = 0L

                    val newItem = ScannedPageItem(
                        id = UUID.randomUUID().toString(),
                        file = savedPageFile,
                        thumbnail = thumb
                    )
                    _uiState.update { current ->
                        current.copy(
                            stage = ScannerStage.CAPTURE,
                            isProcessingPage = false,
                            isAutoCroppedPreview = false,
                            activeRawBitmap = null,
                            filteredPreviewBitmap = null,
                            liveDetectedCorners = null,
                            autoCropNotice = null,
                            scannedPages = current.scannedPages + newItem,
                            errorMessage = null
                        )
                    }
                },
                onFailure = { err ->
                    deleteScratchFile(processedFile)
                    _uiState.update {
                        it.copy(
                            isProcessingPage = false,
                            errorMessage = err.message ?: "Failed to process scanned page."
                        )
                    }
                }
            )
        }
    }

    fun openReviewStage() {
        if (_uiState.value.scannedPages.isEmpty()) return
        _uiState.update { it.copy(stage = ScannerStage.REVIEW, errorMessage = null) }
    }

    fun openCaptureStage() {
        _uiState.update { it.copy(stage = ScannerStage.CAPTURE, errorMessage = null) }
    }

    fun movePage(fromIndex: Int, toIndex: Int) {
        _uiState.update { state ->
            val list = state.scannedPages.toMutableList()
            if (fromIndex !in list.indices || toIndex !in list.indices || fromIndex == toIndex) {
                return@update state
            }
            val item = list.removeAt(fromIndex)
            list.add(toIndex, item)
            state.copy(scannedPages = list)
        }
    }

    fun deleteScannedPage(pageId: String) {
        val currentPages = _uiState.value.scannedPages
        val target = currentPages.firstOrNull { it.id == pageId } ?: return
        deleteScratchFile(target.file)
        val updated = currentPages.filterNot { it.id == pageId }
        _uiState.update {
            it.copy(
                scannedPages = updated,
                stage = if (updated.isEmpty()) ScannerStage.CAPTURE else it.stage
            )
        }
    }

    fun selectQuality(quality: ScanQuality) {
        _uiState.update { it.copy(scanQuality = quality) }
    }

    fun updateOutputFileName(name: String) {
        _uiState.update { it.copy(outputFileName = name) }
    }

    fun saveScannedPdf() {
        val state = _uiState.value
        if (state.scannedPages.isEmpty() || state.progressPercent != null) return
        val outputName = state.outputFileName.trim().ifBlank {
            DocumentScanProcessor.defaultScanFileName()
        }

        saveJob?.cancel()
        saveJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    errorMessage = null,
                    progressPercent = 5,
                    progressMessage = "Building scanned PDF..."
                )
            }
            try {
                scanProcessor.saveScannedPdf(
                    pageFiles = state.scannedPages.map { it.file },
                    outputFileName = outputName,
                    highQuality = state.scanQuality.isHighQuality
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
                            val pageCount = state.scannedPages.size
                            recentFilesRepository.recordExportedPdf(
                                uri = result.data,
                                toolUsed = "Scanned",
                                fallbackName = outputName
                            )
                            withContext(NonCancellable + ioDispatcher) {
                                cleanupAllScratchFiles()
                            }
                            basePreviewUnfiltered = null
                            _uiState.update {
                                it.copy(
                                    activeRawBitmap = null,
                                    filteredPreviewBitmap = null,
                                    scannedPages = emptyList(),
                                    progressPercent = null,
                                    progressMessage = "",
                                    successOutputUri = result.data,
                                    successSummary = "Saved $pageCount scanned page(s) to Downloads/OmniPDF/$outputName."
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

    fun cancelSave() {
        saveJob?.cancel()
        saveJob = null
        _uiState.update { it.copy(progressPercent = null, progressMessage = "") }
    }

    fun dismissError() {
        _uiState.update { it.copy(errorMessage = null) }
    }

    fun dismissSuccess() {
        _uiState.update { it.copy(successOutputUri = null, successSummary = "") }
    }

    private fun deleteScratchFile(file: File) {
        trackedScratchFiles.remove(file)
        fileStorageHelper.unregisterActiveTempPath(file)
        runCatching { file.delete() }
    }

    private fun cleanupAllScratchFiles() {
        activeRawFile?.let {
            fileStorageHelper.unregisterActiveTempPath(it)
            runCatching { it.delete() }
        }
        activeRawFile = null
        trackedScratchFiles.toList().forEach {
            fileStorageHelper.unregisterActiveTempPath(it)
            runCatching { it.delete() }
        }
        trackedScratchFiles.clear()
        // Also sweep any orphaned scan_* files left in work_temp from interrupted sessions.
        runCatching {
            File(context.cacheDir, "work_temp").listFiles()?.forEach { child ->
                if (child.name.startsWith("scan_")) {
                    child.delete()
                }
            }
        }
    }

    override fun onCleared() {
        filterJob?.cancel()
        processJob?.cancel()
        saveJob?.cancel()
        basePreviewUnfiltered = null
        croppedPreviewUnfiltered = null
        lastLiveCorners = null
        lastLiveCornersAspectRatio = 0f
        lastLiveCornersTimestampMs = 0L
        cleanupAllScratchFiles()
        _uiState.update {
            it.copy(
                activeRawBitmap = null,
                filteredPreviewBitmap = null,
                scannedPages = emptyList()
            )
        }
        super.onCleared()
    }

    companion object {
        const val MAX_IMPORT_IMAGE_BYTES = 50L * 1024L * 1024L
        const val MAX_SCANNED_PAGES = ImageToPdfEngine.MAX_IMAGES_BATCH
        const val LIVE_CORNERS_FRESH_MS = 1_500L
        const val LIVE_ASPECT_TOLERANCE = 0.08f
        const val NO_EDGES_NOTICE = "No page edges detected — adjust manually"
        private const val MAX_PAGES_ERROR =
            "Maximum $MAX_SCANNED_PAGES scanned pages reached. Save or remove a page first."
    }
}
