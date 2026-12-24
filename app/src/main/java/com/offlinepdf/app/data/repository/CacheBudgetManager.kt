package com.offlinepdf.app.data.repository

import java.io.File
import java.io.IOException

/**
 * Pure-JVM helper enforcing strict temporary-session cleanup and an LRU disk cache byte cap.
 *
 * All operations validate canonical child paths against their root directory so cleanup can
 * never escape the cache directory or touch app data (`files/`, `datastore/`, `shared_prefs/`).
 */
object CacheBudgetManager {

    const val WORK_TEMP_DIR_NAME = "work_temp"
    const val ACTIVE_SESSION_DIR_NAME = "active_session"
    const val PDFBOX_SCRATCH_DIR_NAME = "pdfbox_scratch"
    const val IMAGE_CACHE_DIR_NAME = "image_cache"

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
            val childCanonical = runCatching { child.canonicalPath }.getOrNull() ?: return@forEach
            if (isStrictChildPath(rootCanonical, childCanonical)) {
                reclaimed += calculateDirectorySizeBytes(child)
                child.deleteRecursively()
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
        if (!target.exists()) return 0L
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
        val guardOk = runCatching {
            assertCanonicalChild(parentGuard, targetDir)
        }.isSuccess
        if (!guardOk) return 0L

        val targetCanonical = runCatching { targetDir.canonicalPath }.getOrNull() ?: return 0L
        var reclaimed = 0L
        targetDir.listFiles()?.forEach { child ->
            val childCanonical = runCatching { child.canonicalPath }.getOrNull() ?: return@forEach
            if (isStrictChildPath(targetCanonical, childCanonical)) {
                reclaimed += calculateDirectorySizeBytes(child)
                child.deleteRecursively()
            }
        }
        return reclaimed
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
