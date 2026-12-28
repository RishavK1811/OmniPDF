package com.offlinepdf.app.ui.tools.crop

import android.graphics.Bitmap
import android.net.Uri
import androidx.core.net.toUri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.offlinepdf.app.data.engine.CropPaddingPreset
import com.offlinepdf.app.data.engine.MarginCropConfig
import com.offlinepdf.app.data.engine.MarginCropMode
import com.offlinepdf.app.data.engine.MarginCropOutput
import com.offlinepdf.app.data.engine.MarginCropPreviewResult
import com.offlinepdf.app.data.engine.NormalizedCropBox
import com.offlinepdf.app.data.engine.PdfMarginCropEngine
import com.offlinepdf.app.data.engine.PdfOverlayEngine
import com.offlinepdf.app.domain.repository.RecentFilesRepository
import com.offlinepdf.app.ui.navigation.AppRoutes
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

data class MarginCropUiState(
    val selectedUri: Uri? = null,
    val fileName: String = "",
    val fileSizeBytes: Long = 0L,
    val pageCount: Int = 0,
    val isLoadingPreview: Boolean = false,
    val requiresPassword: Boolean = false,
    val passwordError: String? = null,
    val previewBitmap: Bitmap? = null,
    val detectedCrop: NormalizedCropBox? = null,
    val trimmedPercent: Int = 0,
    val mode: MarginCropMode = MarginCropMode.PER_PAGE,
    val paddingPreset: CropPaddingPreset = CropPaddingPreset.COMFORTABLE,
    val pageRangeExpression: String = "",
    val progressPercent: Int? = null,
    val progressMessage: String = "",
    val errorMessage: String? = null,
    val successOutput: MarginCropOutput? = null
)

