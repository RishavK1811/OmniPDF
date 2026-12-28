package com.offlinepdf.app.ui.viewer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DirectTextEditSnapshotManagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `default undo history caps at 4 steps and deletes evicted undo files`() {
        assertEquals(4, DirectTextEditSnapshotManager.DEFAULT_MAX_UNDO_STEPS)
        assertEquals(32L * 1024L * 1024L, DirectTextEditSnapshotManager.DEFAULT_MAX_SNAPSHOT_BYTES)

        val workRoot = tempFolder.newFolder("work_temp")
        val sourcePdf = File(tempFolder.root, "source.pdf").apply {
            writeBytes(ByteArray(1024) { 1 })
        }

        val manager = DirectTextEditSnapshotManager(workRootDir = workRoot)
        val working = manager.initializeSession(sourcePdf)
        val sessionDir = manager.sessionDirForTest()
        assertNotNull(sessionDir)

        repeat(6) { step ->
            manager.capturePreEditSnapshot()
            working.writeBytes(ByteArray(1024) { (step + 2).toByte() })
            manager.commitEditClearRedo()
        }

        assertEquals(4, manager.undoCount)
        val undoFiles = sessionDir!!.listFiles()
            ?.map { it.name }
            ?.filter { it.startsWith("undo_") }
            ?.sorted()
            .orEmpty()

        assertEquals(4, undoFiles.size)
        assertFalse("undo_0.pdf should be evicted", "undo_0.pdf" in undoFiles)
        assertFalse("undo_1.pdf should be evicted", "undo_1.pdf" in undoFiles)
        assertEquals(listOf("undo_2.pdf", "undo_3.pdf", "undo_4.pdf", "undo_5.pdf"), undoFiles)
    }

    @Test
    fun `byte budget evicts oldest undo snapshots while preserving total within cap`() {
        val workRoot = tempFolder.newFolder("work_temp_budget")
        val chunkSize = 10_000
        val sourcePdf = File(tempFolder.root, "big.pdf").apply {
            writeBytes(ByteArray(chunkSize) { 0x11 })
        }

        // Cap at 25 KB so at most 2 snapshots of 10 KB can remain (undo + redo combined).
        val manager = DirectTextEditSnapshotManager(
            workRootDir = workRoot,
            maxUndoSteps = 4,
            maxSnapshotBytes = 25_000L
        )
        val working = manager.initializeSession(sourcePdf)
        val sessionDir = manager.sessionDirForTest()!!

        // Push 4 edits (40 KB total raw) -> oldest 2 evicted, 2 remaining (20 KB <= 25 KB).
        repeat(4) { step ->
            manager.capturePreEditSnapshot()
            working.writeBytes(ByteArray(chunkSize) { (0x20 + step).toByte() })
            manager.commitEditClearRedo()
        }

        assertEquals(2, manager.undoCount)
        assertTrue(manager.totalSnapshotBytesForTest() <= 25_000L)
        val undoFilesAfterCommits = sessionDir.listFiles()
            ?.map { it.name }
            ?.filter { it.startsWith("undo_") }
            ?.sorted()
            .orEmpty()
        assertEquals(listOf("undo_2.pdf", "undo_3.pdf"), undoFilesAfterCommits)

        // Undo once: working moves to redo (10 KB) + 1 undo remains (10 KB) = 20 KB <= 25 KB.
        assertTrue(manager.undo())
        assertEquals(1, manager.undoCount)
        assertEquals(1, manager.redoCount)
        assertTrue(manager.totalSnapshotBytesForTest() <= 25_000L)

        // Grow working copy beyond remaining budget before undo -> oldest undo evicted, cap enforced.
        working.writeBytes(ByteArray(18_000) { 0x77 })
        assertTrue(manager.undo())
        assertEquals(0, manager.undoCount)
        assertEquals(2, manager.redoCount)
        assertEquals(28_000L, manager.totalSnapshotBytesForTest())
    }

    @Test
    fun `single large undo snapshot is retained when working pdf exceeds byte cap`() {
        val workRoot = tempFolder.newFolder("work_temp_single")
        val sourcePdf = File(tempFolder.root, "huge.pdf").apply {
            writeBytes(ByteArray(50_000) { 0x33 })
        }

        // Byte cap (20 KB) smaller than a single snapshot (50 KB).
        val manager = DirectTextEditSnapshotManager(
            workRootDir = workRoot,
            maxUndoSteps = 4,
            maxSnapshotBytes = 20_000L
        )
        val working = manager.initializeSession(sourcePdf)

        // Push 2 edits -> oldest evicted, most recent 1 undo step kept so undo still works.
        repeat(2) { step ->
            manager.capturePreEditSnapshot()
            working.writeBytes(ByteArray(50_000) { (0x40 + step).toByte() })
            manager.commitEditClearRedo()
        }

        assertEquals(1, manager.undoCount)
        assertTrue(manager.canUndo)
        assertTrue(manager.undo())
        assertEquals(0, manager.undoCount)
        assertEquals(1, manager.redoCount)
    }

    @Test
    fun `zero byte budget evicts all snapshots including single undo`() {
        val workRoot = tempFolder.newFolder("work_temp_zero")
        val sourcePdf = File(tempFolder.root, "zero.pdf").apply {
            writeBytes(ByteArray(1024) { 0x55 })
        }

        val manager = DirectTextEditSnapshotManager(
            workRootDir = workRoot,
            maxUndoSteps = 4,
            maxSnapshotBytes = 0L
        )
        val working = manager.initializeSession(sourcePdf)
        manager.capturePreEditSnapshot()
        working.writeBytes(ByteArray(1024) { 0x66 })
        manager.commitEditClearRedo()

        assertEquals(0, manager.undoCount)
        assertEquals(0L, manager.totalSnapshotBytesForTest())
    }

    @Test
    fun `cleanup deletes entire direct_edit session directory`() {
        val workRoot = tempFolder.newFolder("work_temp_cleanup")
        val sourcePdf = File(tempFolder.root, "clean.pdf").apply {
            writeBytes(ByteArray(2048) { 0x22 })
        }

        val manager = DirectTextEditSnapshotManager(workRootDir = workRoot)
        val working = manager.initializeSession(sourcePdf)
        val sessionDir = manager.sessionDirForTest()!!
        assertTrue(sessionDir.exists())
        assertTrue(working.exists())

        manager.capturePreEditSnapshot()
        working.writeBytes(ByteArray(2048) { 0x33 })
        manager.commitEditClearRedo()
        assertTrue(manager.undoCount == 1)

        manager.cleanup()

        assertFalse(sessionDir.exists())
        assertFalse(working.exists())
        assertEquals(0, manager.undoCount)
        assertEquals(0, manager.redoCount)
        assertTrue(workRoot.listFiles().isNullOrEmpty())
    }

    @Test
    fun `undo and redo pop missing or zero-byte snapshots so buttons do not get stuck`() {
        val workRoot = tempFolder.newFolder("work_temp_missing_snap")
        val sourcePdf = File(tempFolder.root, "snap.pdf").apply {
            writeBytes(ByteArray(1024) { 0x10 })
        }

        val manager = DirectTextEditSnapshotManager(workRootDir = workRoot)
        val working = manager.initializeSession(sourcePdf)
        val sessionDir = manager.sessionDirForTest()!!

        // Push 1 edit so undo_0.pdf is on undoStack, then corrupt it to 0 bytes.
        manager.capturePreEditSnapshot()
        working.writeBytes(ByteArray(1024) { 0x20 })
        manager.commitEditClearRedo()
        assertTrue(manager.canUndo)
        val undoFile = sessionDir.listFiles()!!.first { it.name.startsWith("undo_") }
        undoFile.writeBytes(ByteArray(0))

        assertFalse(manager.undo())
        assertFalse(manager.canUndo)
        assertEquals(0, manager.undoCount)
        assertFalse(undoFile.exists())

        // Push a valid edit, undo it to populate redoStack, then delete the redo file externally.
        manager.capturePreEditSnapshot()
        working.writeBytes(ByteArray(1024) { 0x30 })
        manager.commitEditClearRedo()
        assertTrue(manager.undo())
        assertTrue(manager.canRedo)
        val redoFile = sessionDir.listFiles()!!.first { it.name.startsWith("redo_") }
        assertTrue(redoFile.delete())

        assertFalse(manager.redo())
        assertFalse(manager.canRedo)
        assertEquals(0, manager.redoCount)
    }
}
