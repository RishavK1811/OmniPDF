package com.offlinepdf.app.ui.tools.watermark

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.core.net.toUri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.offlinepdf.app.data.engine.NativePdfRenderEngine
import com.offlinepdf.app.data.engine.PdfOverlayEngine
import com.offlinepdf.app.data.repository.FileStorageHelper
import com.offlinepdf.app.di.IoDispatcher
import com.offlinepdf.app.domain.model.PageNumberConfig
import com.offlinepdf.app.domain.model.PageNumberPosition
import com.offlinepdf.app.domain.model.PdfDocumentInfo
import com.offlinepdf.app.domain.model.WatermarkConfig
import com.offlinepdf.app.domain.model.WatermarkPosition
import com.offlinepdf.app.domain.model.WorkResult
import com.offlinepdf.app.domain.repository.RecentFilesRepository
import com.offlinepdf.app.domain.usecase.InspectPdfUseCase
import com.offlinepdf.app.domain.usecase.WatermarkAndPageNumbersUseCase
import com.offlinepdf.app.ui.navigation.AppRoutes
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject

data class WatermarkUiState(
    val selectedFile: PdfDocumentInfo? = null,
    val enableWatermark: Boolean = true,
    val watermarkText: String = "CONFIDENTIAL",
    val watermarkOpacity: Float = 0.25f,
    val watermarkAngleDegrees: Float = WatermarkConfig.DEFAULT_ANGLE_DEGREES,
    val watermarkFontSizePt: Float = 44f,
    val watermarkColorArgb: Int = DEFAULT_WATERMARK_COLOR,
    val watermarkPosition: WatermarkPosition = WatermarkPosition.DIAGONAL_CENTER,
    val watermarkPageRange: String = "",
    val enablePageNumbers: Boolean = true,
    val pageNumberPosition: PageNumberPosition = PageNumberPosition.BOTTOM_CENTER,
    val includeTotalPages: Boolean = true,
    val outputFileName: String = "watermarked_document.pdf",
    val previewBitmap: Bitmap? = null,
    val isLoadingPreview: Boolean = false,
    val isInspecting: Boolean = false,
    val progressPercent: Int? = null,
    val progressMessage: String = "",
    val errorMessage: String? = null,
    val successOutputUri: Uri? = null,
    val successSummary: String = ""
) {
    companion object {
        const val DEFAULT_WATERMARK_COLOR = 0xFF94A3B8.toInt()
    }
}

