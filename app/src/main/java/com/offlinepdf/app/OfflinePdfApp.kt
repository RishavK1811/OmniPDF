package com.offlinepdf.app

import android.app.Application
import android.content.ComponentCallbacks2
import android.content.Context
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.memory.MemoryCache
import com.offlinepdf.app.data.performance.DeviceMemoryProfile
import com.offlinepdf.app.data.performance.MemoryTuningConfig
import com.offlinepdf.app.data.performance.PdfBoxInitializer
import com.offlinepdf.app.data.repository.FileStorageHelper
import com.offlinepdf.app.data.repository.SessionPdfCache
import com.offlinepdf.app.data.security.AppLockManager
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltAndroidApp
class OfflinePdfApp : Application(), SingletonImageLoader.Factory {

    @Inject
    lateinit var appLockManager: AppLockManager

    @Inject
    lateinit var fileStorageHelper: FileStorageHelper

    @Inject
    lateinit var sessionPdfCache: SessionPdfCache

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val backgroundCleanupObserver = object : DefaultLifecycleObserver {
        override fun onStop(owner: LifecycleOwner) {
            appScope.launch {
                runCatching { sessionPdfCache.clearIdleCache() }
                val activePaths = runCatching {
                    sessionPdfCache.activeLeasedCanonicalPaths()
                }.getOrDefault(emptySet())
                runCatching { fileStorageHelper.clearIdleDiskCaches(activePaths) }
            }
        }
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader {
        // OmniPDF is 100% offline and loads local URIs only; disable disk cache to prevent bloat.
        return ImageLoader.Builder(context)
            .memoryCache {
                MemoryCache.Builder()
                    .maxSizePercent(context, 0.15)
                    .build()
            }
            .diskCache(null)
            .build()
    }

    override fun onCreate() {
        super.onCreate()
        memoryConfig = DeviceMemoryProfile.detect(applicationContext)
        configureStrictOfflineXmlSecurity()
        PdfBoxInitializer.ensureInitializedAsync(
            context = applicationContext,
            scope = appScope,
            ioDispatcher = Dispatchers.IO
        )
        appLockManager.attachToProcessLifecycle()
        ProcessLifecycleOwner.get().lifecycle.addObserver(backgroundCleanupObserver)
        appScope.launch {
            runCatching { sessionPdfCache.clearAllOrphans() }
            val activePaths = runCatching {
                sessionPdfCache.activeLeasedCanonicalPaths()
            }.getOrDefault(emptySet())
            runCatching { fileStorageHelper.clearIdleDiskCaches(activePaths) }
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        @Suppress("DEPRECATION")
        if (level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
            level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN
        ) {
            appScope.launch {
                runCatching { sessionPdfCache.clearIdleCache() }
                val activePaths = runCatching {
                    sessionPdfCache.activeLeasedCanonicalPaths()
                }.getOrDefault(emptySet())
                runCatching { fileStorageHelper.clearIdleDiskCaches(activePaths) }
            }
        }
        _trimMemoryEvents.tryEmit(level)
    }

    private fun configureStrictOfflineXmlSecurity() {
        // Prevent any XML/XMP parser invoked by PDF libraries from resolving external DTDs or URLs.
        runCatching { System.setProperty("javax.xml.accessExternalDTD", "") }
        runCatching { System.setProperty("javax.xml.accessExternalSchema", "") }
        runCatching { System.setProperty("javax.xml.accessExternalStylesheet", "") }
        runCatching { System.setProperty("xml.catalog.resolve", "ignore") }
    }

    companion object {
        @Volatile
        var memoryConfig: MemoryTuningConfig = DeviceMemoryProfile.DEFAULT_CONFIG
            private set

        @Volatile
        private var memoryConfigDetected: Boolean = false

        private val _trimMemoryEvents = MutableSharedFlow<Int>(extraBufferCapacity = 4)
        val trimMemoryEvents: SharedFlow<Int> = _trimMemoryEvents.asSharedFlow()

        /**
         * Returns the detected [MemoryTuningConfig], initializing once from [context] if needed.
         */
        fun getOrDetectMemoryConfig(context: Context): MemoryTuningConfig {
            if (memoryConfigDetected) return memoryConfig
            return synchronized(this) {
                if (!memoryConfigDetected) {
                    memoryConfig = DeviceMemoryProfile.detect(context.applicationContext)
                    memoryConfigDetected = true
                }
                memoryConfig
            }
        }

        /**
         * Suspends until background PDFBox initialization started in [onCreate] completes.
         * No-op when running in unit tests where [onCreate] was not executed.
         */
        suspend fun awaitPdfBoxInit() {
            PdfBoxInitializer.awaitInitialized()
        }
    }
}
