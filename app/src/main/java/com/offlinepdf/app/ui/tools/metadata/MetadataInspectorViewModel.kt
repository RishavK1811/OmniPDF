package com.offlinepdf.app.ui.tools.metadata

import android.content.Context
import android.net.Uri
import androidx.core.net.toUri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.offlinepdf.app.data.engine.MetadataInspectResult
import com.offlinepdf.app.data.engine.PdfMetadataEngine
import com.offlinepdf.app.data.engine.PdfMetadataReport
import com.offlinepdf.app.data.security.FileIntegrityHelper
import com.offlinepdf.app.di.IoDispatcher
import com.offlinepdf.app.domain.model.WorkResult
import com.offlinepdf.app.domain.repository.RecentFilesRepository
import com.offlinepdf.app.ui.navigation.AppRoutes
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class MetadataInspectorUiState(
    val selectedUri: Uri? = null,
    val fileName: String = "",
    val fileSizeBytes: Long = 0L,
    val isInspecting: Boolean = false,
    val requiresPassword: Boolean = false,
    val passwordError: String? = null,
    val report: PdfMetadataReport? = null,
    val errorMessage: String? = null,
    val isWiping: Boolean = false,
    val wipeProgressPercent: Int = 0,
    val wipeStatusMessage: String = "",
    val cleanOutputUri: Uri? = null,
    val cleanOutputName: String? = null,
    val sha256Hex: String? = null,
    val isComputingHash: Boolean = false,
    val hashErrorMessage: String? = null
)

