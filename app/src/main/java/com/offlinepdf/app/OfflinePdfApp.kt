package com.offlinepdf.app

import android.app.Application
import com.offlinepdf.app.data.repository.FileStorageHelper
import com.offlinepdf.app.data.security.AppLockManager
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        configureStrictOfflineXmlSecurity()
        pdfBoxInitJob = appScope.launch {
            runCatching { PDFBoxResourceLoader.init(applicationContext) }
        }
        appLockManager.attachToProcessLifecycle()
        appScope.launch {
            runCatching { fileStorageHelper.clearTempCache() }
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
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
        private var pdfBoxInitJob: Job? = null

        private val _trimMemoryEvents = MutableSharedFlow<Int>(extraBufferCapacity = 4)
        val trimMemoryEvents: SharedFlow<Int> = _trimMemoryEvents.asSharedFlow()

        /**
         * Suspends until background PDFBox initialization started in [onCreate] completes.
         * No-op when running in unit tests where [onCreate] was not executed.
         */
        suspend fun awaitPdfBoxInit() {
            pdfBoxInitJob?.join()
        }
    }
}
