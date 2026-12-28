package com.offlinepdf.app.data.repository

import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SessionPdfCacheTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `cache hit returns same staged file without re-copying`() {
        val cacheDir = File(tempFolder.root, "session_cache")
        val uri = Uri.parse("content://test.provider/doc1.pdf")
        val payload = "PDF_BYTES_DOCUMENT_ONE".toByteArray()
        val openCount = AtomicInteger(0)
        val fallbackCount = AtomicInteger(0)

        val cache = SessionPdfCache(
            cacheDir = cacheDir,
            fallbackCopier = { _, prefix ->
                fallbackCount.incrementAndGet()
                File(tempFolder.root, "${prefix}fallback.pdf").apply { writeBytes(payload) }
            },
            metadataLookup = { payload.size.toLong() to 1_700_000_000_000L },
            streamOpener = {
                openCount.incrementAndGet()
                ByteArrayInputStream(payload)
            },
            maxEntries = 2,
            maxTotalBytes = 1024L * 1024L,
            maxSingleFileBytes = 512L * 1024L
        )

        val firstLease = cache.acquire(uri)
        val secondLease = cache.acquire(uri)

        assertTrue(firstLease.isCached)
        assertTrue(secondLease.isCached)
        assertEquals(firstLease.file.absolutePath, secondLease.file.absolutePath)
        assertEquals(1, openCount.get())
        assertEquals(0, fallbackCount.get())
        assertEquals(payload.decodeToString(), secondLease.file.readText())

        firstLease.close()
        // Entry stays alive while secondLease is still open.
        assertEquals(1, cache.entryCountForTest())
        assertTrue(firstLease.file.exists())

        // Closing the final lease deletes the cached file immediately (Zero-Retention).
        secondLease.close()
        assertEquals(0, cache.entryCountForTest())
        assertFalse(firstLease.file.exists())
        assertEquals(0L, CacheBudgetManager.calculateDirectorySizeBytes(cacheDir))

        // Reopening after close reloads freshly from the stream opener.
        val reopenedLease = cache.acquire(uri)
        assertEquals(2, openCount.get())
        assertTrue(reopenedLease.file.exists())
        reopenedLease.close()
        assertFalse(reopenedLease.file.exists())
        assertEquals(0, cache.entryCountForTest())
    }

    @Test
    fun `cache misses and refreshes when lastModified or size changes`() {
        val cacheDir = File(tempFolder.root, "session_cache")
        val uri = Uri.parse("content://test.provider/doc_changing.pdf")
        var currentPayload = "VERSION_ONE".toByteArray()
        var currentMod = 1_700_000_000_000L
        val openCount = AtomicInteger(0)

        val cache = SessionPdfCache(
            cacheDir = cacheDir,
            fallbackCopier = { _, prefix ->
                File(tempFolder.root, "${prefix}fallback.pdf").apply { writeBytes(currentPayload) }
            },
            metadataLookup = { currentPayload.size.toLong() to currentMod },
            streamOpener = {
                openCount.incrementAndGet()
                ByteArrayInputStream(currentPayload)
            },
            maxEntries = 2,
            maxTotalBytes = 1024L * 1024L,
            maxSingleFileBytes = 512L * 1024L
        )

        val leaseV1 = cache.acquire(uri)
        val fileV1 = leaseV1.file
        leaseV1.close()

        // Same size, newer lastModified -> must refresh.
        currentPayload = "VERSION_TWO".toByteArray()
        currentMod += 5_000L
        val leaseV2 = cache.acquire(uri)
        val fileV2 = leaseV2.file
        assertTrue(fileV2.absolutePath != fileV1.absolutePath)
        assertEquals("VERSION_TWO", fileV2.readText())
        leaseV2.close()

        // Different size, same lastModified -> must refresh.
        currentPayload = "VERSION_THREE_LONGER".toByteArray()
        val leaseV3 = cache.acquire(uri)
        val fileV3 = leaseV3.file
        assertTrue(fileV3.absolutePath != fileV2.absolutePath)
        assertEquals("VERSION_THREE_LONGER", fileV3.readText())
        leaseV3.close()

        assertEquals(3, openCount.get())
        assertEquals(0, cache.entryCountForTest())
        assertFalse(fileV1.exists())
        assertFalse(fileV2.exists())
        assertFalse(fileV3.exists())
        assertEquals(0L, CacheBudgetManager.calculateDirectorySizeBytes(cacheDir))
    }

    @Test
    fun `missing or non-positive metadata bypasses cache safely`() {
        val cacheDir = File(tempFolder.root, "session_cache")
        val uri = Uri.parse("content://test.provider/no_meta.pdf")
        val payload = "NO_META_PDF".toByteArray()
        var metadata: Pair<Long, Long>? = null
        val fallbackCount = AtomicInteger(0)

        val cache = SessionPdfCache(
            cacheDir = cacheDir,
            fallbackCopier = { _, prefix ->
                fallbackCount.incrementAndGet()
                File(tempFolder.root, "${prefix}${fallbackCount.get()}.pdf").apply { writeBytes(payload) }
            },
            metadataLookup = { metadata },
            streamOpener = { ByteArrayInputStream(payload) }
        )

        val nullMetaLease = cache.acquire(uri)
        assertFalse(nullMetaLease.isCached)
        assertTrue(nullMetaLease.file.exists())
        nullMetaLease.close()
        assertFalse(nullMetaLease.file.exists())

        metadata = payload.size.toLong() to 0L
        val zeroModLease = cache.acquire(uri)
        assertFalse(zeroModLease.isCached)
        zeroModLease.close()
        assertFalse(zeroModLease.file.exists())

        assertEquals(2, fallbackCount.get())
        assertEquals(0, cache.entryCountForTest())
    }

    @Test
    fun `closing last lease immediately deletes file even when below maxEntries`() {
        val cacheDir = File(tempFolder.root, "session_cache")
        val uri1 = Uri.parse("content://test.provider/1.pdf")
        val uri2 = Uri.parse("content://test.provider/2.pdf")
        val uri3 = Uri.parse("content://test.provider/3.pdf")
        val payload = "SAMPLE_PDF_CONTENT".toByteArray()

        val cache = SessionPdfCache(
            cacheDir = cacheDir,
            fallbackCopier = { _, prefix ->
                File(tempFolder.root, "${prefix}fb.pdf").apply { writeBytes(payload) }
            },
            metadataLookup = { payload.size.toLong() to 1_700_000_001_000L },
            streamOpener = { ByteArrayInputStream(payload) },
            maxEntries = 2,
            maxTotalBytes = 1024L * 1024L,
            maxSingleFileBytes = 512L * 1024L
        )

        val lease1 = cache.acquire(uri1)
        val file1 = lease1.file
        assertTrue(file1.exists())
        lease1.close()
        assertFalse(file1.exists())
        assertEquals(0, cache.entryCountForTest())

        val lease2 = cache.acquire(uri2)
        val file2 = lease2.file
        assertTrue(file2.exists())
        lease2.close()
        assertFalse(file2.exists())
        assertEquals(0, cache.entryCountForTest())

        val lease3 = cache.acquire(uri3)
        val file3 = lease3.file
        assertTrue(file3.exists())
        lease3.close()
        assertFalse(file3.exists())
        assertEquals(0, cache.entryCountForTest())
        assertEquals(0L, CacheBudgetManager.calculateDirectorySizeBytes(cacheDir))
    }

    @Test
    fun `evicted file with active lease is retained until lease closes`() {
        val cacheDir = File(tempFolder.root, "session_cache")
        val uri1 = Uri.parse("content://test.provider/active.pdf")
        val uri2 = Uri.parse("content://test.provider/two.pdf")
        val uri3 = Uri.parse("content://test.provider/three.pdf")
        val payload = "ACTIVE_LEASE_PDF".toByteArray()

        val cache = SessionPdfCache(
            cacheDir = cacheDir,
            fallbackCopier = { _, prefix ->
                File(tempFolder.root, "${prefix}fb.pdf").apply { writeBytes(payload) }
            },
            metadataLookup = { payload.size.toLong() to 1_700_000_002_000L },
            streamOpener = { ByteArrayInputStream(payload) },
            maxEntries = 2,
            maxTotalBytes = 1024L * 1024L,
            maxSingleFileBytes = 512L * 1024L
        )

        val activeLease = cache.acquire(uri1)
        val activeFile = activeLease.file

        val lease2 = cache.acquire(uri2)
        val lease3 = cache.acquire(uri3)

        // uri1 was evicted while uri2 and uri3 are concurrently active, yet stays on disk until closed.
        assertEquals(2, cache.entryCountForTest())
        assertFalse(activeFile.absolutePath in cache.cachedFilePathsForTest())
        assertTrue(activeFile.exists())

        lease2.close()
        lease3.close()
        assertEquals(0, cache.entryCountForTest())
        assertTrue(activeFile.exists())

        activeLease.close()
        assertFalse(activeFile.exists())
        assertEquals(0L, CacheBudgetManager.calculateDirectorySizeBytes(cacheDir))
    }

    @Test
    fun `file exceeding single-file cap bypasses cache`() {
        val cacheDir = File(tempFolder.root, "session_cache")
        val uri = Uri.parse("content://test.provider/huge.pdf")
        val payload = ByteArray(128) { it.toByte() }
        val fallbackCount = AtomicInteger(0)
        val streamCount = AtomicInteger(0)

        val cache = SessionPdfCache(
            cacheDir = cacheDir,
            fallbackCopier = { _, prefix ->
                fallbackCount.incrementAndGet()
                File(tempFolder.root, "${prefix}huge.pdf").apply { writeBytes(payload) }
            },
            metadataLookup = { payload.size.toLong() to 1_700_000_003_000L },
            streamOpener = {
                streamCount.incrementAndGet()
                ByteArrayInputStream(payload)
            },
            maxEntries = 2,
            maxTotalBytes = 1024L,
            maxSingleFileBytes = 64L
        )

        val lease = cache.acquire(uri)
        assertFalse(lease.isCached)
        assertEquals(1, fallbackCount.get())
        assertEquals(0, streamCount.get())
        assertEquals(0, cache.entryCountForTest())
        lease.close()
        assertFalse(lease.file.exists())
    }

    @Test
    fun `clearIdleCache deletes unleased PDFs immediately while preserving actively leased PDF`() {
        val cacheDir = File(tempFolder.root, "session_cache_bg")
        val activeUri = Uri.parse("content://test.provider/active_bg.pdf")
        val idleUri = Uri.parse("content://test.provider/idle_bg.pdf")
        val payload = "BACKGROUND_SWEEP_TEST_PDF".toByteArray()

        val cache = SessionPdfCache(
            cacheDir = cacheDir,
            fallbackCopier = { _, prefix ->
                File(tempFolder.root, "${prefix}fb.pdf").apply { writeBytes(payload) }
            },
            metadataLookup = { payload.size.toLong() to 1_700_000_004_000L },
            streamOpener = { ByteArrayInputStream(payload) },
            maxEntries = 2,
            maxTotalBytes = 1024L * 1024L,
            maxSingleFileBytes = 512L * 1024L
        )

        val activeLease = cache.acquire(activeUri)
        val idleLease = cache.acquire(idleUri)
        val idleFile = idleLease.file
        val activeFile = activeLease.file
        idleLease.close()

        assertTrue(activeFile.canonicalPath in cache.activeLeasedCanonicalPaths())
        assertFalse(idleFile.canonicalPath in cache.activeLeasedCanonicalPaths())

        cache.clearIdleCache()

        // Unleased idle file is gone immediately; actively leased file stays alive until closed.
        assertFalse(idleFile.exists())
        assertTrue(activeFile.exists())

        activeLease.close()
        assertFalse(activeFile.exists())
    }

    @Test
    fun `releasing last lease on oversized entry exceeding idle budget deletes file promptly`() {
        val cacheDir = File(tempFolder.root, "session_cache_oversized_idle")
        val uri = Uri.parse("content://test.provider/large_idle.pdf")
        val payload = ByteArray(2048) { it.toByte() }

        val cache = SessionPdfCache(
            cacheDir = cacheDir,
            fallbackCopier = { _, prefix ->
                File(tempFolder.root, "${prefix}fb.pdf").apply { writeBytes(payload) }
            },
            metadataLookup = { payload.size.toLong() to 1_700_000_005_000L },
            streamOpener = { ByteArrayInputStream(payload) },
            maxEntries = 2,
            maxTotalBytes = 4096L,
            maxSingleFileBytes = 4096L,
            idleMaxBytes = 1024L // Smaller than payload (2048B)
        )

        val lease1 = cache.acquire(uri)
        val lease2 = cache.acquire(uri)
        val cachedFile = lease1.file
        assertTrue(lease1.isCached)
        assertEquals(cachedFile.absolutePath, lease2.file.absolutePath)
        assertTrue(cachedFile.exists())

        // Closing only the first lease keeps file alive for lease2.
        lease1.close()
        assertTrue(cachedFile.exists())

        // Closing the final lease immediately evicts & deletes the oversized idle file.
        lease2.close()
        assertFalse(cachedFile.exists())
        assertEquals(0, cache.entryCountForTest())
    }

    @Test
    fun `in-flight copy paths and uncached fallback leases appear in activeLeasedCanonicalPaths`() {
        val cacheDir = File(tempFolder.root, "session_cache_inflight")
        val uriInFlight = Uri.parse("content://test.provider/inflight.pdf")
        val uriFallback = Uri.parse("content://test.provider/fallback.pdf")
        val payload = "IN_FLIGHT_AND_FALLBACK_PDF".toByteArray()
        var sawInFlightDuringStream = false
        var inFlightPathDuringStream: String? = null

        val cache = SessionPdfCache(
            cacheDir = cacheDir,
            fallbackCopier = { _, prefix ->
                File(tempFolder.root, "${prefix}uncached.pdf").apply { writeBytes(payload) }
            },
            metadataLookup = { uri ->
                if (uri == uriInFlight) payload.size.toLong() to 1_700_000_006_000L else null
            },
            streamOpener = {
                val active = cacheActivePathsHolder!!()
                val match = active.firstOrNull { File(it).name.startsWith("sess_") }
                inFlightPathDuringStream = match
                sawInFlightDuringStream = match != null
                ByteArrayInputStream(payload)
            },
            maxEntries = 2,
            maxTotalBytes = 1024L * 1024L,
            maxSingleFileBytes = 512L * 1024L
        )
        cacheActivePathsHolder = { cache.activeLeasedCanonicalPaths() }

        val inFlightLease = cache.acquire(uriInFlight)
        assertTrue("Expected in-flight file to be tracked while streaming", sawInFlightDuringStream)
        assertEquals(inFlightLease.file.canonicalPath, inFlightPathDuringStream)
        assertTrue(inFlightLease.file.canonicalPath in cache.activeLeasedCanonicalPaths())
        inFlightLease.close()
        assertFalse(inFlightLease.file.canonicalPath in cache.activeLeasedCanonicalPaths())

        // Uncached fallback lease must also be protected while open and removed on close().
        val fallbackLease = cache.acquire(uriFallback)
        assertFalse(fallbackLease.isCached)
        assertTrue(fallbackLease.file.canonicalPath in cache.activeLeasedCanonicalPaths())
        fallbackLease.close()
        assertFalse(fallbackLease.file.canonicalPath in cache.activeLeasedCanonicalPaths())
        assertFalse(fallbackLease.file.exists())
        cacheActivePathsHolder = null
    }

    @Test
    fun `stream exceeding maxSingleFileBytes during copy throws FileTooLargeException without fallback`() {
        val cacheDir = File(tempFolder.root, "session_cache_size_limit")
        val uri = Uri.parse("content://test.provider/lying_size.pdf")
        val oversizedPayload = ByteArray(256) { 0x41 }
        val fallbackCount = AtomicInteger(0)

        val cache = SessionPdfCache(
            cacheDir = cacheDir,
            fallbackCopier = { _, prefix ->
                fallbackCount.incrementAndGet()
                File(tempFolder.root, "${prefix}should_not_exist.pdf").apply { writeBytes(oversizedPayload) }
            },
            // Metadata lies and claims 32 bytes (<= 64 byte limit).
            metadataLookup = { 32L to 1_700_000_007_000L },
            streamOpener = { ByteArrayInputStream(oversizedPayload) },
            maxEntries = 2,
            maxTotalBytes = 1024L,
            maxSingleFileBytes = 64L
        )

        try {
            cache.acquire(uri)
            fail("Expected FileTooLargeException when actual stream exceeds maxSingleFileBytes")
        } catch (_: FileStorageHelper.FileTooLargeException) {
            assertEquals(0, fallbackCount.get())
            assertEquals(0, cache.entryCountForTest())
            assertTrue(cache.activeLeasedCanonicalPaths().isEmpty())
            assertEquals(0L, CacheBudgetManager.calculateDirectorySizeBytes(cacheDir))
        }
    }

    private var cacheActivePathsHolder: (() -> Set<String>)? = null
}
