package com.offlinepdf.app.data.repository

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import com.offlinepdf.app.data.performance.DeviceMemoryProfile
import com.offlinepdf.app.data.performance.MemoryTuningConfig
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

data class SessionCacheKey(
    val uriString: String,
    val fileSizeBytes: Long,
    val lastModifiedMs: Long
)

/**
 * Thread-safe, ref-counted LRU cache storing up to [maxEntries] recently opened PDFs
 * under `cacheDir/work_temp/session_cache/`.
 *
 * Entries are strictly keyed by `(uri, fileSize, lastModified)`. If either metadata value
 * is unavailable, the cache is bypassed so stale PDF bytes are never served. Files currently
 * held open by a [Lease] (e.g., an active `ParcelFileDescriptor`) are never deleted until
 * the final lease is closed.
 */
class SessionPdfCache internal constructor(
    private val cacheDir: File,
    private val fallbackCopier: (Uri, String) -> File,
    private val metadataLookup: (Uri) -> Pair<Long, Long>?,
    private val streamOpener: (Uri) -> InputStream?,
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    private val maxTotalBytes: Long = DEFAULT_MAX_TOTAL_BYTES,
    private val maxSingleFileBytes: Long = DEFAULT_MAX_SINGLE_FILE_BYTES,
    private val idleMaxBytes: Long = minOf(DEFAULT_IDLE_MAX_BYTES, maxTotalBytes)
) {

    constructor(
        context: Context,
        fileStorageHelper: FileStorageHelper,
        memoryConfig: MemoryTuningConfig = DeviceMemoryProfile.detect(context)
    ) : this(
        cacheDir = File(File(context.cacheDir, "work_temp"), SESSION_CACHE_DIR),
        fallbackCopier = fileStorageHelper::copyUriToTempFile,
        metadataLookup = { uri -> querySizeAndLastModified(context, uri) },
        streamOpener = { uri -> context.contentResolver.openInputStream(uri) },
        maxEntries = memoryConfig.sessionCacheMaxEntries,
        maxTotalBytes = minOf(DEFAULT_MAX_TOTAL_BYTES, memoryConfig.sessionCacheMaxBytes),
        maxSingleFileBytes = minOf(DEFAULT_MAX_SINGLE_FILE_BYTES, memoryConfig.sessionCacheMaxBytes),
        idleMaxBytes = minOf(DEFAULT_IDLE_MAX_BYTES, minOf(DEFAULT_MAX_TOTAL_BYTES, memoryConfig.sessionCacheMaxBytes))
    )

    private class CacheEntry(
        val key: SessionCacheKey,
        val file: File,
        val sizeBytes: Long,
        var refCount: Int = 0,
        var pendingDelete: Boolean = false
    )

    /**
     * Scoped handle to a staged PDF file. Always close strictly after closing any
     * `PdfRenderer`, `ParcelFileDescriptor`, or `PDDocument` reading [file].
     */
    class Lease internal constructor(
        val file: File,
        val isCached: Boolean,
        private val onRelease: () -> Unit
    ) : Closeable {
        private val released = AtomicBoolean(false)

        override fun close() {
            if (released.compareAndSet(false, true)) {
                onRelease()
            }
        }
    }

    private val lock = Any()
    private val entries = LinkedHashMap<SessionCacheKey, CacheEntry>(4, 0.75f, true)

    /**
     * Returns a [Lease] pointing at a staged local PDF file for [uri], reusing the cached
     * copy when `(uri, size, lastModified)` matches and limits allow.
     */
    fun acquire(uri: Uri, fallbackPrefix: String = "pdf_work_"): Lease {
        val key = resolveKey(uri)
        if (key == null || key.fileSizeBytes > maxSingleFileBytes) {
            return createUncachedLease(uri, fallbackPrefix)
        }

        // Fast path: cache hit
        synchronized(lock) {
            val existing = entries[key]
            if (existing != null) {
                if (!existing.pendingDelete &&
                    existing.file.exists() &&
                    existing.file.isFile &&
                    existing.file.length() == key.fileSizeBytes
                ) {
                    existing.refCount += 1
                    CacheBudgetManager.touchFile(existing.file)
                    return createCachedLease(existing)
                } else {
                    entries.remove(key)
                    if (existing.refCount == 0) {
                        existing.file.delete()
                    } else {
                        existing.pendingDelete = true
                    }
                }
            }
        }

        // Cache miss: stream copy outside lock so concurrent readers aren't blocked.
        val stagedFile = try {
            copyToCacheDir(uri)
        } catch (_: Throwable) {
            return createUncachedLease(uri, fallbackPrefix)
        }

        val actualSize = stagedFile.length()
        if (actualSize <= 0L || actualSize > maxSingleFileBytes) {
            stagedFile.delete()
            return createUncachedLease(uri, fallbackPrefix)
        }

        synchronized(lock) {
            val raced = entries[key]
            if (raced != null &&
                !raced.pendingDelete &&
                raced.file.exists() &&
                raced.file.length() == actualSize
            ) {
                stagedFile.delete()
                raced.refCount += 1
                return createCachedLease(raced)
            }

            if (raced != null) {
                entries.remove(key)
                if (raced.refCount == 0) {
                    raced.file.delete()
                } else {
                    raced.pendingDelete = true
                }
            }

            val newEntry = CacheEntry(
                key = key,
                file = stagedFile,
                sizeBytes = actualSize,
                refCount = 1
            )
            evictLocked(reserveCount = 1, reserveBytes = actualSize)
            entries[key] = newEntry
            return createCachedLease(newEntry)
        }
    }

    /**
     * Evicts all cached entries immediately. Files with active leases are marked for deferred
     * deletion and removed strictly when their last [Lease] closes.
     */
    fun clearIdleCache() {
        val toDelete = mutableListOf<File>()
        synchronized(lock) {
            val iterator = entries.values.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                iterator.remove()
                if (entry.refCount == 0) {
                    toDelete += entry.file
                } else {
                    entry.pendingDelete = true
                }
            }
        }
        toDelete.forEach { it.delete() }
    }

    /**
     * Removes any leftover orphaned files in `session_cache/` on cold start when no leases exist.
     */
    fun clearAllOrphans() {
        val trackedFiles: Set<String>
        synchronized(lock) {
            trackedFiles = entries.values.map { it.file.absolutePath }.toSet()
        }
        if (cacheDir.exists() && cacheDir.isDirectory) {
            cacheDir.listFiles()?.forEach { file ->
                if (file.absolutePath !in trackedFiles) {
                    file.deleteRecursively()
                }
            }
        }
    }

    /**
     * Returns canonical paths for all entries currently held open by at least one active [Lease].
     */
    fun activeLeasedCanonicalPaths(): Set<String> = synchronized(lock) {
        entries.values
            .filter { it.refCount > 0 }
            .mapNotNull { entry -> runCatching { entry.file.canonicalPath }.getOrNull() }
            .toSet()
    }

    internal fun entryCountForTest(): Int = synchronized(lock) { entries.size }

    internal fun cachedFilePathsForTest(): Set<String> = synchronized(lock) {
        entries.values.map { it.file.absolutePath }.toSet()
    }

    private fun resolveKey(uri: Uri): SessionCacheKey? {
        val meta = runCatching { metadataLookup(uri) }.getOrNull() ?: return null
        val (sizeBytes, lastModifiedMs) = meta
        if (sizeBytes <= 0L || lastModifiedMs <= 0L) return null
        return SessionCacheKey(
            uriString = uri.toString(),
            fileSizeBytes = sizeBytes,
            lastModifiedMs = lastModifiedMs
        )
    }

    private fun createUncachedLease(uri: Uri, prefix: String): Lease {
        val tempFile = fallbackCopier(uri, prefix)
        return Lease(file = tempFile, isCached = false) {
            tempFile.delete()
        }
    }

    private fun createCachedLease(entry: CacheEntry): Lease {
        return Lease(file = entry.file, isCached = true) {
            val filesToDelete = mutableListOf<File>()
            synchronized(lock) {
                entry.refCount = (entry.refCount - 1).coerceAtLeast(0)
                if (entry.refCount == 0 && (entry.pendingDelete || entry.sizeBytes > idleMaxBytes)) {
                    entries.remove(entry.key, entry)
                    filesToDelete += entry.file
                } else if (entry.refCount == 0) {
                    var totalBytes = entries.values.sumOf { it.sizeBytes }
                    if (totalBytes > idleMaxBytes) {
                        val iterator = entries.values.iterator()
                        while (iterator.hasNext() && totalBytes > idleMaxBytes) {
                            val candidate = iterator.next()
                            if (candidate.refCount == 0) {
                                iterator.remove()
                                totalBytes -= candidate.sizeBytes
                                filesToDelete += candidate.file
                            }
                        }
                    }
                }
            }
            filesToDelete.forEach { it.delete() }
        }
    }

    private fun evictLocked(reserveCount: Int, reserveBytes: Long) {
        val filesToDelete = mutableListOf<File>()
        val targetMaxEntries = (maxEntries - reserveCount).coerceAtLeast(0)
        val targetMaxBytes = (maxTotalBytes - reserveBytes).coerceAtLeast(0L)

        var totalBytes = entries.values.sumOf { it.sizeBytes }
        val iterator = entries.values.iterator()
        while (iterator.hasNext() && (entries.size > targetMaxEntries || totalBytes > targetMaxBytes)) {
            val candidate = iterator.next()
            iterator.remove()
            totalBytes -= candidate.sizeBytes
            if (candidate.refCount == 0) {
                filesToDelete += candidate.file
            } else {
                candidate.pendingDelete = true
            }
        }
        filesToDelete.forEach { it.delete() }
    }

    private fun copyToCacheDir(uri: Uri): File {
        if (!cacheDir.exists() && !cacheDir.mkdirs()) {
            throw IOException("Unable to create session cache directory: ${cacheDir.absolutePath}")
        }
        val targetFile = File(cacheDir, "sess_${UUID.randomUUID()}.pdf")
        FileStorageHelper.assertCanonicalChild(cacheDir, targetFile)

        val inputStream = streamOpener(uri)
            ?: throw IOException("Unable to open stream for session cache: $uri")

        try {
            var copiedBytes = 0L
            BufferedInputStream(inputStream).use { bufferedIn ->
                BufferedOutputStream(FileOutputStream(targetFile)).use { bufferedOut ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    while (true) {
                        val read = bufferedIn.read(buffer)
                        if (read <= 0) break
                        copiedBytes += read
                        if (copiedBytes > maxSingleFileBytes) {
                            throw IOException("File exceeds session cache single-file limit.")
                        }
                        bufferedOut.write(buffer, 0, read)
                    }
                    bufferedOut.flush()
                }
            }
            if (copiedBytes <= 0L) {
                throw IOException("Empty PDF stream.")
            }
            return targetFile
        } catch (t: Throwable) {
            targetFile.delete()
            throw t
        }
    }

    companion object {
        const val SESSION_CACHE_DIR = "session_cache"
        const val DEFAULT_MAX_ENTRIES = 2
        const val DEFAULT_MAX_TOTAL_BYTES = 16L * 1024L * 1024L
        const val DEFAULT_IDLE_MAX_BYTES = 8L * 1024L * 1024L
        const val DEFAULT_MAX_SINGLE_FILE_BYTES = 100L * 1024L * 1024L

        private fun querySizeAndLastModified(context: Context, uri: Uri): Pair<Long, Long>? {
            var sizeBytes = -1L
            var lastModifiedMs = -1L
            runCatching {
                context.contentResolver.query(
                    uri,
                    arrayOf(
                        OpenableColumns.SIZE,
                        DocumentsContract.Document.COLUMN_LAST_MODIFIED
                    ),
                    null,
                    null,
                    null
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                        if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                            sizeBytes = cursor.getLong(sizeIdx)
                        }
                        val modIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
                        if (modIdx >= 0 && !cursor.isNull(modIdx)) {
                            lastModifiedMs = cursor.getLong(modIdx)
                        }
                    }
                }
            }
            return if (sizeBytes > 0L && lastModifiedMs > 0L) {
                sizeBytes to lastModifiedMs
            } else {
                null
            }
        }
    }
}
