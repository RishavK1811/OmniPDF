package com.offlinepdf.app.data.repository

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class CacheBudgetManagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `clearActiveSession and clearPdfBoxScratch delete temp files completely`() {
        val workTempDir = tempFolder.newFolder("work_temp")
        val activeSessionDir = CacheBudgetManager.ensureActiveSessionDir(workTempDir)
        val scratchDir = File(workTempDir, CacheBudgetManager.PDFBOX_SCRATCH_DIR_NAME).apply {
            mkdirs()
        }

        val activePdf = File(activeSessionDir, "working.pdf").apply { writeBytes(ByteArray(2048)) }
        val scratchFile = File(scratchDir, "pdfbox_spill_1.tmp").apply { writeBytes(ByteArray(1024)) }
        val siblingFile = File(workTempDir, "other_active.pdf").apply { writeBytes(ByteArray(512)) }

        val reclaimedSession = CacheBudgetManager.clearActiveSession(workTempDir)
        assertEquals(2048L, reclaimedSession)
        assertFalse(activePdf.exists())
        assertTrue(scratchFile.exists())
        assertTrue(siblingFile.exists())

        val reclaimedScratch = CacheBudgetManager.clearPdfBoxScratch(workTempDir)
        assertEquals(1024L, reclaimedScratch)
        assertFalse(scratchFile.exists())
        assertTrue(siblingFile.exists())
    }

    @Test
    fun `pruneDirectoryToBudget evicts oldest files first and stays at or below cap`() {
        val cacheDir = tempFolder.newFolder("image_cache")
        val f1 = File(cacheDir, "oldest.webp").apply {
            writeBytes(ByteArray(2_000))
            setLastModified(1_000L)
        }
        val f2 = File(cacheDir, "middle.webp").apply {
            writeBytes(ByteArray(2_000))
            setLastModified(2_000L)
        }
        val f3 = File(cacheDir, "newest.webp").apply {
            writeBytes(ByteArray(2_000))
            setLastModified(3_000L)
        }

        val capBytes = 4_000L
        val reclaimed = CacheBudgetManager.pruneDirectoryToBudget(cacheDir, maxBytes = capBytes)

        assertEquals(2_000L, reclaimed)
        assertFalse(f1.exists())
        assertTrue(f2.exists())
        assertTrue(f3.exists())
        assertTrue(CacheBudgetManager.calculateDirectorySizeBytes(cacheDir) <= capBytes)
    }

    @Test
    fun `pruneDirectoryToBudget removes nested empty subdirectories after eviction`() {
        val cacheDir = tempFolder.newFolder("disk_cache")
        val nested = File(cacheDir, "nested/sub").apply { mkdirs() }
        val oldFile = File(nested, "old_thumb.jpg").apply {
            writeBytes(ByteArray(3_000))
            setLastModified(100L)
        }
        val newFile = File(cacheDir, "fresh_thumb.jpg").apply {
            writeBytes(ByteArray(1_000))
            setLastModified(2_000L)
        }

        CacheBudgetManager.pruneDirectoryToBudget(cacheDir, maxBytes = 1_500L)

        assertFalse(oldFile.exists())
        assertFalse(nested.exists())
        assertTrue(newFile.exists())
        assertEquals(1_000L, CacheBudgetManager.calculateDirectorySizeBytes(cacheDir))
    }

    @Test
    fun `pruneDirectoryToBudget evicts single file exceeding budget`() {
        val cacheDir = tempFolder.newFolder("oversized_cache")
        val bigFile = File(cacheDir, "huge.bin").apply {
            writeBytes(ByteArray(5_000))
            setLastModified(1_000L)
        }

        val reclaimed = CacheBudgetManager.pruneDirectoryToBudget(cacheDir, maxBytes = 4_000L)

        assertEquals(5_000L, reclaimed)
        assertFalse(bigFile.exists())
        assertEquals(0L, CacheBudgetManager.calculateDirectorySizeBytes(cacheDir))
    }

    @Test
    fun `clearStartupOrphans wipes work_temp without touching non-cache app data`() {
        val appRoot = tempFolder.newFolder("app_root")
        val cacheRoot = File(appRoot, "cache").apply { mkdirs() }
        val workTempDir = File(cacheRoot, CacheBudgetManager.WORK_TEMP_DIR_NAME).apply { mkdirs() }
        val sessionCacheDir = File(workTempDir, "session_cache").apply { mkdirs() }
        val scratchDir = File(workTempDir, CacheBudgetManager.PDFBOX_SCRATCH_DIR_NAME).apply { mkdirs() }

        val orphanPdf = File(sessionCacheDir, "sess_orphan.pdf").apply { writeBytes(ByteArray(4_096)) }
        val orphanScratch = File(scratchDir, "spill.tmp").apply { writeBytes(ByteArray(1_024)) }
        val orphanRootTemp = File(workTempDir, "leftover.pdf").apply { writeBytes(ByteArray(512)) }

        // Non-cache app data that MUST NEVER be touched.
        val datastoreFile = File(appRoot, "files/datastore/prefs.preferences_pb").apply {
            parentFile?.mkdirs()
            writeText("theme=dark")
        }
        val fontFile = File(appRoot, "files/fonts/custom.ttf").apply {
            parentFile?.mkdirs()
            writeBytes(ByteArray(256))
        }

        val reclaimed = CacheBudgetManager.clearStartupOrphans(workTempDir)

        assertEquals(4_096L + 1_024L + 512L, reclaimed)
        assertFalse(orphanPdf.exists())
        assertFalse(orphanScratch.exists())
        assertFalse(orphanRootTemp.exists())
        assertEquals(0L, CacheBudgetManager.calculateDirectorySizeBytes(workTempDir))

        // Non-cache data remains completely intact.
        assertTrue(datastoreFile.exists())
        assertEquals("theme=dark", datastoreFile.readText())
        assertTrue(fontFile.exists())
        assertEquals(256L, fontFile.length())
    }
}
