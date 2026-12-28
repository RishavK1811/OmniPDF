package com.offlinepdf.app.data.repository

import java.io.File
import java.io.IOException
import java.nio.file.Files

/**
 * Pure-JVM helper enforcing strict temporary-session cleanup and an LRU disk cache byte cap.
 *
 * All operations validate canonical child paths against their root directory so cleanup can
 * never escape the cache directory or touch app data (`files/`, `datastore/`, `shared_prefs/`).
 */
object CacheBudgetManager {

    const val WORK_TEMP_DIR_NAME = "work_temp"
    const val ACTIVE_SESSION_DIR_NAME = "active_session"
    const val SESSION_CACHE_DIR_NAME = "session_cache"
    const val PDFBOX_SCRATCH_DIR_NAME = "pdfbox_scratch"
    const val EXTERNAL_INBOX_DIR_NAME = "external_inbox"
    const val IMAGE_CACHE_DIR_NAME = "image_cache"
    const val COIL3_DISK_CACHE_DIR_NAME = "coil3_disk_cache"
    const val DIRECT_EDIT_DIR_PREFIX = "direct_edit_"

    /** Strict hard ceiling for disk caches (4 MB). */
    const val DEFAULT_MAX_CACHE_BYTES: Long = 4L * 1024L * 1024L

    /**
     * Ensures and returns `<workTempDir>/active_session`.
     */
    fun ensureActiveSessionDir(workTempDir: File): File {
        ensureDir(workTempDir)
        val sessionDir = File(workTempDir, ACTIVE_SESSION_DIR_NAME)
        assertCanonicalChild(workTempDir, sessionDir)
        ensureDir(sessionDir)
        return sessionDir
    }

    /**
     * Deletes all files inside `<workTempDir>/active_session` (called on viewer exit or PDF switch).
     * Returns the approximate number of bytes reclaimed.
     */
    fun clearActiveSession(workTempDir: File): Long {
        val sessionDir = File(workTempDir, ACTIVE_SESSION_DIR_NAME)
        return clearDirectoryContents(parentGuard = workTempDir, targetDir = sessionDir)
    }

    /**
     * Deletes all files inside `<workTempDir>/pdfbox_scratch` (called in `finally` after PDFBox ops).
     * Returns the approximate number of bytes reclaimed.
     */
    fun clearPdfBoxScratch(workTempDir: File): Long {
        val scratchDir = File(workTempDir, PDFBOX_SCRATCH_DIR_NAME)
        return clearDirectoryContents(parentGuard = workTempDir, targetDir = scratchDir)
    }

    /**
     * Wipes all leftover orphaned files/subdirectories inside [workTempDir] on app cold startup
     * without touching any sibling directories (e.g., DataStore preferences, fonts, databases).
     * Returns the approximate number of bytes reclaimed.
     */
    fun clearStartupOrphans(workTempDir: File): Long {
        if (!workTempDir.exists() || !workTempDir.isDirectory) return 0L
        var reclaimed = 0L
        val rootCanonical = runCatching { workTempDir.canonicalPath }.getOrNull() ?: return 0L
        workTempDir.listFiles()?.forEach { child ->
            if (isSymbolicLink(child)) {
                safeDeleteEntry(child)
                return@forEach
            }
            val childCanonical = runCatching { child.canonicalPath }.getOrNull() ?: return@forEach
            if (isStrictChildPath(rootCanonical, childCanonical)) {
                reclaimed += calculateDirectorySizeBytes(child)
                safeDeleteEntry(child)
            }
        }
        return reclaimed
    }

    /**
     * Deletes any legacy or default Coil disk cache directories (`coil3_disk_cache` and
     * `image_cache`) strictly inside [cacheDir]. Returns approximate bytes reclaimed.
     */
    fun clearLegacyImageCaches(cacheDir: File): Long {
        var reclaimed = 0L
        for (dirName in listOf(COIL3_DISK_CACHE_DIR_NAME, IMAGE_CACHE_DIR_NAME)) {
            val target = File(cacheDir, dirName)
            if (isSymbolicLink(target)) {
                safeDeleteEntry(target)
                continue
            }
            if (target.exists() && target.isDirectory) {
                val guardOk = runCatching { assertCanonicalChild(cacheDir, target) }.isSuccess
                if (guardOk) {
                    reclaimed += calculateDirectorySizeBytes(target)
                    safeDeleteEntry(target)
                }
            }
        }
        return reclaimed
    }

