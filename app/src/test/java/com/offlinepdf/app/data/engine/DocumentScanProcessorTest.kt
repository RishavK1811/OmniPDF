package com.offlinepdf.app.data.engine

import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import androidx.core.graphics.createBitmap
import androidx.test.core.app.ApplicationProvider
import com.offlinepdf.app.data.repository.FileStorageHelper
import com.offlinepdf.app.domain.model.NormalizedPoint
import com.offlinepdf.app.domain.model.WatermarkConfig
import com.offlinepdf.app.domain.model.WorkResult
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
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
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DocumentScanProcessorTest {

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var context: Context
    private lateinit var fileStorageHelper: FileStorageHelper
    private lateinit var processor: DocumentScanProcessor
    private lateinit var mediaProvider: ScanTestMediaProvider
    private lateinit var workTempDir: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        PDFBoxResourceLoader.init(context)
        fileStorageHelper = FileStorageHelper(context)
        processor = DocumentScanProcessor(fileStorageHelper)

        workTempDir = File(context.filesDir, "scan_test_work").apply {
            deleteRecursively()
            mkdirs()
        }

        mediaProvider = Robolectric.buildContentProvider(ScanTestMediaProvider::class.java)
            .create(ProviderInfo().apply { authority = MediaStore.AUTHORITY })
            .get()
        mediaProvider.backingRoot = File(context.filesDir, "scan_test_out").apply {
            deleteRecursively()
            mkdirs()
        }
    }

    @After
    fun tearDown() {
        fileStorageHelper.clearTempCache()
        workTempDir.deleteRecursively()
        mediaProvider.backingRoot.deleteRecursively()
    }

    @Test
    fun `computeOutputDimensions and perspectiveCrop unwarp skewed quad into valid rectangle`() {
        val src = createBitmap(400, 600)
        val canvas = Canvas(src)
        canvas.drawColor(Color.rgb(40, 40, 40))
        // Draw a lighter inner document region
        for (y in 80..520) {
            for (x in 50..350) {
                src.setPixel(x, y, Color.rgb(245, 245, 245))
            }
        }

        val skewed = ScanCorners(
            topLeft = NormalizedPoint(0.15f, 0.12f),
            topRight = NormalizedPoint(0.85f, 0.16f),
            bottomRight = NormalizedPoint(0.92f, 0.88f),
            bottomLeft = NormalizedPoint(0.08f, 0.86f)
        )
        assertTrue(skewed.isValidConvexQuad())

        val (outW, outH) = DocumentScanProcessor.computeOutputDimensions(
            srcWidth = src.width,
            srcHeight = src.height,
            corners = skewed,
            maxDimension = 1200
        )
        assertTrue("Expected positive width, got $outW", outW in 250..400)
        assertTrue("Expected positive height, got $outH", outH in 400..500)

        val cropped = DocumentScanProcessor.perspectiveCrop(src, skewed, maxDimension = 1200)
        assertEquals(outW, cropped.width)
        assertEquals(outH, cropped.height)
    }

    @Test
    fun `all four ScanFilter modes produce valid bitmaps with matching dimensions`() {
        val src = createBitmap(160, 200)
        val canvas = Canvas(src)
        canvas.drawColor(Color.rgb(230, 230, 225))
        for (y in 40..60) {
            for (x in 20..140) {
                src.setPixel(x, y, Color.rgb(25, 45, 110))
            }
        }

        for (filter in ScanFilter.entries) {
            val out = DocumentScanProcessor.applyFilter(src, filter)
            assertEquals("Filter $filter width mismatch", src.width, out.width)
            assertEquals("Filter $filter height mismatch", src.height, out.height)
        }

        val rotated = DocumentScanProcessor.rotate90(src)
        assertEquals(src.height, rotated.width)
        assertEquals(src.width, rotated.height)

        val bowtie = ScanCorners(
            topLeft = NormalizedPoint(0.1f, 0.1f),
            topRight = NormalizedPoint(0.9f, 0.9f),
            bottomRight = NormalizedPoint(0.9f, 0.1f),
            bottomLeft = NormalizedPoint(0.1f, 0.9f)
        )
        assertFalse(bowtie.isValidConvexQuad())
    }

    @Test
    fun `saveScannedPdf creates valid 2-page PDF and leaves work_temp clean`() = runTest(testDispatcher) {
        val page1 = createTempScanJpeg("scan_page_1.jpg", width = 400, height = 560, color = Color.rgb(245, 245, 245))
        val page2 = createTempScanJpeg("scan_page_2.jpg", width = 560, height = 400, color = Color.rgb(235, 240, 250))

        val events = processor.saveScannedPdf(
            pageFiles = listOf(page1, page2),
            outputFileName = "OmniPDF_Scan_Test.pdf",
            highQuality = false
        ).toList()

        assertTrue(events.any { it is WorkResult.Progress })
        val outUri = (events.last() as WorkResult.Success).data
        val outFile = mediaProvider.fileFor(outUri)

        PDDocument.load(outFile, MemoryUsageSetting.setupTempFileOnly()).use { doc ->
            assertEquals(2, doc.numberOfPages)
            // Page 1 is portrait A4, page 2 is landscape A4
            assertTrue(doc.getPage(0).mediaBox.height > doc.getPage(0).mediaBox.width)
            assertTrue(doc.getPage(1).mediaBox.width > doc.getPage(1).mediaBox.height)
        }

        // Remove caller-owned page inputs (normally cleaned by ViewModel.onCleared) and confirm work_temp is empty
        page1.delete()
        page2.delete()
        val remaining = workTempDir.listFiles()?.toList().orEmpty()
        assertTrue("Expected work_temp to be empty, found $remaining", remaining.isEmpty())
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `finite guards reject NaN and Infinity in ScanCorners and WatermarkConfig and oversized image dimensions`() {
        val nanCorners = ScanCorners(
            topLeft = NormalizedPoint(Float.NaN, 0.1f),
            topRight = NormalizedPoint(0.9f, Float.POSITIVE_INFINITY),
            bottomRight = NormalizedPoint(0.9f, 0.9f),
            bottomLeft = NormalizedPoint(0.1f, 0.9f)
        )
        assertFalse(nanCorners.isValidConvexQuad())
        val clamped = nanCorners.clamped()
        assertTrue(clamped.topLeft.x.isFinite())
        assertTrue(clamped.topRight.y.isFinite())

        assertTrue(WatermarkConfig.clampOpacity(Float.NaN).isFinite())
        assertTrue(WatermarkConfig.clampOpacity(Float.POSITIVE_INFINITY).isFinite())
        assertTrue(WatermarkConfig.clampFontSize(Float.NaN).isFinite())
        assertTrue(WatermarkConfig.clampFontSize(Float.NEGATIVE_INFINITY).isFinite())
        assertTrue(WatermarkConfig.clampAngleDegrees(Float.NaN).isFinite())
        assertTrue(WatermarkConfig.clampAngleDegrees(Float.POSITIVE_INFINITY).isFinite())

        // Valid PNG header (with proper CRC32 + IEND) claiming 26,000 x 26,000 (> MAX_RAW_IMAGE_DIMENSION)
        val ihdrData = byteArrayOf(
            0x00, 0x00, 0x65, 0x90.toByte(), // width = 26000
            0x00, 0x00, 0x65, 0x90.toByte(), // height = 26000
            0x08, 0x02, 0x00, 0x00, 0x00
        )
        fun pngChunk(type: String, data: ByteArray): ByteArray {
            val typeBytes = type.toByteArray(Charsets.US_ASCII)
            val crc = java.util.zip.CRC32().apply {
                update(typeBytes)
                update(data)
            }.value.toInt()
            val out = java.io.ByteArrayOutputStream()
            fun writeInt(v: Int) {
                out.write((v ushr 24) and 0xFF)
                out.write((v ushr 16) and 0xFF)
                out.write((v ushr 8) and 0xFF)
                out.write(v and 0xFF)
            }
            writeInt(data.size)
            out.write(typeBytes)
            out.write(data)
            writeInt(crc)
            return out.toByteArray()
        }
        val hugePng = File(workTempDir, "huge_header.png").apply {
            writeBytes(
                byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) +
                    pngChunk("IHDR", ihdrData) +
                    pngChunk("IEND", byteArrayOf())
            )
        }
        val err = runCatching { DocumentScanProcessor.decodeOrientedBitmap(hugePng) }.exceptionOrNull()
        assertTrue("Expected dimension rejection error, got $err", err is IllegalStateException)
    }

    private fun createTempScanJpeg(name: String, width: Int, height: Int, color: Int): File {
        val file = File(workTempDir, name)
        val bmp = createBitmap(width, height)
        Canvas(bmp).drawColor(color)
        try {
            FileOutputStream(file).use { out ->
                bmp.compress(Bitmap.CompressFormat.JPEG, 90, out)
            }
        } finally {
            bmp.recycle()
        }
        return file
    }

    class ScanTestMediaProvider : ContentProvider() {
        lateinit var backingRoot: File
        private var nextId = 1L
        private val files = linkedMapOf<Long, Pair<String, File>>()

        override fun onCreate(): Boolean = true

        override fun insert(uri: Uri, values: ContentValues?): Uri? {
            val id = nextId++
            val name = values?.getAsString(MediaStore.MediaColumns.DISPLAY_NAME) ?: "out_$id"
            val file = File(backingRoot, "out_$id").apply { createNewFile() }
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

        override fun getType(uri: Uri): String? = null

        fun fileFor(uri: Uri): File = files[ContentUris.parseId(uri)]!!.second
    }
}