@HiltViewModel
class MarginCropViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val pdfMarginCropEngine: PdfMarginCropEngine,
    private val recentFilesRepository: RecentFilesRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(MarginCropUiState())
    val uiState: StateFlow<MarginCropUiState> = _uiState.asStateFlow()

    private var unlockedPassword: String? = null
    private var previewJob: Job? = null
    private var cropJob: Job? = null
    private var recomputeJob: Job? = null

    init {
        val initialUri = AppRoutes.decodeRouteUri(savedStateHandle.get<String>(AppRoutes.MARGIN_CROP_ARG_URI))
        if (initialUri != null) {
            selectPdf(initialUri)
        }
    }

    fun selectPdf(uri: Uri) {
        cropJob?.cancel()
        cropJob = null
        recomputeJob?.cancel()
        recomputeJob = null
        unlockedPassword = null
        loadPreview(uri = uri, password = null)
    }

    fun submitPassword(password: String) {
        val uri = _uiState.value.selectedUri ?: return
        if (password.isEmpty()) {
            _uiState.update { it.copy(passwordError = "Enter the PDF password.") }
            return
        }
        unlockedPassword = password
        loadPreview(uri = uri, password = password)
    }

    fun dismissPasswordPrompt() {
        previewJob?.cancel()
        previewJob = null
        recomputeJob?.cancel()
        recomputeJob = null
        cropJob?.cancel()
        cropJob = null
        unlockedPassword = null
        _uiState.update {
            it.copy(
                selectedUri = null,
                fileName = "",
                fileSizeBytes = 0L,
                requiresPassword = false,
                passwordError = null
            )
        }
    }

    private fun loadPreview(uri: Uri, password: String?) {
        previewJob?.cancel()
        previewJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    selectedUri = uri,
                    isLoadingPreview = true,
                    errorMessage = null,
                    passwordError = null,
                    successOutput = null,
                    previewBitmap = null,
                    detectedCrop = null,
                    trimmedPercent = 0
                )
            }
            val currentState = _uiState.value
            val result = pdfMarginCropEngine.previewPageCrop(
                pdfUri = uri,
                password = password,
                pageIndex = 0,
                config = MarginCropConfig(
                    mode = currentState.mode,
                    paddingRatio = currentState.paddingPreset.ratio,
                    pageRangeExpression = currentState.pageRangeExpression
                )
            )
            when (result) {
                is MarginCropPreviewResult.Success -> {
                    val preview = result.preview
                    _uiState.update {
                        it.copy(
                            isLoadingPreview = false,
                            requiresPassword = false,
                            passwordError = null,
                            fileName = preview.fileName,
                            fileSizeBytes = preview.fileSizeBytes,
                            pageCount = preview.pageCount,
                            previewBitmap = preview.bitmap,
                            detectedCrop = preview.detectedCrop,
                            trimmedPercent = preview.trimmedPercent
                        )
                    }
                }

                is MarginCropPreviewResult.PasswordRequired -> {
                    _uiState.update {
                        it.copy(
                            isLoadingPreview = false,
                            requiresPassword = true,
                            fileName = result.fileName,
                            fileSizeBytes = result.fileSizeBytes,
                            passwordError = if (result.incorrectPassword) {
                                "Incorrect password. Please try again."
                            } else {
                                null
                            }
                        )
                    }
                }

                is MarginCropPreviewResult.Error -> {
                    _uiState.update {
                        it.copy(
                            isLoadingPreview = false,
                            requiresPassword = false,
                            errorMessage = result.message
                        )
                    }
                }
            }
        }
    }

    fun selectMode(mode: MarginCropMode) {
        _uiState.update { it.copy(mode = mode, errorMessage = null) }
    }

    fun selectPaddingPreset(preset: CropPaddingPreset) {
        _uiState.update { it.copy(paddingPreset = preset, errorMessage = null) }
        val bitmap = _uiState.value.previewBitmap ?: return
        recomputeJob?.cancel()
        recomputeJob = viewModelScope.launch {
            val updatedCrop = withContext(Dispatchers.Default) {
                PdfMarginCropEngine.detectContentBounds(
                    bitmap = bitmap,
                    paddingRatio = preset.ratio
                )
            }
            _uiState.update { state ->
                if (state.previewBitmap === bitmap && state.paddingPreset == preset) {
                    state.copy(
                        detectedCrop = updatedCrop,
                        trimmedPercent = updatedCrop?.trimmedPercent() ?: 0
                    )
                } else {
                    state
                }
            }
        }
    }

    fun updatePageRange(expression: String) {
        _uiState.update { it.copy(pageRangeExpression = expression, errorMessage = null) }
    }

    fun clearFile() {
        previewJob?.cancel()
        recomputeJob?.cancel()
        cropJob?.cancel()
        unlockedPassword = null
        _uiState.value = MarginCropUiState()
    }

    fun dismissError() {
        _uiState.update { it.copy(errorMessage = null) }
    }

    fun dismissSuccess() {
        _uiState.update { it.copy(successOutput = null) }
    }

    fun cropAndSave() {
        val state = _uiState.value
        val uri = state.selectedUri ?: return

        if (state.pageRangeExpression.isNotBlank()) {
            val matched = PdfOverlayEngine.parsePageIndices(state.pageRangeExpression, state.pageCount)
            if (matched.isEmpty()) {
                _uiState.update {
                    it.copy(errorMessage = "No valid pages found in range (1-${state.pageCount}).")
                }
                return
            }
        }

        cropJob?.cancel()
        cropJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    errorMessage = null,
                    progressPercent = 5,
                    progressMessage = "Preparing margin analysis..."
                )
            }
            try {
                val result = pdfMarginCropEngine.cropMargins(
                    pdfUri = uri,
                    password = unlockedPassword,
                    config = MarginCropConfig(
                        mode = state.mode,
                        paddingRatio = state.paddingPreset.ratio,
                        pageRangeExpression = state.pageRangeExpression.trim()
                    ),
                    onProgress = { progress ->
                        val percent = if (progress.totalPages > 0) {
                            ((progress.currentPage * 90) / progress.totalPages).coerceIn(5, 95)
                        } else {
                            50
                        }
                        _uiState.update {
                            it.copy(
                                progressPercent = percent,
                                progressMessage = progress.statusText
                            )
                        }
                    }
                )

                result.fold(
                    onSuccess = { output ->
                        recentFilesRepository.recordExportedPdf(
                            uri = output.outputUri,
                            toolUsed = "Cropped",
                            fallbackName = output.fileName
                        )
                        _uiState.update {
                            it.copy(
                                progressPercent = null,
                                progressMessage = "",
                                successOutput = output
                            )
                        }
                    },
                    onFailure = { error ->
                        _uiState.update {
                            it.copy(
                                progressPercent = null,
                                progressMessage = "",
                                errorMessage = error.message ?: "Failed to crop PDF margins."
                            )
                        }
                    }
                )
            } catch (e: CancellationException) {
                _uiState.update { it.copy(progressPercent = null, progressMessage = "") }
                throw e
            }
        }
    }

    fun cancelWork() {
        cropJob?.cancel()
        cropJob = null
        _uiState.update { it.copy(progressPercent = null, progressMessage = "") }
    }

    override fun onCleared() {
        previewJob?.cancel()
        recomputeJob?.cancel()
        cropJob?.cancel()
        unlockedPassword = null
        _uiState.update { it.copy(previewBitmap = null) }
        super.onCleared()
    }
}
