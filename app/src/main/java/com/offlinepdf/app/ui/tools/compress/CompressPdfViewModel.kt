package com.offlinepdf.app.ui.tools.compress

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.offlinepdf.app.domain.model.CompressionLevel
import com.offlinepdf.app.domain.model.CompressionResult
import com.offlinepdf.app.domain.model.PdfDocumentInfo
import com.offlinepdf.app.domain.model.WorkResult
import com.offlinepdf.app.domain.repository.RecentFilesRepository
import com.offlinepdf.app.domain.usecase.CompressPdfUseCase
import com.offlinepdf.app.domain.usecase.InspectPdfUseCase
import com.offlinepdf.app.ui.components.formatFileSize
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class CompressPdfUiState(
    val selectedFile: PdfDocumentInfo? = null,
    val selectedLevel: CompressionLevel = CompressionLevel.MEDIUM,
    val outputFileName: String = "compressed_document.pdf",
    val isInspecting: Boolean = false,
    val progressPercent: Int? = null,
    val progressMessage: String = "",
    val errorMessage: String? = null,
    val successResult: CompressionResult? = null,
    val successSummary: String = ""
)

@HiltViewModel
class CompressPdfViewModel @Inject constructor(
    private val inspectPdfUseCase: InspectPdfUseCase,
    private val compressPdfUseCase: CompressPdfUseCase,
    private val recentFilesRepository: RecentFilesRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(CompressPdfUiState())
    val uiState: StateFlow<CompressPdfUiState> = _uiState.asStateFlow()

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
                                outputFileName = "${base}_compressed.pdf",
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

    fun selectLevel(level: CompressionLevel) {
        _uiState.update { it.copy(selectedLevel = level) }
    }

    fun updateOutputFileName(name: String) {
        _uiState.update { it.copy(outputFileName = name) }
    }

    fun dismissError() {
        _uiState.update { it.copy(errorMessage = null) }
    }

    fun dismissSuccess() {
        _uiState.update { it.copy(successResult = null, successSummary = "") }
    }

    fun compressPdf() {
        val state = _uiState.value
        val file = state.selectedFile ?: return
        val outputName = state.outputFileName.trim().ifBlank { "compressed_document.pdf" }

        activeWorkJob?.cancel()
        activeWorkJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    errorMessage = null,
                    progressPercent = 0,
                    progressMessage = "Compressing PDF..."
                )
            }
            try {
                compressPdfUseCase(
                    pdfUri = file.uri,
                    level = state.selectedLevel,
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
                            val res = result.data
                            recentFilesRepository.recordExportedPdf(
                                uri = res.outputUri,
                                toolUsed = "Compressed",
                                fallbackName = outputName,
                                knownSizeBytes = res.compressedBytes
                            )
                            val origText = formatFileSize(res.originalBytes)
                            val compText = formatFileSize(res.compressedBytes)
                            val summary = "$origText → $compText (Saved ${res.savedPercent}%)"
                            _uiState.update {
                                it.copy(
                                    progressPercent = null,
                                    progressMessage = "",
                                    successResult = res,
                                    successSummary = summary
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
