package com.offlinepdf.app.ui.home

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.Immutable
import androidx.core.net.toUri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.offlinepdf.app.di.IoDispatcher
import com.offlinepdf.app.domain.model.RecentFile
import com.offlinepdf.app.domain.repository.RecentFilesRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

@Immutable
data class HomeUiState(
    val recentFiles: List<RecentFile> = emptyList(),
    val filteredRecentFiles: List<RecentFile> = emptyList(),
    val searchQuery: String = ""
)

sealed interface HomeEvent {
    data class OpenPdfViewer(val uri: Uri) : HomeEvent
    data class ShowMessage(val message: String) : HomeEvent
}

@HiltViewModel
class HomeViewModel @Inject constructor(
    private val recentFilesRepository: RecentFilesRepository,
    @param:ApplicationContext private val context: Context,
    @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher
) : ViewModel() {

    private val searchQuery = MutableStateFlow("")

    val uiState: StateFlow<HomeUiState> = combine(
        recentFilesRepository.observeRecentFiles(limit = 30),
        searchQuery
    ) { files, query ->
        val trimmed = query.trim()
        val filtered = if (trimmed.isEmpty()) {
            files
        } else {
            files.filter { file ->
                file.name.contains(trimmed, ignoreCase = true) ||
                    file.toolUsed.contains(trimmed, ignoreCase = true)
            }
        }
        HomeUiState(
            recentFiles = files,
            filteredRecentFiles = filtered,
            searchQuery = query
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = HomeUiState()
    )

    private val _events = MutableSharedFlow<HomeEvent>()
    val events: SharedFlow<HomeEvent> = _events.asSharedFlow()

    fun updateSearchQuery(query: String) {
        searchQuery.value = query
    }

    fun onRecentFileClicked(recentFile: RecentFile) {
        viewModelScope.launch {
            val uri = recentFile.uriString.toUri()
            val isAccessible = withContext(ioDispatcher) {
                runCatching {
                    context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { true }
                        ?: context.contentResolver.openInputStream(uri)?.use { true }
                        ?: false
                }.getOrDefault(false)
            }

            if (isAccessible) {
                _events.emit(HomeEvent.OpenPdfViewer(uri))
            } else {
                recentFilesRepository.deleteById(recentFile.id)
                _events.emit(
                    HomeEvent.ShowMessage("File was deleted or is no longer accessible.")
                )
            }
        }
    }

    fun removeRecentFile(id: Long) {
        viewModelScope.launch {
            recentFilesRepository.deleteById(id)
        }
    }

    fun clearAllRecentFiles() {
        viewModelScope.launch {
            recentFilesRepository.clearAll()
        }
    }
}
