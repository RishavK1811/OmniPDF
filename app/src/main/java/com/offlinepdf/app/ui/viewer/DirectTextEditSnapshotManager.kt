package com.offlinepdf.app.ui.viewer

import com.offlinepdf.app.data.repository.FileStorageHelper
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID

/**
 * Manages an isolated temporary working copy and bounded disk-backed Undo/Redo PDF snapshots
 * under [workRootDir] (typically `cacheDir/work_temp`).
 *
 * Every created child path is validated via [FileStorageHelper.assertCanonicalChild].
 */
class DirectTextEditSnapshotManager(
    private val workRootDir: File,
    val maxUndoSteps: Int = DEFAULT_MAX_UNDO_STEPS,
    val maxSnapshotBytes: Long = DEFAULT_MAX_SNAPSHOT_BYTES,
    private val onSessionDirCreated: (File) -> Unit = {},
    private val onSessionDirCleaned: (File) -> Unit = {}
) {
    init {
        require(maxUndoSteps > 0) { "maxUndoSteps must be positive." }
        require(maxSnapshotBytes >= 0L) { "maxSnapshotBytes must be non-negative." }
    }

    private val sessionLock = Any()
    private var sessionDir: File? = null
    private var currentWorkingFile: File? = null
    private val undoStack = ArrayDeque<File>()
    private val redoStack = ArrayDeque<File>()
    private var pendingPreEditSnapshot: File? = null
    private var nextSequenceId: Long = 0L
    private var currentRevision: Int = 0

    val workingFile: File?
        get() = synchronized(sessionLock) { currentWorkingFile }

    val canUndo: Boolean
        get() = synchronized(sessionLock) { undoStack.isNotEmpty() }

    val canRedo: Boolean
        get() = synchronized(sessionLock) { redoStack.isNotEmpty() }

    val undoCount: Int
        get() = synchronized(sessionLock) { undoStack.size }

    val redoCount: Int
        get() = synchronized(sessionLock) { redoStack.size }

    val hasUnsavedChanges: Boolean
        get() = synchronized(sessionLock) {
            currentWorkingFile != null && (undoStack.isNotEmpty() || currentRevision != 0)
        }

    /**
     * Starts a fresh isolated editing session by copying [sourceFile] into a new session
     * directory inside [workRootDir] without modifying [sourceFile].
     */
    fun initializeSession(sourceFile: File): File = synchronized(sessionLock) {
        if (!sourceFile.exists() || !sourceFile.isFile || sourceFile.length() <= 0L) {
            throw IOException("The source PDF file is empty or unreadable.")
        }

        cleanupLocked()

        if (!workRootDir.exists() && !workRootDir.mkdirs()) {
            throw IOException("Unable to create temporary workspace directory.")
        }

        val newSessionDir = File(workRootDir, "$SESSION_DIR_PREFIX${UUID.randomUUID()}")
        FileStorageHelper.assertCanonicalChild(workRootDir, newSessionDir)
        if (!newSessionDir.mkdirs()) {
            throw IOException("Unable to create isolated edit session directory.")
        }

        val working = File(newSessionDir, WORKING_FILE_NAME)
        try {
            copyFileAtomically(sourceFile, working, newSessionDir)
            sessionDir = newSessionDir
            currentWorkingFile = working
            nextSequenceId = 0L
            currentRevision = 0
            onSessionDirCreated(newSessionDir)
            return@synchronized working
        } catch (t: Throwable) {
            runCatching {
                FileStorageHelper.assertCanonicalChild(workRootDir, newSessionDir)
                newSessionDir.deleteRecursively()
            }
            cleanupLocked()
            throw t
        }
    }

    /**
     * Copies the current `working.pdf` to a staged pre-edit snapshot file so a failed edit can
     * discard it cleanly via [discardLastPreEditSnapshot] or a successful edit can commit it via
     * [commitEditClearRedo].
     */
    fun capturePreEditSnapshot(): File = synchronized(sessionLock) {
        val dir = sessionDir ?: throw IllegalStateException("No active edit session.")
        val working = currentWorkingFile ?: throw IllegalStateException("No working PDF file.")
        FileStorageHelper.assertCanonicalChild(workRootDir, dir)
        FileStorageHelper.assertCanonicalChild(dir, working)
        if (!working.exists() || !working.isFile || working.length() <= 0L) {
            throw IOException("Working PDF file is missing or unreadable.")
        }

        discardLastPreEditSnapshotLocked(dir)

        val snapshotFile = File(dir, "$UNDO_FILE_PREFIX${nextSequenceId++}$PDF_SUFFIX")
        copyFileAtomically(working, snapshotFile, dir)
        pendingPreEditSnapshot = snapshotFile
        return@synchronized snapshotFile
    }

    /**
     * Deletes the staged pre-edit snapshot without affecting the undo/redo stacks.
     */
    fun discardLastPreEditSnapshot() = synchronized(sessionLock) {
        discardLastPreEditSnapshotLocked(sessionDir)
    }

    /**
     * Restores `working.pdf` from the staged pre-edit snapshot (if present) and deletes it.
     * Used when an unexpected error occurs after editing may have started.
     */
    fun restoreLastPreEditSnapshotAndDiscard() = synchronized(sessionLock) {
        val dir = sessionDir ?: run {
            pendingPreEditSnapshot = null
            return@synchronized
        }
        val working = currentWorkingFile
        val pending = pendingPreEditSnapshot
        pendingPreEditSnapshot = null
        if (pending == null) return@synchronized
        try {
            FileStorageHelper.assertCanonicalChild(dir, pending)
            if (working != null && pending.exists() && pending.isFile && pending.length() > 0L) {
                copyFileAtomically(pending, working, dir)
            }
        } finally {
            safeDeleteChild(dir, pending)
        }
    }

    /**
     * Commits the staged pre-edit snapshot onto the undo stack, immediately deletes any oldest
     * evicted undo snapshot exceeding [maxUndoSteps], and clears/deletes the entire redo stack.
     */
    fun commitEditClearRedo() = synchronized(sessionLock) {
        val dir = sessionDir ?: throw IllegalStateException("No active edit session.")
        val snapshot = pendingPreEditSnapshot
            ?: throw IllegalStateException("No pending pre-edit snapshot to commit.")
        FileStorageHelper.assertCanonicalChild(workRootDir, dir)
        FileStorageHelper.assertCanonicalChild(dir, snapshot)
        if (!snapshot.exists() || !snapshot.isFile) {
            pendingPreEditSnapshot = null
            throw IOException("Staged pre-edit snapshot is missing.")
        }

        pendingPreEditSnapshot = null
        undoStack.addLast(snapshot)

        while (undoStack.size > maxUndoSteps) {
            val evicted = undoStack.removeFirst()
            safeDeleteChild(dir, evicted)
        }

        while (redoStack.isNotEmpty()) {
            val redoFile = redoStack.removeLast()
            safeDeleteChild(dir, redoFile)
        }

        enforceSnapshotByteBudgetLocked(dir)

        currentRevision++
    }

    /**
     * Moves the latest undo snapshot back into `working.pdf` while pushing the prior `working.pdf`
     * onto the redo stack.
     */
    fun undo(): Boolean = synchronized(sessionLock) {
        val dir = sessionDir ?: return@synchronized false
        val working = currentWorkingFile ?: return@synchronized false
        if (undoStack.isEmpty()) return@synchronized false

        FileStorageHelper.assertCanonicalChild(workRootDir, dir)
        FileStorageHelper.assertCanonicalChild(dir, working)
        discardLastPreEditSnapshotLocked(dir)

        val undoTarget = undoStack.last()
        FileStorageHelper.assertCanonicalChild(dir, undoTarget)
        if (!undoTarget.exists() || !undoTarget.isFile || undoTarget.length() <= 0L) {
            undoStack.removeLast()
            safeDeleteChild(dir, undoTarget)
            return@synchronized false
        }

        val redoSnapshot = File(dir, "$REDO_FILE_PREFIX${nextSequenceId++}$PDF_SUFFIX")
        try {
            copyFileAtomically(working, redoSnapshot, dir)
            copyFileAtomically(undoTarget, working, dir)
        } catch (t: Throwable) {
            safeDeleteChild(dir, redoSnapshot)
            throw t
        }

        undoStack.removeLast()
        safeDeleteChild(dir, undoTarget)
        redoStack.addLast(redoSnapshot)
        enforceSnapshotByteBudgetLocked(dir)
        currentRevision--
        return@synchronized true
    }

    /**
     * Moves the latest redo snapshot forward into `working.pdf` while pushing the prior
     * `working.pdf` onto the undo stack.
     */
    fun redo(): Boolean = synchronized(sessionLock) {
        val dir = sessionDir ?: return@synchronized false
        val working = currentWorkingFile ?: return@synchronized false
        if (redoStack.isEmpty()) return@synchronized false

        FileStorageHelper.assertCanonicalChild(workRootDir, dir)
        FileStorageHelper.assertCanonicalChild(dir, working)
        discardLastPreEditSnapshotLocked(dir)

        val redoTarget = redoStack.last()
        FileStorageHelper.assertCanonicalChild(dir, redoTarget)
        if (!redoTarget.exists() || !redoTarget.isFile || redoTarget.length() <= 0L) {
            redoStack.removeLast()
            safeDeleteChild(dir, redoTarget)
            return@synchronized false
        }

        val undoSnapshot = File(dir, "$UNDO_FILE_PREFIX${nextSequenceId++}$PDF_SUFFIX")
        try {
            copyFileAtomically(working, undoSnapshot, dir)
            copyFileAtomically(redoTarget, working, dir)
        } catch (t: Throwable) {
            safeDeleteChild(dir, undoSnapshot)
            throw t
        }

        redoStack.removeLast()
        safeDeleteChild(dir, redoTarget)
        undoStack.addLast(undoSnapshot)
        while (undoStack.size > maxUndoSteps) {
            val evicted = undoStack.removeFirst()
            safeDeleteChild(dir, evicted)
        }
        enforceSnapshotByteBudgetLocked(dir)
        currentRevision++
        return@synchronized true
    }

    /**
     * Recursively deletes the entire isolated session directory and resets all state.
     */
    fun cleanup() = synchronized(sessionLock) {
        cleanupLocked()
    }

    private fun cleanupLocked() {
        val dir = sessionDir
        val pending = pendingPreEditSnapshot
        pendingPreEditSnapshot = null
        undoStack.clear()
        redoStack.clear()
        currentWorkingFile = null
        sessionDir = null
        nextSequenceId = 0L
        currentRevision = 0

        if (dir != null) {
            if (pending != null) {
                safeDeleteChild(dir, pending)
            }
            onSessionDirCleaned(dir)
            runCatching {
                FileStorageHelper.assertCanonicalChild(workRootDir, dir)
                if (dir.exists()) {
                    dir.deleteRecursively()
                }
            }
        }
    }

    private fun discardLastPreEditSnapshotLocked(dir: File?) {
        val pending = pendingPreEditSnapshot ?: return
        pendingPreEditSnapshot = null
        if (dir != null) {
            safeDeleteChild(dir, pending)
        } else {
            runCatching { pending.delete() }
        }
    }

    private fun safeDeleteChild(parentDir: File, childFile: File) {
        runCatching {
            FileStorageHelper.assertCanonicalChild(parentDir, childFile)
            if (childFile.exists()) {
                childFile.delete()
            }
        }
    }

    private fun copyFileAtomically(source: File, destination: File, parentDir: File) {
        FileStorageHelper.assertCanonicalChild(parentDir, destination)
        val tempFile = File.createTempFile(TEMP_WRITE_PREFIX, PDF_SUFFIX, parentDir)
        FileStorageHelper.assertCanonicalChild(parentDir, tempFile)
        try {
            BufferedInputStream(source.inputStream()).use { bufferedIn ->
                BufferedOutputStream(FileOutputStream(tempFile)).use { bufferedOut ->
                    bufferedIn.copyTo(bufferedOut, COPY_BUFFER_SIZE)
                    bufferedOut.flush()
                }
            }
            if (tempFile.length() <= 0L) {
                throw IOException("Snapshot copy produced an empty file.")
            }

            if (!tempFile.renameTo(destination)) {
                if (destination.exists() && !destination.delete()) {
                    copyStreamDirectly(tempFile, destination)
                } else if (!tempFile.renameTo(destination)) {
                    copyStreamDirectly(tempFile, destination)
                }
            }
        } finally {
            if (tempFile.exists()) {
                tempFile.delete()
            }
        }
    }

    private fun enforceSnapshotByteBudgetLocked(dir: File) {
        val minUndoRetained = if (maxSnapshotBytes == 0L) 0 else 1
        while (undoStack.size > minUndoRetained && totalSnapshotBytesLocked() > maxSnapshotBytes) {
            val evicted = undoStack.removeFirst()
            safeDeleteChild(dir, evicted)
        }
        if (maxSnapshotBytes == 0L) {
            while (redoStack.isNotEmpty()) {
                val evicted = redoStack.removeFirst()
                safeDeleteChild(dir, evicted)
            }
        }
    }

    private fun totalSnapshotBytesLocked(): Long {
        var total = 0L
        for (file in undoStack) {
            if (file.exists() && file.isFile) {
                total += file.length().coerceAtLeast(0L)
            }
        }
        for (file in redoStack) {
            if (file.exists() && file.isFile) {
                total += file.length().coerceAtLeast(0L)
            }
        }
        return total
    }

    internal fun totalSnapshotBytesForTest(): Long = synchronized(sessionLock) {
        totalSnapshotBytesLocked()
    }

    internal fun sessionDirForTest(): File? = synchronized(sessionLock) { sessionDir }

    private fun copyStreamDirectly(source: File, destination: File) {
        BufferedInputStream(source.inputStream()).use { bufferedIn ->
            BufferedOutputStream(FileOutputStream(destination)).use { bufferedOut ->
                bufferedIn.copyTo(bufferedOut, COPY_BUFFER_SIZE)
                bufferedOut.flush()
            }
        }
    }

    companion object {
        const val DEFAULT_MAX_UNDO_STEPS = 4
        const val DEFAULT_MAX_SNAPSHOT_BYTES = 32L * 1024L * 1024L
        private const val SESSION_DIR_PREFIX = "direct_edit_"
        private const val WORKING_FILE_NAME = "working.pdf"
        private const val UNDO_FILE_PREFIX = "undo_"
        private const val REDO_FILE_PREFIX = "redo_"
        private const val TEMP_WRITE_PREFIX = "snap_tmp_"
        private const val PDF_SUFFIX = ".pdf"
        private const val COPY_BUFFER_SIZE = 16 * 1024
    }
}
