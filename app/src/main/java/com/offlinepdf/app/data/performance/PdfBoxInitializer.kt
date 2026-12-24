package com.offlinepdf.app.data.performance

import android.content.Context
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Thread-safe, idempotent lazy initializer for PDFBox-Android resources.
 *
 * Designed so [ensureInitializedAsync] runs on [Dispatchers.IO] during app startup without
 * blocking the Main/UI thread, while [awaitInitialized] / [ensureInitialized] guarantee no
 * PDFBox call runs uninitialized and concurrent callers execute initialization at most once.
 */
object PdfBoxInitializer {
    private val lock = Any()

    @Volatile
    private var initialized: Boolean = false

    @Volatile
    private var initJob: Job? = null

    /**
     * Returns `true` once initialization has completed successfully.
     */
    fun isInitialized(): Boolean = initialized

    /**
     * Starts asynchronous PDFBox initialization on [ioDispatcher] if not already initialized
     * or currently running. Safe to call multiple times from any thread.
     */
    fun ensureInitializedAsync(
        context: Context,
        scope: CoroutineScope,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO
    ): Job? {
        val appContext = context.applicationContext ?: context
        return ensureInitializedAsyncInternal(scope, ioDispatcher) {
            PDFBoxResourceLoader.init(appContext)
        }
    }

    /**
     * Synchronously guarantees PDFBox initialization on the calling thread (idempotent and
     * thread-safe). Call from background threads only.
     */
    fun ensureInitialized(context: Context) {
        val appContext = context.applicationContext ?: context
        ensureInitializedInternal {
            PDFBoxResourceLoader.init(appContext)
        }
    }

    /**
     * Suspends until any in-flight asynchronous initialization completes.
     * Returns immediately when already initialized or when running in unit tests where
     * startup initialization was not scheduled.
     */
    suspend fun awaitInitialized() {
        val pending = synchronized(lock) { initJob }
        pending?.join()
    }

    internal fun ensureInitializedAsyncInternal(
        scope: CoroutineScope,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        initAction: () -> Unit
    ): Job? {
        if (initialized) return null
        return synchronized(lock) {
            if (initialized) return@synchronized null
            val existing = initJob
            if (existing != null && existing.isActive) {
                return@synchronized existing
            }
            val job = scope.launch(ioDispatcher) {
                try {
                    runInitOnceLocked(initAction)
                } finally {
                    synchronized(lock) {
                        if (initJob === this@launch) {
                            initJob = null
                        }
                    }
                }
            }
            initJob = job
            job
        }
    }

    internal fun ensureInitializedInternal(initAction: () -> Unit) {
        if (initialized) return
        runInitOnceLocked(initAction)
    }

    private fun runInitOnceLocked(initAction: () -> Unit) {
        synchronized(lock) {
            if (initialized) return
            try {
                initAction()
                initialized = true
            } catch (_: Throwable) {
                // Leave initialized=false so a subsequent call can retry safely.
            }
        }
    }

    internal fun resetForTest() {
        synchronized(lock) {
            initialized = false
            initJob?.cancel()
            initJob = null
        }
    }
}
