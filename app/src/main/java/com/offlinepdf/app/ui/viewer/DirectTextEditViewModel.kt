package com.offlinepdf.app.ui.viewer

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.offlinepdf.app.data.engine.DirectTextEditRequest
import com.offlinepdf.app.data.engine.DirectTextEditResult
import com.offlinepdf.app.data.engine.PageEditabilityAnalysis
import com.offlinepdf.app.data.engine.PageEditabilityStatus
import com.offlinepdf.app.data.engine.PdfDirectTextEditEngine
import com.offlinepdf.app.data.repository.FileStorageHelper
import com.offlinepdf.app.di.IoDispatcher
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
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
import java.io.FileOutputStream
import java.io.IOException
import javax.inject.Inject

/**
 * Coordinates an isolated, non-destructive direct PDF text editing session with disk-backed
 * Undo/Redo snapshots, per-page editability inspection, and copy-based export.
 *
 * Privacy guarantee: never logs or embeds PDF contents or user-edited text in errors or events.
 */
@HiltViewModel
class DirectTextEditViewModel private constructor(
    private val engine: PdfDirectTextEditEngine,
    private val snapshotManager: DirectTextEditSnapshotManager,
    private val ioDispatcher: CoroutineDispatcher,
    private val saveCopyToDownloadsFn: suspend (File, String) -> Uri,
    private val saveCopyToUriFn: suspend (File, Uri) -> Unit,
    private val copyUriToFileFn: suspend (Uri) -> File,
    private val cleanupCopiedSourceOnInit: Boolean,
    private val clearPdfBoxScratchFn: () -> Unit = {}
) : ViewModel() {

    @Inject
    constructor(
        engine: PdfDirectTextEditEngine,
        fileStorageHelper: FileStorageHelper,
        @ApplicationContext context: Context,
        @IoDispatcher ioDispatcher: CoroutineDispatcher
    ) : this(
        engine = engine,
        snapshotManager = DirectTextEditSnapshotManager(
            workRootDir = File(context.cacheDir, WORK_TEMP_DIR_NAME),
            onSessionDirCreated = { dir -> fileStorageHelper.registerActiveTempPath(dir) },
            onSessionDirCleaned = { dir -> fileStorageHelper.unregisterActiveTempPath(dir) }
        ),
        ioDispatcher = ioDispatcher,
        saveCopyToDownloadsFn = { sourceFile, fileName ->
            fileStorageHelper.savePdfToDownloads(sourceFile, fileName)
        },
        saveCopyToUriFn = { sourceFile, destinationUri ->
            writeFileToUri(context, sourceFile, destinationUri)
        },
        copyUriToFileFn = { sourceUri ->
            fileStorageHelper.copyUriToTempFile(sourceUri, prefix = SOURCE_TEMP_PREFIX)
        },
        cleanupCopiedSourceOnInit = true,
        clearPdfBoxScratchFn = {
            try {
                fileStorageHelper.clearPdfBoxScratchDir()
            } catch (_: Throwable) {
                // Best-effort scratch cleanup
            }
        }
    )

    internal constructor(
        engine: PdfDirectTextEditEngine,
        snapshotManager: DirectTextEditSnapshotManager,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        saveCopyToDownloads: suspend (File, String) -> Uri = { file, _ -> Uri.fromFile(file) },
        saveCopyToUri: suspend (File, Uri) -> Unit = { _, _ -> },
        copyUriToFile: suspend (Uri) -> File = { uri ->
            val path = uri.path ?: throw IOException("Unable to open source PDF.")
            File(path)
        }
    ) : this(
        engine = engine,
        snapshotManager = snapshotManager,
        ioDispatcher = ioDispatcher,
        saveCopyToDownloadsFn = saveCopyToDownloads,
        saveCopyToUriFn = saveCopyToUri,
        copyUriToFileFn = copyUriToFile,
        cleanupCopiedSourceOnInit = false
    )

    private val _uiState = MutableStateFlow(DirectTextEditUiState())
    val uiState: StateFlow<DirectTextEditUiState> = _uiState.asStateFlow()

    private val _events = MutableSharedFlow<DirectTextEditEvent>(extraBufferCapacity = 16)
    val events: SharedFlow<DirectTextEditEvent> = _events.asSharedFlow()

    private val operationMutex = Mutex()
    private val spanCache = object : LinkedHashMap<Int, PageEditabilityAnalysis>(
        MAX_CACHED_SPAN_PAGES + 1,
        0.75f,
        true
    ) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, PageEditabilityAnalysis>?): Boolean {
            return size > MAX_CACHED_SPAN_PAGES
        }
    }
    private var activePassword: String? = null
    private var sourceWasEncrypted: Boolean = false
    private var sourceAccessPermission: AccessPermission? = null
    private var activeSessionId: Long = 0L
    private var renderVersionCounter: Long = 0L
    private var analysisJob: Job? = null
    private var activeMutationJob: Job? = null

    @Volatile
    private var isCleared: Boolean = false

    /**
     * Initializes an isolated working copy inside `cacheDir/work_temp` and analyzes [currentPage].
     */
    fun enterEditMode(
        sourcePdfFile: File?,
        sourceUri: Uri?,
        sourceDisplayName: String,
        password: String?,
        currentPage: Int,
        pageCount: Int
    ) {
        if (isCleared) return

        analysisJob?.cancel()
        analysisJob = null
        activeMutationJob?.cancel()
        activeMutationJob = null

        val sessionId = ++activeSessionId
        activePassword = password
        sourceWasEncrypted = !password.isNullOrEmpty()
        sourceAccessPermission = null
        clearSpanCache()
        val safeDisplayName = FileStorageHelper.sanitizeSafeFileName(
            rawName = sourceDisplayName.ifBlank { DEFAULT_DOCUMENT_NAME },
            fallbackName = DEFAULT_DOCUMENT_NAME
        )
        val clampedPage = if (pageCount > 0) {
            currentPage.coerceIn(0, pageCount - 1)
        } else {
            currentPage.coerceAtLeast(0)
        }

        _uiState.value = DirectTextEditUiState(
            isActive = true,
            sourceUri = sourceUri,
            sourceDisplayName = safeDisplayName,
            currentPage = clampedPage,
            pageCount = pageCount.coerceAtLeast(0),
            isAnalyzing = true,
            workingRenderVersion = renderVersionCounter
        )

        activeMutationJob = viewModelScope.launch {
            operationMutex.withLock {
                if (isCleared || sessionId != activeSessionId) return@withLock
                try {
                    val (workingFile, detectedEncrypted, detectedPermission) = withContext(ioDispatcher) {
                        var copiedSource: File? = null
                        try {
                            val inputSource = when {
                                sourcePdfFile != null &&
                                    sourcePdfFile.exists() &&
                                    sourcePdfFile.isFile &&
                                    sourcePdfFile.length() > 0L -> sourcePdfFile

                                sourceUri != null -> {
                                    copyUriToFileFn(sourceUri).also {
                                        if (cleanupCopiedSourceOnInit) {
                                            copiedSource = it
                                        }
                                    }
                                }

                                else -> throw IOException("No source PDF available to edit.")
                            }
                            val file = snapshotManager.initializeSession(inputSource)
                            val (encrypted, permission) = engine.inspectEncryption(inputSource, password)
                            Triple(file, encrypted, permission)
                        } finally {
                            copiedSource?.delete()
                        }
                    }

                    ensureActive()
                    if (isCleared || sessionId != activeSessionId) {
                        withContext(NonCancellable + ioDispatcher) {
                            snapshotManager.cleanup()
                        }
                        return@withLock
                    }
                    if (detectedEncrypted) {
                        sourceWasEncrypted = true
                        sourceAccessPermission = detectedPermission
                    }

                    _uiState.update { state ->
                        if (state.isActive && sessionId == activeSessionId) {
                            state.copy(workingPdfFile = workingFile)
                        } else {
                            state
                        }
                    }

                    val analysis = withContext(ioDispatcher) {
                        engine.analyzePage(
                            sourcePdfFile = workingFile,
                            sourceUri = null,
                            password = password,
                            pageIndex = clampedPage
                        )
                    }

                    ensureActive()
                    if (isCleared || sessionId != activeSessionId) return@withLock

                    putCachedSpanAnalysis(clampedPage, analysis)
                    _uiState.update { state ->
                        if (state.isActive && sessionId == activeSessionId) {
                            if (state.currentPage == clampedPage) {
                                state.copy(
                                    workingPdfFile = workingFile,
                                    isAnalyzing = false,
                                    pageStatus = analysis.status,
                                    pageReason = analysis.reason,
                                    spans = analysis.spans,
                                    errorMessage = null
                                )
                            } else {
                                state.copy(workingPdfFile = workingFile)
                            }
                        } else {
                            state
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    withContext(NonCancellable + ioDispatcher) {
                        snapshotManager.cleanup()
                    }
                    if (!isCleared && sessionId == activeSessionId) {
                        activePassword = null
                        sourceWasEncrypted = false
                        sourceAccessPermission = null
                        clearSpanCache()
                        _uiState.value = DirectTextEditUiState(errorMessage = INIT_SESSION_ERROR)
                        _events.tryEmit(DirectTextEditEvent.Error(INIT_SESSION_ERROR))
                    }
                }
            }
        }
    }

    /**
     * Re-analyzes editable text spans when the user navigates to [pageIndex].
     */
    fun onPageChanged(pageIndex: Int) {
        val currentState = _uiState.value
        if (isCleared || !currentState.isActive) return

        val targetPage = if (currentState.pageCount > 0) {
            pageIndex.coerceIn(0, currentState.pageCount - 1)
        } else {
            pageIndex.coerceAtLeast(0)
        }
        if (targetPage == currentState.currentPage &&
            currentState.pageStatus != null &&
            !currentState.isAnalyzing
        ) {
            return
        }

        analysisJob?.cancel()
        val cachedAnalysis = getCachedSpanAnalysis(targetPage)
        if (cachedAnalysis != null) {
            analysisJob = null
            _uiState.update { state ->
                state.copy(
                    currentPage = targetPage,
                    selectedSpanId = null,
                    showEditSheet = false,
                    isAnalyzing = false,
                    spans = cachedAnalysis.spans,
                    pageStatus = cachedAnalysis.status,
                    pageReason = cachedAnalysis.reason,
                    errorMessage = null
                )
            }
            return
        }

        val sessionId = activeSessionId
        val password = activePassword

        _uiState.update { state ->
            state.copy(
                currentPage = targetPage,
                selectedSpanId = null,
                showEditSheet = false,
                isAnalyzing = true,
                spans = emptyList(),
                pageStatus = null,
                pageReason = null,
                errorMessage = null
            )
        }

        analysisJob = viewModelScope.launch {
            operationMutex.withLock {
                if (isCleared || sessionId != activeSessionId) return@withLock
                val state = _uiState.value
                if (!state.isActive || state.currentPage != targetPage) return@withLock

                val workingFile = snapshotManager.workingFile ?: state.workingPdfFile
                if (workingFile == null || !workingFile.exists()) {
                    _uiState.update { s ->
                        if (s.isActive && sessionId == activeSessionId && s.currentPage == targetPage) {
                            s.copy(
                                isAnalyzing = false,
                                pageStatus = PageEditabilityStatus.ENCRYPTED_OR_UNSUPPORTED,
                                pageReason = ANALYZE_PAGE_ERROR,
                                spans = emptyList()
                            )
                        } else {
                            s
                        }
                    }
                    return@withLock
                }

                try {
                    val analysis = withContext(ioDispatcher) {
                        engine.analyzePage(
                            sourcePdfFile = workingFile,
                            sourceUri = null,
                            password = password,
                            pageIndex = targetPage
                        )
                    }
                    ensureActive()
                    if (isCleared || sessionId != activeSessionId) return@withLock

                    putCachedSpanAnalysis(targetPage, analysis)
                    _uiState.update { s ->
                        if (s.isActive && sessionId == activeSessionId && s.currentPage == targetPage) {
                            s.copy(
                                isAnalyzing = false,
                                pageStatus = analysis.status,
                                pageReason = analysis.reason,
                                spans = analysis.spans
                            )
                        } else {
                            s
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    if (!isCleared && sessionId == activeSessionId) {
                        _uiState.update { s ->
                            if (s.isActive && s.currentPage == targetPage) {
                                s.copy(
                                    isAnalyzing = false,
                                    pageStatus = PageEditabilityStatus.ENCRYPTED_OR_UNSUPPORTED,
                                    pageReason = ANALYZE_PAGE_ERROR,
                                    spans = emptyList()
                                )
                            } else {
                                s
                            }
                        }
                    }
                }
            }
        }
    }

    /**
     * Selects a span on the current page and opens the edit sheet.
     */
    fun onSpanSelected(spanId: String) {
        val state = _uiState.value
        if (isCleared || !state.isActive || state.isApplyingEdit || state.isSaving) return
        if (state.spans.none { it.id == spanId && it.pageIndex == state.currentPage }) return

        _uiState.update {
            it.copy(
                selectedSpanId = spanId,
                showEditSheet = true,
                errorMessage = null
            )
        }
    }

    /**
     * Closes the span edit sheet when no write operation is actively executing.
     */
    fun dismissEditSheet() {
        if (_uiState.value.isApplyingEdit) return
        _uiState.update {
            it.copy(
                showEditSheet = false,
                selectedSpanId = null,
                errorMessage = null
            )
        }
    }

    /**
     * Captures a pre-edit snapshot, applies [newText] directly to the selected PDF content-stream
     * operator in `working.pdf`, refreshes spans, and updates Undo/Redo state.
     */
    fun applySpanEdit(newText: String) {
        val preState = _uiState.value
        if (isCleared || !preState.isActive || preState.isApplyingEdit || preState.isSaving) return
        if (preState.selectedSpanId == null) return

        analysisJob?.cancel()
        analysisJob = null

        _uiState.update {
            it.copy(
                isApplyingEdit = true,
                errorMessage = null,
                statusMessage = null
            )
        }

        val sessionId = activeSessionId
        activeMutationJob = viewModelScope.launch {
            operationMutex.withLock {
                if (isCleared || sessionId != activeSessionId) return@withLock

                val state = _uiState.value
                val targetSpanId = state.selectedSpanId
                val targetPage = state.currentPage
                val workingFile = snapshotManager.workingFile
                val password = activePassword

                if (!state.isActive || targetSpanId == null || workingFile == null || !workingFile.exists()) {
                    _uiState.update { it.copy(isApplyingEdit = false) }
                    return@withLock
                }

                var snapshotCaptured = false
                var committed = false
                try {
                    val outcome = withContext(ioDispatcher) {
                        snapshotManager.capturePreEditSnapshot()
                        snapshotCaptured = true

                        val result = engine.applyEdit(
                            sourcePdfFile = workingFile,
                            outputFile = workingFile,
                            request = DirectTextEditRequest(
                                pageIndex = targetPage,
                                targetSpanId = targetSpanId,
                                newText = newText
                            ),
                            password = password,
                            preserveEncryption = false
                        )

                        when (result) {
                            is DirectTextEditResult.Success,
                            is DirectTextEditResult.FontFallbackUsed -> {
                                snapshotManager.commitEditClearRedo()
                                committed = true
                                val analysis = engine.analyzePage(
                                    sourcePdfFile = workingFile,
                                    sourceUri = null,
                                    password = password,
                                    pageIndex = targetPage
                                )
                                result to analysis
                            }

                            is DirectTextEditResult.ScannedOnly -> {
                                snapshotManager.discardLastPreEditSnapshot()
                                snapshotCaptured = false
                                result to null
                            }

                            is DirectTextEditResult.Error -> {
                                if (snapshotCaptured) {
                                    snapshotManager.restoreLastPreEditSnapshotAndDiscard()
                                } else {
                                    snapshotManager.discardLastPreEditSnapshot()
                                }
                                snapshotCaptured = false
                                result to null
                            }
                        }
                    }

                    ensureActive()
                    if (isCleared || sessionId != activeSessionId) return@withLock

                    val (result, analysis) = outcome
                    when (result) {
                        is DirectTextEditResult.Success -> {
                            invalidateCachedSpanPage(targetPage)
                            if (analysis != null) {
                                putCachedSpanAnalysis(targetPage, analysis)
                            }
                            val nextVersion = ++renderVersionCounter
                            _uiState.update { s ->
                                val isSamePage = s.currentPage == targetPage
                                s.copy(
                                    workingPdfFile = workingFile,
                                    isApplyingEdit = false,
                                    showEditSheet = false,
                                    selectedSpanId = null,
                                    pageStatus = if (isSamePage) analysis?.status ?: s.pageStatus else s.pageStatus,
                                    pageReason = if (isSamePage && analysis != null) analysis.reason else s.pageReason,
                                    spans = if (isSamePage) analysis?.spans ?: s.spans else s.spans,
                                    canUndo = snapshotManager.canUndo,
                                    canRedo = snapshotManager.canRedo,
                                    undoDepth = snapshotManager.undoCount,
                                    redoDepth = snapshotManager.redoCount,
                                    hasUnsavedChanges = snapshotManager.hasUnsavedChanges,
                                    editCount = s.editCount + 1,
                                    workingRenderVersion = nextVersion,
                                    statusMessage = TEXT_UPDATED_STATUS,
                                    errorMessage = null
                                )
                            }
                            _events.tryEmit(
                                DirectTextEditEvent.PageUpdated(
                                    pageIndex = targetPage,
                                    renderVersion = nextVersion,
                                    workingFile = workingFile
                                )
                            )
                        }

                        is DirectTextEditResult.FontFallbackUsed -> {
                            invalidateCachedSpanPage(targetPage)
                            if (analysis != null) {
                                putCachedSpanAnalysis(targetPage, analysis)
                            }
                            val nextVersion = ++renderVersionCounter
                            _uiState.update { s ->
                                val isSamePage = s.currentPage == targetPage
                                s.copy(
                                    workingPdfFile = workingFile,
                                    isApplyingEdit = false,
                                    showEditSheet = false,
                                    selectedSpanId = null,
                                    pageStatus = if (isSamePage) analysis?.status ?: s.pageStatus else s.pageStatus,
                                    pageReason = if (isSamePage && analysis != null) analysis.reason else s.pageReason,
                                    spans = if (isSamePage) analysis?.spans ?: s.spans else s.spans,
                                    canUndo = snapshotManager.canUndo,
                                    canRedo = snapshotManager.canRedo,
                                    undoDepth = snapshotManager.undoCount,
                                    redoDepth = snapshotManager.redoCount,
                                    hasUnsavedChanges = snapshotManager.hasUnsavedChanges,
                                    editCount = s.editCount + 1,
                                    workingRenderVersion = nextVersion,
                                    statusMessage = FALLBACK_UPDATED_STATUS,
                                    errorMessage = null
                                )
                            }
                            _events.tryEmit(
                                DirectTextEditEvent.PageUpdated(
                                    pageIndex = targetPage,
                                    renderVersion = nextVersion,
                                    workingFile = workingFile
                                )
                            )
                            _events.tryEmit(DirectTextEditEvent.FontFallbackNotice)
                        }

                        is DirectTextEditResult.ScannedOnly -> {
                            invalidateCachedSpanPage(targetPage)
                            val safeMessage = sanitizeErrorMessage(result.reason, newText, SCANNED_PAGE_ERROR)
                            _uiState.update { s ->
                                val isSamePage = s.currentPage == targetPage
                                s.copy(
                                    isApplyingEdit = false,
                                    pageStatus = if (isSamePage) PageEditabilityStatus.SCANNED_NO_TEXT else s.pageStatus,
                                    pageReason = if (isSamePage) safeMessage else s.pageReason,
                                    canUndo = snapshotManager.canUndo,
                                    canRedo = snapshotManager.canRedo,
                                    undoDepth = snapshotManager.undoCount,
                                    redoDepth = snapshotManager.redoCount,
                                    hasUnsavedChanges = snapshotManager.hasUnsavedChanges,
                                    errorMessage = safeMessage
                                )
                            }
                            _events.tryEmit(DirectTextEditEvent.Error(safeMessage))
                        }

                        is DirectTextEditResult.Error -> {
                            val safeMessage = sanitizeErrorMessage(result.message, newText, APPLY_EDIT_ERROR)
                            _uiState.update { s ->
                                s.copy(
                                    isApplyingEdit = false,
                                    canUndo = snapshotManager.canUndo,
                                    canRedo = snapshotManager.canRedo,
                                    undoDepth = snapshotManager.undoCount,
                                    redoDepth = snapshotManager.redoCount,
                                    hasUnsavedChanges = snapshotManager.hasUnsavedChanges,
                                    errorMessage = safeMessage
                                )
                            }
                            _events.tryEmit(DirectTextEditEvent.Error(safeMessage))
                        }
                    }
                } catch (e: CancellationException) {
                    if (snapshotCaptured && !committed) {
                        withContext(NonCancellable + ioDispatcher) {
                            snapshotManager.restoreLastPreEditSnapshotAndDiscard()
                        }
                    }
                    throw e
                } catch (_: Throwable) {
                    if (snapshotCaptured && !committed) {
                        withContext(NonCancellable + ioDispatcher) {
                            snapshotManager.restoreLastPreEditSnapshotAndDiscard()
                        }
                    }
                    if (!isCleared && sessionId == activeSessionId) {
                        _uiState.update { s ->
                            s.copy(
                                isApplyingEdit = false,
                                canUndo = snapshotManager.canUndo,
                                canRedo = snapshotManager.canRedo,
                                undoDepth = snapshotManager.undoCount,
                                redoDepth = snapshotManager.redoCount,
                                hasUnsavedChanges = snapshotManager.hasUnsavedChanges,
                                errorMessage = APPLY_EDIT_ERROR
                            )
                        }
                        _events.tryEmit(DirectTextEditEvent.Error(APPLY_EDIT_ERROR))
                    }
                }
            }
        }
    }

    /**
     * Restores the previous PDF snapshot from disk and refreshes the current page spans.
     */
    fun undo() {
        restoreHistoryStep(isUndo = true)
    }

    /**
     * Re-applies the next undone PDF snapshot from disk and refreshes the current page spans.
     */
    fun redo() {
        restoreHistoryStep(isUndo = false)
    }

    private fun restoreHistoryStep(isUndo: Boolean) {
        val preState = _uiState.value
        if (isCleared || !preState.isActive || preState.isApplyingEdit || preState.isSaving) return
        if (isUndo && !preState.canUndo) return
        if (!isUndo && !preState.canRedo) return

        analysisJob?.cancel()
        analysisJob = null

        _uiState.update {
            it.copy(
                isApplyingEdit = true,
                errorMessage = null,
                statusMessage = null
            )
        }

        val sessionId = activeSessionId
        activeMutationJob = viewModelScope.launch {
            operationMutex.withLock {
                if (isCleared || sessionId != activeSessionId) return@withLock
                val targetPage = _uiState.value.currentPage
                val password = activePassword

                try {
                    val outcome = withContext(ioDispatcher) {
                        val changed = if (isUndo) {
                            snapshotManager.undo()
                        } else {
                            snapshotManager.redo()
                        }
                        if (!changed) return@withContext null

                        val restoredFile = snapshotManager.workingFile ?: return@withContext null
                        val analysis = engine.analyzePage(
                            sourcePdfFile = restoredFile,
                            sourceUri = null,
                            password = password,
                            pageIndex = targetPage
                        )
                        restoredFile to analysis
                    }

                    ensureActive()
                    if (isCleared || sessionId != activeSessionId) return@withLock

                    if (outcome == null) {
                        _uiState.update { s ->
                            s.copy(
                                isApplyingEdit = false,
                                canUndo = snapshotManager.canUndo,
                                canRedo = snapshotManager.canRedo,
                                undoDepth = snapshotManager.undoCount,
                                redoDepth = snapshotManager.redoCount,
                                hasUnsavedChanges = snapshotManager.hasUnsavedChanges
                            )
                        }
                        return@withLock
                    }

                    val (restoredFile, analysis) = outcome
                    clearSpanCache()
                    putCachedSpanAnalysis(targetPage, analysis)
                    val nextVersion = ++renderVersionCounter
                    _uiState.update { s ->
                        val isSamePage = s.currentPage == targetPage
                        s.copy(
                            workingPdfFile = restoredFile,
                            isApplyingEdit = false,
                            showEditSheet = false,
                            selectedSpanId = null,
                            pageStatus = if (isSamePage) analysis.status else s.pageStatus,
                            pageReason = if (isSamePage) analysis.reason else s.pageReason,
                            spans = if (isSamePage) analysis.spans else s.spans,
                            canUndo = snapshotManager.canUndo,
                            canRedo = snapshotManager.canRedo,
                            undoDepth = snapshotManager.undoCount,
                            redoDepth = snapshotManager.redoCount,
                            hasUnsavedChanges = snapshotManager.hasUnsavedChanges,
                            workingRenderVersion = nextVersion,
                            statusMessage = if (isUndo) UNDONE_STATUS else REDONE_STATUS,
                            errorMessage = null
                        )
                    }
                    _events.tryEmit(
                        DirectTextEditEvent.PageUpdated(
                            pageIndex = targetPage,
                            renderVersion = nextVersion,
                            workingFile = restoredFile
                        )
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    if (!isCleared && sessionId == activeSessionId) {
                        val message = if (isUndo) UNDO_ERROR else REDO_ERROR
                        _uiState.update { s ->
                            s.copy(
                                isApplyingEdit = false,
                                canUndo = snapshotManager.canUndo,
                                canRedo = snapshotManager.canRedo,
                                undoDepth = snapshotManager.undoCount,
                                redoDepth = snapshotManager.redoCount,
                                hasUnsavedChanges = snapshotManager.hasUnsavedChanges,
                                errorMessage = message
                            )
                        }
                        _events.tryEmit(DirectTextEditEvent.Error(message))
                    }
                }
            }
        }
    }

    /**
     * Exports the current edited working copy to `Downloads/OmniPDF/`, cleans up all temporary
     * session files, resets edit state, and emits [DirectTextEditEvent.SavedCopy] followed by
     * [DirectTextEditEvent.ExitedEditMode].
     */
    fun saveCopyToDownloads(desiredFileName: String? = null) {
        val preState = _uiState.value
        if (isCleared || !preState.isActive || preState.isSaving || preState.isApplyingEdit) return

        analysisJob?.cancel()
        analysisJob = null

        _uiState.update {
            it.copy(
                isSaving = true,
                showDiscardDialog = false,
                errorMessage = null
            )
        }

        val sessionId = activeSessionId
        activeMutationJob = viewModelScope.launch {
            operationMutex.withLock {
                if (isCleared || sessionId != activeSessionId) return@withLock

                val state = _uiState.value
                val workingFile = snapshotManager.workingFile
                if (!state.isActive || workingFile == null || !workingFile.exists() || workingFile.length() <= 0L) {
                    _uiState.update {
                        it.copy(
                            isSaving = false,
                            errorMessage = NO_WORKING_FILE_ERROR
                        )
                    }
                    _events.tryEmit(DirectTextEditEvent.Error(NO_WORKING_FILE_ERROR))
                    return@withLock
                }

                val outputFileName = sanitizeEditedOutputName(desiredFileName, state.sourceDisplayName)
                val shouldEncrypt = sourceWasEncrypted
                val passwordForExport = activePassword
                val permissionForExport = sourceAccessPermission
                var tempEncryptedExport: File? = null
                try {
                    val savedUri = withContext(ioDispatcher) {
                        val fileToSave = if (shouldEncrypt) {
                            engine.createEncryptedExportCopy(
                                sourcePdfFile = workingFile,
                                userPassword = passwordForExport.orEmpty(),
                                accessPermission = permissionForExport
                            ).also { tempEncryptedExport = it }
                        } else {
                            workingFile
                        }
                        saveCopyToDownloadsFn(fileToSave, outputFileName)
                    }
                    ensureActive()
                    if (isCleared || sessionId != activeSessionId) return@withLock

                    withContext(NonCancellable + ioDispatcher) {
                        snapshotManager.cleanup()
                    }
                    activePassword = null
                    sourceWasEncrypted = false
                    sourceAccessPermission = null
                    activeSessionId++
                    clearSpanCache()
                    _uiState.value = DirectTextEditUiState(
                        savedDocumentUri = savedUri,
                        savedDocumentName = outputFileName
                    )
                    _events.tryEmit(DirectTextEditEvent.SavedCopy(savedUri, outputFileName))
                    _events.tryEmit(DirectTextEditEvent.ExitedEditMode)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    if (!isCleared && sessionId == activeSessionId) {
                        _uiState.update {
                            it.copy(
                                isSaving = false,
                                errorMessage = SAVE_COPY_ERROR
                            )
                        }
                        _events.tryEmit(DirectTextEditEvent.Error(SAVE_COPY_ERROR))
                    }
                } finally {
                    withContext(NonCancellable + ioDispatcher) {
                        tempEncryptedExport?.delete()
                    }
                }
            }
        }
    }

    /**
     * Streams the current edited working copy to a SAF [destinationUri] (e.g., from
     * `CreateDocument("application/pdf")`), cleans up all temporary session files, resets edit
     * state, and emits [DirectTextEditEvent.SavedCopy] followed by
     * [DirectTextEditEvent.ExitedEditMode].
     */
    fun saveCopyToUri(destinationUri: Uri, displayName: String? = null) {
        val preState = _uiState.value
        if (isCleared || !preState.isActive || preState.isSaving || preState.isApplyingEdit) return

        analysisJob?.cancel()
        analysisJob = null

        _uiState.update {
            it.copy(
                isSaving = true,
                showDiscardDialog = false,
                errorMessage = null
            )
        }

        val sessionId = activeSessionId
        activeMutationJob = viewModelScope.launch {
            operationMutex.withLock {
                if (isCleared || sessionId != activeSessionId) return@withLock

                val state = _uiState.value
                val workingFile = snapshotManager.workingFile
                if (!state.isActive || workingFile == null || !workingFile.exists() || workingFile.length() <= 0L) {
                    _uiState.update {
                        it.copy(
                            isSaving = false,
                            errorMessage = NO_WORKING_FILE_ERROR
                        )
                    }
                    _events.tryEmit(DirectTextEditEvent.Error(NO_WORKING_FILE_ERROR))
                    return@withLock
                }

                val outputFileName = sanitizeEditedOutputName(displayName, state.sourceDisplayName)
                val shouldEncrypt = sourceWasEncrypted
                val passwordForExport = activePassword
                val permissionForExport = sourceAccessPermission
                var tempEncryptedExport: File? = null
                try {
                    withContext(ioDispatcher) {
                        val fileToSave = if (shouldEncrypt) {
                            engine.createEncryptedExportCopy(
                                sourcePdfFile = workingFile,
                                userPassword = passwordForExport.orEmpty(),
                                accessPermission = permissionForExport
                            ).also { tempEncryptedExport = it }
                        } else {
                            workingFile
                        }
                        saveCopyToUriFn(fileToSave, destinationUri)
                    }
                    ensureActive()
                    if (isCleared || sessionId != activeSessionId) return@withLock

                    withContext(NonCancellable + ioDispatcher) {
                        snapshotManager.cleanup()
                    }
                    activePassword = null
                    sourceWasEncrypted = false
                    sourceAccessPermission = null
                    activeSessionId++
                    clearSpanCache()
                    _uiState.value = DirectTextEditUiState(
                        savedDocumentUri = destinationUri,
                        savedDocumentName = outputFileName
                    )
                    _events.tryEmit(DirectTextEditEvent.SavedCopy(destinationUri, outputFileName))
                    _events.tryEmit(DirectTextEditEvent.ExitedEditMode)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    if (!isCleared && sessionId == activeSessionId) {
                        _uiState.update {
                            it.copy(
                                isSaving = false,
                                errorMessage = SAVE_COPY_ERROR
                            )
                        }
                        _events.tryEmit(DirectTextEditEvent.Error(SAVE_COPY_ERROR))
                    }
                } finally {
                    withContext(NonCancellable + ioDispatcher) {
                        tempEncryptedExport?.delete()
                    }
                }
            }
        }
    }

    /**
     * Prompts the user before discarding unsaved edits; exits immediately if no edits exist.
     */
    fun requestExitEditMode() {
        val state = _uiState.value
        if (!state.isActive) return

        if (state.hasUnsavedChanges || snapshotManager.hasUnsavedChanges) {
            _uiState.update { it.copy(showDiscardDialog = true) }
        } else {
            confirmExitEditMode()
        }
    }

    /**
     * Dismisses the discard-changes confirmation dialog.
     */
    fun dismissDiscardDialog() {
        _uiState.update { it.copy(showDiscardDialog = false) }
    }

    /**
     * Cancels active edit jobs, deletes all temporary session files, resets UI state, and emits
     * [DirectTextEditEvent.ExitedEditMode].
     */
    fun confirmExitEditMode() {
        val exitSessionId = ++activeSessionId
        activePassword = null
        sourceWasEncrypted = false
        sourceAccessPermission = null
        clearSpanCache()
        analysisJob?.cancel()
        analysisJob = null
        activeMutationJob?.cancel()
        activeMutationJob = null
        _uiState.value = DirectTextEditUiState()

        viewModelScope.launch {
            operationMutex.withLock {
                if (activeSessionId != exitSessionId) return@withLock
                withContext(NonCancellable + ioDispatcher) {
                    snapshotManager.cleanup()
                    clearPdfBoxScratchFn()
                }
                if (!isCleared && activeSessionId == exitSessionId) {
                    _events.tryEmit(DirectTextEditEvent.ExitedEditMode)
                }
            }
        }
    }

    /**
     * Clears the current error message from UI state.
     */
    fun clearError() {
        _uiState.update { it.copy(errorMessage = null) }
    }

    /**
     * Suggests a safe `<base>_edited.pdf` filename derived from [sourceDisplayName].
     */
    fun suggestEditedFileName(sourceDisplayName: String): String =
        Companion.suggestEditedFileName(sourceDisplayName)

    override fun onCleared() {
        isCleared = true
        activeSessionId++
        activePassword = null
        sourceWasEncrypted = false
        sourceAccessPermission = null
        clearSpanCache()
        analysisJob?.cancel()
        analysisJob = null
        activeMutationJob?.cancel()
        activeMutationJob = null
        snapshotManager.cleanup()
        clearPdfBoxScratchFn()
        super.onCleared()
    }

    private fun sanitizeEditedOutputName(
        desiredFileName: String?,
        sourceDisplayName: String
    ): String {
        val fallback = suggestEditedFileName(sourceDisplayName)
        val raw = desiredFileName?.takeIf { it.isNotBlank() } ?: return fallback
        val sanitized = FileStorageHelper.sanitizeSafeFileName(raw, fallback)
        return if (sanitized.endsWith(PDF_EXTENSION, ignoreCase = true)) {
            sanitized
        } else {
            val base = sanitized.take(MAX_OUTPUT_BASE_LENGTH)
            FileStorageHelper.sanitizeSafeFileName("$base$PDF_EXTENSION", fallback)
        }
    }

    private fun sanitizeErrorMessage(
        rawMessage: String,
        userText: String,
        fallback: String
    ): String {
        if (rawMessage.isBlank()) return fallback
        if (userText.isNotEmpty() && rawMessage.contains(userText)) return fallback
        return rawMessage
    }

    private fun getCachedSpanAnalysis(pageIndex: Int): PageEditabilityAnalysis? =
        synchronized(spanCache) { spanCache[pageIndex] }

    private fun putCachedSpanAnalysis(pageIndex: Int, analysis: PageEditabilityAnalysis) {
        synchronized(spanCache) { spanCache[pageIndex] = analysis }
    }

    private fun invalidateCachedSpanPage(pageIndex: Int) {
        synchronized(spanCache) { spanCache.remove(pageIndex) }
    }

    private fun clearSpanCache() {
        synchronized(spanCache) { spanCache.clear() }
    }

    internal fun cachedSpanPageCountForTest(): Int = synchronized(spanCache) { spanCache.size }

    internal fun isPageSpanCachedForTest(pageIndex: Int): Boolean =
        synchronized(spanCache) { spanCache.containsKey(pageIndex) }

    companion object {
        const val MAX_CACHED_SPAN_PAGES = 10
        private const val WORK_TEMP_DIR_NAME = "work_temp"
        private const val SOURCE_TEMP_PREFIX = "direct_edit_src_"
        private const val DEFAULT_DOCUMENT_NAME = "Document.pdf"
        private const val DEFAULT_EDITED_FILE_NAME = "Document_edited.pdf"
        private const val PDF_EXTENSION = ".pdf"
        private const val EDITED_SUFFIX = "_edited.pdf"
        private const val MAX_OUTPUT_BASE_LENGTH = 96

        private const val INIT_SESSION_ERROR = "Unable to open PDF for text editing."
        private const val ANALYZE_PAGE_ERROR = "Unable to inspect this PDF page."
        private const val APPLY_EDIT_ERROR = "Failed to apply direct text edit."
        private const val SCANNED_PAGE_ERROR = "This page contains no editable vector text."
        private const val UNDO_ERROR = "Unable to undo edit."
        private const val REDO_ERROR = "Unable to redo edit."
        private const val SAVE_COPY_ERROR = "Unable to save edited PDF copy."
        private const val NO_WORKING_FILE_ERROR = "No edited PDF is available to save."
        private const val TEXT_UPDATED_STATUS = "Text updated."
        private const val FALLBACK_UPDATED_STATUS = "Applied with fallback font."
        private const val UNDONE_STATUS = "Undid last edit."
        private const val REDONE_STATUS = "Redid edit."

        /**
         * Suggests a safe `<base>_edited.pdf` filename derived from [sourceDisplayName].
         */
        fun suggestEditedFileName(sourceDisplayName: String): String {
            val sanitized = FileStorageHelper.sanitizeSafeFileName(
                rawName = sourceDisplayName.ifBlank { DEFAULT_DOCUMENT_NAME },
                fallbackName = DEFAULT_DOCUMENT_NAME
            )
            val baseName = if (sanitized.endsWith(PDF_EXTENSION, ignoreCase = true)) {
                sanitized.dropLast(PDF_EXTENSION.length)
            } else {
                sanitized.substringBeforeLast('.', sanitized)
            }.trimEnd('.', '_', '-', ' ')
                .take(MAX_OUTPUT_BASE_LENGTH)
                .ifBlank { "Document" }
            return FileStorageHelper.sanitizeSafeFileName(
                rawName = "$baseName$EDITED_SUFFIX",
                fallbackName = DEFAULT_EDITED_FILE_NAME
            )
        }

        private fun writeFileToUri(context: Context, sourceFile: File, destinationUri: Uri) {
            if (!sourceFile.exists() || !sourceFile.isFile || sourceFile.length() <= 0L) {
                throw IOException("Working PDF file is unavailable.")
            }
            val resolver = context.contentResolver
            val truncatingStream = runCatching {
                resolver.openOutputStream(destinationUri, "wt")
            }.getOrNull() ?: runCatching {
                resolver.openOutputStream(destinationUri, "rwt")
            }.getOrNull()

            if (truncatingStream != null) {
                sourceFile.inputStream().buffered().use { input ->
                    truncatingStream.buffered().use { output ->
                        input.copyTo(output, DEFAULT_BUFFER_SIZE)
                        output.flush()
                    }
                }
                return
            }

            val pfd = runCatching {
                resolver.openFileDescriptor(destinationUri, "rw")
            }.getOrNull() ?: throw IOException(
                "Destination does not support safe truncating writes. Choose a new filename instead."
            )

            pfd.use { descriptor ->
                FileOutputStream(descriptor.fileDescriptor).use { fos ->
                    fos.channel.truncate(0L)
                    sourceFile.inputStream().buffered().use { input ->
                        val output = fos.buffered()
                        input.copyTo(output, DEFAULT_BUFFER_SIZE)
                        output.flush()
                    }
                    fos.channel.force(true)
                }
            }
        }
    }
}
