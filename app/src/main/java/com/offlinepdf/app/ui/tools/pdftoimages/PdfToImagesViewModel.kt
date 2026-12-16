package com.offlinepdf.app.ui.tools.pdftoimages

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.offlinepdf.app.data.engine.PdfBoxEngine
import com.offlinepdf.app.domain.model.ImageOutputFormat
import com.offlinepdf.app.domain.model.PdfDocumentInfo
import com.offlinepdf.app.domain.model.RenderScale
import com.offlinepdf.app.domain.model.WorkResult
import com.offlinepdf.app.domain.repository.RecentFilesRepository
import com.offlinepdf.app.domain.usecase.InspectPdfUseCase
import com.offlinepdf.app.domain.usecase.PdfToImagesUseCase
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class PdfToImagesUiState(
    val selectedFile: PdfDocumentInfo? = null,
    val format: ImageOutputFormat = ImageOutputFormat.JPG,
    val scale: RenderScale = RenderScale.STANDARD,
    val pageRangeFilter: String = "",
    val outputFolderName: String = "PDF_Images",
    val isInspecting: Boolean = false,
    val progressPercent: Int? = null,
    val progressMessage: String = "",
    val errorMessage: String? = null,
    val successOutputUris: List<Uri> = emptyList(),
    val successSummary: String = ""
)

@HiltViewModel
class PdfToImagesViewModel @Inject constructor(
    private val inspectPdfUseCase: InspectPdfUseCase,
    private val pdfToImagesUseCase: PdfToImagesUseCase,
    private val recentFilesRepository: RecentFilesRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(PdfToImagesUiState())
    val uiState: StateFlow<PdfToImagesUiState> = _uiState.asStateFlow()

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
                        val defaultFolder = info.name
                            .removeSuffix(".pdf")
                            .removeSuffix(".PDF")
                            .ifBlank { "PDF" } + "_Images"
                        _uiState.update {
                            it.copy(
                                selectedFile = info,
                                outputFolderName = defaultFolder,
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
        _uiState.update { it.copy(selectedFile = null, pageRangeFilter = "", errorMessage = null) }
    }

    fun selectFormat(format: ImageOutputFormat) {
        _uiState.update { it.copy(format = format) }
    }

    fun selectScale(scale: RenderScale) {
        _uiState.update { it.copy(scale = scale) }
    }

    fun updatePageRangeFilter(value: String) {
        _uiState.update { it.copy(pageRangeFilter = value, errorMessage = null) }
    }

    fun updateOutputFolderName(value: String) {
        _uiState.update { it.copy(outputFolderName = value) }
    }

    fun dismissError() {
        _uiState.update { it.copy(errorMessage = null) }
    }

    fun dismissSuccess() {
        _uiState.update { it.copy(successOutputUris = emptyList(), successSummary = "") }
    }

    fun exportImages() {
        val state = _uiState.value
        val file = state.selectedFile ?: return

        val parsedIndices: List<Int>? = if (state.pageRangeFilter.isBlank()) {
            null
        } else {
            val parsed = PdfBoxEngine.parsePageRanges(state.pageRangeFilter, file.pageCount)
            val ranges = parsed.getOrElse { err ->
                _uiState.update { it.copy(errorMessage = err.message ?: "Invalid page range.") }
                return
            }
            ranges.flatMap { it.toList() }.distinct()
        }

        val folderName = state.outputFolderName.trim().ifBlank { "PDF_Images" }

        activeWorkJob?.cancel()
        activeWorkJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    errorMessage = null,
                    progressPercent = 0,
                    progressMessage = "Rendering pages..."
                )
            }
            try {
                pdfToImagesUseCase(
                    pdfUri = file.uri,
                    pageIndices = parsedIndices,
                    format = state.format,
                    scale = state.scale,
                    outputFolderName = folderName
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
                            recentFilesRepository.recordFile(
                                uri = file.uri,
                                name = file.name,
                                sizeBytes = file.sizeBytes,
                                pageCount = file.pageCount,
                                toolUsed = "Exported ${state.format.name}"
                            )
                            _uiState.update {
                                it.copy(
                                    progressPercent = null,
                                    progressMessage = "",
                                    successOutputUris = result.data,
                                    successSummary = "Exported ${result.data.size} ${state.format.name} image(s) to $folderName."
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
