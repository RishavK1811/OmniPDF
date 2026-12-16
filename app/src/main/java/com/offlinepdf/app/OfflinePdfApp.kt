package com.offlinepdf.app

import android.app.Application
import com.offlinepdf.app.data.repository.FileStorageHelper
import com.offlinepdf.app.data.security.AppLockManager
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltAndroidApp
class OfflinePdfApp : Application() {

    @Inject
    lateinit var appLockManager: AppLockManager

    @Inject
    lateinit var fileStorageHelper: FileStorageHelper

    override fun onCreate() {
        super.onCreate()
        configureStrictOfflineXmlSecurity()
        PDFBoxResourceLoader.init(applicationContext)
        appLockManager.attachToProcessLifecycle()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            runCatching { fileStorageHelper.clearTempCache() }
        }
    }

    private fun configureStrictOfflineXmlSecurity() {
        // Prevent any XML/XMP parser invoked by PDF libraries from resolving external DTDs or URLs.
        runCatching { System.setProperty("javax.xml.accessExternalDTD", "") }
        runCatching { System.setProperty("javax.xml.accessExternalSchema", "") }
        runCatching { System.setProperty("javax.xml.accessExternalStylesheet", "") }
        runCatching { System.setProperty("xml.catalog.resolve", "ignore") }
    }
}
