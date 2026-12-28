package com.offlinepdf.app.ui.tools.pdftoimages

import android.net.Uri
import androidx.core.net.toUri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.offlinepdf.app.OfflinePdfApp
import com.offlinepdf.app.data.engine.PdfBoxEngine
import com.offlinepdf.app.data.engine.PdfSecurityEngine
import com.offlinepdf.app.data.repository.FileStorageHelper
import com.offlinepdf.app.domain.model.ImageOutputFormat
import com.offlinepdf.app.domain.model.PdfDocumentInfo
import com.offlinepdf.app.domain.model.RenderScale
import com.offlinepdf.app.domain.model.WorkResult
import com.offlinepdf.app.domain.repository.RecentFilesRepository
import com.offlinepdf.app.domain.usecase.InspectPdfUseCase
import com.offlinepdf.app.domain.usecase.PdfToImagesUseCase
import com.offlinepdf.app.ui.navigation.AppRoutes
import com.tom_roush.pdfbox.pdmodel.PDDocument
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
    val requiresPassword: Boolean = false,
    val isUnlocking: Boolean = false,
    val passwordError: String? = null,
    val pendingEncryptedFileName: String = "",
    val progressPercent: Int? = null,
    val progressMessage: String = "",
    val errorMessage: String? = null,
    val successOutputUris: List<Uri> = emptyList(),
    val successSummary: String = ""
)

@HiltViewModel
class PdfToImagesViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val inspectPdfUseCase: InspectPdfUseCase,
    private val pdfToImagesUseCase: PdfToImagesUseCase,
    private val pdfSecurityEngine: PdfSecurityEngine,
    private val fileStorageHelper: FileStorageHelper,
    private val recentFilesRepository: RecentFilesRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(PdfToImagesUiState())
    val uiState: StateFlow<PdfToImagesUiState> = _uiState.asStateFlow()

    private var inspectJob: Job? = null
    private var passwordJob: Job? = null
    private var activeWorkJob: Job? = null
    private var activeRequestId: Long = 0L
    private var pendingInspectUri: Uri? = null
    private var pendingEncryptedInfo: PdfDocumentInfo? = null
    private var unlockedPassword: String? = null

    init {
        val initialUri = AppRoutes.decodeRouteUri(savedStateHandle.get<String>(AppRoutes.PDF_TO_IMAGES_ARG_URI))
        if (initialUri != null) {
            selectPdf(initialUri)
        }
    }

    private fun cancelAllJobs() {
        activeWorkJob?.cancel()
        activeWorkJob = null
        inspectJob?.cancel()
        inspectJob = null
        passwordJob?.cancel()
        passwordJob = null
    }

    fun selectPdf(uri: Uri) {
        cancelAllJobs()
        val requestId = ++activeRequestId
        pendingInspectUri = uri
        pendingEncryptedInfo = null
        unlockedPassword = null
        _uiState.update {
            it.copy(
                selectedFile = null,
                isInspecting = true,
                requiresPassword = false,
                isUnlocking = false,
                passwordError = null,
                pendingEncryptedFileName = "",
                progressPercent = null,
                progressMessage = "",
                errorMessage = null
            )
        }
        inspectJob = viewModelScope.launch {
            inspectPdfUseCase(uri).fold(
                onSuccess = { info ->
                    if (requestId != activeRequestId || pendingInspectUri != uri) return@fold
                    if (info.isEncrypted) {
                        pendingEncryptedInfo = info
                        _uiState.update {
                            it.copy(
                                isInspecting = false,
                                requiresPassword = true,
                                pendingEncryptedFileName = info.name,
                                passwordError = null,
                                errorMessage = null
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
                                requiresPassword = false,
                                errorMessage = null
                            )
                        }
                    }
                },
                onFailure = { error ->
                    if (requestId != activeRequestId || pendingInspectUri != uri) return@fold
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

    fun submitPassword(password: String) {
        val info = pendingEncryptedInfo ?: return
        if (password.isBlank()) {
            _uiState.update { it.copy(passwordError = "Enter the PDF password.") }
            return
        }
        passwordJob?.cancel()
        val requestId = activeRequestId
        val targetUri = info.uri
        passwordJob = viewModelScope.launch {
            _uiState.update { it.copy(isUnlocking = true, passwordError = null) }
            val result = pdfSecurityEngine.decryptToTempFile(targetUri, password)
            result.fold(
                onSuccess = { decryptedFile ->
                    if (requestId != activeRequestId || pendingEncryptedInfo?.uri != targetUri) {
                        decryptedFile.delete()
                        return@fold
                    }
                    val pageCount = try {
                        OfflinePdfApp.awaitPdfBoxInit()
                        PDDocument.load(decryptedFile, fileStorageHelper.newPdfBoxMemorySetting()).use { doc ->
                            doc.numberOfPages
                        }
                    } catch (_: Throwable) {
                        0
                    } finally {
                        decryptedFile.delete()
                    }
                    if (requestId != activeRequestId || pendingEncryptedInfo?.uri != targetUri) {
                        return@fold
                    }
                    if (pageCount <= 0) {
                        _uiState.update {
                            it.copy(
                                isUnlocking = false,
                                passwordError = "Unlocked PDF contains no readable pages."
                            )
                        }
                        return@fold
                    }
                    unlockedPassword = password
                    pendingEncryptedInfo = null
                    val defaultFolder = info.name
                        .removeSuffix(".pdf")
                        .removeSuffix(".PDF")
                        .ifBlank { "PDF" } + "_Images"
                    _uiState.update {
                        it.copy(
                            selectedFile = info.copy(pageCount = pageCount, isEncrypted = false),
                            outputFolderName = defaultFolder,
                            isUnlocking = false,
                            requiresPassword = false,
                            passwordError = null,
                            errorMessage = null
                        )
                    }
                },
                onFailure = { error ->
                    if (requestId != activeRequestId || pendingEncryptedInfo?.uri != targetUri) {
                        return@fold
                    }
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

    fun clearFile() {
        cancelAllJobs()
        activeRequestId++
        pendingInspectUri = null
        pendingEncryptedInfo = null
        unlockedPassword = null
        _uiState.update {
            it.copy(
                selectedFile = null,
                pageRangeFilter = "",
                isInspecting = false,
                requiresPassword = false,
                isUnlocking = false,
                passwordError = null,
                pendingEncryptedFileName = "",
                progressPercent = null,
                progressMessage = "",
                errorMessage = null
            )
        }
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
                    outputFolderName = folderName,
                    password = unlockedPassword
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
                                    successSummary = "Saved ${result.data.size} ${state.format.name} image(s) to Pictures/OmniPDF/$folderName/."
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
        cancelAllJobs()
        activeRequestId++
        pendingInspectUri = null
        pendingEncryptedInfo = null
        unlockedPassword = null
        super.onCleared()
    }
}