@HiltViewModel
class WatermarkViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    @param:ApplicationContext private val context: Context,
    private val inspectPdfUseCase: InspectPdfUseCase,
    private val watermarkAndPageNumbersUseCase: WatermarkAndPageNumbersUseCase,
    private val nativePdfRenderEngine: NativePdfRenderEngine,
    private val fileStorageHelper: FileStorageHelper,
    private val recentFilesRepository: RecentFilesRepository,
    @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher
) : ViewModel() {

    private val _uiState = MutableStateFlow(WatermarkUiState())
    val uiState: StateFlow<WatermarkUiState> = _uiState.asStateFlow()

    private var inspectJob: Job? = null
    private var activeWorkJob: Job? = null
    private var previewJob: Job? = null
    private var inspectRequestId: Long = 0L
    private var pendingInspectUri: Uri? = null
    private var ownedExternalInboxUri: Uri? = null

    init {
        val initialUri = AppRoutes.decodeRouteUri(savedStateHandle.get<String>(AppRoutes.WATERMARK_ARG_URI))
        if (initialUri != null) {
            selectPdf(initialUri)
        }
    }

    fun selectPdf(uri: Uri) {
        inspectJob?.cancel()
        activeWorkJob?.cancel()
        activeWorkJob = null
        previewJob?.cancel()
        val requestId = ++inspectRequestId
        pendingInspectUri = uri
        val previousOwned = ownedExternalInboxUri
        if (previousOwned != null && previousOwned != uri) {
            releaseExternalInboxUriAsync(previousOwned)
            ownedExternalInboxUri = null
        }
        val isExternalInbox = fileStorageHelper.isExternalInboxUri(uri)
        if (isExternalInbox) {
            ownedExternalInboxUri = uri
        }
        inspectJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    selectedFile = null,
                    isInspecting = true,
                    progressPercent = null,
                    progressMessage = "",
                    errorMessage = null,
                    previewBitmap = null,
                    isLoadingPreview = false
                )
            }
            inspectPdfUseCase(uri).fold(
                onSuccess = { info ->
                    if (requestId != inspectRequestId || pendingInspectUri != uri) return@fold
                    if (info.isEncrypted) {
                        if (isExternalInbox && ownedExternalInboxUri == uri) {
                            ownedExternalInboxUri = null
                            releaseExternalInboxUriAsync(uri)
                        }
                        _uiState.update {
                            it.copy(
                                isInspecting = false,
                                errorMessage = "This PDF is password-protected. Unlock it first."
                            )
                        }
                    } else {
                        val base = info.name
                            .removeSuffix(".pdf")
                            .removeSuffix(".PDF")
                            .ifBlank { "document" }
                        _uiState.update {
                            it.copy(
                                selectedFile = info,
                                outputFileName = "${base}_stamped.pdf",
                                isInspecting = false,
                                errorMessage = null
                            )
                        }
                        loadPageOnePreview(uri)
                    }
                },
                onFailure = { error ->
                    if (requestId != inspectRequestId || pendingInspectUri != uri) return@fold
                    if (isExternalInbox && ownedExternalInboxUri == uri) {
                        ownedExternalInboxUri = null
                        releaseExternalInboxUriAsync(uri)
                    }
                    _uiState.update {
                        it.copy(
                            isInspecting = false,
                            errorMessage = error.message ?: "Failed to inspect selected PDF."
                        )
                    }
                }
            )
        }
    }

    private fun loadPageOnePreview(uri: Uri) {
        previewJob?.cancel()
        previewJob = viewModelScope.launch {
            _uiState.update { it.copy(isLoadingPreview = true, previewBitmap = null) }
            val bitmap = try {
                nativePdfRenderEngine.renderPageThumbnailFromUri(
                    context = context,
                    uri = uri,
                    pageIndex = 0,
                    targetWidthPx = PREVIEW_TARGET_WIDTH_PX
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                null
            }

            _uiState.update { state ->
                if (state.selectedFile?.uri == uri) {
                    state.copy(previewBitmap = bitmap, isLoadingPreview = false)
                } else {
                    state.copy(isLoadingPreview = false)
                }
            }
        }
    }

    fun clearFile() {
        inspectJob?.cancel()
        inspectJob = null
        activeWorkJob?.cancel()
        activeWorkJob = null
        previewJob?.cancel()
        previewJob = null
        inspectRequestId++
        pendingInspectUri = null
        val uriToRelease = ownedExternalInboxUri
        ownedExternalInboxUri = null
        if (uriToRelease != null) {
            releaseExternalInboxUriAsync(uriToRelease)
        }
        _uiState.update {
            it.copy(
                selectedFile = null,
                isInspecting = false,
                progressPercent = null,
                progressMessage = "",
                previewBitmap = null,
                isLoadingPreview = false,
                errorMessage = null
            )
        }
    }

    private fun releaseExternalInboxUriAsync(uri: Uri) {
        CoroutineScope(ioDispatcher + NonCancellable).launch {
            fileStorageHelper.releaseExternalInboxUri(uri)
        }
    }

    fun toggleWatermark(enabled: Boolean) {
        _uiState.update { it.copy(enableWatermark = enabled, errorMessage = null) }
    }

    fun updateWatermarkText(text: String) {
        _uiState.update { it.copy(watermarkText = text, errorMessage = null) }
    }

    fun applyPreset(presetText: String) {
        _uiState.update {
            it.copy(
                enableWatermark = true,
                watermarkText = presetText,
                errorMessage = null
            )
        }
    }

    fun appendDateToWatermarkText() {
        val stamp = formatTodayStamp()
        _uiState.update { state ->
            val current = state.watermarkText.trim()
            val next = when {
                current.isEmpty() -> stamp
                current.contains(stamp, ignoreCase = true) -> current
                else -> "$current - $stamp"
            }
            state.copy(
                enableWatermark = true,
                watermarkText = next,
                errorMessage = null
            )
        }
    }

    fun updateWatermarkOpacity(opacity: Float) {
        _uiState.update { it.copy(watermarkOpacity = opacity.coerceIn(0.10f, 0.80f)) }
    }

    fun updateWatermarkAngle(angleDegrees: Float) {
        _uiState.update {
            it.copy(watermarkAngleDegrees = WatermarkConfig.clampAngleDegrees(angleDegrees))
        }
    }

    fun updateWatermarkFontSize(fontSizePt: Float) {
        _uiState.update {
            it.copy(watermarkFontSizePt = fontSizePt.coerceIn(12f, 96f))
        }
    }

    fun updateWatermarkColor(colorArgb: Int) {
        val opaqueColor = colorArgb or (0xFF shl 24)
        _uiState.update { it.copy(watermarkColorArgb = opaqueColor) }
    }

    fun selectWatermarkPosition(position: WatermarkPosition) {
        _uiState.update { it.copy(watermarkPosition = position) }
    }

    fun updateWatermarkPageRange(expression: String) {
        _uiState.update { it.copy(watermarkPageRange = expression, errorMessage = null) }
    }

    fun togglePageNumbers(enabled: Boolean) {
        _uiState.update { it.copy(enablePageNumbers = enabled, errorMessage = null) }
    }

    fun selectPageNumberPosition(position: PageNumberPosition) {
        _uiState.update { it.copy(pageNumberPosition = position) }
    }

    fun toggleIncludeTotalPages(include: Boolean) {
        _uiState.update { it.copy(includeTotalPages = include) }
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

    fun applyOverlays() {
        val state = _uiState.value
        val file = state.selectedFile ?: return

        if (!state.enableWatermark && !state.enablePageNumbers) {
            _uiState.update {
                it.copy(errorMessage = "Enable Text Watermark or Page Numbers to continue.")
            }
            return
        }

        if (state.enableWatermark && PdfOverlayEngine.normalizeWatermarkText(state.watermarkText).isBlank()) {
            _uiState.update { it.copy(errorMessage = "Enter watermark text using standard characters.") }
            return
        }

        if (state.enableWatermark && state.watermarkPageRange.isNotBlank()) {
            val matchedPages = PdfOverlayEngine.parsePageIndices(state.watermarkPageRange, file.pageCount)
            if (matchedPages.isEmpty()) {
                _uiState.update {
                    it.copy(errorMessage = "No valid pages found in range (1-${file.pageCount}).")
                }
                return
            }
        }

        val watermark = if (state.enableWatermark) {
            WatermarkConfig(
                text = state.watermarkText.trim(),
                opacity = state.watermarkOpacity,
                fontSize = state.watermarkFontSizePt,
                colorArgb = state.watermarkColorArgb,
                position = state.watermarkPosition,
                angleDegrees = state.watermarkAngleDegrees,
                pageRangeExpression = state.watermarkPageRange.trim()
            )
        } else {
            null
        }

        val pageNumbers = if (state.enablePageNumbers) {
            PageNumberConfig(
                position = state.pageNumberPosition,
                includeTotalPages = state.includeTotalPages
            )
        } else {
            null
        }

        val outputName = state.outputFileName.trim().ifBlank { "watermarked_document.pdf" }

        activeWorkJob?.cancel()
        activeWorkJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    errorMessage = null,
                    progressPercent = 0,
                    progressMessage = "Applying overlays..."
                )
            }
            try {
                watermarkAndPageNumbersUseCase(
                    pdfUri = file.uri,
                    watermark = watermark,
                    pageNumbers = pageNumbers,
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
                                toolUsed = "Watermarked",
                                fallbackName = outputName
                            )
                            val targetCount = if (watermark != null) {
                                PdfOverlayEngine.parsePageIndices(watermark.pageRangeExpression, file.pageCount).size
                            } else {
                                file.pageCount
                            }
                            _uiState.update {
                                it.copy(
                                    progressPercent = null,
                                    progressMessage = "",
                                    successOutputUri = result.data,
                                    successSummary = "Saved $outputName ($targetCount page(s) stamped)."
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

    override fun onCleared() {
        inspectJob?.cancel()
        activeWorkJob?.cancel()
        previewJob?.cancel()
        inspectRequestId++
        pendingInspectUri = null
        val uriToRelease = ownedExternalInboxUri
        ownedExternalInboxUri = null
        if (uriToRelease != null) {
            releaseExternalInboxUriAsync(uriToRelease)
        }
        _uiState.update { it.copy(previewBitmap = null) }
        super.onCleared()
    }

    companion object {
        private const val PREVIEW_TARGET_WIDTH_PX = 720

        fun formatTodayStamp(nowMs: Long = System.currentTimeMillis()): String {
            return SimpleDateFormat("dd MMM yyyy", Locale.US)
                .format(Date(nowMs))
                .uppercase(Locale.US)
        }

        fun buildKycPresets(nowMs: Long = System.currentTimeMillis()): List<String> {
            val today = formatTodayStamp(nowMs)
            return listOf(
                "FOR BANK KYC ONLY - $today",
                "FOR SIM VERIFICATION - $today",
                "SELF ATTESTED - $today",
                "CONFIDENTIAL",
                "COPY - DO NOT MISUSE"
            )
        }
    }
}
