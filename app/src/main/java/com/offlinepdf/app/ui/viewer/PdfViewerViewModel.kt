package com.offlinepdf.app.ui.viewer

import android.content.ComponentCallbacks2
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.LruCache
import androidx.annotation.VisibleForTesting
import androidx.core.graphics.createBitmap
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.offlinepdf.app.OfflinePdfApp
import com.offlinepdf.app.data.engine.NativePdfRenderEngine
import com.offlinepdf.app.data.engine.NormalizedRect
import com.offlinepdf.app.data.engine.PdfAnnotationEngine
import com.offlinepdf.app.data.engine.PdfOutlineEngine
import com.offlinepdf.app.data.engine.PdfOutlineNode
import com.offlinepdf.app.data.engine.PdfRedactionEngine
import com.offlinepdf.app.data.engine.PdfSearchMatch
import com.offlinepdf.app.data.engine.PdfSecurityEngine
import com.offlinepdf.app.data.engine.PdfSignatureEngine
import com.offlinepdf.app.data.engine.PdfTextSearchEngine
import com.offlinepdf.app.data.local.AppLockPreferences
import com.offlinepdf.app.data.local.BookmarkDao
import com.offlinepdf.app.data.local.BookmarkEntity
import com.offlinepdf.app.data.local.ThemePreferences
import com.offlinepdf.app.data.repository.FileStorageHelper
import com.offlinepdf.app.data.security.FileIntegrityHelper
import com.offlinepdf.app.data.security.SecureClipboardHelper
import com.offlinepdf.app.data.security.SignatureVaultManager
import com.offlinepdf.app.di.IoDispatcher
import dagger.hilt.android.qualifiers.ApplicationContext
import com.offlinepdf.app.domain.model.AnnotationHistoryState
import com.offlinepdf.app.domain.model.AnnotationTool
import com.offlinepdf.app.domain.model.NormalizedPoint
import com.offlinepdf.app.domain.model.PdfAnnotation
import com.offlinepdf.app.domain.model.PlacedSignature
import com.offlinepdf.app.domain.model.RedactionBox
import com.offlinepdf.app.domain.model.RedactionHistoryState
import com.offlinepdf.app.domain.model.SavedSignature
import com.offlinepdf.app.domain.model.SignatureHistoryState
import com.offlinepdf.app.domain.model.WorkResult
import com.offlinepdf.app.domain.repository.RecentFilesRepository
import com.offlinepdf.app.domain.usecase.InspectPdfUseCase
import com.offlinepdf.app.ui.navigation.AppRoutes
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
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
import kotlin.math.sqrt

data class PdfViewerUiState(
    val documentUri: Uri? = null,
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
    val pageAspectRatios: Map<Int, Float> = emptyMap(),
    val isAnnotationMode: Boolean = false,
    val activeTool: AnnotationTool = AnnotationTool.PEN,
    val penColorArgb: Int = DEFAULT_PEN_COLOR,
    val highlighterColorArgb: Int = DEFAULT_HIGHLIGHTER_COLOR,
    val textColorArgb: Int = DEFAULT_TEXT_COLOR,
    val penStrokeWidthDp: Float = 4f,
    val highlighterStrokeWidthDp: Float = 22f,
    val textFontSizeSp: Float = 16f,
    val annotations: List<PdfAnnotation> = emptyList(),
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    val isSaving: Boolean = false,
    val saveProgressPercent: Int = 0,
    val saveStatusMessage: String? = null,
    val saveErrorMessage: String? = null,
    val savedDocumentUri: Uri? = null,
    val savedDocumentName: String? = null,
    val savedDocumentTitle: String = "Edited PDF Saved",
    val isSearchBarOpen: Boolean = false,
    val searchQuery: String = "",
    val isSearching: Boolean = false,
    val searchMatches: List<PdfSearchMatch> = emptyList(),
    val activeMatchIndex: Int = 0,
    val hasAnySearchableText: Boolean = true,
    val activeMatchScrollRequest: Pair<Int, Long>? = null,
    val isExtractSheetVisible: Boolean = false,
    val isExtractingText: Boolean = false,
    val extractedPageText: String = "",
    val extractedPageIndex: Int = 0,
    val autoClearClipboardEnabled: Boolean = true,
    val outlineNodes: List<PdfOutlineNode> = emptyList(),
    val isLoadingOutline: Boolean = false,
    val bookmarks: List<BookmarkEntity> = emptyList(),
    val bookmarkedPages: Set<Int> = emptySet(),
    val isContentsSheetVisible: Boolean = false,
    val activeContentsTab: Int = 0,
    val isRedactMode: Boolean = false,
    val redactionBoxes: List<RedactionBox> = emptyList(),
    val canUndoRedaction: Boolean = false,
    val canRedoRedaction: Boolean = false,
    val isSignMode: Boolean = false,
    val savedSignatures: List<SavedSignature> = emptyList(),
    val signatureBitmaps: Map<String, Bitmap> = emptyMap(),
    val placedSignatures: List<PlacedSignature> = emptyList(),
    val selectedPlacedSignatureId: String? = null,
    val canUndoSignature: Boolean = false,
    val canRedoSignature: Boolean = false,
    val isSignaturePadVisible: Boolean = false,
    val isSavingSignatureToVault: Boolean = false,
    val signaturePadError: String? = null,
    val keepScreenOn: Boolean = false,
    val horizontalPageMode: Boolean = false,
    val isIntegrityDialogVisible: Boolean = false,
    val integritySha256Hex: String? = null,
    val isComputingIntegrityHash: Boolean = false,
    val integrityHashError: String? = null
) {
    val activeColorArgb: Int
        get() = when (activeTool) {
            AnnotationTool.PEN -> penColorArgb
            AnnotationTool.HIGHLIGHTER -> highlighterColorArgb
            AnnotationTool.TEXT -> textColorArgb
            AnnotationTool.ERASER -> penColorArgb
        }

    companion object {
        const val DEFAULT_PEN_COLOR = 0xFF111113.toInt()
        const val DEFAULT_HIGHLIGHTER_COLOR = 0xFFFFEB3B.toInt()
        const val DEFAULT_TEXT_COLOR = 0xFF111113.toInt()
    }
}