    /**
     * Safely deletes all contents inside [externalCacheDir] (if present and non-null).
     * Never deletes [externalCacheDir] itself or touches non-cache directories.
     */
    fun clearExternalCacheDir(externalCacheDir: File?): Long {
        if (externalCacheDir == null || !externalCacheDir.exists() || !externalCacheDir.isDirectory) {
            return 0L
        }
        val rootCanonical = runCatching { externalCacheDir.canonicalPath }.getOrNull() ?: return 0L
        var reclaimed = 0L
        externalCacheDir.listFiles()?.forEach { child ->
            if (isSymbolicLink(child)) {
                safeDeleteEntry(child)
                return@forEach
            }
            val childCanonical = runCatching { child.canonicalPath }.getOrNull() ?: return@forEach
            if (isStrictChildPath(rootCanonical, childCanonical)) {
                reclaimed += calculateDirectorySizeBytes(child)
                safeDeleteEntry(child)
            }
        }
        return reclaimed
    }

    /**
     * Deletes all `direct_edit_*` working session directories inside [workTempDir].
     * Returns the approximate number of bytes reclaimed.
     */
    fun clearDirectEditSessions(workTempDir: File): Long {
        if (!workTempDir.exists() || !workTempDir.isDirectory) return 0L
        val rootCanonical = runCatching { workTempDir.canonicalPath }.getOrNull() ?: return 0L
        var reclaimed = 0L
        workTempDir.listFiles()?.forEach { child ->
            if (isSymbolicLink(child)) {
                if (child.name.startsWith(DIRECT_EDIT_DIR_PREFIX)) {
                    safeDeleteEntry(child)
                }
                return@forEach
            }
            val childCanonical = runCatching { child.canonicalPath }.getOrNull() ?: return@forEach
            if (isStrictChildPath(rootCanonical, childCanonical) &&
                child.isDirectory &&
                child.name.startsWith(DIRECT_EDIT_DIR_PREFIX)
            ) {
                reclaimed += calculateDirectorySizeBytes(child)
                safeDeleteEntry(child)
            }
        }
        return reclaimed
    }

    /**
     * Strict Zero-Retention sweep: recursively deletes EVERY file and subdirectory inside
     * [cacheDir] and [externalCacheDir] that is NOT listed in [activeCanonicalPaths] and is
     * NOT [codeCacheDir] (or inside [codeCacheDir]).
     *
     * Ancestor directories containing an actively leased file are preserved so the active file's
     * path remains valid while all non-active siblings inside them are removed.
     *
     * Never touches sibling app data directories (`filesDir`, `databases/`, `datastore/`,
     * `shared_prefs/`, `noBackupFilesDir`, or `codeCacheDir`).
     */
    fun clearAllNonActiveCaches(
        cacheDir: File,
        externalCacheDir: File? = null,
        activeCanonicalPaths: Set<String> = emptySet(),
        codeCacheDir: File? = null
    ): Long {
        val normalizedActive = activeCanonicalPaths.mapNotNull { raw ->
            runCatching { File(raw).canonicalPath }.getOrNull()
        }.toSet()
        val normalizedCodeCache = codeCacheDir?.let { dir ->
            runCatching { dir.canonicalPath }.getOrNull()
        }

        var reclaimed = 0L
        reclaimed += sweepCacheTree(
            rootDir = cacheDir,
            currentDir = cacheDir,
            activeCanonicalPaths = normalizedActive,
            protectedTreeCanonicalPath = normalizedCodeCache
        )
        if (externalCacheDir != null) {
            reclaimed += sweepCacheTree(
                rootDir = externalCacheDir,
                currentDir = externalCacheDir,
                activeCanonicalPaths = normalizedActive,
                protectedTreeCanonicalPath = normalizedCodeCache
            )
        }
        return reclaimed
    }

    private fun sweepCacheTree(
        rootDir: File,
        currentDir: File,
        activeCanonicalPaths: Set<String>,
        protectedTreeCanonicalPath: String?
    ): Long {
        if (!currentDir.exists() || !currentDir.isDirectory) return 0L
        val rootCanonical = runCatching { rootDir.canonicalPath }.getOrNull() ?: return 0L
        var reclaimed = 0L
        val children = currentDir.listFiles() ?: return 0L
        for (child in children) {
            // Delete symlinks directly without resolving or recursing into their target.
            if (isSymbolicLink(child)) {
                safeDeleteEntry(child)
                continue
            }
            val childCanonical = runCatching { child.canonicalPath }.getOrNull() ?: continue
            if (!isStrictChildPath(rootCanonical, childCanonical)) continue

            if (protectedTreeCanonicalPath != null &&
                (childCanonical == protectedTreeCanonicalPath ||
                    isStrictChildPath(protectedTreeCanonicalPath, childCanonical))
            ) {
                continue
            }

            if (childCanonical in activeCanonicalPaths) {
                continue
            }

            val containsActive = activeCanonicalPaths.any { active ->
                isStrictChildPath(childCanonical, active)
            }
            val containsProtectedTree = protectedTreeCanonicalPath != null &&
                isStrictChildPath(childCanonical, protectedTreeCanonicalPath)

            if (child.isDirectory && (containsActive || containsProtectedTree)) {
                reclaimed += sweepCacheTree(
                    rootDir = rootDir,
                    currentDir = child,
                    activeCanonicalPaths = activeCanonicalPaths,
                    protectedTreeCanonicalPath = protectedTreeCanonicalPath
                )
                if (child.listFiles().isNullOrEmpty()) {
                    runCatching { child.delete() }
                }
            } else {
                reclaimed += calculateDirectorySizeBytes(child)
                safeDeleteEntry(child)
            }
        }
        return reclaimed
    }

