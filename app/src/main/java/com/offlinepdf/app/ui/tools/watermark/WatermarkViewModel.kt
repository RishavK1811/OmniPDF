package com.offlinepdf.app.ui.tools.watermark

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.offlinepdf.app.domain.model.PageNumberConfig
import com.offlinepdf.app.domain.model.PageNumberPosition
import com.offlinepdf.app.domain.model.PdfDocumentInfo
import com.offlinepdf.app.domain.model.WatermarkConfig
import com.offlinepdf.app.domain.model.WatermarkPosition
import com.offlinepdf.app.domain.model.WorkResult
import com.offlinepdf.app.domain.repository.RecentFilesRepository
import com.offlinepdf.app.domain.usecase.InspectPdfUseCase
import com.offlinepdf.app.domain.usecase.WatermarkAndPageNumbersUseCase
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class WatermarkUiState(
    val selectedFile: PdfDocumentInfo? = null,
    val enableWatermark: Boolean = true,
    val watermarkText: String = "CONFIDENTIAL",
    val watermarkOpacity: Float = 0.25f,
    val watermarkPosition: WatermarkPosition = WatermarkPosition.DIAGONAL_CENTER,
    val enablePageNumbers: Boolean = true,
    val pageNumberPosition: PageNumberPosition = PageNumberPosition.BOTTOM_CENTER,
    val includeTotalPages: Boolean = true,
    val outputFileName: String = "watermarked_document.pdf",
    val isInspecting: Boolean = false,
    val progressPercent: Int? = null,
    val progressMessage: String = "",
    val errorMessage: String? = null,
    val successOutputUri: Uri? = null,
    val successSummary: String = ""
)

@HiltViewModel
class WatermarkViewModel @Inject constructor(
    private val inspectPdfUseCase: InspectPdfUseCase,
    private val watermarkAndPageNumbersUseCase: WatermarkAndPageNumbersUseCase,
    private val recentFilesRepository: RecentFilesRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(WatermarkUiState())
    val uiState: StateFlow<WatermarkUiState> = _uiState.asStateFlow()

    private var activeWorkJob: Job? = null

    fun selectPdf(uri: Uri) {
        viewModelScope.launch {
            _uiState.update { it.copy(isInspecting = true, errorMessage = null) }
            inspectPdfUseCase(uri).fold(
                onSuccess = { info ->
                    if (info.isEncrypted) {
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
                    }
                },
                onFailure = { error ->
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

    fun clearFile() {
        _uiState.update { it.copy(selectedFile = null, errorMessage = null) }
    }

    fun toggleWatermark(enabled: Boolean) {
        _uiState.update { it.copy(enableWatermark = enabled, errorMessage = null) }
    }

    fun updateWatermarkText(text: String) {
        _uiState.update { it.copy(watermarkText = text, errorMessage = null) }
    }

    fun updateWatermarkOpacity(opacity: Float) {
        _uiState.update { it.copy(watermarkOpacity = opacity.coerceIn(0.10f, 0.80f)) }
    }

    fun selectWatermarkPosition(position: WatermarkPosition) {
        _uiState.update { it.copy(watermarkPosition = position) }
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

        if (state.enableWatermark && state.watermarkText.isBlank()) {
            _uiState.update { it.copy(errorMessage = "Enter watermark text.") }
            return
        }

        val watermark = if (state.enableWatermark) {
            WatermarkConfig(
                text = state.watermarkText.trim(),
                opacity = state.watermarkOpacity,
                position = state.watermarkPosition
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
                            _uiState.update {
                                it.copy(
                                    progressPercent = null,
                                    progressMessage = "",
                                    successOutputUri = result.data,
                                    successSummary = "Applied overlays to ${file.pageCount} page(s) in $outputName."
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
}
