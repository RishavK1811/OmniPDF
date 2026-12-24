package com.offlinepdf.app.ui.tools.wordtopdf

import android.net.Uri
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.offlinepdf.app.data.engine.docx.DocxToPdfEngine
import com.offlinepdf.app.data.repository.FileStorageHelper
import com.offlinepdf.app.domain.model.WorkResult
import com.offlinepdf.app.domain.repository.RecentFilesRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

@Immutable
data class SelectedDocxFile(
    val uri: Uri,
    val name: String,
    val sizeBytes: Long
)

@Immutable
data class WordToPdfUiState(
    val selectedFile: SelectedDocxFile? = null,
    val progressPercent: Int? = null,
    val progressMessage: String = "",
    val outputUri: Uri? = null,
    val outputFileName: String? = null,
    val errorMessage: String? = null
)

@HiltViewModel
class WordToPdfViewModel @Inject constructor(
    private val docxToPdfEngine: DocxToPdfEngine,
    private val fileStorageHelper: FileStorageHelper,
    private val recentFilesRepository: RecentFilesRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(WordToPdfUiState())
    val uiState: StateFlow<WordToPdfUiState> = _uiState.asStateFlow()

    private var conversionJob: Job? = null

    fun selectDocument(uri: Uri) {
        conversionJob?.cancel()
        conversionJob = null
        val metadata = fileStorageHelper.getFileMetadata(uri)
        val displayName = metadata.displayName
        val isLegacyDoc = displayName.endsWith(".doc", ignoreCase = true) &&
            !displayName.endsWith(".docx", ignoreCase = true)

        _uiState.update {
            WordToPdfUiState(
                selectedFile = SelectedDocxFile(
                    uri = uri,
                    name = displayName,
                    sizeBytes = metadata.sizeBytes
                ),
                errorMessage = if (isLegacyDoc) {
                    LEGACY_DOC_NOTICE
                } else {
                    null
                }
            )
        }
    }

    fun clearSelection() {
        conversionJob?.cancel()
        conversionJob = null
        _uiState.update { WordToPdfUiState() }
    }

    fun convertToPdf() {
        val selected = _uiState.value.selectedFile ?: return
        if (conversionJob?.isActive == true) return

        val outputName = derivePdfName(selected.name)
        _uiState.update {
            it.copy(
                progressPercent = 2,
                progressMessage = "Starting conversion…",
                outputUri = null,
                outputFileName = null,
                errorMessage = null
            )
        }

        conversionJob = viewModelScope.launch {
            try {
                docxToPdfEngine.convertDocxToPdf(
                    sourceUri = selected.uri,
                    desiredOutputName = outputName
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
                            val savedUri = result.data
                            val outMeta = fileStorageHelper.getFileMetadata(savedUri)
                            runCatching {
                                recentFilesRepository.recordFile(
                                    uri = savedUri,
                                    name = outMeta.displayName.ifBlank { outputName },
                                    sizeBytes = outMeta.sizeBytes,
                                    pageCount = 0,
                                    toolUsed = "Word to PDF"
                                )
                            }
                            _uiState.update {
                                it.copy(
                                    progressPercent = null,
                                    progressMessage = "",
                                    outputUri = savedUri,
                                    outputFileName = outMeta.displayName.ifBlank { outputName },
                                    errorMessage = null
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
                _uiState.update {
                    it.copy(
                        progressPercent = null,
                        progressMessage = ""
                    )
                }
                throw e
            } finally {
                conversionJob = null
            }
        }
    }

    fun cancelConversion() {
        conversionJob?.cancel()
        conversionJob = null
        _uiState.update {
            it.copy(
                progressPercent = null,
                progressMessage = ""
            )
        }
    }

    fun dismissSuccess() {
        _uiState.update {
            it.copy(
                outputUri = null,
                outputFileName = null
            )
        }
    }

    fun dismissError() {
        _uiState.update { it.copy(errorMessage = null) }
    }

    override fun onCleared() {
        conversionJob?.cancel()
        conversionJob = null
        super.onCleared()
    }

    companion object {
        const val DOCX_MIME_TYPE =
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        const val LEGACY_DOC_MIME_TYPE = "application/msword"
        private const val LEGACY_DOC_NOTICE =
            "Legacy .doc files aren't supported. Please save the file as .docx in Word or Google Docs and try again."

        private fun derivePdfName(docxName: String): String {
            val base = docxName
                .removeSuffix(".docx")
                .removeSuffix(".DOCX")
                .removeSuffix(".doc")
                .removeSuffix(".DOC")
                .ifBlank { "Converted_Document" }
            return FileStorageHelper.sanitizeSafeFileName("$base.pdf", "Converted_Document.pdf")
        }
    }
}