    /**
     * Removes entries inside [inboxDir] that are NOT protected by [activeCanonicalPaths].
     * Defaults to zero idle retention (`maxIdleBytes = 0L`). Returns approximate bytes reclaimed.
     */
    fun clearExternalInbox(
        inboxDir: File,
        activeCanonicalPaths: Set<String> = emptySet(),
        maxIdleBytes: Long = 0L
    ): Long {
        if (!inboxDir.exists() || !inboxDir.isDirectory) return 0L
        val rootCanonical = runCatching { inboxDir.canonicalPath }.getOrNull() ?: return 0L
        val normalizedActive = activeCanonicalPaths.mapNotNull { raw ->
            runCatching { File(raw).canonicalPath }.getOrNull()
        }.toSet()

        var reclaimed = 0L
        inboxDir.listFiles()?.forEach { child ->
            if (isSymbolicLink(child)) {
                safeDeleteEntry(child)
                return@forEach
            }
            val childCanonical = runCatching { child.canonicalPath }.getOrNull() ?: return@forEach
            if (!isStrictChildPath(rootCanonical, childCanonical)) return@forEach
            val isProtected = normalizedActive.any { active ->
                active == childCanonical || isStrictChildPath(childCanonical, active)
            }
            if (!isProtected) {
                reclaimed += calculateDirectorySizeBytes(child)
                safeDeleteEntry(child)
            }
        }

        // Enforce strict idle ceiling on any remaining non-active regular files if needed.
        if (normalizedActive.isEmpty()) {
            reclaimed += pruneDirectoryToBudget(inboxDir, maxIdleBytes)
        }
        return reclaimed
    }

    /**
     * Background sweep for [workTempDir]: clears `pdfbox_scratch` and any orphaned files/dirs
     * that are NOT in [activeCanonicalPaths], NOT inside `session_cache` (managed by
     * `SessionPdfCache.clearIdleCache()`), and NOT an active `direct_edit_*` session directory.
     */
    fun clearIdleWorkTemp(
        workTempDir: File,
        activeCanonicalPaths: Set<String> = emptySet()
    ): Long {
        if (!workTempDir.exists() || !workTempDir.isDirectory) return 0L
        val rootCanonical = runCatching { workTempDir.canonicalPath }.getOrNull() ?: return 0L
        val normalizedActive = activeCanonicalPaths.mapNotNull { raw ->
            runCatching { File(raw).canonicalPath }.getOrNull()
        }.toSet()

        var reclaimed = 0L
        reclaimed += clearPdfBoxScratch(workTempDir)

        workTempDir.listFiles()?.forEach { child ->
            if (isSymbolicLink(child)) {
                safeDeleteEntry(child)
                return@forEach
            }
            val childCanonical = runCatching { child.canonicalPath }.getOrNull() ?: return@forEach
            if (!isStrictChildPath(rootCanonical, childCanonical)) return@forEach

            val name = child.name
            if (name == SESSION_CACHE_DIR_NAME || name == PDFBOX_SCRATCH_DIR_NAME) {
                return@forEach
            }
            if (child.isDirectory && name.startsWith(DIRECT_EDIT_DIR_PREFIX)) {
                return@forEach
            }
            val isProtected = normalizedActive.any { active ->
                active == childCanonical || isStrictChildPath(childCanonical, active)
            }
            if (!isProtected) {
                reclaimed += calculateDirectorySizeBytes(child)
                safeDeleteEntry(child)
            }
        }
        return reclaimed
    }

