package com.offlinepdf.app.ui.tools.merge

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.offlinepdf.app.data.repository.FileStorageHelper
import com.offlinepdf.app.di.IoDispatcher
import com.offlinepdf.app.domain.model.PdfDocumentInfo
import com.offlinepdf.app.domain.model.WorkResult
import com.offlinepdf.app.domain.repository.RecentFilesRepository
import com.offlinepdf.app.domain.usecase.InspectPdfUseCase
import com.offlinepdf.app.domain.usecase.MergePdfUseCase
import dagger.hilt.android.lifecycle.HiltViewModel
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
import javax.inject.Inject

data class MergePdfUiState(
    val selectedFiles: List<PdfDocumentInfo> = emptyList(),
    val outputFileName: String = "merged_document.pdf",
    val isInspecting: Boolean = false,
    val progressPercent: Int? = null,
    val progressMessage: String = "",
    val errorMessage: String? = null,
    val successOutputUri: Uri? = null,
    val successSummary: String = ""
)

@HiltViewModel
class MergePdfViewModel @Inject constructor(
    private val inspectPdfUseCase: InspectPdfUseCase,
    private val mergePdfUseCase: MergePdfUseCase,
    private val recentFilesRepository: RecentFilesRepository,
    private val fileStorageHelper: FileStorageHelper,
    @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher
) : ViewModel() {

    private val _uiState = MutableStateFlow(MergePdfUiState())
    val uiState: StateFlow<MergePdfUiState> = _uiState.asStateFlow()

    private var inspectJob: Job? = null
    private var activeWorkJob: Job? = null
    private val ownedExternalInboxUris = mutableSetOf<Uri>()

    fun addPdfUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        inspectJob?.cancel()
        inspectJob = viewModelScope.launch {
            _uiState.update { it.copy(isInspecting = true, errorMessage = null) }
            val existingUris = _uiState.value.selectedFiles.map { it.uri.toString() }.toMutableSet()
            val added = mutableListOf<PdfDocumentInfo>()
            val rejectedExternalUris = mutableListOf<Uri>()
            var firstError: String? = null

            for (uri in uris) {
                if (!existingUris.add(uri.toString())) continue
                val isExternalInbox = fileStorageHelper.isExternalInboxUri(uri)
                inspectPdfUseCase(uri).fold(
                    onSuccess = { info ->
                        if (info.isEncrypted) {
                            firstError = "\"${info.name}\" is password-protected. Unlock it first."
                            if (isExternalInbox) rejectedExternalUris += uri
                        } else {
                            if (isExternalInbox) ownedExternalInboxUris += uri
                            added += info
                        }
                    },
                    onFailure = { error ->
                        firstError = error.message ?: "Failed to inspect selected PDF."
                        if (isExternalInbox) rejectedExternalUris += uri
                    }
                )
            }

            if (rejectedExternalUris.isNotEmpty()) {
                releaseExternalInboxUrisAsync(rejectedExternalUris)
            }

            _uiState.update { state ->
                state.copy(
                    selectedFiles = state.selectedFiles + added,
                    isInspecting = false,
                    errorMessage = firstError ?: state.errorMessage
                )
            }
        }
    }

    fun moveFile(fromIndex: Int, toIndex: Int) {
        _uiState.update { state ->
            val list = state.selectedFiles.toMutableList()
            if (fromIndex !in list.indices || toIndex !in list.indices || fromIndex == toIndex) {
                return@update state
            }
            val item = list.removeAt(fromIndex)
            list.add(toIndex, item)
            state.copy(selectedFiles = list)
        }
    }

    fun removeFile(index: Int) {
        activeWorkJob?.cancel()
        activeWorkJob = null
        inspectJob?.cancel()
        inspectJob = null
        var removedUri: Uri? = null
        _uiState.update { state ->
            val list = state.selectedFiles.toMutableList()
            if (index !in list.indices) return@update state
            removedUri = list.removeAt(index).uri
            state.copy(
                selectedFiles = list,
                isInspecting = false,
                progressPercent = null,
                progressMessage = ""
            )
        }
        val uri = removedUri
        if (uri != null && ownedExternalInboxUris.remove(uri)) {
            releaseExternalInboxUrisAsync(listOf(uri))
        }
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

    fun mergePdfs() {
        val files = _uiState.value.selectedFiles
        if (files.size < 2) {
            _uiState.update { it.copy(errorMessage = "Select at least 2 PDF files to merge.") }
            return
        }
        val outputName = _uiState.value.outputFileName.trim().ifBlank { "merged_document.pdf" }

        activeWorkJob?.cancel()
        activeWorkJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    errorMessage = null,
                    progressPercent = 0,
                    progressMessage = "Starting merge..."
                )
            }
            try {
                mergePdfUseCase(
                    inputUris = files.map { it.uri },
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
                                toolUsed = "Merged",
                                fallbackName = outputName
                            )
                            val totalPages = files.sumOf { it.pageCount }
                            _uiState.update {
                                it.copy(
                                    progressPercent = null,
                                    progressMessage = "",
                                    successOutputUri = result.data,
                                    successSummary = "Combined ${files.size} PDFs ($totalPages pages) into $outputName."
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

    private fun releaseExternalInboxUrisAsync(uris: List<Uri>) {
        if (uris.isEmpty()) return
        CoroutineScope(ioDispatcher + NonCancellable).launch {
            uris.forEach { fileStorageHelper.releaseExternalInboxUri(it) }
        }
    }

    override fun onCleared() {
        inspectJob?.cancel()
        activeWorkJob?.cancel()
        val toRelease = ownedExternalInboxUris.toList()
        ownedExternalInboxUris.clear()
        releaseExternalInboxUrisAsync(toRelease)
        super.onCleared()
    }
}
