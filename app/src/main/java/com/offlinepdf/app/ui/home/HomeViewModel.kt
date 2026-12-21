package com.offlinepdf.app.ui.home

import android.content.ComponentCallbacks2
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.util.LruCache
import androidx.compose.runtime.Immutable
import androidx.core.net.toUri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.offlinepdf.app.OfflinePdfApp
import com.offlinepdf.app.data.engine.NativePdfRenderEngine
import com.offlinepdf.app.data.performance.DeviceRamTier
import com.offlinepdf.app.data.performance.MemoryTuningConfig
import com.offlinepdf.app.data.repository.FileStorageHelper
import com.offlinepdf.app.data.repository.SessionPdfCache
import com.offlinepdf.app.di.IoDispatcher
import com.offlinepdf.app.domain.model.RecentFile
import com.offlinepdf.app.domain.repository.RecentFilesRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject

@Immutable
data class HomeUiState(
    val recentFiles: List<RecentFile> = emptyList(),
    val filteredRecentFiles: List<RecentFile> = emptyList(),
    val searchQuery: String = "",
    val isGridView: Boolean = true,
    val thumbnailVersion: Long = 0L
)

sealed interface HomeEvent {
    data class OpenPdfViewer(val uri: Uri) : HomeEvent
    data class ShowMessage(val message: String) : HomeEvent
}

