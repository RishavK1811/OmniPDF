package com.offlinepdf.app

import android.app.Application
import android.content.ComponentCallbacks2
import android.content.Context
import com.offlinepdf.app.data.performance.DeviceMemoryProfile
import com.offlinepdf.app.data.performance.MemoryTuningConfig
import com.offlinepdf.app.data.performance.PdfBoxInitializer
import com.offlinepdf.app.data.repository.CacheBudgetManager
import com.offlinepdf.app.data.repository.FileStorageHelper
import com.offlinepdf.app.data.repository.SessionPdfCache
import java.io.File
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
class OfflinePdfApp : Application() {

    @Inject
    lateinit var appLockManager: AppLockManager

    @Inject
    lateinit var fileStorageHelper: FileStorageHelper

    @Inject
    lateinit var sessionPdfCache: SessionPdfCache

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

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
        appScope.launch {
            runCatching { sessionPdfCache.clearAllOrphans() }
            runCatching { fileStorageHelper.clearTempCache() }
            runCatching {
                CacheBudgetManager.pruneDirectoryToBudget(
                    dir = File(cacheDir, CacheBudgetManager.IMAGE_CACHE_DIR_NAME),
                    maxBytes = CacheBudgetManager.DEFAULT_MAX_CACHE_BYTES
                )
            }
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        @Suppress("DEPRECATION")
        if (level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
            level >= ComponentCallbacks2.TRIM_MEMORY_COMPLETE
        ) {
            sessionPdfCache.clearIdleCache()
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
