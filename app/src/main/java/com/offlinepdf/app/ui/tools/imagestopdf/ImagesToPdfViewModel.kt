package com.offlinepdf.app.ui.tools.imagestopdf

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.offlinepdf.app.data.repository.FileStorageHelper
import com.offlinepdf.app.di.IoDispatcher
import com.offlinepdf.app.domain.model.MarginOption
import com.offlinepdf.app.domain.model.PageSizeOption
import com.offlinepdf.app.domain.model.WorkResult
import com.offlinepdf.app.domain.repository.RecentFilesRepository
import com.offlinepdf.app.domain.usecase.ImagesToPdfUseCase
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
import kotlinx.coroutines.withContext
import javax.inject.Inject
import kotlin.math.roundToInt

data class SelectedImageItem(
    val uri: Uri,
    val displayName: String,
    val sizeBytes: Long
)

data class ImagesToPdfUiState(
    val selectedImages: List<SelectedImageItem> = emptyList(),
    val pageSize: PageSizeOption = PageSizeOption.A4,
    val margin: MarginOption = MarginOption.SMALL,
    val jpegQualityPercent: Int = 85,
    val outputFileName: String = "images_to_pdf.pdf",
    val progressPercent: Int? = null,
    val progressMessage: String = "",
    val errorMessage: String? = null,
    val successOutputUri: Uri? = null,
    val successSummary: String = ""
)

@HiltViewModel
class ImagesToPdfViewModel @Inject constructor(
    private val imagesToPdfUseCase: ImagesToPdfUseCase,
    private val fileStorageHelper: FileStorageHelper,
    private val recentFilesRepository: RecentFilesRepository,
    @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher
) : ViewModel() {

    private val _uiState = MutableStateFlow(ImagesToPdfUiState())
    val uiState: StateFlow<ImagesToPdfUiState> = _uiState.asStateFlow()

    private var activeWorkJob: Job? = null
    private val ownedExternalInboxUris = mutableSetOf<Uri>()

    fun addImages(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            val existing = _uiState.value.selectedImages.map { it.uri.toString() }.toMutableSet()
            val added = withContext(ioDispatcher) {
                uris.mapNotNull { uri ->
                    if (!existing.add(uri.toString())) return@mapNotNull null
                    val meta = fileStorageHelper.getFileMetadata(uri)
                    SelectedImageItem(
                        uri = uri,
                        displayName = meta.displayName,
                        sizeBytes = meta.sizeBytes
                    )
                }
            }
            added.forEach { item ->
                if (fileStorageHelper.isExternalInboxUri(item.uri)) {
                    ownedExternalInboxUris += item.uri
                }
            }
            _uiState.update { it.copy(selectedImages = it.selectedImages + added, errorMessage = null) }
        }
    }

    fun moveImage(fromIndex: Int, toIndex: Int) {
        _uiState.update { state ->
            val list = state.selectedImages.toMutableList()
            if (fromIndex !in list.indices || toIndex !in list.indices || fromIndex == toIndex) {
                return@update state
            }
            val item = list.removeAt(fromIndex)
            list.add(toIndex, item)
            state.copy(selectedImages = list)
        }
    }

    fun removeImage(index: Int) {
        activeWorkJob?.cancel()
        activeWorkJob = null
        var removedUri: Uri? = null
        _uiState.update { state ->
            val list = state.selectedImages.toMutableList()
            if (index !in list.indices) return@update state
            removedUri = list.removeAt(index).uri
            state.copy(
                selectedImages = list,
                progressPercent = null,
                progressMessage = ""
            )
        }
        val uri = removedUri
        if (uri != null && ownedExternalInboxUris.remove(uri)) {
            releaseExternalInboxUrisAsync(listOf(uri))
        }
    }

    fun selectPageSize(option: PageSizeOption) {
        _uiState.update { it.copy(pageSize = option) }
    }

    fun selectMargin(option: MarginOption) {
        _uiState.update { it.copy(margin = option) }
    }

    fun updateJpegQuality(percent: Float) {
        _uiState.update { it.copy(jpegQualityPercent = percent.roundToInt().coerceIn(50, 100)) }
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

    fun convertToPdf() {
        val images = _uiState.value.selectedImages
        if (images.isEmpty()) {
            _uiState.update { it.copy(errorMessage = "Select at least 1 image.") }
            return
        }
        val state = _uiState.value
        val outputName = state.outputFileName.trim().ifBlank { "images_to_pdf.pdf" }

        activeWorkJob?.cancel()
        activeWorkJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    errorMessage = null,
                    progressPercent = 0,
                    progressMessage = "Starting conversion..."
                )
            }
            try {
                imagesToPdfUseCase(
                    imageUris = images.map { it.uri },
                    pageSize = state.pageSize,
                    margin = state.margin,
                    jpegQuality = state.jpegQualityPercent,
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
                                toolUsed = "Converted",
                                fallbackName = outputName
                            )
                            _uiState.update {
                                it.copy(
                                    progressPercent = null,
                                    progressMessage = "",
                                    successOutputUri = result.data,
                                    successSummary = "Created PDF with ${images.size} image(s)."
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
        activeWorkJob?.cancel()
        val toRelease = ownedExternalInboxUris.toList()
        ownedExternalInboxUris.clear()
        releaseExternalInboxUrisAsync(toRelease)
        super.onCleared()
    }
}