@HiltViewModel
class MetadataInspectorViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    @param:ApplicationContext private val context: Context,
    private val pdfMetadataEngine: PdfMetadataEngine,
    private val recentFilesRepository: RecentFilesRepository,
    @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher
) : ViewModel() {

    private val _uiState = MutableStateFlow(MetadataInspectorUiState())
    val uiState: StateFlow<MetadataInspectorUiState> = _uiState.asStateFlow()

    private var unlockedPassword: String? = null
    private var inspectRequestId: Long = 0L
    private var inspectJob: Job? = null
    private var wipeJob: Job? = null
    private var hashJob: Job? = null

    init {
        val initialUri = AppRoutes.decodeRouteUri(savedStateHandle.get<String>(AppRoutes.METADATA_ARG_URI))
        if (initialUri != null) {
            selectPdf(initialUri)
        }
    }

    fun selectPdf(uri: Uri) {
        inspectJob?.cancel()
        wipeJob?.cancel()
        hashJob?.cancel()
        unlockedPassword = null
        _uiState.update {
            MetadataInspectorUiState(
                selectedUri = uri,
                isInspecting = true,
                isComputingHash = true
            )
        }
        runInspect(uri, password = null)
        runHash(uri)
    }

    private fun runHash(uri: Uri) {
        hashJob = viewModelScope.launch(ioDispatcher) {
            val result = FileIntegrityHelper.computeSha256(context, uri)
            result.fold(
                onSuccess = { hex ->
                    _uiState.update {
                        if (it.selectedUri == uri) {
                            it.copy(sha256Hex = hex, isComputingHash = false, hashErrorMessage = null)
                        } else {
                            it
                        }
                    }
                },
                onFailure = { err ->
                    _uiState.update {
                        if (it.selectedUri == uri) {
                            it.copy(
                                sha256Hex = null,
                                isComputingHash = false,
                                hashErrorMessage = err.message ?: "Unable to compute SHA-256 hash."
                            )
                        } else {
                            it
                        }
                    }
                }
            )
        }
    }

    fun submitPassword(password: String) {
        val uri = _uiState.value.selectedUri ?: return
        if (password.isBlank()) {
            _uiState.update { it.copy(passwordError = "Enter the PDF password.") }
            return
        }
        inspectJob?.cancel()
        unlockedPassword = password
        _uiState.update { it.copy(isInspecting = true, passwordError = null) }
        runInspect(uri, password = password)
    }

    private fun runInspect(uri: Uri, password: String?) {
        val requestId = ++inspectRequestId
        inspectJob = viewModelScope.launch {
            when (val result = pdfMetadataEngine.inspectMetadata(uri, password)) {
                is MetadataInspectResult.Success -> {
                    if (requestId != inspectRequestId || _uiState.value.selectedUri != uri) return@launch
                    _uiState.update {
                        it.copy(
                            isInspecting = false,
                            requiresPassword = false,
                            passwordError = null,
                            fileName = result.report.fileName,
                            fileSizeBytes = result.report.fileSizeBytes,
                            report = result.report,
                            errorMessage = null
                        )
                    }
                }

                is MetadataInspectResult.PasswordRequired -> {
                    if (requestId != inspectRequestId || _uiState.value.selectedUri != uri) return@launch
                    unlockedPassword = null
                    _uiState.update {
                        it.copy(
                            isInspecting = false,
                            requiresPassword = true,
                            fileName = result.fileName,
                            fileSizeBytes = result.fileSizeBytes,
                            passwordError = result.errorMessage,
                            report = null,
                            errorMessage = null
                        )
                    }
                }

                is MetadataInspectResult.Error -> {
                    if (requestId != inspectRequestId || _uiState.value.selectedUri != uri) return@launch
                    unlockedPassword = null
                    _uiState.update {
                        it.copy(
                            isInspecting = false,
                            requiresPassword = false,
                            report = null,
                            errorMessage = result.message
                        )
                    }
                }
            }
        }
    }

    fun wipeMetadata() {
        val state = _uiState.value
        val uri = state.selectedUri ?: return
        if (state.isWiping || state.report?.hasSensitiveMetadata != true) return

        val outputFileName = PdfMetadataEngine.defaultCleanFileName()
        wipeJob?.cancel()
        wipeJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isWiping = true,
                    wipeProgressPercent = 5,
                    wipeStatusMessage = "Preparing clean copy...",
                    errorMessage = null,
                    cleanOutputUri = null,
                    cleanOutputName = null
                )
            }
            try {
                pdfMetadataEngine.scrubMetadata(
                    uri = uri,
                    password = unlockedPassword,
                    outputFileName = outputFileName
                ).collect { result ->
                    when (result) {
                        is WorkResult.Progress -> {
                            _uiState.update {
                                it.copy(
                                    isWiping = true,
                                    wipeProgressPercent = result.percent,
                                    wipeStatusMessage = result.message
                                )
                            }
                        }

                        is WorkResult.Success -> {
                            recentFilesRepository.recordExportedPdf(
                                uri = result.data,
                                toolUsed = "Clean Metadata",
                                fallbackName = outputFileName
                            )
                            _uiState.update {
                                it.copy(
                                    isWiping = false,
                                    wipeProgressPercent = 100,
                                    wipeStatusMessage = "",
                                    cleanOutputUri = result.data,
                                    cleanOutputName = outputFileName
                                )
                            }
                        }

                        is WorkResult.Error -> {
                            _uiState.update {
                                it.copy(
                                    isWiping = false,
                                    wipeStatusMessage = "",
                                    errorMessage = result.message
                                )
                            }
                        }
                    }
                }
            } catch (e: CancellationException) {
                _uiState.update { it.copy(isWiping = false, wipeStatusMessage = "") }
                throw e
            }
        }
    }

    fun inspectCleanCopy() {
        val cleanUri = _uiState.value.cleanOutputUri ?: return
        selectPdf(cleanUri)
    }

    fun cancelWipe() {
        wipeJob?.cancel()
        wipeJob = null
        _uiState.update { it.copy(isWiping = false, wipeStatusMessage = "") }
    }

    fun clearFile() {
        inspectJob?.cancel()
        wipeJob?.cancel()
        hashJob?.cancel()
        inspectRequestId++
        unlockedPassword = null
        _uiState.value = MetadataInspectorUiState()
    }

    fun dismissError() {
        _uiState.update { it.copy(errorMessage = null) }
    }

    override fun onCleared() {
        inspectJob?.cancel()
        wipeJob?.cancel()
        hashJob?.cancel()
        inspectRequestId++
        unlockedPassword = null
        super.onCleared()
    }
}
