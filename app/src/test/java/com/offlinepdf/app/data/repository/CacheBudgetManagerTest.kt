package com.offlinepdf.app.data.repository

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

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

    @Test
    fun `cold start sweeps external_inbox coil3_disk_cache image_cache and externalCacheDir without touching filesDir`() {
        val appRoot = tempFolder.newFolder("app_cold_start")
        val cacheRoot = File(appRoot, "cache").apply { mkdirs() }
        val extCacheRoot = File(appRoot, "ext_cache").apply { mkdirs() }
        val filesRoot = File(appRoot, "files").apply { mkdirs() }

        val inboxDir = File(cacheRoot, CacheBudgetManager.EXTERNAL_INBOX_DIR_NAME).apply { mkdirs() }
        val freshInboxFile = File(inboxDir, "uuid1/shared.pdf").apply {
            parentFile?.mkdirs()
            writeBytes(ByteArray(2048))
            setLastModified(System.currentTimeMillis()) // freshly created (< 24h old!)
        }

        val coil3Dir = File(cacheRoot, CacheBudgetManager.COIL3_DISK_CACHE_DIR_NAME).apply { mkdirs() }
        val coil3Blob = File(coil3Dir, "cached_img.0").apply { writeBytes(ByteArray(1024)) }

        val legacyImgDir = File(cacheRoot, CacheBudgetManager.IMAGE_CACHE_DIR_NAME).apply { mkdirs() }
        val legacyImgBlob = File(legacyImgDir, "thumb.0").apply { writeBytes(ByteArray(512)) }

        val extOrphan = File(extCacheRoot, "ext_tmp.bin").apply { writeBytes(ByteArray(256)) }
        val userSignature = File(filesRoot, "signatures/sig.png").apply {
            parentFile?.mkdirs()
            writeBytes(ByteArray(128))
        }

        // Cold-start sweep (empty active set) wipes ALL inbox + legacy Coil + externalCacheDir.
        CacheBudgetManager.clearExternalInbox(inboxDir, activeCanonicalPaths = emptySet(), maxIdleBytes = 0L)
        CacheBudgetManager.clearLegacyImageCaches(cacheRoot)
        CacheBudgetManager.clearExternalCacheDir(extCacheRoot)

        assertFalse(freshInboxFile.exists())
        assertFalse(coil3Dir.exists())
        assertFalse(coil3Blob.exists())
        assertFalse(legacyImgDir.exists())
        assertFalse(legacyImgBlob.exists())
        assertFalse(extOrphan.exists())
        assertTrue(extCacheRoot.exists())
        assertTrue(userSignature.exists())
        assertEquals(128L, userSignature.length())
    }

    @Test
    fun `background idle sweep preserves active external_inbox and leased work_temp files`() {
        val cacheRoot = tempFolder.newFolder("bg_cache")
        val inboxDir = File(cacheRoot, CacheBudgetManager.EXTERNAL_INBOX_DIR_NAME).apply { mkdirs() }
        val activeInboxFile = File(inboxDir, "active_id/open.pdf").apply {
            parentFile?.mkdirs()
            writeBytes(ByteArray(512))
        }
        val staleInboxFile = File(inboxDir, "stale_id/old.pdf").apply {
            parentFile?.mkdirs()
            writeBytes(ByteArray(512))
        }

        val workTempDir = File(cacheRoot, CacheBudgetManager.WORK_TEMP_DIR_NAME).apply { mkdirs() }
        val leasedFile = File(workTempDir, "active_leased.pdf").apply { writeBytes(ByteArray(512)) }
        val idleFile = File(workTempDir, "idle_leftover.pdf").apply { writeBytes(ByteArray(512)) }
        val scratchFile = File(workTempDir, "${CacheBudgetManager.PDFBOX_SCRATCH_DIR_NAME}/spill.tmp").apply {
            parentFile?.mkdirs()
            writeBytes(ByteArray(512))
        }
        val directEditFile = File(workTempDir, "${CacheBudgetManager.DIRECT_EDIT_DIR_PREFIX}abc/working.pdf").apply {
            parentFile?.mkdirs()
            writeBytes(ByteArray(512))
        }

        val activeSet = setOf(activeInboxFile.canonicalPath, leasedFile.canonicalPath)
        CacheBudgetManager.clearExternalInbox(inboxDir, activeCanonicalPaths = activeSet)
        CacheBudgetManager.clearIdleWorkTemp(workTempDir, activeCanonicalPaths = activeSet)

        assertTrue(activeInboxFile.exists())
        assertFalse(staleInboxFile.exists())
        assertTrue(leasedFile.exists())
        assertFalse(idleFile.exists())
        assertFalse(scratchFile.exists())
        assertTrue(directEditFile.exists())
    }

    @Test
    fun `clearAllNonActiveCaches wipes all non-active cache trees and unknown files while preserving active lease codeCacheDir filesDir and databases`() {
        val appRoot = tempFolder.newFolder("zero_retention_app")
        val cacheRoot = File(appRoot, "cache").apply { mkdirs() }
        val extCacheRoot = File(appRoot, "ext_cache").apply { mkdirs() }
        val codeCacheRoot = File(appRoot, "code_cache").apply { mkdirs() }
        val filesRoot = File(appRoot, "files").apply { mkdirs() }
        val databasesRoot = File(appRoot, "databases").apply { mkdirs() }
        val datastoreRoot = File(filesRoot, "datastore").apply { mkdirs() }

        // Populate every known & unknown cache path.
        val unknownRootFile = File(cacheRoot, "random_temp.bin").apply { writeBytes(ByteArray(300)) }
        val unknownSubDirFile = File(cacheRoot, "unknown_dir/nested.tmp").apply {
            parentFile?.mkdirs()
            writeBytes(ByteArray(200))
        }
        val activeLeasedPdf = File(cacheRoot, "work_temp/session_cache/sess_active.pdf").apply {
            parentFile?.mkdirs()
            writeBytes(ByteArray(1024))
        }
        val staleSessionPdf = File(cacheRoot, "work_temp/session_cache/sess_stale.pdf").apply {
            writeBytes(ByteArray(1024))
        }
        val activeSessionTmp = File(cacheRoot, "work_temp/active_session/working.pdf").apply {
            parentFile?.mkdirs()
            writeBytes(ByteArray(512))
        }
        val scratchTmp = File(cacheRoot, "work_temp/pdfbox_scratch/spill.tmp").apply {
            parentFile?.mkdirs()
            writeBytes(ByteArray(512))
        }
        val directEditTmp = File(cacheRoot, "work_temp/direct_edit_123/working.pdf").apply {
            parentFile?.mkdirs()
            writeBytes(ByteArray(512))
        }
        val inboxFile = File(cacheRoot, "external_inbox/uuid/shared.pdf").apply {
            parentFile?.mkdirs()
            writeBytes(ByteArray(512))
        }
        val coil3File = File(cacheRoot, "coil3_disk_cache/entry.0").apply {
            parentFile?.mkdirs()
            writeBytes(ByteArray(512))
        }
        val imageCacheFile = File(cacheRoot, "image_cache/thumb.0").apply {
            parentFile?.mkdirs()
            writeBytes(ByteArray(512))
        }
        val extCacheFile = File(extCacheRoot, "ext_sub/leftover.tmp").apply {
            parentFile?.mkdirs()
            writeBytes(ByteArray(256))
        }

        // Persistent directories that MUST stay 100% untouched.
        val codeCacheFile = File(codeCacheRoot, "dex.odex").apply { writeBytes(ByteArray(128)) }
        val dbFile = File(databasesRoot, "pdfall_rk.db").apply { writeText("recent_rows") }
        val sigFile = File(filesRoot, "signatures/sig1.png").apply {
            parentFile?.mkdirs()
            writeBytes(ByteArray(64))
        }
        val prefsFile = File(datastoreRoot, "settings.preferences_pb").apply { writeText("theme=dark") }

        // 1. Sweep with one actively leased PDF.
        CacheBudgetManager.clearAllNonActiveCaches(
            cacheDir = cacheRoot,
            externalCacheDir = extCacheRoot,
            activeCanonicalPaths = setOf(activeLeasedPdf.canonicalPath),
            codeCacheDir = codeCacheRoot
        )

        assertTrue(activeLeasedPdf.exists())
        assertFalse(unknownRootFile.exists())
        assertFalse(unknownSubDirFile.exists())
        assertFalse(staleSessionPdf.exists())
        assertFalse(activeSessionTmp.exists())
        assertFalse(scratchTmp.exists())
        assertFalse(directEditTmp.exists())
        assertFalse(inboxFile.exists())
        assertFalse(coil3File.exists())
        assertFalse(imageCacheFile.exists())
        assertFalse(extCacheFile.exists())
        assertEquals(0L, CacheBudgetManager.calculateDirectorySizeBytes(extCacheRoot))

        // Persistent directories completely intact.
        assertTrue(codeCacheFile.exists())
        assertTrue(dbFile.exists())
        assertEquals("recent_rows", dbFile.readText())
        assertTrue(sigFile.exists())
        assertTrue(prefsFile.exists())

        // 2. Sweep with empty active set (background/cold start with no open PDF) -> 0 bytes in cacheDir.
        CacheBudgetManager.clearAllNonActiveCaches(
            cacheDir = cacheRoot,
            externalCacheDir = extCacheRoot,
            activeCanonicalPaths = emptySet(),
            codeCacheDir = codeCacheRoot
        )

        assertFalse(activeLeasedPdf.exists())
        assertEquals(0L, CacheBudgetManager.calculateDirectorySizeBytes(cacheRoot))
        assertEquals(0L, CacheBudgetManager.calculateDirectorySizeBytes(extCacheRoot))
        assertTrue(codeCacheFile.exists())
        assertTrue(dbFile.exists())
        assertTrue(sigFile.exists())
        assertTrue(prefsFile.exists())
    }

    @Test
    fun `clearAllNonActiveCaches unlinks symlinks without recursing into target directory`() {
        val appRoot = tempFolder.newFolder("symlink_test_app")
        val cacheRoot = File(appRoot, "cache").apply { mkdirs() }
        val outsideTargetDir = File(appRoot, "files/signatures").apply { mkdirs() }
        val protectedTargetFile = File(outsideTargetDir, "keep_me.png").apply { writeText("secret") }

        val symlink = File(cacheRoot, "evil_link")
        Files.createSymbolicLink(symlink.toPath(), outsideTargetDir.toPath())

        CacheBudgetManager.clearAllNonActiveCaches(cacheDir = cacheRoot)

        assertFalse(Files.exists(symlink.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS))
        assertTrue(outsideTargetDir.exists())
        assertTrue(protectedTargetFile.exists())
        assertEquals("secret", protectedTargetFile.readText())
    }
}
