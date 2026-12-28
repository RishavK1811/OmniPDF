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
import androidx.compose.runtime.Immutable
import androidx.core.graphics.createBitmap
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.offlinepdf.app.OfflinePdfApp
import com.offlinepdf.app.data.engine.NativePdfRenderEngine
import com.offlinepdf.app.data.engine.NormalizedPageRect
import com.offlinepdf.app.data.engine.NormalizedRect
import com.offlinepdf.app.data.engine.PdfAnnotationEngine
import com.offlinepdf.app.data.engine.PdfOutlineEngine
import com.offlinepdf.app.data.engine.PdfOutlineNode
import com.offlinepdf.app.data.engine.PdfRedactionEngine
import com.offlinepdf.app.data.engine.PdfSearchMatch
import com.offlinepdf.app.data.engine.PdfSecurityEngine
import com.offlinepdf.app.data.engine.PdfSignatureEngine
import com.offlinepdf.app.data.engine.PdfTextSearchEngine
import com.offlinepdf.app.data.engine.ZoomTileGeometry
import com.offlinepdf.app.data.engine.ZoomTileState
import com.offlinepdf.app.data.local.AppLockPreferences
import com.offlinepdf.app.data.local.BookmarkDao
import com.offlinepdf.app.data.local.BookmarkEntity
import com.offlinepdf.app.data.local.ThemePreferences
import com.offlinepdf.app.data.performance.DeviceRamTier
import com.offlinepdf.app.data.performance.MemoryTuningConfig
import com.offlinepdf.app.data.repository.FileStorageHelper
import com.offlinepdf.app.data.repository.SessionPdfCache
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
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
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

