package com.offlinepdf.app.ui.tools.compress

import android.net.Uri
import androidx.core.net.toUri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.offlinepdf.app.data.engine.PdfCompressionEngine
import com.offlinepdf.app.data.engine.TargetCompressionRequest
import com.offlinepdf.app.data.engine.TargetCompressionResult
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

enum class CompressMode(val label: String) {
    PRESET("Preset"),
    TARGET_SIZE("Target Size")
}

data class TargetSizePreset(
    val label: String,
    val kb: Long
)

data class CompressPdfUiState(
    val selectedFile: PdfDocumentInfo? = null,
    val mode: CompressMode = CompressMode.PRESET,
    val selectedLevel: CompressionLevel = CompressionLevel.MEDIUM,
    val targetKbInput: String = "200",
    val targetKbError: String? = null,
    val allowGrayscale: Boolean = true,
    val grayscaleUserOverridden: Boolean = false,
    val outputFileName: String = "compressed_document.pdf",
    val isInspecting: Boolean = false,
    val progressPercent: Int? = null,
    val progressMessage: String = "",
    val errorMessage: String? = null,
    val successResult: CompressionResult? = null,
    val successSummary: String = "",
    val targetSuccessResult: TargetCompressionResult? = null
)

@HiltViewModel
class CompressPdfViewModel @Inject constructor(
    private val inspectPdfUseCase: InspectPdfUseCase,
    private val compressPdfUseCase: CompressPdfUseCase,
    private val pdfCompressionEngine: PdfCompressionEngine,
    private val recentFilesRepository: RecentFilesRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(CompressPdfUiState())
    val uiState: StateFlow<CompressPdfUiState> = _uiState.asStateFlow()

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
                    errorMessage = null,
                    targetSuccessResult = null,
                    successResult = null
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
                errorMessage = null,
                targetSuccessResult = null,
                successResult = null
            )
        }
    }

    fun selectMode(mode: CompressMode) {
        _uiState.update { it.copy(mode = mode, errorMessage = null) }
    }

    fun selectLevel(level: CompressionLevel) {
        _uiState.update { it.copy(selectedLevel = level) }
    }

    fun selectTargetPreset(preset: TargetSizePreset) {
        _uiState.update { state ->
            val autoGray = if (state.grayscaleUserOverridden) {
                state.allowGrayscale
            } else {
                preset.kb <= AUTO_GRAYSCALE_THRESHOLD_KB
            }
            state.copy(
                targetKbInput = preset.kb.toString(),
                targetKbError = null,
                allowGrayscale = autoGray,
                errorMessage = null
            )
        }
    }

    fun updateTargetKbInput(raw: String) {
        val digitsOnly = raw.filter { it.isDigit() }.take(6)
        val parsed = digitsOnly.toLongOrNull()
        val error = validateTargetKbInput(digitsOnly)
        _uiState.update { state ->
            val autoGray = if (state.grayscaleUserOverridden || parsed == null) {
                state.allowGrayscale
            } else {
                parsed <= AUTO_GRAYSCALE_THRESHOLD_KB
            }
            state.copy(
                targetKbInput = digitsOnly,
                targetKbError = error,
                allowGrayscale = autoGray,
                errorMessage = null
            )
        }
    }

    fun toggleAllowGrayscale(enabled: Boolean) {
        _uiState.update {
            it.copy(
                allowGrayscale = enabled,
                grayscaleUserOverridden = true
            )
        }
    }

    fun updateOutputFileName(name: String) {
        _uiState.update { it.copy(outputFileName = name) }
    }

    fun dismissError() {
        _uiState.update { it.copy(errorMessage = null) }
    }

    fun dismissSuccess() {
        _uiState.update {
            it.copy(
                successResult = null,
                successSummary = "",
                targetSuccessResult = null
            )
        }
    }

    fun compressPdf() {
        val state = _uiState.value
        val file = state.selectedFile ?: return
        if (state.mode == CompressMode.TARGET_SIZE) {
            compressToTargetSize(file, state)
            return
        }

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

    private fun compressToTargetSize(file: PdfDocumentInfo, state: CompressPdfUiState) {
        val validationError = validateTargetKbInput(state.targetKbInput)
        val targetKb = state.targetKbInput.toLongOrNull()
        if (validationError != null || targetKb == null) {
            _uiState.update {
                it.copy(targetKbError = validationError ?: "Enter a valid target size in KB.")
            }
            return
        }

        val targetBytes = targetKb * 1024L
        activeWorkJob?.cancel()
        activeWorkJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    errorMessage = null,
                    targetKbError = null,
                    progressPercent = 5,
                    progressMessage = "Preparing target-size compression..."
                )
            }
            try {
                val result = pdfCompressionEngine.compressToTargetSize(
                    pdfUri = file.uri,
                    request = TargetCompressionRequest(
                        targetBytes = targetBytes,
                        allowGrayscale = state.allowGrayscale
                    ),
                    onProgress = { progress ->
                        val percent = if (progress.maxAttempts > 0) {
                            ((progress.currentAttempt * 90) / progress.maxAttempts).coerceIn(5, 95)
                        } else {
                            50
                        }
                        val bestLabel = if (progress.bestBytesSoFar > 0L) {
                            " • Best: ${formatFileSize(progress.bestBytesSoFar)}"
                        } else {
                            ""
                        }
                        _uiState.update {
                            it.copy(
                                progressPercent = percent,
                                progressMessage = "${progress.statusText}$bestLabel"
                            )
                        }
                    }
                )

                result.fold(
                    onSuccess = { res ->
                        if (!res.alreadyUnderTarget) {
                            recentFilesRepository.recordExportedPdf(
                                uri = res.outputUri.toUri(),
                                toolUsed = "Compressed",
                                fallbackName = res.fileName,
                                knownSizeBytes = res.finalBytes
                            )
                        }
                        _uiState.update {
                            it.copy(
                                progressPercent = null,
                                progressMessage = "",
                                targetSuccessResult = res
                            )
                        }
                    },
                    onFailure = { err ->
                        _uiState.update {
                            it.copy(
                                progressPercent = null,
                                progressMessage = "",
                                errorMessage = err.message ?: "Target-size compression failed."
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

    companion object {
        const val AUTO_GRAYSCALE_THRESHOLD_KB = 250L

        val TARGET_PRESETS: List<TargetSizePreset> = listOf(
            TargetSizePreset(label = "100 KB", kb = 100L),
            TargetSizePreset(label = "200 KB", kb = 200L),
            TargetSizePreset(label = "500 KB", kb = 500L),
            TargetSizePreset(label = "1 MB", kb = 1024L)
        )

        fun validateTargetKbInput(raw: String): String? {
            if (raw.isBlank()) return "Enter a target size in KB."
            val value = raw.toLongOrNull() ?: return "Numbers only."
            return when {
                value < PdfCompressionEngine.MIN_TARGET_KB ->
                    "Minimum target is ${PdfCompressionEngine.MIN_TARGET_KB} KB."
                value > PdfCompressionEngine.MAX_TARGET_KB ->
                    "Maximum target is 50,000 KB."
                else -> null
            }
        }
    }
}