@HiltViewModel
class HomeViewModel @Inject constructor(
    private val recentFilesRepository: RecentFilesRepository,
    private val nativePdfRenderEngine: NativePdfRenderEngine,
    private val sessionPdfCache: SessionPdfCache,
    private val fileStorageHelper: FileStorageHelper,
    private val memoryConfig: MemoryTuningConfig,
    @param:ApplicationContext private val context: Context,
    @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher
) : ViewModel() {

    private val searchQuery = MutableStateFlow("")
    private val isGridView = MutableStateFlow(true)
    private val thumbnailVersion = MutableStateFlow(0L)

    private val memoryClassKb = (fileStorageHelper.getAppMemoryClassBytes() / 1024L)
        .toInt()
        .coerceAtLeast(16 * 1024)
    private val maxHeapKb = (Runtime.getRuntime().maxMemory() / 1024L)
        .toInt()
        .coerceAtLeast(1024)
    private val cacheSizeKb = minOf(
        memoryClassKb / 10,
        maxHeapKb / 8,
        memoryConfig.pageCacheBudgetKb / 3
    ).coerceAtLeast(2048)

    // Never recycle inside entryRemoved because Compose may still draw a frame referencing the bitmap.
    private val thumbnailCache = object : LruCache<String, Bitmap>(cacheSizeKb) {
        override fun sizeOf(key: String, value: Bitmap): Int {
            return (value.allocationByteCount / 1024).coerceAtLeast(1)
        }
    }
    private val activeThumbnailJobs = ConcurrentHashMap<String, Job>()
    private val failedThumbnailUris = ConcurrentHashMap.newKeySet<String>()
    private val thumbnailMutex = Mutex()

    @Volatile
    private var isCleared = false

    val uiState: StateFlow<HomeUiState> = combine(
        recentFilesRepository.observeRecentFiles(limit = 30),
        searchQuery,
        isGridView,
        thumbnailVersion
    ) { files, query, grid, thumbVer ->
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
            searchQuery = query,
            isGridView = grid,
            thumbnailVersion = thumbVer
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = HomeUiState()
    )

    private val _events = MutableSharedFlow<HomeEvent>()
    val events: SharedFlow<HomeEvent> = _events.asSharedFlow()

    init {
        viewModelScope.launch {
            val isLowOrMid = memoryConfig.tier == DeviceRamTier.LOW_4GB ||
                memoryConfig.tier == DeviceRamTier.MID_6GB
            OfflinePdfApp.trimMemoryEvents.collect { level ->
                @Suppress("DEPRECATION")
                when {
                    level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND ||
                        level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
                        (isLowOrMid && level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) -> {
                        thumbnailCache.evictAll()
                        thumbnailVersion.update { it + 1L }
                    }

                    isLowOrMid && (
                        level == ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN ||
                            level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE
                        ) -> {
                        thumbnailCache.trimToSize((cacheSizeKb * 0.35f).toInt().coerceAtLeast(1))
                        thumbnailVersion.update { it + 1L }
                    }

                    level == ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN ||
                        level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> {
                        thumbnailCache.trimToSize(cacheSizeKb / 2)
                        thumbnailVersion.update { it + 1L }
                    }
                }
            }
        }
    }

    fun updateSearchQuery(query: String) {
        searchQuery.value = query
    }

    fun toggleViewMode() {
        isGridView.update { !it }
    }

    fun getThumbnail(uriString: String): Bitmap? {
        val bmp = thumbnailCache.get(uriString) ?: return null
        return if (bmp.isRecycled) {
            thumbnailCache.remove(uriString)
            null
        } else {
            bmp
        }
    }

    fun requestThumbnail(file: RecentFile) {
        if (isCleared) return
        val key = file.uriString
        if (getThumbnail(key) != null) return
        if (key in failedThumbnailUris) return
        if (activeThumbnailJobs[key]?.isActive == true) return

        val job = viewModelScope.launch(ioDispatcher, start = CoroutineStart.LAZY) {
            val self = coroutineContext[Job]
            var lease: SessionPdfCache.Lease? = null
            try {
                val bmp = thumbnailMutex.withLock {
                    if (isCleared || getThumbnail(key) != null) return@withLock null
                    val uri = key.toUri()
                    val acquired = runCatching {
                        sessionPdfCache.acquire(uri, fallbackPrefix = "home_thumb_")
                    }.getOrNull() ?: return@withLock null
                    lease = acquired
                    try {
                        nativePdfRenderEngine.renderPageThumbnail(
                            tempPdfFile = acquired.file,
                            pageIndex = 0,
                            targetWidthPx = memoryConfig.thumbnailMaxWidthPx
                        )
                    } finally {
                        runCatching { acquired.close() }
                        lease = null
                    }
                }
                if (bmp != null && !isCleared) {
                    thumbnailCache.put(key, bmp)
                    thumbnailVersion.update { it + 1L }
                } else if (!isCleared) {
                    failedThumbnailUris.add(key)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                if (!isCleared) {
                    failedThumbnailUris.add(key)
                }
            } finally {
                runCatching { lease?.close() }
                if (self != null) {
                    activeThumbnailJobs.remove(key, self)
                }
            }
        }
        val previous = activeThumbnailJobs.put(key, job)
        previous?.cancel()
        job.start()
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
                thumbnailCache.remove(recentFile.uriString)
                failedThumbnailUris.remove(recentFile.uriString)
                recentFilesRepository.deleteById(recentFile.id)
                _events.emit(
                    HomeEvent.ShowMessage("File was deleted or is no longer accessible.")
                )
            }
        }
    }

    fun removeRecentFile(file: RecentFile) {
        activeThumbnailJobs.remove(file.uriString)?.cancel()
        thumbnailCache.remove(file.uriString)
        failedThumbnailUris.remove(file.uriString)
        viewModelScope.launch {
            recentFilesRepository.deleteById(file.id)
        }
    }

    fun clearAllRecentFiles() {
        activeThumbnailJobs.forEach { (_, job) -> job.cancel() }
        activeThumbnailJobs.clear()
        thumbnailCache.evictAll()
        failedThumbnailUris.clear()
        thumbnailVersion.update { it + 1L }
        viewModelScope.launch {
            recentFilesRepository.clearAll()
        }
    }

    override fun onCleared() {
        isCleared = true
        activeThumbnailJobs.forEach { (_, job) -> job.cancel() }
        activeThumbnailJobs.clear()
        thumbnailCache.evictAll()
        super.onCleared()
    }
}