@HiltViewModel
class PdfViewerViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val inspectPdfUseCase: InspectPdfUseCase,
    private val pdfSecurityEngine: PdfSecurityEngine,
    private val pdfAnnotationEngine: PdfAnnotationEngine,
    private val pdfRedactionEngine: PdfRedactionEngine,
    private val pdfSignatureEngine: PdfSignatureEngine,
    private val signatureVaultManager: SignatureVaultManager,
    private val pdfTextSearchEngine: PdfTextSearchEngine,
    private val pdfOutlineEngine: PdfOutlineEngine,
    private val bookmarkDao: BookmarkDao,
    private val secureClipboardHelper: SecureClipboardHelper,
    private val appLockPreferences: AppLockPreferences,
    private val themePreferences: ThemePreferences,
    private val fileStorageHelper: FileStorageHelper,
    private val recentFilesRepository: RecentFilesRepository,
    @param:ApplicationContext private val context: Context,
    @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher
) : ViewModel() {

    private val _uiState = MutableStateFlow(PdfViewerUiState())
    val uiState: StateFlow<PdfViewerUiState> = _uiState.asStateFlow()

    private val _snackbarMessages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val snackbarMessages: SharedFlow<String> = _snackbarMessages.asSharedFlow()

    private data class CachedPageBitmap(
        val bitmap: Bitmap,
        val renderedWidthPx: Int
    )

    enum class ZoomRenderBucket(val multiplier: Float) {
        BASE(1.0f),
        MEDIUM(2.0f),
        HIGH(2.8f)
    }

    data class ZoomBitmapKey(
        val pageIndex: Int,
        val bucket: ZoomRenderBucket
    )

    private val memoryClassKb = (fileStorageHelper.getAppMemoryClassBytes() / 1024L)
        .toInt()
        .coerceAtLeast(16 * 1024)
    private val maxHeapKb = (Runtime.getRuntime().maxMemory() / 1024L)
        .toInt()
        .coerceAtLeast(1024)
    private val cacheSizeKb = minOf(memoryClassKb / 6, maxHeapKb / 4).coerceAtLeast(4096)
    private val maxSingleBaseBitmapBytes = minOf(
        (cacheSizeKb.toLong() * 1024L) / 2L,
        MAX_BASE_BITMAP_BYTES
    )
    // Base-resolution (1x) pages only. Never recycle inside entryRemoved because Compose may
    // still draw a frame referencing an evicted bitmap; let GC reclaim it safely.
    private val bitmapCache = object : LruCache<Int, CachedPageBitmap>(cacheSizeKb) {
        override fun sizeOf(key: Int, value: CachedPageBitmap): Int {
            return (value.bitmap.allocationByteCount / 1024).coerceAtLeast(1)
        }
    }

    // Dedicated single-entry high-res slot so zoomed bitmaps never thrash the base LruCache.
    @Volatile
    private var activeZoomedPage: Pair<ZoomBitmapKey, Bitmap>? = null

    @Volatile
    private var activeZoomRequestKey: ZoomBitmapKey? = null

    private val renderMutex = Mutex()
    private val activeRenderJobs = ConcurrentHashMap<Int, Job>()
    private val activeRenderWidths = ConcurrentHashMap<Int, Int>()
    private val activeRenderIsPrefetch = ConcurrentHashMap<Int, Boolean>()
    private var zoomRenderJob: Job? = null
    private var prefetchJob: Job? = null

    @Volatile
    private var lastBaseRenderWidthPx: Int = 0

    private var documentUri: Uri? = null
    private var documentSizeBytes: Long = 0L
    private var unlockedPassword: String? = null
    private var tempPdfFile: File? = null
    private var parcelFileDescriptor: ParcelFileDescriptor? = null
    private var pdfRenderer: PdfRenderer? = null
    private var openJob: Job? = null
    private var saveJob: Job? = null
    private var searchJob: Job? = null
    private var extractJob: Job? = null
    private var outlineJob: Job? = null
    private var bookmarksObserveJob: Job? = null
    private var integrityJob: Job? = null
    private var scrollRequestCounter: Long = 0L
    private var pendingStartInRedactMode: Boolean =
        savedStateHandle.get<Boolean>(AppRoutes.VIEWER_ARG_REDACT) ?: false
    private var pendingStartInSignMode: Boolean =
        savedStateHandle.get<Boolean>(AppRoutes.VIEWER_ARG_SIGN) ?: false
    private var annotationHistory = AnnotationHistoryState()
    private var redactionHistory = RedactionHistoryState()
    private var signatureHistory = SignatureHistoryState()

    @Volatile
    private var isCleared = false

    init {
        viewModelScope.launch {
            OfflinePdfApp.trimMemoryEvents.collect { level ->
                handleTrimMemory(level)
            }
        }
        viewModelScope.launch {
            appLockPreferences.autoClearClipboard.collect { enabled ->
                _uiState.update { it.copy(autoClearClipboardEnabled = enabled) }
            }
        }
        viewModelScope.launch {
            themePreferences.keepScreenOn.collect { enabled ->
                _uiState.update { it.copy(keepScreenOn = enabled) }
            }
        }
        viewModelScope.launch {
            themePreferences.horizontalPageMode.collect { enabled ->
                _uiState.update { it.copy(horizontalPageMode = enabled) }
            }
        }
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
        saveJob?.cancel()
        searchJob?.cancel()
        extractJob?.cancel()
        outlineJob?.cancel()
        integrityJob?.cancel()
        observeBookmarksForDocument(uri.toString())
        unlockedPassword = null
        annotationHistory = AnnotationHistoryState()
        redactionHistory = RedactionHistoryState()
        signatureHistory = SignatureHistoryState()
        openJob = viewModelScope.launch {
            closeSessionAsync()
            _uiState.update {
                PdfViewerUiState(
                    documentUri = uri,
                    fileName = "Loading...",
                    isLoading = true,
                    isNightMode = it.isNightMode,
                    autoClearClipboardEnabled = it.autoClearClipboardEnabled,
                    keepScreenOn = it.keepScreenOn,
                    horizontalPageMode = it.horizontalPageMode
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
                    unlockedPassword = password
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

    fun toggleKeepScreenOn() {
        val next = !_uiState.value.keepScreenOn
        viewModelScope.launch {
            themePreferences.setKeepScreenOn(next)
        }
    }

    fun toggleHorizontalPageMode() {
        val next = !_uiState.value.horizontalPageMode
        viewModelScope.launch {
            themePreferences.setHorizontalPageMode(next)
        }
    }

    fun openIntegrityDialog() {
        val uri = documentUri ?: return
        integrityJob?.cancel()
        _uiState.update {
            it.copy(
                isIntegrityDialogVisible = true,
                isComputingIntegrityHash = true,
                integritySha256Hex = null,
                integrityHashError = null
            )
        }
        integrityJob = viewModelScope.launch {
            val result = FileIntegrityHelper.computeSha256(context, uri)
            result.fold(
                onSuccess = { hex ->
                    _uiState.update {
                        it.copy(
                            integritySha256Hex = hex,
                            isComputingIntegrityHash = false,
                            integrityHashError = null
                        )
                    }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            integritySha256Hex = null,
                            isComputingIntegrityHash = false,
                            integrityHashError = err.message ?: "Unable to compute SHA-256 hash."
                        )
                    }
                }
            )
        }
    }

    fun dismissIntegrityDialog() {
        integrityJob?.cancel()
        integrityJob = null
        _uiState.update {
            it.copy(
                isIntegrityDialogVisible = false,
                isComputingIntegrityHash = false
            )
        }
    }

    fun toggleAnnotationMode() {
        _uiState.update {
            val next = !it.isAnnotationMode
            it.copy(
                isAnnotationMode = next,
                isRedactMode = if (next) false else it.isRedactMode,
                isSignMode = if (next) false else it.isSignMode,
                selectedPlacedSignatureId = if (next) null else it.selectedPlacedSignatureId
            )
        }
    }

    fun toggleRedactMode() {
        _uiState.update {
            val next = !it.isRedactMode
            it.copy(
                isRedactMode = next,
                isAnnotationMode = if (next) false else it.isAnnotationMode,
                isSignMode = if (next) false else it.isSignMode,
                isSearchBarOpen = if (next) false else it.isSearchBarOpen,
                selectedPlacedSignatureId = if (next) null else it.selectedPlacedSignatureId
            )
        }
    }

    fun toggleSignMode() {
        val enteringSignMode = !_uiState.value.isSignMode
        _uiState.update {
            it.copy(
                isSignMode = enteringSignMode,
                isAnnotationMode = if (enteringSignMode) false else it.isAnnotationMode,
                isRedactMode = if (enteringSignMode) false else it.isRedactMode,
                isSearchBarOpen = if (enteringSignMode) false else it.isSearchBarOpen,
                selectedPlacedSignatureId = if (enteringSignMode) it.selectedPlacedSignatureId else null
            )
        }
        if (enteringSignMode) {
            loadSavedSignatures()
        }
    }

    private fun loadSavedSignatures() {
        viewModelScope.launch {
            val list = signatureVaultManager.listSignatures()
            val bitmaps = mutableMapOf<String, Bitmap>()
            for (sig in list) {
                val existing = _uiState.value.signatureBitmaps[sig.id]
                val loaded = if (existing != null && !existing.isRecycled) {
                    existing
                } else {
                    signatureVaultManager.loadSignatureBitmap(sig.id)
                }
                if (loaded != null) {
                    bitmaps[sig.id] = loaded
                }
            }
            _uiState.update {
                it.copy(
                    savedSignatures = list,
                    signatureBitmaps = bitmaps
                )
            }
        }
    }

    fun openSignaturePad() {
        _uiState.update {
            it.copy(
                isSignaturePadVisible = true,
                signaturePadError = null
            )
        }
    }

    fun dismissSignaturePad() {
        if (_uiState.value.isSavingSignatureToVault) return
        _uiState.update {
            it.copy(
                isSignaturePadVisible = false,
                signaturePadError = null
            )
        }
    }

    fun saveSignatureToVault(label: String, bitmap: Bitmap) {
        if (_uiState.value.isSavingSignatureToVault) return
        viewModelScope.launch {
            _uiState.update { it.copy(isSavingSignatureToVault = true, signaturePadError = null) }
            val result = signatureVaultManager.saveSignature(label, bitmap)
            result.fold(
                onSuccess = { saved ->
                    val decoded = signatureVaultManager.loadSignatureBitmap(saved.id)
                    _uiState.update { state ->
                        val nextBitmaps = if (decoded != null) {
                            state.signatureBitmaps + (saved.id to decoded)
                        } else {
                            state.signatureBitmaps
                        }
                        state.copy(
                            isSavingSignatureToVault = false,
                            isSignaturePadVisible = false,
                            signaturePadError = null,
                            savedSignatures = listOf(saved) + state.savedSignatures.filterNot { it.id == saved.id },
                            signatureBitmaps = nextBitmaps
                        )
                    }
                    _snackbarMessages.tryEmit("Saved \"${saved.label}\" to Vault")
                },
                onFailure = { error ->
                    _uiState.update {
                        it.copy(
                            isSavingSignatureToVault = false,
                            signaturePadError = error.message ?: "Failed to save signature."
                        )
                    }
                }
            )
        }
    }

    fun deleteSavedSignature(signature: SavedSignature) {
        viewModelScope.launch {
            val deleted = signatureVaultManager.deleteSignature(signature.id)
            if (deleted) {
                val nextHistory = signatureHistory.removeBySignatureVaultId(signature.id)
                signatureHistory = nextHistory
                _uiState.update { state ->
                    val removedSelected = state.selectedPlacedSignatureId != null &&
                        nextHistory.signatures.none { it.id == state.selectedPlacedSignatureId }
                    state.copy(
                        savedSignatures = state.savedSignatures.filterNot { it.id == signature.id },
                        signatureBitmaps = state.signatureBitmaps - signature.id,
                        placedSignatures = nextHistory.signatures,
                        canUndoSignature = nextHistory.canUndo,
                        canRedoSignature = nextHistory.canRedo,
                        selectedPlacedSignatureId = if (removedSelected) null else state.selectedPlacedSignatureId
                    )
                }
                _snackbarMessages.tryEmit("Removed \"${signature.label}\"")
            }
        }
    }

    fun placeSavedSignature(signature: SavedSignature) {
        val state = _uiState.value
        if (state.pageCount <= 0) return
        val pageIndex = state.currentPage.coerceIn(0, state.pageCount - 1)
        val pageAspectRatio = (state.pageAspectRatios[pageIndex] ?: DEFAULT_PAGE_ASPECT_RATIO)
            .coerceIn(0.4f, 2.5f)
        val sigAspectRatio = signature.aspectRatio.coerceIn(0.1f, 10f)

        var widthNorm = 0.42f
        var heightNorm = widthNorm * (pageAspectRatio / sigAspectRatio)
        if (heightNorm > 0.35f) {
            heightNorm = 0.35f
            widthNorm = (heightNorm * (sigAspectRatio / pageAspectRatio)).coerceIn(0.10f, 0.85f)
        }
        val left = ((1f - widthNorm) / 2f).coerceIn(0f, (1f - widthNorm).coerceAtLeast(0f))
        val top = ((1f - heightNorm) / 2f).coerceIn(0f, (1f - heightNorm).coerceAtLeast(0f))

        val placed = PlacedSignature(
            pageIndex = pageIndex,
            signatureId = signature.id,
            normalizedLeft = left,
            normalizedTop = top,
            normalizedWidth = widthNorm,
            normalizedHeight = heightNorm
        )
        applySignatureHistory(signatureHistory.addSignature(placed), selectedId = placed.id)
    }

    fun selectPlacedSignature(id: String?) {
        _uiState.update { it.copy(selectedPlacedSignatureId = id) }
    }

    fun updatePlacedSignature(
        id: String,
        left: Float,
        top: Float,
        width: Float,
        height: Float
    ) {
        val existing = signatureHistory.signatures.firstOrNull { it.id == id } ?: return
        val clampedW = width.coerceIn(0.08f, 1f)
        val clampedH = height.coerceIn(0.02f, 1f)
        val clampedL = left.coerceIn(0f, (1f - clampedW).coerceAtLeast(0f))
        val clampedT = top.coerceIn(0f, (1f - clampedH).coerceAtLeast(0f))
        val updated = existing.copy(
            normalizedLeft = clampedL,
            normalizedTop = clampedT,
            normalizedWidth = clampedW,
            normalizedHeight = clampedH
        )
        applySignatureHistory(signatureHistory.updateSignature(updated), selectedId = id)
    }

    fun removePlacedSignature(id: String) {
        val next = signatureHistory.removeById(id)
        val selectedId = if (_uiState.value.selectedPlacedSignatureId == id) null else _uiState.value.selectedPlacedSignatureId
        applySignatureHistory(next, selectedId = selectedId)
    }

    fun undoSignature() {
        val next = signatureHistory.undo()
        val selectedId = _uiState.value.selectedPlacedSignatureId?.takeIf { id ->
            next.signatures.any { it.id == id }
        }
        applySignatureHistory(next, selectedId = selectedId)
    }

    fun redoSignature() {
        val next = signatureHistory.redo()
        val selectedId = _uiState.value.selectedPlacedSignatureId?.takeIf { id ->
            next.signatures.any { it.id == id }
        }
        applySignatureHistory(next, selectedId = selectedId)
    }

    fun saveSignedPdf() {
        if (_uiState.value.isSaving) return
        val snapshot = signatureHistory.signatures
        if (snapshot.isEmpty()) {
            _uiState.update { it.copy(saveErrorMessage = "Place at least one signature before saving.") }
            return
        }

        val outputFileName = PdfSignatureEngine.defaultSignedFileName()
        saveJob?.cancel()
        saveJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isSaving = true,
                    saveProgressPercent = 5,
                    saveStatusMessage = "Embedding signatures...",
                    saveErrorMessage = null
                )
            }
            pdfSignatureEngine.signPdf(
                sourcePdfFile = tempPdfFile,
                sourceUri = documentUri,
                password = unlockedPassword,
                placedSignatures = snapshot,
                outputFileName = outputFileName
            ).collect { result ->
                when (result) {
                    is WorkResult.Progress -> {
                        _uiState.update {
                            it.copy(
                                isSaving = true,
                                saveProgressPercent = result.percent,
                                saveStatusMessage = result.message.ifBlank { "Signing PDF..." }
                            )
                        }
                    }

                    is WorkResult.Success -> {
                        val savedUri = result.data
                        recentFilesRepository.recordExportedPdf(
                            uri = savedUri,
                            toolUsed = "Signed",
                            fallbackName = outputFileName
                        )
                        signatureHistory = SignatureHistoryState()
                        _uiState.update {
                            it.copy(
                                isSaving = false,
                                isSignMode = false,
                                placedSignatures = emptyList(),
                                selectedPlacedSignatureId = null,
                                canUndoSignature = false,
                                canRedoSignature = false,
                                saveProgressPercent = 100,
                                saveStatusMessage = null,
                                savedDocumentUri = savedUri,
                                savedDocumentName = outputFileName,
                                savedDocumentTitle = "Signed PDF Saved"
                            )
                        }
                    }

                    is WorkResult.Error -> {
                        _uiState.update {
                            it.copy(
                                isSaving = false,
                                saveStatusMessage = null,
                                saveErrorMessage = result.message
                            )
                        }
                    }
                }
            }
        }
    }

    private fun applySignatureHistory(next: SignatureHistoryState, selectedId: String?) {
        signatureHistory = next
        _uiState.update {
            it.copy(
                placedSignatures = next.signatures,
                selectedPlacedSignatureId = selectedId,
                canUndoSignature = next.canUndo,
                canRedoSignature = next.canRedo
            )
        }
    }

    fun addRedactionBox(pageIndex: Int, rect: NormalizedRect) {
        if (rect.right <= rect.left || rect.bottom <= rect.top) return
        val box = RedactionBox(pageIndex = pageIndex, rect = rect)
        applyRedactionHistory(redactionHistory.addBox(box))
    }

    fun removeRedactionBox(id: String) {
        applyRedactionHistory(redactionHistory.removeBox(id))
    }

    fun clearPageRedactions(pageIndex: Int) {
        applyRedactionHistory(redactionHistory.clearPage(pageIndex))
    }

    fun undoRedaction() {
        applyRedactionHistory(redactionHistory.undo())
    }

    fun redoRedaction() {
        applyRedactionHistory(redactionHistory.redo())
    }

    fun applyRedactions(stripMetadata: Boolean) {
        if (_uiState.value.isSaving) return
        if (redactionHistory.boxes.isEmpty()) {
            _uiState.update { it.copy(saveErrorMessage = "Draw at least one redaction box before applying.") }
            return
        }

        val grouped = redactionHistory.boxes.groupBy({ it.pageIndex }, { it.rect })
        val outputFileName = PdfRedactionEngine.defaultRedactedFileName()
        saveJob?.cancel()
        saveJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isSaving = true,
                    saveProgressPercent = 5,
                    saveStatusMessage = "Flattening redacted pages...",
                    saveErrorMessage = null
                )
            }
            pdfRedactionEngine.redactPdf(
                sourcePdfFile = tempPdfFile,
                sourceUri = documentUri,
                password = unlockedPassword,
                redactionsByPage = grouped,
                stripMetadata = stripMetadata,
                outputFileName = outputFileName
            ).collect { result ->
                when (result) {
                    is WorkResult.Progress -> {
                        _uiState.update {
                            it.copy(
                                isSaving = true,
                                saveProgressPercent = result.percent,
                                saveStatusMessage = result.message ?: "Redacting..."
                            )
                        }
                    }

                    is WorkResult.Success -> {
                        val savedUri = result.data
                        recentFilesRepository.recordExportedPdf(
                            uri = savedUri,
                            toolUsed = "Redacted",
                            fallbackName = outputFileName
                        )
                        redactionHistory = RedactionHistoryState()
                        _uiState.update {
                            it.copy(
                                isSaving = false,
                                isRedactMode = false,
                                redactionBoxes = emptyList(),
                                canUndoRedaction = false,
                                canRedoRedaction = false,
                                saveProgressPercent = 100,
                                saveStatusMessage = null,
                                savedDocumentUri = savedUri,
                                savedDocumentName = outputFileName,
                                savedDocumentTitle = "Redacted PDF Saved"
                            )
                        }
                    }

                    is WorkResult.Error -> {
                        _uiState.update {
                            it.copy(
                                isSaving = false,
                                saveStatusMessage = null,
                                saveErrorMessage = result.message
                            )
                        }
                    }
                }
            }
        }
    }

    private fun applyRedactionHistory(next: RedactionHistoryState) {
        redactionHistory = next
        _uiState.update {
            it.copy(
                redactionBoxes = next.boxes,
                canUndoRedaction = next.canUndo,
                canRedoRedaction = next.canRedo
            )
        }
    }

    fun selectAnnotationTool(tool: AnnotationTool) {
        _uiState.update { it.copy(activeTool = tool) }
    }

    fun setActiveToolColor(colorArgb: Int) {
        val opaqueColor = colorArgb or (0xFF shl 24)
        _uiState.update { state ->
            when (state.activeTool) {
                AnnotationTool.PEN -> state.copy(penColorArgb = opaqueColor)
                AnnotationTool.HIGHLIGHTER -> state.copy(highlighterColorArgb = opaqueColor)
                AnnotationTool.TEXT -> state.copy(textColorArgb = opaqueColor)
                AnnotationTool.ERASER -> state.copy(penColorArgb = opaqueColor)
            }
        }
    }

    fun setPenStrokeWidthDp(widthDp: Float) {
        _uiState.update { it.copy(penStrokeWidthDp = widthDp.coerceIn(1f, 20f)) }
    }

    fun setHighlighterStrokeWidthDp(widthDp: Float) {
        _uiState.update { it.copy(highlighterStrokeWidthDp = widthDp.coerceIn(10f, 36f)) }
    }

    fun setTextFontSizeSp(sizeSp: Float) {
        _uiState.update { it.copy(textFontSizeSp = sizeSp.coerceIn(10f, 36f)) }
    }

    fun addStrokeAnnotation(
        pageIndex: Int,
        points: List<NormalizedPoint>,
        strokeWidthNormalized: Float
    ) {
        if (points.isEmpty()) return
        val state = _uiState.value
        val isHighlighter = state.activeTool == AnnotationTool.HIGHLIGHTER
        val colorArgb = if (isHighlighter) state.highlighterColorArgb else state.penColorArgb
        val stroke = PdfAnnotation.StrokeAnnotation(
            pageIndex = pageIndex,
            points = points,
            colorArgb = colorArgb,
            strokeWidthNormalized = strokeWidthNormalized.coerceIn(0.001f, 0.25f),
            isHighlighter = isHighlighter
        )
        applyHistoryUpdate(annotationHistory.addAnnotation(stroke))
    }

    fun addTextAnnotation(
        pageIndex: Int,
        xNormalized: Float,
        yNormalized: Float,
        text: String,
        colorArgb: Int,
        fontSizeSp: Float,
        fontSizeNormalized: Float
    ) {
        if (text.isBlank()) return
        val annotation = PdfAnnotation.TextAnnotation(
            pageIndex = pageIndex,
            xNormalized = xNormalized.coerceIn(0f, 0.95f),
            yNormalized = yNormalized.coerceIn(0f, 0.95f),
            text = text.trimEnd(),
            colorArgb = colorArgb or (0xFF shl 24),
            fontSizeSp = fontSizeSp.coerceIn(10f, 36f),
            fontSizeNormalized = fontSizeNormalized.coerceIn(0.01f, 0.2f)
        )
        applyHistoryUpdate(annotationHistory.addAnnotation(annotation))
    }

    fun updateTextAnnotation(
        id: String,
        text: String,
        colorArgb: Int,
        fontSizeSp: Float,
        fontSizeNormalized: Float
    ) {
        if (text.isBlank()) {
            deleteAnnotation(id)
            return
        }
        val existing = annotationHistory.annotations
            .filterIsInstance<PdfAnnotation.TextAnnotation>()
            .firstOrNull { it.id == id } ?: return
        val updated = existing.copy(
            text = text.trimEnd(),
            colorArgb = colorArgb or (0xFF shl 24),
            fontSizeSp = fontSizeSp.coerceIn(10f, 36f),
            fontSizeNormalized = fontSizeNormalized.coerceIn(0.01f, 0.2f)
        )
        applyHistoryUpdate(annotationHistory.updateAnnotation(updated))
    }

    fun moveTextAnnotation(id: String, xNormalized: Float, yNormalized: Float) {
        val existing = annotationHistory.annotations
            .filterIsInstance<PdfAnnotation.TextAnnotation>()
            .firstOrNull { it.id == id } ?: return
        val clampedX = xNormalized.coerceIn(0f, 0.95f)
        val clampedY = yNormalized.coerceIn(0f, 0.95f)
        if (clampedX == existing.xNormalized && clampedY == existing.yNormalized) return
        applyHistoryUpdate(
            annotationHistory.updateAnnotation(
                existing.copy(xNormalized = clampedX, yNormalized = clampedY)
            )
        )
    }

    fun deleteAnnotation(id: String) {
        applyHistoryUpdate(annotationHistory.removeByIds(setOf(id)))
    }

    fun eraseAnnotationsByIds(ids: Set<String>) {
        if (ids.isEmpty()) return
        applyHistoryUpdate(annotationHistory.removeByIds(ids))
    }

    fun undoAnnotation() {
        applyHistoryUpdate(annotationHistory.undo())
    }

    fun redoAnnotation() {
        applyHistoryUpdate(annotationHistory.redo())
    }

    fun saveAnnotatedPdf() {
        if (_uiState.value.isSaving) return
        if (annotationHistory.annotations.isEmpty()) {
            _uiState.update { it.copy(saveErrorMessage = "Add at least one annotation before saving.") }
            return
        }

        val outputFileName = PdfAnnotationEngine.defaultEditedFileName()
        val snapshot = annotationHistory.annotations
        saveJob?.cancel()
        saveJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isSaving = true,
                    saveProgressPercent = 5,
                    saveStatusMessage = "Saving edited PDF...",
                    saveErrorMessage = null
                )
            }
            pdfAnnotationEngine.saveAnnotatedPdf(
                sourcePdfFile = tempPdfFile,
                sourceUri = documentUri,
                annotations = snapshot,
                outputFileName = outputFileName
            ).collect { result ->
                when (result) {
                    is WorkResult.Progress -> {
                        _uiState.update {
                            it.copy(
                                isSaving = true,
                                saveProgressPercent = result.percent,
                                saveStatusMessage = result.message ?: "Saving..."
                            )
                        }
                    }

                    is WorkResult.Success -> {
                        val savedUri = result.data
                        recentFilesRepository.recordExportedPdf(
                            uri = savedUri,
                            toolUsed = "Annotated",
                            fallbackName = outputFileName
                        )
                        _uiState.update {
                            it.copy(
                                isSaving = false,
                                saveProgressPercent = 100,
                                saveStatusMessage = null,
                                savedDocumentUri = savedUri,
                                savedDocumentName = outputFileName,
                                savedDocumentTitle = "Edited PDF Saved"
                            )
                        }
                    }

                    is WorkResult.Error -> {
                        _uiState.update {
                            it.copy(
                                isSaving = false,
                                saveStatusMessage = null,
                                saveErrorMessage = result.message
                            )
                        }
                    }
                }
            }
        }
    }

    fun cancelSave() {
        saveJob?.cancel()
        saveJob = null
        _uiState.update { it.copy(isSaving = false, saveStatusMessage = null) }
    }

    fun dismissSaveSuccess() {
        _uiState.update { it.copy(savedDocumentUri = null, savedDocumentName = null) }
    }

    fun dismissSaveError() {
        _uiState.update { it.copy(saveErrorMessage = null) }
    }

    fun openSearch() {
        _uiState.update {
            it.copy(
                isSearchBarOpen = true,
                isAnnotationMode = false
            )
        }
    }

    fun closeSearch() {
        searchJob?.cancel()
        searchJob = null
        _uiState.update {
            it.copy(
                isSearchBarOpen = false,
                searchQuery = "",
                isSearching = false,
                searchMatches = emptyList(),
                activeMatchIndex = 0,
                hasAnySearchableText = true
            )
        }
    }

    fun onSearchQueryChanged(query: String) {
        searchJob?.cancel()
        _uiState.update { it.copy(searchQuery = query) }
        if (query.isBlank()) {
            _uiState.update {
                it.copy(
                    isSearching = false,
                    searchMatches = emptyList(),
                    activeMatchIndex = 0,
                    hasAnySearchableText = true
                )
            }
            return
        }

        val currentPdfFile = tempPdfFile
        val currentUri = documentUri
        val currentPassword = unlockedPassword
        searchJob = viewModelScope.launch {
            delay(SEARCH_DEBOUNCE_MS)
            _uiState.update { it.copy(isSearching = true) }
            val result = pdfTextSearchEngine.searchDocument(
                sourcePdfFile = currentPdfFile,
                sourceUri = currentUri,
                password = currentPassword,
                query = query
            )
            val scrollTarget = result.matches.firstOrNull()?.let { match ->
                match.pageIndex to ++scrollRequestCounter
            }
            _uiState.update {
                it.copy(
                    isSearching = false,
                    searchMatches = result.matches,
                    activeMatchIndex = 0,
                    hasAnySearchableText = result.hasAnySearchableText,
                    activeMatchScrollRequest = scrollTarget ?: it.activeMatchScrollRequest
                )
            }
        }
    }

    fun nextSearchMatch() {
        val matches = _uiState.value.searchMatches
        if (matches.isEmpty()) return
        val nextIdx = (_uiState.value.activeMatchIndex + 1) % matches.size
        val targetPage = matches[nextIdx].pageIndex
        _uiState.update {
            it.copy(
                activeMatchIndex = nextIdx,
                activeMatchScrollRequest = targetPage to ++scrollRequestCounter
            )
        }
    }

    fun previousSearchMatch() {
        val matches = _uiState.value.searchMatches
        if (matches.isEmpty()) return
        val prevIdx = (_uiState.value.activeMatchIndex - 1 + matches.size) % matches.size
        val targetPage = matches[prevIdx].pageIndex
        _uiState.update {
            it.copy(
                activeMatchIndex = prevIdx,
                activeMatchScrollRequest = targetPage to ++scrollRequestCounter
            )
        }
    }

    fun openExtractTextSheet() {
        val targetPage = _uiState.value.currentPage
        extractJob?.cancel()
        _uiState.update {
            it.copy(
                isExtractSheetVisible = true,
                isExtractingText = true,
                extractedPageText = "",
                extractedPageIndex = targetPage
            )
        }
        val currentPdfFile = tempPdfFile
        val currentUri = documentUri
        val currentPassword = unlockedPassword
        extractJob = viewModelScope.launch {
            val extracted = pdfTextSearchEngine.extractPageText(
                sourcePdfFile = currentPdfFile,
                sourceUri = currentUri,
                password = currentPassword,
                pageIndex = targetPage
            )
            _uiState.update {
                it.copy(
                    isExtractingText = false,
                    extractedPageText = extracted
                )
            }
        }
    }

    fun dismissExtractTextSheet() {
        extractJob?.cancel()
        extractJob = null
        _uiState.update {
            it.copy(
                isExtractSheetVisible = false,
                isExtractingText = false
            )
        }
    }

    fun copyExtractedPageText() {
        val text = _uiState.value.extractedPageText
        if (text.isBlank()) return
        viewModelScope.launch {
            val autoClearScheduled = secureClipboardHelper.copyText(text)
            _uiState.update { it.copy(isExtractSheetVisible = false) }
            val msg = if (autoClearScheduled) {
                "Copied to clipboard (auto-clears in 45s)"
            } else {
                "Copied to clipboard"
            }
            _snackbarMessages.tryEmit(msg)
        }
    }

    fun toggleCurrentPageBookmark() {
        val docKey = documentUri?.toString() ?: return
        val page = _uiState.value.currentPage
        if (_uiState.value.pageCount <= 0) return

        viewModelScope.launch {
            if (page in _uiState.value.bookmarkedPages) {
                bookmarkDao.deleteByDocumentAndPage(docKey, page)
                _snackbarMessages.tryEmit("Bookmark removed (Page ${page + 1})")
            } else {
                val matchingOutline = _uiState.value.outlineNodes.firstOrNull { it.pageIndex == page }?.title
                val defaultLabel = matchingOutline ?: "Page ${page + 1}"
                bookmarkDao.upsertByDocumentAndPage(
                    BookmarkEntity(
                        documentKey = docKey,
                        pageIndex = page,
                        label = defaultLabel,
                        createdAt = System.currentTimeMillis()
                    )
                )
                _snackbarMessages.tryEmit("Bookmarked Page ${page + 1}")
            }
        }
    }

    fun renameBookmark(id: Long, newLabel: String) {
        val trimmed = newLabel.trim()
        if (trimmed.isEmpty()) return
        viewModelScope.launch {
            bookmarkDao.updateLabel(id, trimmed)
        }
    }

    fun deleteBookmark(id: Long) {
        viewModelScope.launch {
            bookmarkDao.deleteById(id)
        }
    }

    fun openContentsSheet() {
        _uiState.update { it.copy(isContentsSheetVisible = true) }
        if (_uiState.value.outlineNodes.isEmpty() && !_uiState.value.isLoadingOutline) {
            loadOutlineForCurrentDocument()
        }
    }

    fun selectContentsTab(tabIndex: Int) {
        _uiState.update { it.copy(activeContentsTab = tabIndex.coerceIn(0, 1)) }
    }

    fun dismissContentsSheet() {
        _uiState.update { it.copy(isContentsSheetVisible = false) }
    }

    private fun observeBookmarksForDocument(documentKey: String) {
        bookmarksObserveJob?.cancel()
        bookmarksObserveJob = viewModelScope.launch {
            bookmarkDao.observeBookmarks(documentKey).collect { list ->
                _uiState.update { state ->
                    state.copy(
                        bookmarks = list,
                        bookmarkedPages = list.map { it.pageIndex }.toSet()
                    )
                }
            }
        }
    }

    private fun loadOutlineForCurrentDocument() {
        val currentPdfFile = tempPdfFile
        val currentUri = documentUri
        val currentPassword = unlockedPassword
        outlineJob?.cancel()
        outlineJob = viewModelScope.launch {
            _uiState.update { it.copy(isLoadingOutline = true) }
            val nodes = pdfOutlineEngine.extractOutline(
                sourcePdfFile = currentPdfFile,
                sourceUri = currentUri,
                password = currentPassword
            )
            _uiState.update {
                it.copy(
                    outlineNodes = nodes,
                    isLoadingOutline = false
                )
            }
        }
    }

    private fun applyHistoryUpdate(nextHistory: AnnotationHistoryState) {
        annotationHistory = nextHistory
        _uiState.update {
            it.copy(
                annotations = nextHistory.annotations,
                canUndo = nextHistory.canUndo,
                canRedo = nextHistory.canRedo
            )
        }
    }

    fun onCurrentPageChanged(pageIndex: Int) {
        val count = _uiState.value.pageCount
        if (count <= 0) return
        val clamped = pageIndex.coerceIn(0, count - 1)
        if (_uiState.value.currentPage != clamped) {
            _uiState.update { it.copy(currentPage = clamped) }
            cancelStaleRenderJobs(anchorPage = clamped)
            val zoomedPage = activeZoomedPage?.first?.pageIndex
            val requestedPage = activeZoomRequestKey?.pageIndex
            if ((zoomedPage != null && zoomedPage != clamped) ||
                (requestedPage != null && requestedPage != clamped)
            ) {
                clearZoomedPage(notifyUi = zoomedPage != null && zoomedPage != clamped)
            }
            if (lastBaseRenderWidthPx > 0) {
                scheduleAdjacentPrefetch(anchorPage = clamped, targetWidthPx = lastBaseRenderWidthPx)
            }
        }
    }

    /**
     * Handles memory-pressure callbacks from [OfflinePdfApp.onTrimMemory] safely without calling
     * `recycle()` on bitmaps that Compose may still be drawing on screen.
     */
    internal fun handleTrimMemory(level: Int) {
        when {
            level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND ||
                level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL -> {
                prefetchJob?.cancel()
                prefetchJob = null
                clearZoomedPage(notifyUi = false)
                bitmapCache.evictAll()
            }

            level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN ||
                level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> {
                prefetchJob?.cancel()
                prefetchJob = null
                clearZoomedPage(notifyUi = false)
                bitmapCache.trimToSize(cacheSizeKb / 2)
            }
        }
    }

    fun cancelStaleRenderJobs(anchorPage: Int, prefetchRadius: Int = RENDER_PREFETCH_RADIUS) {
        activeRenderJobs.entries.toList().forEach { (page, job) ->
            if (kotlin.math.abs(page - anchorPage) > prefetchRadius) {
                job.cancel()
                if (activeRenderJobs.remove(page, job)) {
                    activeRenderWidths.remove(page)
                    activeRenderIsPrefetch.remove(page)
                }
            }
        }
    }

    private fun scheduleAdjacentPrefetch(anchorPage: Int, targetWidthPx: Int) {
        prefetchJob?.cancel()
        val count = _uiState.value.pageCount
        if (isCleared || count <= 1 || targetWidthPx <= 0) return

        prefetchJob = viewModelScope.launch(ioDispatcher) {
            delay(PREFETCH_SETTLE_DELAY_MS)
            if (isCleared || _uiState.value.currentPage != anchorPage) return@launch
            val neighbors = listOf(anchorPage + 1, anchorPage - 1)
            for (neighbor in neighbors) {
                if (neighbor in 0 until count && getCachedBitmap(neighbor) == null) {
                    requestPageRender(neighbor, targetWidthPx, isPrefetch = true)
                }
            }
        }
    }

    /**
     * Stale-while-revalidate lookup: returns the zoomed bitmap if ready for [pageIndex]
     * (preferring the exact [bucket], falling back to a previous zoomed tier for the same
     * page), otherwise always keeping the cached base (1x) page visible while zooming loads.
     */
    fun getDisplayedBitmap(
        pageIndex: Int,
        bucket: ZoomRenderBucket = ZoomRenderBucket.BASE
    ): Bitmap? {
        val zoomed = activeZoomedPage
        if (bucket != ZoomRenderBucket.BASE &&
            zoomed != null &&
            zoomed.first.pageIndex == pageIndex &&
            !zoomed.second.isRecycled
        ) {
            return zoomed.second
        }
        return getCachedBitmap(pageIndex)
    }

    fun getCachedBitmap(pageIndex: Int): Bitmap? {
        val entry = bitmapCache.get(pageIndex) ?: return null
        return if (entry.bitmap.isRecycled) {
            bitmapCache.remove(pageIndex)
            null
        } else {
            entry.bitmap
        }
    }

    fun clearZoomedPage(notifyUi: Boolean = true) {
        zoomRenderJob?.cancel()
        zoomRenderJob = null
        activeZoomRequestKey = null
        val hadZoomed = activeZoomedPage != null
        activeZoomedPage = null
        if (notifyUi && hadZoomed && !isCleared) {
            _uiState.update { it.copy(renderVersion = it.renderVersion + 1L) }
        }
    }

    @VisibleForTesting
    internal fun putBaseBitmapForTest(pageIndex: Int, bitmap: Bitmap) {
        bitmapCache.put(pageIndex, CachedPageBitmap(bitmap, bitmap.width))
    }

    @VisibleForTesting
    internal fun putZoomedBitmapForTest(
        pageIndex: Int,
        bucket: ZoomRenderBucket,
        bitmap: Bitmap
    ) {
        activeZoomedPage = ZoomBitmapKey(pageIndex, bucket) to bitmap
    }

    @VisibleForTesting
    internal fun hasActiveZoomedPageForTest(): Boolean = activeZoomedPage != null

    @VisibleForTesting
    internal fun cachedBasePageCountForTest(): Int = bitmapCache.size()

    @VisibleForTesting
    internal fun trackRenderJobForTest(pageIndex: Int, job: Job, isPrefetch: Boolean = false) {
        activeRenderJobs[pageIndex] = job
        activeRenderIsPrefetch[pageIndex] = isPrefetch
    }

    @VisibleForTesting
    internal fun activeRenderJobPagesForTest(): Set<Int> = activeRenderJobs.keys.toSet()

    fun requestPageRender(
        pageIndex: Int,
        targetWidthPx: Int,
        isPrefetch: Boolean = false
    ) {
        if (isCleared) return
        if (pageIndex < 0 || pageIndex >= _uiState.value.pageCount) return

        val currentPage = _uiState.value.currentPage
        if (isPrefetch && kotlin.math.abs(pageIndex - currentPage) > RENDER_PREFETCH_RADIUS) {
            return
        }

        val requestedWidth = targetWidthPx.coerceIn(MIN_RENDER_WIDTH_PX, MAX_BASE_RENDER_WIDTH_PX)
        if (!isPrefetch) {
            lastBaseRenderWidthPx = requestedWidth
        }

        val cached = bitmapCache.get(pageIndex)
        if (cached != null &&
            !cached.bitmap.isRecycled &&
            cached.renderedWidthPx >= (requestedWidth * 0.9f).roundToInt()
        ) {
            return
        }

        val activeWidth = activeRenderWidths[pageIndex]
        if (activeRenderJobs[pageIndex]?.isActive == true &&
            activeWidth != null &&
            activeWidth >= (requestedWidth * 0.9f).roundToInt()
        ) {
            if (!isPrefetch) {
                activeRenderIsPrefetch[pageIndex] = false
            }
            return
        }

        // Prioritize the currently visible page over lower-priority queued prefetch jobs.
        if (!isPrefetch && pageIndex == currentPage) {
            activeRenderJobs.entries.toList().forEach { (page, job) ->
                if (page != pageIndex && activeRenderIsPrefetch[page] == true) {
                    job.cancel()
                    if (activeRenderJobs.remove(page, job)) {
                        activeRenderWidths.remove(page)
                        activeRenderIsPrefetch.remove(page)
                    }
                }
            }
        }

        activeRenderJobs[pageIndex]?.cancel()
        activeRenderWidths[pageIndex] = requestedWidth
        activeRenderIsPrefetch[pageIndex] = isPrefetch

        lateinit var renderJob: Job
        renderJob = viewModelScope.launch(ioDispatcher) {
            try {
                val rendered = renderMutex.withLock {
                    coroutineContext.ensureActive()
                    if (isCleared) return@withLock null
                    if (kotlin.math.abs(pageIndex - _uiState.value.currentPage) > RENDER_PREFETCH_RADIUS) {
                        return@withLock null
                    }
                    val renderer = pdfRenderer ?: return@withLock null
                    if (pageIndex >= renderer.pageCount) return@withLock null

                    renderer.openPage(pageIndex).use { page ->
                        val pageW = page.width.coerceAtLeast(1)
                        val pageH = page.height.coerceAtLeast(1)
                        val aspectRatio = pageW.toFloat() / pageH.toFloat()

                        var renderWidth = requestedWidth
                        var renderHeight = (renderWidth / aspectRatio).roundToInt().coerceAtLeast(1)
                        if (renderHeight > MAX_BASE_RENDER_HEIGHT_PX) {
                            renderHeight = MAX_BASE_RENDER_HEIGHT_PX
                            renderWidth = (renderHeight * aspectRatio)
                                .roundToInt()
                                .coerceIn(1, MAX_BASE_RENDER_WIDTH_PX)
                        }
                        // RGB_565 uses 2 bytes per pixel (50% lower resident memory than ARGB_8888).
                        val estimatedBytes = renderWidth.toLong() * renderHeight.toLong() * 2L
                        if (estimatedBytes > maxSingleBaseBitmapBytes && estimatedBytes > 0L) {
                            val scaleDown = sqrt(maxSingleBaseBitmapBytes.toDouble() / estimatedBytes.toDouble())
                            renderWidth = (renderWidth * scaleDown)
                                .roundToInt()
                                .coerceAtLeast(MIN_RENDER_WIDTH_PX.coerceAtMost(renderWidth))
                            renderHeight = (renderWidth / aspectRatio)
                                .roundToInt()
                                .coerceIn(1, MAX_BASE_RENDER_HEIGHT_PX)
                        }

                        val latestCached = bitmapCache.get(pageIndex)
                        if (latestCached != null &&
                            !latestCached.bitmap.isRecycled &&
                            latestCached.renderedWidthPx >= (renderWidth * 0.9f).roundToInt()
                        ) {
                            return@withLock latestCached.bitmap to aspectRatio
                        }

                        val tempArgb = createBitmap(renderWidth, renderHeight)
                        Canvas(tempArgb).drawColor(Color.WHITE)
                        page.render(
                            tempArgb,
                            null,
                            null,
                            PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY
                        )
                        val bitmap = NativePdfRenderEngine.renderOpaqueRgb565Copy(tempArgb)
                        bitmapCache.put(pageIndex, CachedPageBitmap(bitmap, renderWidth))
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
                    if (!isPrefetch && pageIndex == _uiState.value.currentPage) {
                        scheduleAdjacentPrefetch(anchorPage = pageIndex, targetWidthPx = requestedWidth)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                // Keep placeholder for individual failed page without crashing viewer.
            } finally {
                if (activeRenderJobs[pageIndex] === renderJob) {
                    activeRenderJobs.remove(pageIndex)
                    activeRenderWidths.remove(pageIndex)
                    activeRenderIsPrefetch.remove(pageIndex)
                }
            }
        }
        activeRenderJobs[pageIndex] = renderJob
    }

    /**
     * Renders a quantized high-resolution bitmap strictly into the single-entry
     * [activeZoomedPage] slot after debouncing, keeping the base (1x) bitmap visible throughout.
     */
    fun requestZoomedPageRender(
        pageIndex: Int,
        baseWidthPx: Int,
        bucket: ZoomRenderBucket
    ) {
        if (isCleared || bucket == ZoomRenderBucket.BASE) return
        if (pageIndex < 0 || pageIndex >= _uiState.value.pageCount) return

        val key = ZoomBitmapKey(pageIndex = pageIndex, bucket = bucket)
        val currentZoomed = activeZoomedPage
        if (currentZoomed != null && currentZoomed.first == key && !currentZoomed.second.isRecycled) {
            return
        }
        if (zoomRenderJob?.isActive == true && activeZoomRequestKey == key) {
            return
        }

        zoomRenderJob?.cancel()
        activeZoomRequestKey = key

        lateinit var job: Job
        job = viewModelScope.launch(ioDispatcher) {
            try {
                delay(ZOOM_RENDER_DEBOUNCE_MS)
                coroutineContext.ensureActive()

                val renderedAspect = renderMutex.withLock {
                    coroutineContext.ensureActive()
                    if (isCleared || activeZoomRequestKey != key) return@withLock null
                    val existing = activeZoomedPage
                    if (existing != null && existing.first == key && !existing.second.isRecycled) {
                        return@withLock null
                    }
                    val renderer = pdfRenderer ?: return@withLock null
                    if (pageIndex >= renderer.pageCount) return@withLock null

                    renderer.openPage(pageIndex).use { page ->
                        val pageW = page.width.coerceAtLeast(1)
                        val pageH = page.height.coerceAtLeast(1)
                        val aspectRatio = pageW.toFloat() / pageH.toFloat()
                        val (renderWidth, renderHeight) = computeSafeZoomDimensions(
                            pageWidthPt = pageW,
                            pageHeightPt = pageH,
                            baseWidthPx = baseWidthPx,
                            bucket = bucket
                        )
                        val bitmap = createBitmap(renderWidth, renderHeight)
                        Canvas(bitmap).drawColor(Color.WHITE)
                        page.render(
                            bitmap,
                            null,
                            null,
                            PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY
                        )
                        if (activeZoomRequestKey == key && !isCleared) {
                            activeZoomedPage = key to bitmap
                            aspectRatio
                        } else {
                            null
                        }
                    }
                }

                if (renderedAspect != null && !isCleared) {
                    _uiState.update { state ->
                        val updatedRatios = if (state.pageAspectRatios[pageIndex] == renderedAspect) {
                            state.pageAspectRatios
                        } else {
                            state.pageAspectRatios + (pageIndex to renderedAspect)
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
                // Keep base (1x) bitmap visible if high-res zoom render fails.
            } finally {
                if (zoomRenderJob === job) {
                    zoomRenderJob = null
                    activeZoomRequestKey = null
                }
            }
        }
        zoomRenderJob = job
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

            val shouldStartInRedact = pendingStartInRedactMode
            val shouldStartInSign = pendingStartInSignMode && !shouldStartInRedact
            pendingStartInRedactMode = false
            pendingStartInSignMode = false
            _uiState.update {
                it.copy(
                    pageCount = pageCount,
                    currentPage = 0,
                    isLoading = false,
                    requiresPassword = false,
                    isUnlocking = false,
                    passwordError = null,
                    errorMessage = null,
                    isRedactMode = shouldStartInRedact,
                    isSignMode = shouldStartInSign,
                    renderVersion = it.renderVersion + 1L
                )
            }
            if (shouldStartInSign) {
                loadSavedSignatures()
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
            loadOutlineForCurrentDocument()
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
        prefetchJob?.cancel()
        prefetchJob = null
        activeRenderJobs.values.forEach { it.cancel() }
        activeRenderJobs.clear()
        activeRenderWidths.clear()
        activeRenderIsPrefetch.clear()
        clearZoomedPage(notifyUi = false)
        bitmapCache.evictAll()
        _uiState.update { it.copy(signatureBitmaps = emptyMap()) }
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
        saveJob?.cancel()
        searchJob?.cancel()
        extractJob?.cancel()
        outlineJob?.cancel()
        bookmarksObserveJob?.cancel()
        integrityJob?.cancel()
        prefetchJob?.cancel()
        prefetchJob = null
        activeRenderJobs.values.forEach { it.cancel() }
        activeRenderJobs.clear()
        activeRenderWidths.clear()
        activeRenderIsPrefetch.clear()
        clearZoomedPage(notifyUi = false)
        bitmapCache.evictAll()
        _uiState.update { it.copy(signatureBitmaps = emptyMap()) }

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
        const val ZOOM_SLOT_CLEAR_THRESHOLD = 1.15f
        const val ZOOM_MEDIUM_THRESHOLD = 1.6f
        const val ZOOM_HIGH_THRESHOLD = 2.6f
        const val MAX_BASE_RENDER_WIDTH_PX = 1440
        const val MAX_BASE_RENDER_HEIGHT_PX = 2048
        const val MAX_ZOOM_RENDER_DIMENSION_PX = 2400
        const val MAX_ZOOM_BITMAP_BYTES = 20L * 1024L * 1024L
        const val ZOOM_RENDER_DEBOUNCE_MS = 180L
        const val PREFETCH_SETTLE_DELAY_MS = 120L
        const val RENDER_PREFETCH_RADIUS = 2
        private const val MIN_RENDER_WIDTH_PX = 320
        private const val MAX_BASE_BITMAP_BYTES = 12L * 1024L * 1024L
        private const val SEARCH_DEBOUNCE_MS = 250L

        fun quantizeZoomBucket(scale: Float): ZoomRenderBucket = when {
            scale > ZOOM_HIGH_THRESHOLD -> ZoomRenderBucket.HIGH
            scale >= ZOOM_MEDIUM_THRESHOLD -> ZoomRenderBucket.MEDIUM
            else -> ZoomRenderBucket.BASE
        }

        fun computeSafeZoomDimensions(
            pageWidthPt: Int,
            pageHeightPt: Int,
            baseWidthPx: Int,
            bucket: ZoomRenderBucket,
            maxDimensionPx: Int = MAX_ZOOM_RENDER_DIMENSION_PX,
            maxBytes: Long = MAX_ZOOM_BITMAP_BYTES
        ): Pair<Int, Int> {
            val safePageW = pageWidthPt.coerceAtLeast(1)
            val safePageH = pageHeightPt.coerceAtLeast(1)
            val aspectRatio = safePageW.toFloat() / safePageH.toFloat()
            val safeBaseW = baseWidthPx.coerceIn(MIN_RENDER_WIDTH_PX, MAX_BASE_RENDER_WIDTH_PX)
            val targetW = (safeBaseW * bucket.multiplier).roundToInt().coerceAtLeast(safeBaseW)
            val targetH = (targetW / aspectRatio).roundToInt().coerceAtLeast(1)

            var width = targetW
            var height = targetH
            val longest = maxOf(width, height)
            if (longest > maxDimensionPx) {
                val factor = maxDimensionPx.toFloat() / longest.toFloat()
                width = (width * factor).roundToInt().coerceIn(1, maxDimensionPx)
                height = (height * factor).roundToInt().coerceIn(1, maxDimensionPx)
            }
            val estimatedBytes = width.toLong() * height.toLong() * 4L
            if (estimatedBytes > maxBytes && estimatedBytes > 0L) {
                val factor = sqrt(maxBytes.toDouble() / estimatedBytes.toDouble())
                width = (width * factor).toInt().coerceIn(1, maxDimensionPx)
                height = (height * factor).toInt().coerceIn(1, maxDimensionPx)
            }
            return width to height
        }
    }
}
