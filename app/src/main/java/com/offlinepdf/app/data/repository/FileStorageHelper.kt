package com.offlinepdf.app.data.repository

import android.app.ActivityManager
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import com.offlinepdf.app.OfflinePdfApp
import com.offlinepdf.app.data.performance.DeviceMemoryProfile
import com.offlinepdf.app.data.performance.DeviceRamTier
import com.offlinepdf.app.domain.model.FileMetadata
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap

/**
 * Manages scoped storage imports/exports and isolated temporary working files under `cacheDir/work_temp`.
 */
class FileStorageHelper(
    private val context: Context
) {

    /**
     * Copies an external provider URI into an isolated `cacheDir/external_inbox` file so temporary
     * `Intent` permissions from third-party apps remain valid across App Lock unlock and restarts.
     */
    fun stageExternalUri(uri: Uri): Uri {
        if (uri.scheme == ContentResolver.SCHEME_FILE) {
            val existing = uri.path?.let(::File)
            if (existing != null && existing.exists() && existing.isFile && existing.length() > 0L &&
                runCatching { assertCanonicalChild(context.cacheDir, existing) }.isSuccess
            ) {
                return uri
            }
        }

        val inboxRoot = ensureDir(EXTERNAL_INBOX_DIR)
        val itemDir = File(inboxRoot, java.util.UUID.randomUUID().toString()).apply {
            if (!exists() && !mkdirs()) {
                throw IOException("Unable to create external inbox directory: $absolutePath")
            }
        }
        val rawDisplayName = getFileMetadata(uri).displayName
        val safeName = sanitizeSafeFileName(rawDisplayName, DEFAULT_DISPLAY_NAME)
        val targetFile = File(itemDir, safeName)
        assertCanonicalChild(itemDir, targetFile)

        val inputStream = context.contentResolver.openInputStream(uri)
            ?: run {
                itemDir.deleteRecursively()
                throw IOException("Unable to open shared document.")
            }

        try {
            BufferedInputStream(inputStream).use { bufferedIn ->
                BufferedOutputStream(FileOutputStream(targetFile)).use { bufferedOut ->
                    bufferedIn.copyTo(bufferedOut, DEFAULT_BUFFER_SIZE)
                    bufferedOut.flush()
                }
            }
            if (!targetFile.exists() || targetFile.length() <= 0L) {
                throw IOException("The selected file is empty or corrupted.")
            }
            registerExternalInboxFile(targetFile)
            return Uri.fromFile(targetFile)
        } catch (t: Throwable) {
            itemDir.deleteRecursively()
            throw t
        }
    }

    /**
     * Copies a SAF `content://` (or readable `file://`) URI into `cacheDir/work_temp` using buffered streams.
     */
    fun copyUriToTempFile(uri: Uri, prefix: String = "pdf_work_"): File {
        val safePrefix = sanitizeFilePrefix(prefix)
        val suffix = extractSafeExtensionSuffix(uri)
        val inputStream = context.contentResolver.openInputStream(uri)
            ?: throw IOException("Unable to open input stream for URI: $uri")

        val tempFile = createTempFileResilient(WORK_TEMP_DIR, safePrefix, suffix)
        assertCanonicalChild(tempFile.parentFile ?: ensureWorkTempDir(), tempFile)
        try {
            BufferedInputStream(inputStream).use { bufferedIn ->
                BufferedOutputStream(FileOutputStream(tempFile)).use { bufferedOut ->
                    bufferedIn.copyTo(bufferedOut, DEFAULT_BUFFER_SIZE)
                    bufferedOut.flush()
                }
            }
            return tempFile
        } catch (t: Throwable) {
            tempFile.delete()
            throw t
        }
    }

    /**
     * Queries `ContentResolver` to safely extract display name and byte size for a document URI.
     */
    fun getFileMetadata(uri: Uri): FileMetadata {
        var displayName: String? = null
        var sizeBytes: Long? = null

        runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (nameIndex >= 0 && !cursor.isNull(nameIndex)) {
                        displayName = cursor.getString(nameIndex)?.takeIf { it.isNotBlank() }
                    }
                    val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) {
                        val size = cursor.getLong(sizeIndex)
                        if (size >= 0L) {
                            sizeBytes = size
                        }
                    }
                }
            }
        }

        val resolvedName = displayName ?: fallbackDisplayName(uri)
        val resolvedSize = sizeBytes ?: fallbackSizeBytes(uri)
        return FileMetadata(displayName = resolvedName, sizeBytes = resolvedSize)
    }

    /**
     * Exports a PDF file to public `Downloads/OmniPDF/`, resolving filename collisions with `(1)`, `(2)`, etc.
     */
    fun savePdfToDownloads(sourceFile: File, desiredFileName: String): Uri {
        if (!sourceFile.exists() || !sourceFile.isFile) {
            throw FileNotFoundException("Source PDF does not exist: ${sourceFile.absolutePath}")
        }
        if (sourceFile.length() <= 0L) {
            throw IOException("The selected file is empty or corrupted.")
        }

        val (baseName, extension) = splitNameAndExtension(
            rawName = desiredFileName,
            defaultBaseName = DEFAULT_PDF_BASE_NAME,
            forcedExtension = PDF_EXTENSION
        )

        val relativePath = "${Environment.DIRECTORY_DOWNLOADS}/$APP_PUBLIC_FOLDER"
        val uniqueName = resolveUniqueMediaStoreName(
            collectionUri = MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            relativePath = relativePath,
            baseName = baseName,
            extension = extension
        )
        return insertPendingMediaStoreEntry(
            collectionUri = MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            displayName = uniqueName,
            mimeType = PDF_MIME_TYPE,
            relativePath = relativePath
        ) { outputStream ->
            copyFileToStream(sourceFile, outputStream)
        }
    }

    /**
     * Exports image bytes to `Pictures/OmniPDF/<subFolder>/` via `MediaStore.Images`.
     */
    fun saveImageToPictures(
        sourceBytes: ByteArray,
        subFolder: String,
        fileName: String,
        mimeType: String
    ): Uri {
        if (sourceBytes.isEmpty()) {
            throw IOException("Generated image data is empty.")
        }
        return saveImageToPictures(
            subFolder = subFolder,
            fileName = fileName,
            mimeType = mimeType
        ) { outputStream ->
            BufferedOutputStream(outputStream).use { bufferedOut ->
                bufferedOut.write(sourceBytes)
                bufferedOut.flush()
            }
        }
    }

    /**
     * Streams image bytes directly to `Pictures/OmniPDF/<subFolder>/` via `MediaStore.Images`,
     * avoiding intermediate full-page `ByteArray` allocations during high-DPI exports.
     */
    fun saveImageToPictures(
        subFolder: String,
        fileName: String,
        mimeType: String,
        writeContent: (OutputStream) -> Unit
    ): Uri {
        val cleanSubFolder = sanitizeSubFolder(subFolder)
        val relativeFolder = if (cleanSubFolder.isEmpty()) {
            APP_PUBLIC_FOLDER
        } else {
            "$APP_PUBLIC_FOLDER/$cleanSubFolder"
        }
        val derivedExtension = extensionForImageMime(mimeType)
        val (baseName, extension) = splitNameAndExtension(
            rawName = fileName,
            defaultBaseName = DEFAULT_IMAGE_BASE_NAME,
            fallbackExtension = derivedExtension
        )

        val relativePath = "${Environment.DIRECTORY_PICTURES}/$relativeFolder"
        val uniqueName = resolveUniqueMediaStoreName(
            collectionUri = MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            relativePath = relativePath,
            baseName = baseName,
            extension = extension
        )
        return insertPendingMediaStoreEntry(
            collectionUri = MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            displayName = uniqueName,
            mimeType = mimeType,
            relativePath = relativePath,
            writeContent = writeContent
        )
    }

    /**
     * Returns the app's per-process memory class in bytes from [ActivityManager], falling back
     * to [Runtime.maxMemory] if the system service is unavailable.
     */
    fun getAppMemoryClassBytes(): Long {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memoryClassMb = am?.memoryClass ?: 0
        return if (memoryClassMb > 0) {
            memoryClassMb.toLong() * 1024L * 1024L
        } else {
            Runtime.getRuntime().maxMemory()
        }
    }

    private val activeExternalInboxPaths = ConcurrentHashMap.newKeySet<String>()
    private val activeTempPaths = ConcurrentHashMap.newKeySet<String>()
    private val cacheSweepLock = Any()

    /**
     * Marks an active mid-session temp file or directory strictly inside `cacheDir` so
     * background `ON_STOP` / `onTrimMemory` sweeps do not delete it while its screen is open.
     */
    fun registerActiveTempPath(file: File) {
        synchronized(cacheSweepLock) {
            runCatching {
                assertCanonicalChild(context.cacheDir, file)
                activeTempPaths.add(file.canonicalPath)
            }
        }
    }

    /**
     * Unregisters a previously registered active mid-session temp file or directory so the next
     * sweep (or immediate caller deletion) can reclaim it.
     */
    fun unregisterActiveTempPath(file: File?) {
        if (file == null) return
        synchronized(cacheSweepLock) {
            runCatching {
                activeTempPaths.remove(file.canonicalPath)
            }
        }
    }

    /**
     * Marks a staged `external_inbox` file as actively in use so background sweeps do not
     * delete it while the user is unlocking or viewing the document.
     */
    fun registerExternalInboxFile(file: File) {
        synchronized(cacheSweepLock) {
            runCatching {
                val inboxDir = File(context.cacheDir, EXTERNAL_INBOX_DIR)
                assertCanonicalChild(inboxDir, file)
                activeExternalInboxPaths.add(file.canonicalPath)
            }
        }
    }

    /**
     * Releases an `external_inbox` URI previously staged by [stageExternalUri]. When inside
     * `cacheDir/external_inbox`, its item directory is deleted immediately once released.
     */
    fun releaseExternalInboxUri(uri: Uri?) {
        if (uri == null || uri.scheme != ContentResolver.SCHEME_FILE) return
        val file = uri.path?.let(::File) ?: return
        runCatching {
            val inboxDir = File(context.cacheDir, EXTERNAL_INBOX_DIR)
            assertCanonicalChild(inboxDir, file)
            val canonical = file.canonicalPath
            activeExternalInboxPaths.remove(canonical)
            val parent = file.parentFile
            if (parent != null && parent.canonicalPath != inboxDir.canonicalPath) {
                assertCanonicalChild(inboxDir, parent)
                parent.deleteRecursively()
            } else {
                file.delete()
            }
        }
    }

    private fun activeExternalInboxCanonicalPaths(): Set<String> {
        return activeExternalInboxPaths.toSet()
    }

    /**
     * Returns `true` when [uri] points strictly inside `cacheDir/external_inbox`.
     */
    fun isExternalInboxUri(uri: Uri?): Boolean {
        if (uri == null || uri.scheme != ContentResolver.SCHEME_FILE) return false
        val file = uri.path?.let(::File) ?: return false
        val inboxDir = File(context.cacheDir, EXTERNAL_INBOX_DIR)
        return runCatching {
            assertCanonicalChild(inboxDir, file)
            true
        }.getOrDefault(false)
    }

    /**
     * Cold-start Zero-Retention cleanup: unconditionally wipes EVERY file and subdirectory
     * inside `context.cacheDir` (including `work_temp`, `session_cache`, `active_session`,
     * `pdfbox_scratch`, `external_inbox`, `image_cache`, `coil3_disk_cache`, and unknown
     * root-level temp files) AND `context.externalCacheDir`.
     * Never touches `filesDir`, `databases`, `DataStore`, `shared_prefs`, `noBackupFilesDir`,
     * or `codeCacheDir`.
     */
    fun clearTempCache() {
        synchronized(cacheSweepLock) {
            activeExternalInboxPaths.clear()
            activeTempPaths.clear()

            CacheBudgetManager.clearAllNonActiveCaches(
                cacheDir = context.cacheDir,
                externalCacheDir = context.externalCacheDir,
                activeCanonicalPaths = emptySet(),
                codeCacheDir = context.codeCacheDir
            )
        }
    }

    /**
     * Background-exit / memory-trim Zero-Retention cleanup: recursively deletes EVERY file and
     * subdirectory inside `context.cacheDir` (including unknown root-level files, `work_temp`,
     * `session_cache`, `active_session`, `pdfbox_scratch`, `external_inbox`, `image_cache`,
     * and `coil3_disk_cache`) AND `context.externalCacheDir`, preserving only files in
     * [activeSessionPaths], actively open `external_inbox` entries, and registered active
     * mid-session temp paths — never touching `codeCacheDir`, `filesDir`, `databases`,
     * `DataStore`, or `shared_prefs`.
     */
    fun clearIdleDiskCaches(activeSessionPaths: Set<String> = emptySet()) {
        synchronized(cacheSweepLock) {
            val protectedPaths = activeSessionPaths +
                activeExternalInboxCanonicalPaths() +
                activeTempPaths.toSet()

            CacheBudgetManager.clearAllNonActiveCaches(
                cacheDir = context.cacheDir,
                externalCacheDir = context.externalCacheDir,
                activeCanonicalPaths = protectedPaths,
                codeCacheDir = context.codeCacheDir
            )
        }
    }

    /**
     * Deletes any `direct_edit_*` working session directories inside `cacheDir/work_temp`.
     */
    fun clearDirectEditSessions() {
        val workTempDir = File(context.cacheDir, WORK_TEMP_DIR)
        CacheBudgetManager.clearDirectEditSessions(workTempDir)
    }

    /**
     * Ensures and returns the dedicated active-session directory under `cacheDir/work_temp/active_session`.
     */
    fun ensureActiveSessionDir(): File {
        val workTempDir = ensureWorkTempDir()
        return CacheBudgetManager.ensureActiveSessionDir(workTempDir)
    }

    /**
     * Safely deletes all temporary files inside `cacheDir/work_temp/active_session`.
     */
    fun clearActiveSessionDir() {
        val workTempDir = File(context.cacheDir, WORK_TEMP_DIR)
        CacheBudgetManager.clearActiveSession(workTempDir)
    }

    /**
     * Ensures and returns the dedicated PDFBox disk-spill directory under `cacheDir/work_temp/pdfbox_scratch`.
     */
    fun ensurePdfBoxScratchDir(): File {
        val workTempDir = ensureWorkTempDir()
        val scratchDir = File(workTempDir, DeviceMemoryProfile.PDFBOX_SCRATCH_DIR)
        assertCanonicalChild(workTempDir, scratchDir)
        if (!scratchDir.exists() && !scratchDir.mkdirs()) {
            throw IOException("Unable to create PDFBox scratch directory: ${scratchDir.absolutePath}")
        }
        return scratchDir
    }

    /**
     * Safely deletes temporary PDFBox disk-spill scratch files under `cacheDir/work_temp/pdfbox_scratch`
     * without disturbing active working copies in `cacheDir/work_temp`.
     */
    fun clearPdfBoxScratchDir() {
        val workTempDir = File(context.cacheDir, WORK_TEMP_DIR)
        CacheBudgetManager.clearPdfBoxScratch(workTempDir)
    }

    /**
     * Scoped handle for a single PDFBox operation's isolated temp-file-only scratch directory
     * (`cacheDir/work_temp/pdfbox_scratch/op_<uuid>/`).
     *
     * Always close strictly after `PDDocument.close()` so concurrent operations never delete
     * each other's scratch files.
     */
    class IsolatedPdfBoxScratch internal constructor(
        private val scratchRootDir: File,
        val opDir: File,
        val memoryUsageSetting: MemoryUsageSetting
    ) : java.io.Closeable {
        override fun close() {
            deleteIsolatedPdfBoxScratchDir(scratchRootDir, opDir)
        }
    }

    /**
     * Creates a unique per-operation subdirectory under `cacheDir/work_temp/pdfbox_scratch/op_<uuid>/`
     * validated via [assertCanonicalChild].
     */
    fun createIsolatedPdfBoxScratchDir(): File {
        val scratchRoot = ensurePdfBoxScratchDir()
        return createIsolatedPdfBoxScratchDirUnder(scratchRoot)
    }

    /**
     * Returns a [MemoryUsageSetting.setupTempFileOnly] bound to [scratchDir].
     */
    fun newTempFileOnlyPdfBoxMemorySetting(scratchDir: File): MemoryUsageSetting {
        if (!scratchDir.exists() && !scratchDir.mkdirs()) {
            throw IOException("Unable to create isolated PDFBox scratch directory: ${scratchDir.absolutePath}")
        }
        return MemoryUsageSetting.setupTempFileOnly().setTempDir(scratchDir)
    }

    /**
     * Creates an [IsolatedPdfBoxScratch] handle holding a unique `op_<uuid>` directory and a
     * [MemoryUsageSetting.setupTempFileOnly] bound to it.
     */
    fun openIsolatedPdfBoxScratch(): IsolatedPdfBoxScratch {
        val scratchRoot = ensurePdfBoxScratchDir()
        val opDir = createIsolatedPdfBoxScratchDirUnder(scratchRoot)
        return IsolatedPdfBoxScratch(
            scratchRootDir = scratchRoot,
            opDir = opDir,
            memoryUsageSetting = newTempFileOnlyPdfBoxMemorySetting(opDir)
        )
    }

    /**
     * Creates a fresh per-operation PDFBox [MemoryUsageSetting.setupMixed] tied to the active
     * [DeviceRamTier] and spilling overflow buffers into `cacheDir/work_temp/pdfbox_scratch`.
     */
    fun newPdfBoxMemorySetting(
        tier: DeviceRamTier = OfflinePdfApp.memoryConfig.tier
    ): MemoryUsageSetting {
        val scratchDir = runCatching { ensurePdfBoxScratchDir() }.getOrNull()
        return DeviceMemoryProfile.createPdfBoxMemorySetting(tier = tier, scratchDir = scratchDir)
    }

    private fun ensureWorkTempDir(): File = ensureDir(WORK_TEMP_DIR)

    private fun ensureDir(dirName: String): File {
        val dir = File(context.cacheDir, dirName)
        if (!dir.exists() && !dir.mkdirs()) {
            throw IOException("Unable to create cache directory: ${dir.absolutePath}")
        }
        return dir
    }

    private fun createTempFileResilient(dirName: String, prefix: String, suffix: String): File {
        val dir = ensureDir(dirName)
        return try {
            File.createTempFile(prefix, suffix, dir)
        } catch (e: IOException) {
            if (!dir.exists()) {
                val recreated = ensureDir(dirName)
                File.createTempFile(prefix, suffix, recreated)
            } else {
                throw e
            }
        }
    }

    private fun insertPendingMediaStoreEntry(
        collectionUri: Uri,
        displayName: String,
        mimeType: String,
        relativePath: String,
        writeContent: (OutputStream) -> Unit
    ): Uri {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
            put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }

        val targetUri = resolver.insert(collectionUri, values)
            ?: throw IOException("Failed to create MediaStore entry for $displayName")

        try {
            val outputStream = resolver.openOutputStream(targetUri)
                ?: throw IOException("Failed to open MediaStore output stream for $targetUri")
            outputStream.use(writeContent)

            val finalizeValues = ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }
            resolver.update(targetUri, finalizeValues, null, null)
            return targetUri
        } catch (e: kotlinx.coroutines.CancellationException) {
            runCatching { resolver.delete(targetUri, null, null) }
            throw e
        } catch (t: Throwable) {
            runCatching { resolver.delete(targetUri, null, null) }
            throw t
        }
    }

    private fun resolveUniqueMediaStoreName(
        collectionUri: Uri,
        relativePath: String,
        baseName: String,
        extension: String
    ): String {
        val normalizedPath = relativePath.trimEnd('/')
        var index = 0
        while (true) {
            val candidate = formatCandidateName(baseName, extension, index)
            if (!mediaStoreEntryExists(collectionUri, normalizedPath, candidate)) {
                return candidate
            }
            index++
        }
    }

    private fun mediaStoreEntryExists(
        collectionUri: Uri,
        normalizedRelativePath: String,
        displayName: String
    ): Boolean {
        val projection = arrayOf(MediaStore.MediaColumns._ID)
        val selection =
            "${MediaStore.MediaColumns.DISPLAY_NAME} = ? AND " +
                "(${MediaStore.MediaColumns.RELATIVE_PATH} = ? OR ${MediaStore.MediaColumns.RELATIVE_PATH} = ?)"
        val selectionArgs = arrayOf(displayName, normalizedRelativePath, "$normalizedRelativePath/")

        return context.contentResolver.query(
            collectionUri,
            projection,
            selection,
            selectionArgs,
            null
        )?.use { cursor ->
            cursor.moveToFirst()
        } ?: false
    }

    private fun copyFileToStream(sourceFile: File, outputStream: OutputStream) {
        BufferedInputStream(sourceFile.inputStream()).use { bufferedIn ->
            BufferedOutputStream(outputStream).use { bufferedOut ->
                bufferedIn.copyTo(bufferedOut, DEFAULT_BUFFER_SIZE)
                bufferedOut.flush()
            }
        }
    }

    private fun fallbackDisplayName(uri: Uri): String {
        if (uri.scheme == ContentResolver.SCHEME_FILE) {
            val fileName = uri.path?.let(::File)?.name
            if (!fileName.isNullOrBlank()) return fileName
        }
        return uri.lastPathSegment
            ?.substringAfterLast('/')
            ?.takeIf { it.isNotBlank() }
            ?: DEFAULT_DISPLAY_NAME
    }

    private fun fallbackSizeBytes(uri: Uri): Long {
        if (uri.scheme == ContentResolver.SCHEME_FILE) {
            return uri.path?.let(::File)?.takeIf { it.exists() }?.length() ?: 0L
        }
        return runCatching {
            context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
                afd.length.takeIf { it >= 0L } ?: 0L
            } ?: 0L
        }.getOrDefault(0L)
    }

    private fun sanitizeFilePrefix(prefix: String): String {
        val noNulls = prefix.replace("\u0000", "")
        var cleaned = noNulls
            .substringAfterLast('/')
            .substringAfterLast('\\')
        while (cleaned.contains("..")) {
            cleaned = cleaned.replace("..", "_")
        }
        cleaned = cleaned.replace(Regex("[^A-Za-z0-9_-]"), "_")
        return when {
            cleaned.length >= MIN_TEMP_PREFIX_LENGTH -> cleaned.take(40)
            cleaned.isEmpty() -> DEFAULT_TEMP_PREFIX
            else -> cleaned.padEnd(MIN_TEMP_PREFIX_LENGTH, '_')
        }
    }

    private fun extractSafeExtensionSuffix(uri: Uri): String {
        val name = getFileMetadata(uri).displayName
        val ext = name.substringAfterLast('.', "")
        return if (ext.matches(Regex("[A-Za-z0-9]{1,10}"))) {
            ".$ext"
        } else {
            ".tmp"
        }
    }

    private fun sanitizeSubFolder(subFolder: String): String {
        return subFolder
            .split('/', '\\')
            .asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && it != "." && it != ".." }
            .map { it.replace(Regex("[^A-Za-z0-9_ .-]+"), "_") }
            .joinToString("/")
    }

    private fun splitNameAndExtension(
        rawName: String,
        defaultBaseName: String,
        forcedExtension: String? = null,
        fallbackExtension: String = PDF_EXTENSION
    ): Pair<String, String> {
        var leafName = rawName
            .replace("\u0000", "")
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .trim()
        while (leafName.contains("..")) {
            leafName = leafName.replace("..", "_")
        }
        leafName = leafName
            .replace(Regex("[^A-Za-z0-9._ -]"), "_")
            .trimStart('.', '_', ' ')

        if (forcedExtension != null) {
            val stripped = if (leafName.endsWith(".$forcedExtension", ignoreCase = true)) {
                leafName.dropLast(forcedExtension.length + 1)
            } else {
                leafName
            }
            val safeBase = stripped.ifBlank { defaultBaseName }.take(100)
            return safeBase to forcedExtension
        }

        val dotIndex = leafName.lastIndexOf('.')
        if (dotIndex > 0 && dotIndex < leafName.length - 1) {
            val ext = leafName.substring(dotIndex + 1)
            if (ext.matches(Regex("[A-Za-z0-9]{1,8}"))) {
                return leafName.substring(0, dotIndex).ifBlank { defaultBaseName }.take(100) to ext
            }
        }
        return leafName.ifBlank { defaultBaseName }.take(100) to fallbackExtension
    }

    private fun formatCandidateName(baseName: String, extension: String, collisionIndex: Int): String {
        return if (collisionIndex == 0) {
            "$baseName.$extension"
        } else {
            "$baseName ($collisionIndex).$extension"
        }
    }

    private fun extensionForImageMime(mimeType: String): String {
        return when (mimeType.lowercase()) {
            "image/png" -> "png"
            "image/webp" -> "webp"
            else -> "jpg"
        }
    }

    companion object {
        private const val WORK_TEMP_DIR = "work_temp"
        private const val EXTERNAL_INBOX_DIR = "external_inbox"
        private const val APP_PUBLIC_FOLDER = "OmniPDF"
        private const val PDF_MIME_TYPE = "application/pdf"
        private const val PDF_EXTENSION = "pdf"
        private const val DEFAULT_PDF_BASE_NAME = "document"
        private const val DEFAULT_IMAGE_BASE_NAME = "image"
        private const val DEFAULT_DISPLAY_NAME = "document.pdf"
        private const val DEFAULT_TEMP_PREFIX = "pdf_work_"
        private const val MIN_TEMP_PREFIX_LENGTH = 3
        private const val MAX_SAFE_FILENAME_LENGTH = 120
        private val PDF_MAGIC_BYTES = "%PDF-".toByteArray(Charsets.US_ASCII)

        /**
         * Strips directory traversal sequences, null bytes, and unsafe characters from incoming
         * filenames while preserving safe extensions.
         */
        fun sanitizeSafeFileName(
            rawName: String,
            fallbackName: String = DEFAULT_DISPLAY_NAME
        ): String {
            var candidate = rawName
                .replace("\u0000", "")
                .substringAfterLast('/')
                .substringAfterLast('\\')
                .trim()
            while (candidate.contains("..")) {
                candidate = candidate.replace("..", "_")
            }
            candidate = candidate
                .replace(Regex("[^A-Za-z0-9._-]"), "_")
                .trimStart('.', '_')
            if (candidate.isBlank()) return fallbackName

            val dotIdx = candidate.lastIndexOf('.')
            if (dotIdx > 0 && dotIdx < candidate.length - 1) {
                val base = candidate.substring(0, dotIdx).take(MAX_SAFE_FILENAME_LENGTH - 12)
                val ext = candidate.substring(dotIdx + 1).take(10)
                val combined = "${base.ifBlank { "file" }}.$ext"
                return combined.take(MAX_SAFE_FILENAME_LENGTH)
            }
            return candidate.take(MAX_SAFE_FILENAME_LENGTH)
        }

        /**
         * Verifies [childFile] resolves strictly inside [parentDir] after canonicalization.
         */
        fun assertCanonicalChild(parentDir: File, childFile: File) {
            val parentCanonical = parentDir.canonicalPath.trimEnd(File.separatorChar)
            val childCanonical = childFile.canonicalPath
            if (!childCanonical.startsWith(parentCanonical + File.separator)) {
                throw SecurityException("Blocked unsafe file path outside sandbox.")
            }
        }

        /**
         * Pure-JVM helper creating a unique `op_<uuid>` scratch directory strictly inside
         * [scratchRoot], validated via [assertCanonicalChild].
         */
        fun createIsolatedPdfBoxScratchDirUnder(scratchRoot: File): File {
            if (!scratchRoot.exists() && !scratchRoot.mkdirs()) {
                throw IOException("Unable to create PDFBox scratch directory: ${scratchRoot.absolutePath}")
            }
            val opDir = File(scratchRoot, "op_${java.util.UUID.randomUUID()}")
            assertCanonicalChild(scratchRoot, opDir)
            if (!opDir.exists() && !opDir.mkdirs()) {
                throw IOException("Unable to create isolated PDFBox scratch directory: ${opDir.absolutePath}")
            }
            return opDir
        }

        /**
         * Pure-JVM helper safely deleting an isolated `op_<uuid>` scratch directory strictly
         * inside [scratchRoot] without affecting sibling concurrent operations.
         */
        fun deleteIsolatedPdfBoxScratchDir(scratchRoot: File, opDir: File) {
            runCatching {
                assertCanonicalChild(scratchRoot, opDir)
                if (opDir.exists()) {
                    opDir.deleteRecursively()
                }
            }
        }

        /**
         * Inspects the leading bytes of [file] for a valid `%PDF-` signature header
         * (allowing an optional UTF-8 BOM or leading ASCII whitespace within the first 1024 bytes).
         */
        fun hasPdfMagicHeader(file: File): Boolean {
            if (!file.exists() || !file.isFile || file.length() < PDF_MAGIC_BYTES.size) return false
            return runCatching {
                file.inputStream().use { input ->
                    val buffer = ByteArray(1024)
                    val read = input.read(buffer)
                    if (read < PDF_MAGIC_BYTES.size) return false

                    var offset = 0
                    if (read >= 3 &&
                        buffer[0] == 0xEF.toByte() &&
                        buffer[1] == 0xBB.toByte() &&
                        buffer[2] == 0xBF.toByte()
                    ) {
                        offset = 3
                    }
                    while (offset < read && buffer[offset].toInt() in 0..0x20) {
                        offset++
                    }
                    if (offset + PDF_MAGIC_BYTES.size > read) return false
                    for (i in PDF_MAGIC_BYTES.indices) {
                        if (buffer[offset + i] != PDF_MAGIC_BYTES[i]) return false
                    }
                    true
                }
            }.getOrDefault(false)
        }
    }
}