@Immutable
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
    val documentContentVersion: Long = 0L,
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
    val integrityHashError: String? = null,
    val zoomTile: ZoomTileState? = null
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
    private val sessionPdfCache: SessionPdfCache,
    private val memoryConfig: MemoryTuningConfig,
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

    private data class ZoomTileRequest(
        val pageIndex: Int,
        val region: NormalizedPageRect,
        val scale: Float
    )

    private val maxHeapKb = (Runtime.getRuntime().maxMemory() / 1024L)
        .toInt()
        .coerceAtLeast(1024)
    private val maxAllowedHeapBudgetKb = (maxHeapKb / 8L).toInt().coerceAtLeast(1024)
    private val cacheSizeKb = minOf(
        memoryConfig.pageCacheBudgetKb,
        maxAllowedHeapBudgetKb
    ).coerceAtLeast(minOf(4096, maxAllowedHeapBudgetKb))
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

    // Dedicated single-entry request tracker for the crisp viewport zoom tile overlay.
    @Volatile
    private var pendingZoomTileRequest: ZoomTileRequest? = null

    private val renderMutex = Mutex()
    private val activeRenderJobs = ConcurrentHashMap<Int, Job>()
    private val activeRenderWidths = ConcurrentHashMap<Int, Int>()
    private val activeRenderIsPrefetch = ConcurrentHashMap<Int, Boolean>()
    @Volatile
    private var zoomTileJob: Job? = null
    private var prefetchJob: Job? = null

    @Volatile
    private var lastBaseRenderWidthPx: Int = 0

    private var documentUri: Uri? = null
    private var documentSizeBytes: Long = 0L
    private var unlockedPassword: String? = null
    private var tempPdfFile: File? = null
    @Volatile
    private var overridePdfFile: File? = null
    @Volatile
    private var currentPdfLease: SessionPdfCache.Lease? = null
    private var parcelFileDescriptor: ParcelFileDescriptor? = null
    @Volatile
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
        val initialUri = AppRoutes.decodeRouteUri(savedStateHandle.get<String>(AppRoutes.VIEWER_ARG_URI))
        if (initialUri != null) {
            openDocument(initialUri)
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
        val previousUri = documentUri
        val previousUriToRelease = if (previousUri != null && previousUri != uri) {
            previousUri
        } else {
            null
        }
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
            closeSessionAsync(
                externalInboxUriToRelease = previousUriToRelease,
                clearDirectEditWorkDirs = previousUriToRelease != null
            )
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

            if (fileStorageHelper.isExternalInboxUri(uri)) {
                val targetFile = uri.path?.let(::File)
                if (targetFile == null || !targetFile.exists() || targetFile.length() <= 0L) {
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            errorMessage = TEMPORARY_SHARED_FILE_CLEARED_MESSAGE
                        )
                    }
                    return@launch
                }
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
                    val message = if (fileStorageHelper.isExternalInboxUri(uri)) {
                        TEMPORARY_SHARED_FILE_CLEARED_MESSAGE
                    } else {
                        error.message ?: "Unable to open PDF document."
                    }
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            errorMessage = message
                        )
                    }
                }
            )
        }
    }

    /**
     * Immediately closes the active PDF session, evicts RAM page bitmaps, releases any
     * `SessionPdfCache` lease (deleting the staged `sess_*.pdf` immediately), wipes
     * `active_session`, `pdfbox_scratch`, and `direct_edit_*` working files, and deletes
     * any staged `external_inbox` copy while leaving Recent Files metadata intact in Room.
     */
    fun closeDocument() {
        val uriToRelease = documentUri
        val hasActiveResources = uriToRelease != null ||
            tempPdfFile != null ||
            currentPdfLease != null ||
            pdfRenderer != null ||
            parcelFileDescriptor != null
        documentUri = null
        openJob?.cancel()
        saveJob?.cancel()
        searchJob?.cancel()
        extractJob?.cancel()
        outlineJob?.cancel()
        bookmarksObserveJob?.cancel()
        integrityJob?.cancel()
        unlockedPassword = null
        annotationHistory = AnnotationHistoryState()
        redactionHistory = RedactionHistoryState()
        signatureHistory = SignatureHistoryState()
        if (!hasActiveResources) {
            return
        }
        openJob = viewModelScope.launch {
            closeSessionAsync(
                externalInboxUriToRelease = uriToRelease,
                clearDirectEditWorkDirs = true
            )
            _uiState.update {
                PdfViewerUiState(
                    isLoading = false,
                    isNightMode = it.isNightMode,
                    autoClearClipboardEnabled = it.autoClearClipboardEnabled,
                    keepScreenOn = it.keepScreenOn,
                    horizontalPageMode = it.horizontalPageMode
                )
            }
        }
    }

    fun submitPassword(password: String) {
        val uri = documentUri ?: return
        if (password.isBlank()) {
            _uiState.update { it.copy(passwordError = "Enter the PDF password.") }
            return
        }

        openJob?.cancel()
        openJob = viewModelScope.launch {
            _uiState.update { it.copy(isUnlocking = true, passwordError = null) }
            val decryptResult = pdfSecurityEngine.decryptToTempFile(uri, password)
            decryptResult.fold(
                onSuccess = { decryptedFile ->
                    if (isCleared || documentUri != uri) {
                        runCatching { decryptedFile.delete() }
                        return@fold
                    }
                    unlockedPassword = password
                    openRendererFromTempFile(decryptedFile, expectedUri = uri)
                },
                onFailure = { error ->
                    if (error is CancellationException) throw error
                    if (isCleared || documentUri != uri) return@fold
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
        val stagedFile = if (unlockedPassword == null) {
            tempPdfFile?.takeIf { it.exists() && it.isFile }
        } else {
            null
        }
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
            val result = if (stagedFile != null) {
                val fromStaged = FileIntegrityHelper.computeSha256(stagedFile)
                ensureActive()
                if (fromStaged.isSuccess) {
                    fromStaged
                } else {
                    FileIntegrityHelper.computeSha256(context, uri)
                }
            } else {
                FileIntegrityHelper.computeSha256(context, uri)
            }
            ensureActive()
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
                    signatureVaultManager.loadSignatureBitmap(
                        id = sig.id,
                        maxEdgePx = SIGNATURE_VAULT_THUMBNAIL_MAX_PX
                    )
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
                    val decoded = signatureVaultManager.loadSignatureBitmap(
                        id = saved.id,
                        maxEdgePx = SIGNATURE_VAULT_THUMBNAIL_MAX_PX
                    )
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
            val tilePage = _uiState.value.zoomTile?.pageIndex
            val requestedPage = pendingZoomTileRequest?.pageIndex
            if ((tilePage != null && kotlin.math.abs(tilePage - clamped) > 1) ||
                (requestedPage != null && kotlin.math.abs(requestedPage - clamped) > 1)
            ) {
                clearZoomTile()
            }
            if (lastBaseRenderWidthPx > 0) {
                scheduleAdjacentPrefetch(anchorPage = clamped, targetWidthPx = lastBaseRenderWidthPx)
            }
        }
    }

    /**
     * Thread-safe memory trim entry point wired to [OfflinePdfApp.onTrimMemory].
     * Releases cached page bitmap references without calling `recycle()` and without
     * affecting active document URI or unsaved Direct Text Edit state.
     */
    fun trimMemory(level: Int) {
        handleTrimMemory(level)
    }

    /**
     * Handles memory-pressure callbacks from [OfflinePdfApp.onTrimMemory] safely without calling
     * `recycle()` on bitmaps that Compose may still be drawing on screen.
     */
    @Suppress("DEPRECATION")
    internal fun handleTrimMemory(level: Int) {
        when (level) {
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW,
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL,
            ComponentCallbacks2.TRIM_MEMORY_MODERATE,
            ComponentCallbacks2.TRIM_MEMORY_COMPLETE -> {
                prefetchJob?.cancel()
                prefetchJob = null
                clearZoomTile()
                bitmapCache.evictAll()
            }

            ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN,
            ComponentCallbacks2.TRIM_MEMORY_BACKGROUND -> {
                prefetchJob?.cancel()
                prefetchJob = null
                clearZoomTile()
                bitmapCache.trimToSize((bitmapCache.maxSize() / 4).coerceAtLeast(1))
            }
        }
    }

    fun cancelStaleRenderJobs(
        anchorPage: Int,
        prefetchRadius: Int = memoryConfig.offscreenCancelDistance
    ) {
        activeRenderJobs.forEach { (page, job) ->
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
            val radius = memoryConfig.prefetchRadius.coerceAtLeast(1)
            for (delta in 1..radius) {
                val forward = anchorPage + delta
                if (forward in 0 until count && getCachedBitmap(forward) == null) {
                    requestPageRender(forward, targetWidthPx, isPrefetch = true)
                }
                val backward = anchorPage - delta
                if (backward in 0 until count && getCachedBitmap(backward) == null) {
                    requestPageRender(backward, targetWidthPx, isPrefetch = true)
                }
            }
        }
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

    /**
     * Cancels any pending zoom-tile job and clears the single-slot [ZoomTileState] overlay
     * without ever calling `recycle()` on a bitmap exposed to Compose UI.
     */
    fun clearZoomTile() {
        val jobToCancel = zoomTileJob
        zoomTileJob = null
        pendingZoomTileRequest = null
        jobToCancel?.cancel()
        if (_uiState.value.zoomTile != null) {
            _uiState.update { state ->
                if (state.zoomTile != null) state.copy(zoomTile = null) else state
            }
        }
    }

    @VisibleForTesting
    internal fun putBaseBitmapForTest(pageIndex: Int, bitmap: Bitmap) {
        bitmapCache.put(pageIndex, CachedPageBitmap(bitmap, bitmap.width))
    }

    @VisibleForTesting
    internal fun putZoomTileForTest(tile: ZoomTileState) {
        _uiState.update { it.copy(zoomTile = tile) }
    }

    @VisibleForTesting
    internal fun hasActiveZoomTileForTest(): Boolean = _uiState.value.zoomTile != null

    @VisibleForTesting
    internal fun cachedBasePageCountForTest(): Int = bitmapCache.size()

    @VisibleForTesting
    internal fun trackRenderJobForTest(pageIndex: Int, job: Job, isPrefetch: Boolean = false) {
        activeRenderJobs[pageIndex] = job
        activeRenderIsPrefetch[pageIndex] = isPrefetch
    }

    @VisibleForTesting
    internal fun activeRenderJobPagesForTest(): Set<Int> = activeRenderJobs.keys.toSet()

    @VisibleForTesting
    internal fun setPageCountForTest(pageCount: Int) {
        _uiState.update { it.copy(pageCount = pageCount, isLoading = false, errorMessage = null) }
    }

    fun requestPageRender(
        pageIndex: Int,
        targetWidthPx: Int,
        isPrefetch: Boolean = false
    ) {
        if (isCleared) return
        if (pageIndex < 0 || pageIndex >= _uiState.value.pageCount) return

        val currentPage = _uiState.value.currentPage
        if (isPrefetch && kotlin.math.abs(pageIndex - currentPage) > memoryConfig.prefetchRadius) {
            return
        }

        val requestedWidth = targetWidthPx.coerceIn(
            MIN_RENDER_WIDTH_PX,
            memoryConfig.maxBaseRenderWidthPx
        )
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
            activeRenderJobs.forEach { (page, job) ->
                if (page != pageIndex && activeRenderIsPrefetch[page] == true) {
                    job.cancel()
                    if (activeRenderJobs.remove(page, job)) {
                        activeRenderWidths.remove(page)
                        activeRenderIsPrefetch.remove(page)
                    }
                }
            }
        }

        activeRenderWidths[pageIndex] = requestedWidth
        activeRenderIsPrefetch[pageIndex] = isPrefetch

        val job = viewModelScope.launch(ioDispatcher, start = CoroutineStart.LAZY) {
            val self = coroutineContext[Job]
            try {
                val rendered = renderMutex.withLock {
                    coroutineContext.ensureActive()
                    if (isCleared) return@withLock null
                    if (kotlin.math.abs(pageIndex - _uiState.value.currentPage) > memoryConfig.offscreenCancelDistance) {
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
                                .coerceIn(1, memoryConfig.maxBaseRenderWidthPx)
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

                        val renderedPair = withContext(NonCancellable) {
                            var tempArgb: Bitmap? = null
                            try {
                                val scratch = createBitmap(renderWidth, renderHeight, Bitmap.Config.ARGB_8888)
                                tempArgb = scratch
                                Canvas(scratch).drawColor(Color.WHITE)
                                page.render(
                                    scratch,
                                    null,
                                    null,
                                    PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY
                                )
                                val bitmap = NativePdfRenderEngine.renderOpaqueRgb565Copy(scratch)
                                tempArgb = null
                                bitmapCache.put(pageIndex, CachedPageBitmap(bitmap, renderWidth))
                                bitmap to aspectRatio
                            } catch (_: Throwable) {
                                tempArgb?.let { if (!it.isRecycled) it.recycle() }
                                null
                            }
                        }
                        renderedPair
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
                if (self != null && activeRenderJobs.remove(pageIndex, self)) {
                    activeRenderWidths.remove(pageIndex)
                    activeRenderIsPrefetch.remove(pageIndex)
                }
            }
        }
        val previousJob = activeRenderJobs.put(pageIndex, job)
        previousJob?.cancel()
        job.start()
    }

    /**
     * Debounced single-slot viewport tile request for crisp 1.5x–8x deep zoom.
     *
     * Always keeps the base page bitmap visible underneath and skips redundant renders when the
     * active tile already covers [visibleRegion] within its overscan and scale jitter is < 12%.
     */
    fun requestZoomTile(
        pageIndex: Int,
        scale: Float,
        visibleRegion: NormalizedPageRect
    ) {
        if (scale < ZoomTileGeometry.MIN_ZOOM_TILE_SCALE) {
            clearZoomTile()
            return
        }
        if (isCleared || pageIndex < 0 || pageIndex >= _uiState.value.pageCount) return

        val clampedVisible = visibleRegion.clamped()
        if (!ZoomTileGeometry.shouldRefreshZoomTile(
                currentTile = _uiState.value.zoomTile,
                targetPage = pageIndex,
                targetScale = scale,
                visibleRegion = clampedVisible
            )
        ) {
            return
        }

        val activeReq = pendingZoomTileRequest
        if (zoomTileJob?.isActive == true &&
            activeReq != null &&
            activeReq.pageIndex == pageIndex &&
            activeReq.region.contains(clampedVisible) &&
            kotlin.math.abs(activeReq.scale - scale) / activeReq.scale < ZoomTileGeometry.SCALE_REFRESH_THRESHOLD
        ) {
            return
        }

        val targetRegion = ZoomTileGeometry.expandWithOverscan(
            region = clampedVisible,
            overscanFraction = ZoomTileGeometry.DEFAULT_OVERSCAN_FRACTION
        )
        val request = ZoomTileRequest(
            pageIndex = pageIndex,
            region = targetRegion,
            scale = scale
        )
        val previousJob = zoomTileJob
        pendingZoomTileRequest = request

        val job = viewModelScope.launch(ioDispatcher, start = CoroutineStart.LAZY) {
            val self = coroutineContext[Job]
            try {
                delay(ZOOM_TILE_DEBOUNCE_MS)
                coroutineContext.ensureActive()
                if (isCleared || pendingZoomTileRequest != request) return@launch
                if (kotlin.math.abs(pageIndex - _uiState.value.currentPage) > 1) return@launch

                val tileBitmap = NativePdfRenderEngine.renderPageRegionLocked(
                    pageIndex = pageIndex,
                    region = targetRegion,
                    maxTileDimensionPx = memoryConfig.maxZoomTileDimensionPx,
                    renderMutex = renderMutex,
                    rendererProvider = { if (isCleared) null else pdfRenderer },
                    isStillValid = { !isCleared && pendingZoomTileRequest == request }
                )

                if (tileBitmap != null && !isCleared && pendingZoomTileRequest == request) {
                    val newTile = ZoomTileState(
                        pageIndex = pageIndex,
                        region = targetRegion,
                        scale = scale,
                        bitmap = tileBitmap
                    )
                    _uiState.update { state ->
                        if (!isCleared && pendingZoomTileRequest == request) {
                            state.copy(zoomTile = newTile)
                        } else {
                            state
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                // Keep base page bitmap visible if viewport tile rendering fails.
            } finally {
                if (self != null && zoomTileJob === self) {
                    zoomTileJob = null
                    pendingZoomTileRequest = null
                }
            }
        }
        zoomTileJob = job
        previousJob?.cancel()
        job.start()
    }

    private suspend fun openUnencryptedUri(uri: Uri, displayName: String) {
        // Fast path: stream directly from contentResolver ParcelFileDescriptor with zero cacheDir copy.
        val directOpened = try {
            openRendererFromUriDirectly(uri, displayName)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            false
        }
        if (directOpened || isCleared) {
            return
        }

        // Fallback for non-seekable providers: stage a temporary copy and clean it on exit/switch.
        var acquiredLease: SessionPdfCache.Lease? = null
        var ownershipTransferred = false
        try {
            acquiredLease = withContext(ioDispatcher) {
                sessionPdfCache.acquire(uri, fallbackPrefix = "view_")
            }
            if (isCleared || documentUri != uri) {
                return
            }
            _uiState.update { it.copy(fileName = displayName) }
            ownershipTransferred = true
            openRendererFromTempFile(acquiredLease.file, acquiredLease, expectedUri = uri)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            _uiState.update {
                it.copy(
                    isLoading = false,
                    errorMessage = t.message ?: "Failed to load PDF for viewing."
                )
            }
        } finally {
            if (!ownershipTransferred && acquiredLease != null) {
                runCatching { acquiredLease.close() }
                runCatching { sessionPdfCache.clearIdleCache() }
            }
        }
    }

    private suspend fun openRendererFromUriDirectly(uri: Uri, displayName: String): Boolean {
        val pfd = withContext(ioDispatcher) {
            runCatching { context.contentResolver.openFileDescriptor(uri, "r") }.getOrNull()
        } ?: return false

        var assignedToSession = false
        val pageCount = try {
            withContext(ioDispatcher) {
                renderMutex.withLock {
                    if (isCleared || documentUri != uri) {
                        return@withLock null
                    }
                    closeCurrentRendererLocked()
                    val renderer = PdfRenderer(pfd)
                    if (isCleared || documentUri != uri) {
                        runCatching { renderer.close() }
                        return@withLock null
                    }
                    parcelFileDescriptor = pfd
                    pdfRenderer = renderer
                    tempPdfFile = null
                    currentPdfLease = null
                    assignedToSession = true
                    renderer.pageCount
                }
            }
        } catch (e: CancellationException) {
            if (!assignedToSession) {
                runCatching { pfd.close() }
            }
            throw e
        } catch (_: Throwable) {
            if (!assignedToSession) {
                runCatching { pfd.close() }
            }
            return false
        }

        if (pageCount == null) {
            runCatching { pfd.close() }
            return false
        }

        _uiState.update { it.copy(fileName = displayName) }
        finishOpenRenderer(pageCount)
        return true
    }

    private suspend fun finishOpenRenderer(pageCount: Int) {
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
    }

    private suspend fun openRendererFromTempFile(
        pdfFile: File,
        lease: SessionPdfCache.Lease? = null,
        expectedUri: Uri? = documentUri
    ) {
        var assignedToSession = false
        try {
            val pageCount = withContext(ioDispatcher) {
                renderMutex.withLock {
                    if (isCleared || expectedUri == null || documentUri != expectedUri) {
                        return@withLock null
                    }
                    closeCurrentRendererLocked()
                    val pfd = ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY)
                    val renderer = try {
                        PdfRenderer(pfd)
                    } catch (t: Throwable) {
                        runCatching { pfd.close() }
                        throw t
                    }
                    if (isCleared || documentUri != expectedUri) {
                        runCatching { renderer.close() }
                        runCatching { pfd.close() }
                        return@withLock null
                    }
                    if (lease == null) {
                        fileStorageHelper.registerActiveTempPath(pdfFile)
                    }
                    tempPdfFile = pdfFile
                    currentPdfLease = lease
                    parcelFileDescriptor = pfd
                    pdfRenderer = renderer
                    assignedToSession = true
                    renderer.pageCount
                }
            }

            if (pageCount == null) {
                if (lease != null) {
                    runCatching { lease.close() }
                } else {
                    fileStorageHelper.unregisterActiveTempPath(pdfFile)
                    pdfFile.delete()
                }
                return
            }

            finishOpenRenderer(pageCount)
        } catch (e: CancellationException) {
            if (!assignedToSession) {
                if (lease != null) {
                    runCatching { lease.close() }
                } else {
                    pdfFile.delete()
                }
            }
            throw e
        } catch (t: Throwable) {
            if (!assignedToSession) {
                if (lease != null) {
                    runCatching { lease.close() }
                } else {
                    pdfFile.delete()
                }
            }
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

    private suspend fun closeSessionAsync(
        externalInboxUriToRelease: Uri? = null,
        clearDirectEditWorkDirs: Boolean = false
    ) {
        prefetchJob?.cancel()
        prefetchJob = null
        activeRenderJobs.values.forEach { it.cancel() }
        activeRenderJobs.clear()
        activeRenderWidths.clear()
        activeRenderIsPrefetch.clear()
        clearZoomTile()
        bitmapCache.evictAll()
        _uiState.update { it.copy(signatureBitmaps = emptyMap()) }
        withContext(NonCancellable + ioDispatcher) {
            renderMutex.withLock {
                closeCurrentRendererLocked()
            }
            runCatching { sessionPdfCache.clearIdleCache() }
            runCatching { fileStorageHelper.clearActiveSessionDir() }
            runCatching { fileStorageHelper.clearPdfBoxScratchDir() }
            if (clearDirectEditWorkDirs) {
                runCatching { fileStorageHelper.clearDirectEditSessions() }
            }
            if (externalInboxUriToRelease != null) {
                runCatching { fileStorageHelper.releaseExternalInboxUri(externalInboxUriToRelease) }
            }
        }
    }

    fun getSourcePdfFileForDirectEdit(): File? =
        tempPdfFile?.takeIf { it.exists() && it.isFile }

    fun getUnlockedPasswordForDirectEdit(): String? = unlockedPassword

    fun closeConflictingModesForDirectEdit() {
        searchJob?.cancel()
        searchJob = null
        extractJob?.cancel()
        extractJob = null
        _uiState.update {
            it.copy(
                isAnnotationMode = false,
                isRedactMode = false,
                isSignMode = false,
                selectedPlacedSignatureId = null,
                isSearchBarOpen = false,
                searchQuery = "",
                isSearching = false,
                searchMatches = emptyList(),
                activeMatchIndex = 0,
                hasAnySearchableText = true,
                isExtractSheetVisible = false,
                isExtractingText = false
            )
        }
    }

    /**
     * Atomically swaps the viewer's [PdfRenderer] onto an isolated direct-edit working file
     * without closing or deleting the original [currentPdfLease] / [tempPdfFile].
     *
     * Evicts cached page bitmaps so edits, undo, and redo reflect immediately with no stale frames.
     */
    fun applyDirectEditWorkingFile(workingFile: File) {
        if (isCleared || !workingFile.exists() || !workingFile.isFile || workingFile.length() <= 0L) {
            return
        }
        cancelRenderQueuesForSwap()
        viewModelScope.launch {
            val pageCount = withContext(ioDispatcher) {
                renderMutex.withLock {
                    if (isCleared || !workingFile.exists() || !workingFile.isFile || workingFile.length() <= 0L) {
                        return@withLock null
                    }
                    closeActiveRendererOnlyLocked()
                    val openedCount = runCatching {
                        val pfd = ParcelFileDescriptor.open(workingFile, ParcelFileDescriptor.MODE_READ_ONLY)
                        try {
                            val renderer = PdfRenderer(pfd)
                            parcelFileDescriptor = pfd
                            pdfRenderer = renderer
                            overridePdfFile = workingFile
                            renderer.pageCount
                        } catch (t: Throwable) {
                            runCatching { pfd.close() }
                            throw t
                        }
                    }.getOrElse {
                        overridePdfFile = null
                        reopenOriginalRendererLocked()
                    }
                    bitmapCache.evictAll()
                    openedCount
                }
            }
            if (isCleared || pageCount == null) return@launch
            _uiState.update { state ->
                state.copy(
                    pageCount = pageCount,
                    currentPage = state.currentPage.coerceIn(0, (pageCount - 1).coerceAtLeast(0)),
                    renderVersion = state.renderVersion + 1L,
                    documentContentVersion = state.documentContentVersion + 1L
                )
            }
            if (lastBaseRenderWidthPx > 0) {
                requestPageRender(_uiState.value.currentPage, lastBaseRenderWidthPx)
            }
        }
    }

    /**
     * Closes the active [PdfRenderer]/[ParcelFileDescriptor] when it currently points at an
     * isolated direct-edit working file, keeping [overridePdfFile] and [bitmapCache] intact so
     * the UI does not flicker while the working file is rewritten on disk.
     */
    fun detachOverrideRendererForWrite(onDetached: () -> Unit) {
        if (overridePdfFile == null || pdfRenderer == null) {
            onDetached()
            return
        }
        cancelRenderQueuesForSwap()
        viewModelScope.launch {
            withContext(ioDispatcher) {
                renderMutex.withLock {
                    if (overridePdfFile != null) {
                        closeActiveRendererOnlyLocked()
                    }
                }
            }
            if (!isCleared) {
                onDetached()
            }
        }
    }

    /**
     * Reopens [workingFile] without evicting [bitmapCache] if the renderer was previously
     * detached for a write that failed or returned an error.
     */
    fun reattachOverrideRendererIfDetached(workingFile: File?) {
        if (isCleared || overridePdfFile == null || pdfRenderer != null) return
        val target = workingFile?.takeIf { it.exists() && it.isFile && it.length() > 0L } ?: return
        viewModelScope.launch {
            withContext(ioDispatcher) {
                renderMutex.withLock {
                    if (isCleared || overridePdfFile == null || pdfRenderer != null) return@withLock
                    if (!target.exists() || !target.isFile || target.length() <= 0L) return@withLock
                    runCatching {
                        val pfd = ParcelFileDescriptor.open(target, ParcelFileDescriptor.MODE_READ_ONLY)
                        try {
                            val renderer = PdfRenderer(pfd)
                            parcelFileDescriptor = pfd
                            pdfRenderer = renderer
                            overridePdfFile = target
                        } catch (t: Throwable) {
                            runCatching { pfd.close() }
                            throw t
                        }
                    }
                }
            }
        }
    }

    /**
     * Detaches the viewer's [PdfRenderer] from any direct-edit working file and reopens the
     * original [tempPdfFile]. When provided, [onDetached] runs only after the working-file
     * descriptor is closed (safe before deleting the temp session directory).
     */
    fun restoreOriginalRenderer(onDetached: (() -> Unit)? = null) {
        if (overridePdfFile == null) {
            onDetached?.invoke()
            return
        }
        cancelRenderQueuesForSwap()
        viewModelScope.launch {
            val pageCount = withContext(ioDispatcher) {
                renderMutex.withLock {
                    if (overridePdfFile == null) return@withLock null
                    overridePdfFile = null
                    closeActiveRendererOnlyLocked()
                    if (isCleared) return@withLock null
                    val reopened = reopenOriginalRendererLocked()
                    bitmapCache.evictAll()
                    reopened
                }
            }
            if (!isCleared) {
                onDetached?.invoke()
            }
            if (isCleared || pageCount == null) return@launch
            _uiState.update { state ->
                state.copy(
                    pageCount = pageCount,
                    currentPage = state.currentPage.coerceIn(0, (pageCount - 1).coerceAtLeast(0)),
                    renderVersion = state.renderVersion + 1L,
                    documentContentVersion = state.documentContentVersion + 1L
                )
            }
            if (lastBaseRenderWidthPx > 0) {
                requestPageRender(_uiState.value.currentPage, lastBaseRenderWidthPx)
            }
        }
    }

    private fun cancelRenderQueuesForSwap() {
        prefetchJob?.cancel()
        prefetchJob = null
        activeRenderJobs.values.forEach { it.cancel() }
        activeRenderJobs.clear()
        activeRenderWidths.clear()
        activeRenderIsPrefetch.clear()
        clearZoomTile()
    }

    private fun closeActiveRendererOnlyLocked() {
        runCatching { pdfRenderer?.close() }
        pdfRenderer = null
        runCatching { parcelFileDescriptor?.close() }
        parcelFileDescriptor = null
    }

    private fun reopenOriginalRendererLocked(): Int? {
        val original = tempPdfFile?.takeIf { it.exists() && it.isFile && it.length() > 0L } ?: return null
        return runCatching {
            val pfd = ParcelFileDescriptor.open(original, ParcelFileDescriptor.MODE_READ_ONLY)
            try {
                val renderer = PdfRenderer(pfd)
                parcelFileDescriptor = pfd
                pdfRenderer = renderer
                renderer.pageCount
            } catch (t: Throwable) {
                runCatching { pfd.close() }
                throw t
            }
        }.getOrNull()
    }

    private fun closeCurrentRendererLocked() {
        overridePdfFile = null
        closeActiveRendererOnlyLocked()
        val lease = currentPdfLease
        currentPdfLease = null
        val fileToDelete = tempPdfFile
        tempPdfFile = null
        if (lease != null) {
            runCatching { lease.close() }
        } else if (fileToDelete != null) {
            fileStorageHelper.unregisterActiveTempPath(fileToDelete)
            fileToDelete.delete()
        }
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
        clearZoomTile()
        bitmapCache.evictAll()
        runCatching { fileStorageHelper.clearPdfBoxScratchDir() }
        _uiState.update { it.copy(signatureBitmaps = emptyMap()) }

        if (renderMutex.tryLock()) {
            try {
                closeCurrentRendererLocked()
            } finally {
                renderMutex.unlock()
            }
            runCatching { sessionPdfCache.clearIdleCache() }
            runCatching { fileStorageHelper.clearActiveSessionDir() }
            runCatching { fileStorageHelper.clearPdfBoxScratchDir() }
            runCatching { fileStorageHelper.clearDirectEditSessions() }
            runCatching { fileStorageHelper.releaseExternalInboxUri(documentUri) }
        } else {
            val rendererToClose = pdfRenderer
            val pfdToClose = parcelFileDescriptor
            val leaseToClose = currentPdfLease
            val fileToDelete = tempPdfFile
            val uriToRelease = documentUri
            pdfRenderer = null
            parcelFileDescriptor = null
            overridePdfFile = null
            currentPdfLease = null
            tempPdfFile = null
            CoroutineScope(ioDispatcher + NonCancellable).launch {
                renderMutex.withLock {
                    runCatching { rendererToClose?.close() }
                    runCatching { pfdToClose?.close() }
                    if (leaseToClose != null) {
                        runCatching { leaseToClose.close() }
                    } else if (fileToDelete != null) {
                        fileStorageHelper.unregisterActiveTempPath(fileToDelete)
                        fileToDelete.delete()
                    }
                }
                runCatching { sessionPdfCache.clearIdleCache() }
                runCatching { fileStorageHelper.clearActiveSessionDir() }
                runCatching { fileStorageHelper.clearPdfBoxScratchDir() }
                runCatching { fileStorageHelper.clearDirectEditSessions() }
                runCatching { fileStorageHelper.releaseExternalInboxUri(uriToRelease) }
            }
        }
        super.onCleared()
    }

    companion object {
        const val DEFAULT_PAGE_ASPECT_RATIO = 595f / 842f
        const val MAX_BASE_RENDER_WIDTH_PX = 1440
        const val MAX_BASE_RENDER_HEIGHT_PX = 2048
        const val ZOOM_TILE_DEBOUNCE_MS = 160L
        const val PREFETCH_SETTLE_DELAY_MS = 120L
        const val RENDER_PREFETCH_RADIUS = 2
        const val TEMPORARY_SHARED_FILE_CLEARED_MESSAGE =
            "Temporary shared file was cleared — please reopen from its original app."
        private const val MIN_RENDER_WIDTH_PX = 320
        private const val MAX_BASE_BITMAP_BYTES = 12L * 1024L * 1024L
        private const val SEARCH_DEBOUNCE_MS = 250L
        private const val SIGNATURE_VAULT_THUMBNAIL_MAX_PX = 384
    }
}
