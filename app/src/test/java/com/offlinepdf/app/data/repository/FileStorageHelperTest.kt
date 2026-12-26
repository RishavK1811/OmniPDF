package com.offlinepdf.app.data.repository

import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
class FileStorageHelperTest {

    private lateinit var context: Context
    private lateinit var helper: FileStorageHelper
    private lateinit var fakeSafProvider: FakeSafProvider
    private lateinit var fakeMediaProvider: FakeMediaStoreProvider
    private lateinit var tempFilesToDelete: MutableList<File>

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        helper = FileStorageHelper(context)
        tempFilesToDelete = mutableListOf()

        fakeSafProvider = Robolectric.buildContentProvider(FakeSafProvider::class.java)
            .create(ProviderInfo().apply { authority = FakeSafProvider.AUTHORITY })
            .get()

        fakeMediaProvider = Robolectric.buildContentProvider(FakeMediaStoreProvider::class.java)
            .create(ProviderInfo().apply { authority = MediaStore.AUTHORITY })
            .get()
        fakeMediaProvider.backingRoot = File(context.filesDir, "fake_media_store").apply {
            deleteRecursively()
            mkdirs()
        }
    }

    @After
    fun tearDown() {
        helper.clearTempCache()
        tempFilesToDelete.forEach { it.deleteRecursively() }
    }

    @Test
    @Config(sdk = [35])
    fun `copyUriToTempFile copies content bytes into work_temp with expected prefix`() {
        val expectedBytes = "%PDF-1.7\nHello OfflinePDF".toByteArray()
        val uri = fakeSafProvider.registerFile(
            id = "doc1",
            displayName = "sample.pdf",
            bytes = expectedBytes
        )

        val copiedFile = helper.copyUriToTempFile(uri)

        assertTrue(copiedFile.exists())
        assertEquals("work_temp", copiedFile.parentFile?.name)
        assertEquals(context.cacheDir, copiedFile.parentFile?.parentFile)
        assertTrue(copiedFile.name.startsWith("pdf_work_"))
        assertTrue(copiedFile.name.endsWith(".pdf"))
        assertArrayEquals(expectedBytes, copiedFile.readBytes())
    }

    @Test
    @Config(sdk = [35])
    fun `copyUriToTempFile throws IOException when stream cannot be opened`() {
        val missingUri = Uri.parse("content://${FakeSafProvider.AUTHORITY}/missing")

        try {
            helper.copyUriToTempFile(missingUri)
            fail("Expected IOException for unreadable URI")
        } catch (expected: IOException) {
            val workTemp = File(context.cacheDir, "work_temp")
            val leftovers = workTemp.listFiles()?.toList().orEmpty()
            assertTrue("Expected no partial temp files left behind, found $leftovers", leftovers.isEmpty())
        }
    }

    @Test
    @Config(sdk = [35])
    fun `getFileMetadata extracts display name and size from ContentResolver`() {
        val payload = ByteArray(2048) { it.toByte() }
        val uri = fakeSafProvider.registerFile(
            id = "meta1",
            displayName = "Quarterly Report.pdf",
            bytes = payload
        )

        val metadata = helper.getFileMetadata(uri)

        assertEquals("Quarterly Report.pdf", metadata.displayName)
        assertEquals(2048L, metadata.sizeBytes)
    }

    @Test
    @Config(sdk = [35])
    fun `getFileMetadata falls back safely when provider omits columns`() {
        val uri = fakeSafProvider.registerFile(
            id = "opaque_doc",
            displayName = null,
            bytes = ByteArray(512),
            omitSizeColumn = true
        )

        val metadata = helper.getFileMetadata(uri)

        assertEquals("opaque_doc", metadata.displayName)
        assertTrue(metadata.sizeBytes >= 0L)
    }

    @Test
    @Config(sdk = [35])
    fun `savePdfToDownloads writes via MediaStore and appends numeric suffix on collisions`() {
        val source1 = createSourceFile("v1.pdf", "PDF v1".toByteArray())
        val source2 = createSourceFile("v2.pdf", "PDF v2".toByteArray())
        val source3 = createSourceFile("v3.pdf", "PDF v3".toByteArray())

        val uri1 = helper.savePdfToDownloads(source1, "merged")
        val uri2 = helper.savePdfToDownloads(source2, "merged.pdf")
        val uri3 = helper.savePdfToDownloads(source3, "merged.pdf")

        assertEquals("merged.pdf", fakeMediaProvider.displayNameFor(uri1))
        assertEquals("merged (1).pdf", fakeMediaProvider.displayNameFor(uri2))
        assertEquals("merged (2).pdf", fakeMediaProvider.displayNameFor(uri3))
        assertEquals(0, fakeMediaProvider.pendingStateFor(uri1))
        assertEquals(0, fakeMediaProvider.pendingStateFor(uri2))
        assertEquals(0, fakeMediaProvider.pendingStateFor(uri3))
        assertArrayEquals("PDF v1".toByteArray(), fakeMediaProvider.bytesFor(uri1))
        assertArrayEquals("PDF v2".toByteArray(), fakeMediaProvider.bytesFor(uri2))
        assertArrayEquals("PDF v3".toByteArray(), fakeMediaProvider.bytesFor(uri3))
    }

    @Test
    @Config(sdk = [35])
    fun `saveImageToPictures writes to Pictures OmniPDF subfolder via MediaStore`() {
        val pngBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 1, 2, 3, 4)

        val uri1 = helper.saveImageToPictures(
            sourceBytes = pngBytes,
            subFolder = "ExtractedPages",
            fileName = "page_01",
            mimeType = "image/png"
        )
        val uri2 = helper.saveImageToPictures(
            sourceBytes = pngBytes,
            subFolder = "ExtractedPages",
            fileName = "page_01.png",
            mimeType = "image/png"
        )

        assertEquals("page_01.png", fakeMediaProvider.displayNameFor(uri1))
        assertEquals("page_01 (1).png", fakeMediaProvider.displayNameFor(uri2))
        assertEquals(
            "${Environment.DIRECTORY_PICTURES}/OmniPDF/ExtractedPages",
            fakeMediaProvider.relativePathFor(uri1)
        )
        assertEquals(0, fakeMediaProvider.pendingStateFor(uri1))
        assertArrayEquals(pngBytes, fakeMediaProvider.bytesFor(uri1))
    }

    @Test
    @Config(sdk = [35])
    fun `clearTempCache wipes all files inside cacheDir without touching filesDir or codeCacheDir`() {
        val workTempDir = File(context.cacheDir, "work_temp").apply { mkdirs() }
        val tempFile = File(workTempDir, "pdf_work_1.pdf").apply { writeText("temp") }
        val nestedDir = File(workTempDir, "nested").apply { mkdirs() }
        val nestedFile = File(nestedDir, "page.png").apply { writeText("img") }
        val rootCacheFile = File(context.cacheDir, "unknown_root_temp.bin").apply { writeText("wipe") }
        val persistentFile = File(context.filesDir, "signatures/keep.png").apply {
            parentFile?.mkdirs()
            writeText("keep_sig")
        }
        val codeCacheFile = File(context.codeCacheDir, "keep_code.bin").apply {
            parentFile?.mkdirs()
            writeText("keep_code")
        }
        tempFilesToDelete += persistentFile
        tempFilesToDelete += codeCacheFile

        helper.clearTempCache()

        assertFalse(tempFile.exists())
        assertFalse(nestedFile.exists())
        assertFalse(nestedDir.exists())
        assertFalse(rootCacheFile.exists())
        assertTrue(context.cacheDir.listFiles()?.isEmpty() ?: true)
        assertTrue(persistentFile.exists())
        assertTrue(codeCacheFile.exists())
    }

    @Test
    @Config(sdk = [35])
    fun `clearIdleDiskCaches deletes unowned fresh external_inbox files while keeping actively registered paths`() {
        val appHelper = (context as com.offlinepdf.app.OfflinePdfApp).fileStorageHelper
        val inboxDir = File(context.cacheDir, "external_inbox")
        val activeFile = File(inboxDir, "active_uuid/open.pdf")
        appHelper.registerExternalInboxFile(activeFile)
        activeFile.parentFile?.mkdirs()
        activeFile.writeText("active_pdf")
        activeFile.setLastModified(System.currentTimeMillis())

        val unownedFreshFile = File(inboxDir, "unowned_uuid/fresh.pdf").apply {
            parentFile?.mkdirs()
            writeText("unowned_fresh_pdf")
            setLastModified(System.currentTimeMillis())
        }

        // Immediately sweeps unowned fresh (< 15 min old) file, while retaining actively registered file.
        appHelper.clearIdleDiskCaches()
        assertFalse(unownedFreshFile.exists())
        assertTrue(activeFile.exists())

        // Once released, the file is deleted immediately on release.
        appHelper.releaseExternalInboxUri(Uri.fromFile(activeFile))
        assertFalse(activeFile.exists())
    }

    @Test
    @Config(sdk = [35])
    fun `stageExternalUri rejects path-prefix bypass outside cacheDir`() {
        val evilSiblingDir = File(context.cacheDir.parentFile, "${context.cacheDir.name}_evil").apply {
            mkdirs()
        }
        val bypassFile = File(evilSiblingDir, "bypass.pdf").apply {
            writeText("%PDF-1.7\nbypass")
        }
        tempFilesToDelete += evilSiblingDir

        val stagedUri = helper.stageExternalUri(Uri.fromFile(bypassFile))
        val stagedFile = File(stagedUri.path!!)

        // Must NOT accept the sibling *_evil directory as already inside cacheDir.
        assertTrue(stagedFile.canonicalPath != bypassFile.canonicalPath)
        assertTrue(helper.isExternalInboxUri(stagedUri))
        assertTrue(stagedFile.exists())

        helper.releaseExternalInboxUri(stagedUri)
        assertFalse(stagedFile.exists())
    }

    @Test
    @Config(sdk = [35])
    fun `clearIdleDiskCaches preserves registered active temp files and dirs and sweeps unregistered root tmp files`() {
        val appHelper = (context as com.offlinepdf.app.OfflinePdfApp).fileStorageHelper
        val workTempDir = File(context.cacheDir, "work_temp")
        val activeEditDir = File(workTempDir, "direct_edit_active_1")
        val activeWorkingPdf = File(activeEditDir, "working.pdf")
        val activeDecryptedPdf = File(workTempDir, "view_dec_active.pdf")

        // Register BEFORE creating on disk so no background sweep can race before registration.
        appHelper.registerActiveTempPath(activeEditDir)
        appHelper.registerActiveTempPath(activeDecryptedPdf)

        activeEditDir.mkdirs()
        activeWorkingPdf.writeText("working_edit_pdf")
        activeDecryptedPdf.writeText("decrypted_open_pdf")

        val staleEditPdf = File(workTempDir, "direct_edit_stale/working.pdf").apply {
            parentFile?.mkdirs()
            writeText("stale_edit")
        }
        val strayPdfBoxTmp = File(context.cacheDir, "PDFBox123456.tmp").apply {
            writeText("stray_tmp")
        }
        val coil3Dir = File(context.cacheDir, "coil3_disk_cache/entry.0").apply {
            parentFile?.mkdirs()
            writeText("coil")
        }
        val imageCacheDir = File(context.cacheDir, "image_cache/thumb.0").apply {
            parentFile?.mkdirs()
            writeText("img")
        }
        val codeCacheFile = File(context.codeCacheDir, "keep_code.bin").apply {
            parentFile?.mkdirs()
            writeText("keep")
        }
        val persistentFile = File(context.filesDir, "signatures/keep.png").apply {
            parentFile?.mkdirs()
            writeText("keep_sig")
        }
        tempFilesToDelete += codeCacheFile
        tempFilesToDelete += persistentFile

        // Sweep preserves active registered paths, deletes everything else in cacheDir.
        appHelper.clearIdleDiskCaches()
        assertTrue(activeEditDir.exists())
        assertTrue(activeWorkingPdf.exists())
        assertTrue(activeDecryptedPdf.exists())
        assertFalse(staleEditPdf.exists())
        assertFalse(strayPdfBoxTmp.exists())
        assertFalse(coil3Dir.exists())
        assertFalse(imageCacheDir.exists())
        assertTrue(codeCacheFile.exists())
        assertTrue(persistentFile.exists())

        // After unregistering, the next sweep deletes them immediately.
        appHelper.unregisterActiveTempPath(activeEditDir)
        appHelper.unregisterActiveTempPath(activeDecryptedPdf)
        appHelper.clearIdleDiskCaches()
        assertFalse(activeEditDir.exists())
        assertFalse(activeWorkingPdf.exists())
        assertFalse(activeDecryptedPdf.exists())
        assertTrue(codeCacheFile.exists())
        assertTrue(persistentFile.exists())
    }

    @Test
    @Config(sdk = [35])
    fun `AppModule provideFileStorageHelper returns working instance`() {
        val provided = com.offlinepdf.app.di.AppModule.provideFileStorageHelper(context)
        val uri = fakeSafProvider.registerFile("di_doc", "di.pdf", "PDF".toByteArray())

        val copied = provided.copyUriToTempFile(uri)

        assertTrue(copied.exists())
        assertEquals("work_temp", copied.parentFile?.name)
        provided.clearTempCache()
        assertFalse(copied.exists())
    }

    private fun createSourceFile(name: String, content: ByteArray): File {
        return File(context.filesDir, name).apply {
            writeBytes(content)
            tempFilesToDelete += this
        }
    }

    class FakeSafProvider : ContentProvider() {
        companion object {
            const val AUTHORITY = "com.offlinepdf.app.test.saf"
        }

        private data class Entry(
            val displayName: String?,
            val bytes: ByteArray,
            val omitSizeColumn: Boolean
        )

        private val entries = mutableMapOf<String, Entry>()

        fun registerFile(
            id: String,
            displayName: String?,
            bytes: ByteArray,
            omitSizeColumn: Boolean = false
        ): Uri {
            entries[id] = Entry(displayName, bytes, omitSizeColumn)
            return Uri.parse("content://$AUTHORITY/files/$id")
        }

        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?
        ): Cursor? {
            val id = uri.lastPathSegment ?: return null
            val entry = entries[id] ?: return null
            val columns = if (entry.omitSizeColumn) {
                arrayOf(OpenableColumns.DISPLAY_NAME)
            } else {
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
            }
            return MatrixCursor(columns).apply {
                if (entry.omitSizeColumn) {
                    addRow(arrayOf<Any?>(entry.displayName))
                } else {
                    addRow(arrayOf<Any?>(entry.displayName, entry.bytes.size.toLong()))
                }
            }
        }

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            val id = uri.lastPathSegment ?: throw IOException("Missing segment")
            val entry = entries[id] ?: throw IOException("File not found: $uri")
            val safRoot = File(context!!.filesDir, "fake_saf_provider").apply {
                if (!exists()) mkdirs()
            }
            val file = File.createTempFile("saf_", ".bin", safRoot).apply {
                writeBytes(entry.bytes)
                deleteOnExit()
            }
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        }

        override fun getType(uri: Uri): String = "application/pdf"
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?
        ): Int = 0
    }

    class FakeMediaStoreProvider : ContentProvider() {
        lateinit var backingRoot: File

        private data class Record(
            val id: Long,
            val collection: String,
            val file: File,
            var displayName: String,
            var relativePath: String,
            var mimeType: String,
            var isPending: Int
        )

        private var nextId = 1L
        private val records = linkedMapOf<Long, Record>()

        override fun onCreate(): Boolean = true

        override fun insert(uri: Uri, values: ContentValues?): Uri? {
            val id = nextId++
            val displayName = values?.getAsString(MediaStore.MediaColumns.DISPLAY_NAME) ?: "file_$id"
            val relativePath = values?.getAsString(MediaStore.MediaColumns.RELATIVE_PATH).orEmpty()
            val mimeType = values?.getAsString(MediaStore.MediaColumns.MIME_TYPE).orEmpty()
            val isPending = values?.getAsInteger(MediaStore.MediaColumns.IS_PENDING) ?: 0
            val file = File(backingRoot, "media_$id").apply { createNewFile() }
            val collection = if (uri.toString().contains("images")) "images" else "downloads"

            records[id] = Record(
                id = id,
                collection = collection,
                file = file,
                displayName = displayName,
                relativePath = relativePath,
                mimeType = mimeType,
                isPending = isPending
            )
            return ContentUris.withAppendedId(uri, id)
        }

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?
        ): Cursor {
            val cols = projection ?: arrayOf(
                MediaStore.MediaColumns._ID,
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.RELATIVE_PATH
            )
            val cursor = MatrixCursor(cols)
            val collection = if (uri.toString().contains("images")) "images" else "downloads"
            val requestedName = selectionArgs?.firstOrNull()
            records.values
                .filter { it.collection == collection }
                .filter { requestedName == null || it.displayName == requestedName }
                .filter { rec ->
                    val argPath = selectionArgs?.getOrNull(1)?.trimEnd('/')
                    argPath == null || rec.relativePath.trimEnd('/') == argPath
                }
                .forEach { rec ->
                    val row = cols.map<String, Any?> { col ->
                        when (col) {
                            MediaStore.MediaColumns._ID -> rec.id
                            MediaStore.MediaColumns.DISPLAY_NAME -> rec.displayName
                            MediaStore.MediaColumns.RELATIVE_PATH -> rec.relativePath
                            else -> null
                        }
                    }.toTypedArray()
                    cursor.addRow(row)
                }
            return cursor
        }

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?
        ): Int {
            val id = ContentUris.parseId(uri)
            val record = records[id] ?: return 0
            values?.getAsInteger(MediaStore.MediaColumns.IS_PENDING)?.let { record.isPending = it }
            values?.getAsString(MediaStore.MediaColumns.DISPLAY_NAME)?.let { record.displayName = it }
            return 1
        }

        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
            val id = ContentUris.parseId(uri)
            val removed = records.remove(id) ?: return 0
            removed.file.delete()
            return 1
        }

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            val id = ContentUris.parseId(uri)
            val record = records[id] ?: throw IOException("Record not found: $uri")
            val pfdMode = if (mode.contains("w")) {
                ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_TRUNCATE
            } else {
                ParcelFileDescriptor.MODE_READ_ONLY
            }
            return ParcelFileDescriptor.open(record.file, pfdMode)
        }

        override fun getType(uri: Uri): String? = null

        fun displayNameFor(uri: Uri): String? = records[ContentUris.parseId(uri)]?.displayName
        fun relativePathFor(uri: Uri): String? = records[ContentUris.parseId(uri)]?.relativePath
        fun pendingStateFor(uri: Uri): Int? = records[ContentUris.parseId(uri)]?.isPending
        fun bytesFor(uri: Uri): ByteArray = records[ContentUris.parseId(uri)]!!.file.readBytes()
    }
}
