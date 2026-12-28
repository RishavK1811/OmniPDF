package com.offlinepdf.app.data.engine

import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.test.core.app.ApplicationProvider
import com.offlinepdf.app.data.repository.FileStorageHelper
import com.offlinepdf.app.domain.model.PageConfig
import com.offlinepdf.app.domain.model.SplitMode
import com.offlinepdf.app.domain.model.WorkResult
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PdfBoxEngineTest {

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var context: Context
    private lateinit var fileStorageHelper: FileStorageHelper
    private lateinit var engine: PdfBoxEngine
    private lateinit var safProvider: EngineTestSafProvider
    private lateinit var mediaProvider: EngineTestMediaProvider
    private lateinit var fixturesDir: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        PDFBoxResourceLoader.init(context)
        fileStorageHelper = FileStorageHelper(context)
        engine = PdfBoxEngine(fileStorageHelper, testDispatcher)

        fixturesDir = File(context.filesDir, "pdf_fixtures").apply {
            deleteRecursively()
            mkdirs()
        }

        safProvider = Robolectric.buildContentProvider(EngineTestSafProvider::class.java)
            .create(ProviderInfo().apply { authority = EngineTestSafProvider.AUTHORITY })
            .get()

        mediaProvider = Robolectric.buildContentProvider(EngineTestMediaProvider::class.java)
            .create(ProviderInfo().apply { authority = MediaStore.AUTHORITY })
            .get()
        mediaProvider.backingRoot = File(context.filesDir, "engine_media_out").apply {
            deleteRecursively()
            mkdirs()
        }
    }

    @After
    fun tearDown() {
        fileStorageHelper.clearTempCache()
        fixturesDir.deleteRecursively()
        mediaProvider.backingRoot.deleteRecursively()
    }

    @Test
    fun `inspectPdf returns pageCount and metadata for valid PDF and cleans temp files`() = runTest(testDispatcher) {
        val uri = createPdfUri(
            name = "contract.pdf",
            pageHeights = listOf(100f, 200f, 300f)
        )

        val result = engine.inspectPdf(uri)

        assertTrue(result.isSuccess)
        val info = result.getOrThrow()
        assertEquals("contract.pdf", info.name)
        assertEquals(3, info.pageCount)
        assertFalse(info.isEncrypted)
        assertTrue(info.sizeBytes > 0L)
        assertWorkTempEmpty()
    }

    @Test
    fun `inspectPdf returns encrypted flag without crashing on password-protected PDF`() = runTest(testDispatcher) {
        val file = File(fixturesDir, "locked.pdf")
        PDDocument().use { doc ->
            doc.addPage(PDPage(PDRectangle.A4))
            val policy = StandardProtectionPolicy("owner123", "user123", AccessPermission())
            doc.protect(policy)
            doc.save(file)
        }
        val uri = safProvider.register("locked", "locked.pdf", file)

        val result = engine.inspectPdf(uri)

        assertTrue(result.isSuccess)
        val info = result.getOrThrow()
        assertEquals("locked.pdf", info.name)
        assertTrue(info.isEncrypted)
        assertEquals(0, info.pageCount)
        assertWorkTempEmpty()
    }

    @Test
    fun `inspectPdf fails on empty or corrupted file`() = runTest(testDispatcher) {
        val emptyFile = File(fixturesDir, "empty.pdf").apply { writeBytes(byteArrayOf()) }
        val corruptFile = File(fixturesDir, "corrupt.pdf").apply { writeText("not a pdf") }

        val emptyResult = engine.inspectPdf(safProvider.register("empty", "empty.pdf", emptyFile))
        val corruptResult = engine.inspectPdf(safProvider.register("corrupt", "corrupt.pdf", corruptFile))

        assertTrue(emptyResult.isFailure)
        assertTrue(corruptResult.isFailure)
        assertWorkTempEmpty()
    }

    @Test
    fun `mergePdfs requires at least 2 inputs`() = runTest(testDispatcher) {
        val singleUri = createPdfUri("one.pdf", listOf(100f))

        val events = engine.mergePdfs(listOf(singleUri), "merged.pdf").toList()

        assertTrue(events.last() is WorkResult.Error)
        assertWorkTempEmpty()
    }

    @Test
    fun `mergePdfs combines multiple PDFs and preserves page count and order`() = runTest(testDispatcher) {
        val uri1 = createPdfUri("a.pdf", listOf(110f, 120f))
        val uri2 = createPdfUri("b.pdf", listOf(210f))

        val events = engine.mergePdfs(listOf(uri1, uri2), "combined.pdf").toList()

        assertTrue(events.any { it is WorkResult.Progress })
        val success = events.last() as WorkResult.Success
        val outFile = mediaProvider.fileFor(success.data)
        PDDocument.load(outFile, MemoryUsageSetting.setupTempFileOnly()).use { merged ->
            assertEquals(3, merged.numberOfPages)
            assertEquals(110f, merged.getPage(0).mediaBox.height, 0.5f)
            assertEquals(120f, merged.getPage(1).mediaBox.height, 0.5f)
            assertEquals(210f, merged.getPage(2).mediaBox.height, 0.5f)
        }
        assertWorkTempEmpty()
    }

    @Test
    fun `mergePdfs emits clear error when an input PDF is password-protected`() = runTest(testDispatcher) {
        val openUri = createPdfUri("open.pdf", listOf(100f))
        val lockedFile = File(fixturesDir, "locked_merge.pdf")
        PDDocument().use { doc ->
            doc.addPage(PDPage(PDRectangle.A4))
            doc.protect(StandardProtectionPolicy("owner", "secret", AccessPermission()))
            doc.save(lockedFile)
        }
        val lockedUri = safProvider.register("locked_merge", "locked_merge.pdf", lockedFile)

        val events = engine.mergePdfs(listOf(openUri, lockedUri), "merged.pdf").toList()

        val error = events.last() as WorkResult.Error
        assertTrue(error.message.contains("password-protected", ignoreCase = true))
        assertWorkTempEmpty()
    }

    @Test
    fun `mergePdfs rejects more than MAX_MERGE_FILES and combined pages exceeding MAX_PDF_PAGES`() =
        runTest(testDispatcher) {
            val singleUri = createPdfUri("single_item.pdf", listOf(100f))
            val tooMany = List(PdfBoxEngine.MAX_MERGE_FILES + 1) { singleUri }
            val fileLimitEvents = engine.mergePdfs(tooMany, "too_many.pdf").toList()
            val fileLimitError = fileLimitEvents.last() as WorkResult.Error
            assertTrue(fileLimitError.message.contains("${PdfBoxEngine.MAX_MERGE_FILES}"))
            assertWorkTempEmpty()

            val bigA = createPdfUri("big_a.pdf", List(501) { 100f })
            val bigB = createPdfUri("big_b.pdf", List(501) { 100f })
            val pageLimitEvents = engine.mergePdfs(listOf(bigA, bigB), "too_many_pages.pdf").toList()
            val pageLimitError = pageLimitEvents.last() as WorkResult.Error
            assertTrue(pageLimitError.message.contains("${PdfBoxEngine.MAX_PDF_PAGES}"))
            assertWorkTempEmpty()
        }

    @Test
    fun `splitPdf ByPageRange extracts requested ranges into separate PDFs`() = runTest(testDispatcher) {
        val uri = createPdfUri("book.pdf", listOf(100f, 200f, 300f, 400f, 500f))

        val events = engine.splitPdf(uri, SplitMode.ByPageRange("1-2, 4"), "book").toList()

        assertTrue(events.any { it is WorkResult.Progress })
        val success = events.last() as WorkResult.Success
        assertEquals(2, success.data.size)
        assertEquals("book_pages_1-2.pdf", mediaProvider.displayNameFor(success.data[0]))
        assertEquals("book_page_4.pdf", mediaProvider.displayNameFor(success.data[1]))

        PDDocument.load(mediaProvider.fileFor(success.data[0])).use { first ->
            assertEquals(2, first.numberOfPages)
            assertEquals(100f, first.getPage(0).mediaBox.height, 0.5f)
            assertEquals(200f, first.getPage(1).mediaBox.height, 0.5f)
        }
        PDDocument.load(mediaProvider.fileFor(success.data[1])).use { second ->
            assertEquals(1, second.numberOfPages)
            assertEquals(400f, second.getPage(0).mediaBox.height, 0.5f)
        }
        assertWorkTempEmpty()
    }

    @Test
    fun `splitPdf ExtractAllPages exports one PDF per page`() = runTest(testDispatcher) {
        val uri = createPdfUri("slides.pdf", listOf(100f, 200f, 300f))

        val events = engine.splitPdf(uri, SplitMode.ExtractAllPages, "slides").toList()

        val success = events.last() as WorkResult.Success
        assertEquals(3, success.data.size)
        assertEquals(
            listOf("slides_page_1.pdf", "slides_page_2.pdf", "slides_page_3.pdf"),
            success.data.map { mediaProvider.displayNameFor(it) }
        )
        assertWorkTempEmpty()
    }

    @Test
    fun `splitPdf EveryNPages validates chunkSize and splits into sequential parts`() = runTest(testDispatcher) {
        val uri = createPdfUri("manual.pdf", listOf(100f, 200f, 300f, 400f, 500f))

        val invalidEvents = engine.splitPdf(uri, SplitMode.EveryNPages(0), "manual").toList()
        assertTrue(invalidEvents.last() is WorkResult.Error)

        val validEvents = engine.splitPdf(uri, SplitMode.EveryNPages(2), "manual").toList()
        val success = validEvents.last() as WorkResult.Success
        assertEquals(3, success.data.size)
        assertEquals(
            listOf("manual_part_1.pdf", "manual_part_2.pdf", "manual_part_3.pdf"),
            success.data.map { mediaProvider.displayNameFor(it) }
        )
        PDDocument.load(mediaProvider.fileFor(success.data[0])).use { assertEquals(2, it.numberOfPages) }
        PDDocument.load(mediaProvider.fileFor(success.data[1])).use { assertEquals(2, it.numberOfPages) }
        PDDocument.load(mediaProvider.fileFor(success.data[2])).use { assertEquals(1, it.numberOfPages) }
        assertWorkTempEmpty()
    }

    @Test
    fun `organizePages reorders filters deleted and applies cumulative rotation`() = runTest(testDispatcher) {
        val uri = createPdfUri(
            name = "scan.pdf",
            pageHeights = listOf(100f, 200f, 300f),
            initialRotations = listOf(90, 0, 180)
        )
        val configs = listOf(
            PageConfig(originalPageIndex = 2, rotationDegrees = 180, isDeleted = false),
            PageConfig(originalPageIndex = 1, rotationDegrees = 0, isDeleted = true),
            PageConfig(originalPageIndex = 0, rotationDegrees = 270, isDeleted = false)
        )

        val events = engine.organizePages(uri, configs, "organized.pdf").toList()

        assertTrue(events.any { it is WorkResult.Progress })
        val success = events.last() as WorkResult.Success
        PDDocument.load(mediaProvider.fileFor(success.data)).use { organized ->
            assertEquals(2, organized.numberOfPages)
            assertEquals(300f, organized.getPage(0).mediaBox.height, 0.5f)
            assertEquals(0, organized.getPage(0).rotation) // (180 + 180) % 360 == 0
            assertEquals(100f, organized.getPage(1).mediaBox.height, 0.5f)
            assertEquals(0, organized.getPage(1).rotation) // (90 + 270) % 360 == 0
        }
        assertWorkTempEmpty()
    }

    @Test
    fun `organizePages fails gracefully when all pages are deleted`() = runTest(testDispatcher) {
        val uri = createPdfUri("scan.pdf", listOf(100f, 200f))
        val configs = listOf(
            PageConfig(0, isDeleted = true),
            PageConfig(1, isDeleted = true)
        )

        val events = engine.organizePages(uri, configs, "empty_out.pdf").toList()

        assertTrue(events.last() is WorkResult.Error)
        assertWorkTempEmpty()
    }

    @Test
    fun `organizePages emits error when page index exceeds document page count`() = runTest(testDispatcher) {
        val uri = createPdfUri("short.pdf", listOf(100f, 200f))
        val configs = listOf(PageConfig(originalPageIndex = 5))

        val events = engine.organizePages(uri, configs, "oob.pdf").toList()

        assertTrue(events.last() is WorkResult.Error)
        assertWorkTempEmpty()
    }

    @Test
    fun `splitPdf emits password error on encrypted PDF`() = runTest(testDispatcher) {
        val lockedFile = File(fixturesDir, "locked_split.pdf")
        PDDocument().use { doc ->
            doc.addPage(PDPage(PDRectangle.A4))
            doc.protect(StandardProtectionPolicy("owner", "secret", AccessPermission()))
            doc.save(lockedFile)
        }
        val lockedUri = safProvider.register("locked_split", "locked_split.pdf", lockedFile)

        val events = engine.splitPdf(lockedUri, SplitMode.ExtractAllPages, "locked").toList()

        val error = events.last() as WorkResult.Error
        assertTrue(error.message.contains("password-protected", ignoreCase = true))
        assertWorkTempEmpty()
    }

    @Test
    fun `PdfRepositoryImpl delegates inspectPdf to PdfBoxEngine`() = runTest(testDispatcher) {
        val uri = createPdfUri("repo.pdf", listOf(100f, 200f))
        val repository = com.offlinepdf.app.data.repository.PdfRepositoryImpl(
            pdfBoxEngine = engine,
            imageToPdfEngine = ImageToPdfEngine(fileStorageHelper, testDispatcher),
            nativePdfRenderEngine = NativePdfRenderEngine(fileStorageHelper, testDispatcher),
            pdfCompressionEngine = PdfCompressionEngine(fileStorageHelper, testDispatcher),
            pdfSecurityEngine = PdfSecurityEngine(fileStorageHelper, testDispatcher),
            pdfOverlayEngine = PdfOverlayEngine(fileStorageHelper, testDispatcher)
        )

        val result = repository.inspectPdf(uri)

        assertTrue(result.isSuccess)
        assertEquals(2, result.getOrThrow().pageCount)
        assertWorkTempEmpty()
    }

    private fun createPdfUri(
        name: String,
        pageHeights: List<Float>,
        initialRotations: List<Int> = List(pageHeights.size) { 0 }
    ): Uri {
        val file = File(fixturesDir, name)
        PDDocument().use { doc ->
            pageHeights.forEachIndexed { idx, height ->
                val page = PDPage(PDRectangle(300f, height))
                page.rotation = initialRotations[idx]
                doc.addPage(page)
            }
            doc.save(file)
        }
        return safProvider.register(name.substringBeforeLast('.'), name, file)
    }

    private fun assertWorkTempEmpty() {
        val workTemp = File(context.cacheDir, "work_temp")
        val remaining = workTemp.walkTopDown()
            .filter { it != workTemp && !(it.isDirectory && it.name == "pdfbox_scratch" && it.list().isNullOrEmpty()) }
            .toList()
        assertTrue("Expected work_temp to be empty, found $remaining", remaining.isEmpty())
    }

    class EngineTestSafProvider : ContentProvider() {
        companion object {
            const val AUTHORITY = "com.offlinepdf.app.test.engine.saf"
        }

        private val files = mutableMapOf<String, Pair<String, File>>()

        fun register(id: String, displayName: String, file: File): Uri {
            files[id] = displayName to file
            return Uri.parse("content://$AUTHORITY/docs/$id")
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
            val (name, file) = files[id] ?: return null
            return MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)).apply {
                addRow(arrayOf<Any?>(name, file.length()))
            }
        }

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            val id = uri.lastPathSegment ?: throw IOException("Missing id")
            val (_, file) = files[id] ?: throw IOException("Missing file for $uri")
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

    class EngineTestMediaProvider : ContentProvider() {
        lateinit var backingRoot: File
        private var nextId = 1L
        private val files = linkedMapOf<Long, Pair<String, File>>()

        override fun onCreate(): Boolean = true

        override fun insert(uri: Uri, values: ContentValues?): Uri? {
            val id = nextId++
            val name = values?.getAsString(MediaStore.MediaColumns.DISPLAY_NAME) ?: "out_$id.pdf"
            val file = File(backingRoot, "out_$id.pdf").apply { createNewFile() }
            files[id] = name to file
            return ContentUris.withAppendedId(uri, id)
        }

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?
        ): Cursor {
            val cols = projection ?: arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME)
            val cursor = MatrixCursor(cols)
            val targetName = selectionArgs?.firstOrNull()
            files.entries
                .filter { targetName == null || it.value.first == targetName }
                .forEach { (id, pair) ->
                    val row = cols.map<String, Any?> { col ->
                        when (col) {
                            MediaStore.MediaColumns._ID -> id
                            MediaStore.MediaColumns.DISPLAY_NAME -> pair.first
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
        ): Int = 1

        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
            val id = ContentUris.parseId(uri)
            val removed = files.remove(id) ?: return 0
            removed.second.delete()
            return 1
        }

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            val id = ContentUris.parseId(uri)
            val (_, file) = files[id] ?: throw IOException("Not found: $uri")
            val pfdMode = if (mode.contains("w")) {
                ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_TRUNCATE
            } else {
                ParcelFileDescriptor.MODE_READ_ONLY
            }
            return ParcelFileDescriptor.open(file, pfdMode)
        }

        override fun getType(uri: Uri): String = "application/pdf"

        fun fileFor(uri: Uri): File = files[ContentUris.parseId(uri)]!!.second
        fun displayNameFor(uri: Uri): String = files[ContentUris.parseId(uri)]!!.first
    }
}
