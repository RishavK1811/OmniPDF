package com.offlinepdf.app.ui.tools.split

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.offlinepdf.app.domain.model.PdfDocumentInfo
import com.offlinepdf.app.domain.model.SplitMode
import com.offlinepdf.app.domain.model.WorkResult
import com.offlinepdf.app.domain.repository.RecentFilesRepository
import com.offlinepdf.app.domain.usecase.InspectPdfUseCase
import com.offlinepdf.app.domain.usecase.SplitPdfUseCase
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

enum class SplitUiMode(val label: String) {
    PAGE_RANGE("Page Range"),
    EXTRACT_ALL("Extract All"),
    EVERY_N_PAGES("Every N Pages")
}

data class SplitPdfUiState(
    val selectedFile: PdfDocumentInfo? = null,
    val selectedMode: SplitUiMode = SplitUiMode.PAGE_RANGE,
    val rangeExpression: String = "",
    val chunkSizeText: String = "2",
    val baseOutputName: String = "split_document",
    val isInspecting: Boolean = false,
    val progressPercent: Int? = null,
    val progressMessage: String = "",
    val errorMessage: String? = null,
    val successOutputUris: List<Uri> = emptyList(),
    val successSummary: String = ""
)

@HiltViewModel
class SplitPdfViewModel @Inject constructor(
    private val inspectPdfUseCase: InspectPdfUseCase,
    private val splitPdfUseCase: SplitPdfUseCase,
    private val recentFilesRepository: RecentFilesRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(SplitPdfUiState())
    val uiState: StateFlow<SplitPdfUiState> = _uiState.asStateFlow()

    private var inspectJob: Job? = null
    private var activeWorkJob: Job? = null
    private var inspectRequestId: Long = 0L
    private var pendingInspectUri: Uri? = null

    fun selectPdf(uri: Uri) {
        inspectJob?.cancel()
        activeWorkJob?.cancel()
        activeWorkJob = null
        val requestId = ++inspectRequestId
        pendingInspectUri = uri
        inspectJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    selectedFile = null,
                    isInspecting = true,
                    progressPercent = null,
                    progressMessage = "",
                    errorMessage = null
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
                    } else {
                        val defaultBase = info.name
                            .removeSuffix(".pdf")
                            .removeSuffix(".PDF")
                            .ifBlank { "split_document" }
                        _uiState.update {
                            it.copy(
                                selectedFile = info,
                                baseOutputName = defaultBase,
                                isInspecting = false,
                                errorMessage = null
                            )
                        }
                    }
                },
                onFailure = { error ->
                    if (requestId != inspectRequestId || pendingInspectUri != uri) return@fold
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
        inspectJob?.cancel()
        inspectJob = null
        activeWorkJob?.cancel()
        activeWorkJob = null
        inspectRequestId++
        pendingInspectUri = null
        _uiState.update {
            it.copy(
                selectedFile = null,
                isInspecting = false,
                progressPercent = null,
                progressMessage = "",
                errorMessage = null
            )
        }
    }

    fun selectMode(mode: SplitUiMode) {
        _uiState.update { it.copy(selectedMode = mode, errorMessage = null) }
    }

    fun updateRangeExpression(value: String) {
        _uiState.update { it.copy(rangeExpression = value, errorMessage = null) }
    }

    fun updateChunkSizeText(value: String) {
        val digitsOnly = value.filter { it.isDigit() }.take(4)
        _uiState.update { it.copy(chunkSizeText = digitsOnly, errorMessage = null) }
    }

    fun stepChunkSize(delta: Int) {
        val current = _uiState.value.chunkSizeText.toIntOrNull() ?: 1
        val next = (current + delta).coerceIn(1, 999)
        _uiState.update { it.copy(chunkSizeText = next.toString(), errorMessage = null) }
    }

    fun updateBaseOutputName(value: String) {
        _uiState.update { it.copy(baseOutputName = value) }
    }

    fun dismissError() {
        _uiState.update { it.copy(errorMessage = null) }
    }

    fun dismissSuccess() {
        _uiState.update { it.copy(successOutputUris = emptyList(), successSummary = "") }
    }

    fun splitPdf() {
        val file = _uiState.value.selectedFile ?: return
        val splitMode = when (_uiState.value.selectedMode) {
            SplitUiMode.PAGE_RANGE -> SplitMode.ByPageRange(_uiState.value.rangeExpression)
            SplitUiMode.EXTRACT_ALL -> SplitMode.ExtractAllPages
            SplitUiMode.EVERY_N_PAGES -> {
                val chunk = _uiState.value.chunkSizeText.toIntOrNull() ?: 0
                if (chunk < 1) {
                    _uiState.update { it.copy(errorMessage = "Enter a valid page count (>= 1).") }
                    return
                }
                SplitMode.EveryNPages(chunk)
            }
        }
        val baseName = _uiState.value.baseOutputName.trim().ifBlank { "split_document" }

        activeWorkJob?.cancel()
        activeWorkJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    errorMessage = null,
                    progressPercent = 0,
                    progressMessage = "Preparing split..."
                )
            }
            try {
                splitPdfUseCase(
                    inputUri = file.uri,
                    mode = splitMode,
                    baseOutputName = baseName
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
                            result.data.firstOrNull()?.let { firstUri ->
                                recentFilesRepository.recordExportedPdf(
                                    uri = firstUri,
                                    toolUsed = "Split"
                                )
                            }
                            _uiState.update {
                                it.copy(
                                    progressPercent = null,
                                    progressMessage = "",
                                    successOutputUris = result.data,
                                    successSummary = "Exported ${result.data.size} PDF file(s)."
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
        inspectRequestId++
        pendingInspectUri = null
        super.onCleared()
    }
}