    /**
     * Enforces an LRU byte ceiling on [dir] by evicting oldest regular files first (ascending
     * [File.lastModified]) until total size is strictly `<= maxBytes`.
     * Empty subdirectories left behind after eviction are removed automatically.
     *
     * Returns the approximate number of bytes reclaimed.
     */
    fun pruneDirectoryToBudget(
        dir: File,
        maxBytes: Long = DEFAULT_MAX_CACHE_BYTES
    ): Long {
        require(maxBytes >= 0L) { "maxBytes must be non-negative." }
        if (!dir.exists() || !dir.isDirectory) return 0L

        val rootCanonical = runCatching { dir.canonicalPath }.getOrNull() ?: return 0L
        val files = mutableListOf<File>()
        collectRegularFiles(rootCanonical, dir, files)

        var totalBytes = files.sumOf { it.length().coerceAtLeast(0L) }
        if (totalBytes <= maxBytes) return 0L

        // Evict oldest files first (stable tie-breaker on path for deterministic behavior).
        files.sortWith(compareBy<File>({ it.lastModified() }, { it.absolutePath }))

        var reclaimed = 0L
        for (file in files) {
            if (totalBytes <= maxBytes) break
            val size = file.length().coerceAtLeast(0L)
            if (runCatching { file.delete() }.getOrDefault(false)) {
                totalBytes -= size
                reclaimed += size
            }
        }

        pruneEmptySubdirectories(rootCanonical, dir)
        return reclaimed
    }

    /**
     * Computes the total size in bytes of [target] (either a single file or a directory tree).
     */
    fun calculateDirectorySizeBytes(target: File): Long {
        if (isSymbolicLink(target) || !target.exists()) return 0L
        if (target.isFile) return target.length().coerceAtLeast(0L)
        if (!target.isDirectory) return 0L

        var total = 0L
        target.listFiles()?.forEach { child ->
            total += calculateDirectorySizeBytes(child)
        }
        return total
    }

    /**
     * Best-effort update of a cache file's modification time for LRU ordering.
     */
    fun touchFile(file: File, nowMs: Long = System.currentTimeMillis()) {
        if (file.exists() && file.isFile) {
            runCatching { file.setLastModified(nowMs) }
        }
    }

    private fun clearDirectoryContents(parentGuard: File, targetDir: File): Long {
        if (!targetDir.exists() || !targetDir.isDirectory) return 0L
        if (isSymbolicLink(targetDir)) {
            safeDeleteEntry(targetDir)
            return 0L
        }
        val guardOk = runCatching {
            assertCanonicalChild(parentGuard, targetDir)
        }.isSuccess
        if (!guardOk) return 0L

        val targetCanonical = runCatching { targetDir.canonicalPath }.getOrNull() ?: return 0L
        var reclaimed = 0L
        targetDir.listFiles()?.forEach { child ->
            if (isSymbolicLink(child)) {
                safeDeleteEntry(child)
                return@forEach
            }
            val childCanonical = runCatching { child.canonicalPath }.getOrNull() ?: return@forEach
            if (isStrictChildPath(targetCanonical, childCanonical)) {
                reclaimed += calculateDirectorySizeBytes(child)
                safeDeleteEntry(child)
            }
        }
        return reclaimed
    }

    private fun isSymbolicLink(file: File): Boolean {
        return runCatching { Files.isSymbolicLink(file.toPath()) }.getOrDefault(false)
    }

    private fun safeDeleteEntry(file: File) {
        if (isSymbolicLink(file)) {
            runCatching { file.delete() }
        } else {
            runCatching { file.deleteRecursively() }
        }
    }

    private fun collectRegularFiles(rootCanonical: String, dir: File, out: MutableList<File>) {
        val children = dir.listFiles() ?: return
        for (child in children) {
            val childCanonical = runCatching { child.canonicalPath }.getOrNull() ?: continue
            if (!isStrictChildPath(rootCanonical, childCanonical)) continue
            if (child.isFile) {
                out += child
            } else if (child.isDirectory) {
                collectRegularFiles(rootCanonical, child, out)
            }
        }
    }

    private fun pruneEmptySubdirectories(rootCanonical: String, dir: File) {
        val children = dir.listFiles() ?: return
        for (child in children) {
            if (!child.isDirectory) continue
            val childCanonical = runCatching { child.canonicalPath }.getOrNull() ?: continue
            if (!isStrictChildPath(rootCanonical, childCanonical)) continue
            pruneEmptySubdirectories(rootCanonical, child)
            if (child.listFiles().isNullOrEmpty()) {
                runCatching { child.delete() }
            }
        }
    }

    private fun ensureDir(dir: File) {
        if (!dir.exists() && !dir.mkdirs()) {
            throw IOException("Unable to create cache directory: ${dir.absolutePath}")
        }
    }

    private fun assertCanonicalChild(parentDir: File, child: File) {
        val parentCanonical = parentDir.canonicalPath
        val childCanonical = child.canonicalPath
        if (!isStrictChildPath(parentCanonical, childCanonical)) {
            throw SecurityException("Path escapes allowed cache directory: ${child.name}")
        }
    }

    private fun isStrictChildPath(parentCanonical: String, childCanonical: String): Boolean {
        val normalizedParent = if (parentCanonical.endsWith(File.separator)) {
            parentCanonical
        } else {
            parentCanonical + File.separator
        }
        return childCanonical.startsWith(normalizedParent) && childCanonical != parentCanonical
    }
}
