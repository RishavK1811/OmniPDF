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
import android.provider.OpenableColumns
import androidx.exifinterface.media.ExifInterface
import androidx.test.core.app.ApplicationProvider
import com.offlinepdf.app.data.repository.FileStorageHelper
import com.offlinepdf.app.domain.model.CompressionLevel
import com.offlinepdf.app.domain.model.ImageOutputFormat
import com.offlinepdf.app.domain.model.MarginOption
import com.offlinepdf.app.domain.model.PageSizeOption
import com.offlinepdf.app.domain.model.RenderScale
import com.offlinepdf.app.domain.model.WorkResult
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MediaAndCompressionEnginesTest {

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var context: Context
    private lateinit var fileStorageHelper: FileStorageHelper
    private lateinit var imageToPdfEngine: ImageToPdfEngine
    private lateinit var renderEngine: NativePdfRenderEngine
    private lateinit var compressionEngine: PdfCompressionEngine
    private lateinit var safProvider: LocalTestSafProvider
    private lateinit var mediaProvider: LocalTestMediaProvider
    private lateinit var fixturesDir: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        PDFBoxResourceLoader.init(context)
        fileStorageHelper = FileStorageHelper(context)
        imageToPdfEngine = ImageToPdfEngine(fileStorageHelper, testDispatcher)
        renderEngine = NativePdfRenderEngine(fileStorageHelper, testDispatcher)
        compressionEngine = PdfCompressionEngine(fileStorageHelper, testDispatcher)

        fixturesDir = File(context.filesDir, "media_engine_fixtures").apply {
            deleteRecursively()
            mkdirs()
        }

        safProvider = Robolectric.buildContentProvider(LocalTestSafProvider::class.java)
            .create(ProviderInfo().apply { authority = LocalTestSafProvider.AUTHORITY })
            .get()

        mediaProvider = Robolectric.buildContentProvider(LocalTestMediaProvider::class.java)
            .create(ProviderInfo().apply { authority = MediaStore.AUTHORITY })
            .get()
        mediaProvider.backingRoot = File(context.filesDir, "media_engine_out").apply {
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
    fun `convertImagesToPdf rejects empty selection`() = runTest(testDispatcher) {
        val events = imageToPdfEngine.convertImagesToPdf(
            imageUris = emptyList(),
            pageSize = PageSizeOption.A4,
            margin = MarginOption.NONE,
            jpegQuality = 85,
            outputFileName = "empty.pdf"
        ).toList()

        assertTrue(events.last() is WorkResult.Error)
        assertWorkTempEmpty()
    }

    @Test
    fun `convertImagesToPdf respects EXIF rotation and exports upright multi-page A4 PDF`() = runTest(testDispatcher) {
        val rotatedJpeg = createTestJpeg(
            name = "rotated.jpg",
            width = 400,
            height = 200,
            exifOrientation = ExifInterface.ORIENTATION_ROTATE_90
        )
        val secondJpeg = createTestJpeg(
            name = "normal.jpg",
            width = 300,
            height = 300,
            exifOrientation = ExifInterface.ORIENTATION_NORMAL
        )

        val fitEvents = imageToPdfEngine.convertImagesToPdf(
            imageUris = listOf(rotatedJpeg),
            pageSize = PageSizeOption.FIT_TO_IMAGE,
            margin = MarginOption.NONE,
            jpegQuality = 85,
            outputFileName = "fit_rotated.pdf"
        ).toList()

        assertTrue(fitEvents.any { it is WorkResult.Progress })
        val fitSuccess = fitEvents.last() as WorkResult.Success
        PDDocument.load(mediaProvider.fileFor(fitSuccess.data), MemoryUsageSetting.setupTempFileOnly()).use { doc ->
            assertEquals(1, doc.numberOfPages)
            val box = doc.getPage(0).mediaBox
            // Original 400x200 rotated 90 degrees becomes 200x400 portrait -> scaled to 421x842
            assertTrue("Expected portrait width < height, got ${box.width}x${box.height}", box.width < box.height)
            assertEquals(0.5f, box.width / box.height, 0.02f)
        }

        val a4Events = imageToPdfEngine.convertImagesToPdf(
            imageUris = listOf(rotatedJpeg, secondJpeg),
            pageSize = PageSizeOption.A4,
            margin = MarginOption.MEDIUM,
            jpegQuality = 80,
            outputFileName = "album.pdf"
        ).toList()

        val a4Success = a4Events.last() as WorkResult.Success
        PDDocument.load(mediaProvider.fileFor(a4Success.data), MemoryUsageSetting.setupTempFileOnly()).use { doc ->
            assertEquals(2, doc.numberOfPages)
            assertEquals(595f, doc.getPage(0).mediaBox.width, 0.5f)
            assertEquals(842f, doc.getPage(0).mediaBox.height, 0.5f)
            assertTrue(doc.getPage(0).resources.xObjectNames.iterator().hasNext())
            assertTrue(doc.getPage(1).resources.xObjectNames.iterator().hasNext())
        }
        assertWorkTempEmpty()
    }

    @Test
    fun `compressPdf downscales oversized embedded images and shares deduplicated XObjects`() = runTest(testDispatcher) {
        val pdfFile = File(fixturesDir, "heavy.pdf")
        val bitmap = createVariedPhotoBitmap(width = 1600, height = 1200)
        try {
            PDDocument(MemoryUsageSetting.setupTempFileOnly()).use { doc ->
                val losslessImage = LosslessFactory.createFromImage(doc, bitmap)
                repeat(2) {
                    val page = PDPage(PDRectangle.A4)
                    doc.addPage(page)
                    PDPageContentStream(doc, page).use { cs ->
                        cs.drawImage(losslessImage, 20f, 100f, 555f, 416f)
                    }
                }
                doc.save(pdfFile)
            }
        } finally {
            bitmap.recycle()
        }
        val inputUri = safProvider.register("heavy", "heavy.pdf", pdfFile)

        val events = compressionEngine.compressPdf(
            pdfUri = inputUri,
            level = CompressionLevel.HIGH,
            outputFileName = "heavy_compressed.pdf"
        ).toList()

        assertTrue(events.any { it is WorkResult.Progress })
        val success = events.last() as WorkResult.Success
        val result = success.data
        assertEquals(pdfFile.length(), result.originalBytes)
        assertTrue(
            "Expected compressedBytes (${result.compressedBytes}) < originalBytes (${result.originalBytes})",
            result.compressedBytes < result.originalBytes
        )
        assertTrue(result.savedPercent > 0)

        PDDocument.load(mediaProvider.fileFor(result.outputUri), MemoryUsageSetting.setupTempFileOnly()).use { outDoc ->
            assertEquals(2, outDoc.numberOfPages)
            val page0ImageName = outDoc.getPage(0).resources.xObjectNames.first()
            val page1ImageName = outDoc.getPage(1).resources.xObjectNames.first()
            val img0 = outDoc.getPage(0).resources.getXObject(page0ImageName) as PDImageXObject
            val img1 = outDoc.getPage(1).resources.getXObject(page1ImageName) as PDImageXObject
            assertEquals(900, img0.width)
            assertEquals(675, img0.height)
            assertEquals(900, img1.width)
            assertEquals(675, img1.height)
            assertTrue(img0.cosObject === img1.cosObject)
        }
        assertWorkTempEmpty()
    }

    @Test
    fun `compressPdf skips stencil masks and emits error for password-protected PDF`() = runTest(testDispatcher) {
        val stencilPdf = File(fixturesDir, "stencil.pdf")
        PDDocument(MemoryUsageSetting.setupTempFileOnly()).use { doc ->
            val page = PDPage(PDRectangle.A4)
            page.resources = PDResources()
            doc.addPage(page)
            val stencil = PDImageXObject(
                doc,
                ByteArrayInputStream(byteArrayOf(0xAA.toByte(), 0x55)),
                COSName.FLATE_DECODE,
                4,
                4,
                1,
                null
            ).apply {
                isStencil = true
            }
            page.resources.put(COSName.getPDFName("ImStencil"), stencil)
            doc.save(stencilPdf)
        }
        val stencilUri = safProvider.register("stencil", "stencil.pdf", stencilPdf)
        val stencilEvents = compressionEngine.compressPdf(
            pdfUri = stencilUri,
            level = CompressionLevel.MEDIUM,
            outputFileName = "stencil_out.pdf"
        ).toList()
        val stencilSuccess = stencilEvents.last() as WorkResult.Success
        PDDocument.load(mediaProvider.fileFor(stencilSuccess.data.outputUri)).use { outDoc ->
            val img = outDoc.getPage(0).resources.getXObject(COSName.getPDFName("ImStencil")) as PDImageXObject
            assertTrue(img.isStencil)
        }

        val lockedFile = File(fixturesDir, "locked_compress.pdf")
        PDDocument().use { doc ->
            doc.addPage(PDPage(PDRectangle.A4))
            doc.protect(StandardProtectionPolicy("owner", "secret", AccessPermission()))
            doc.save(lockedFile)
        }
        val lockedUri = safProvider.register("locked_compress", "locked_compress.pdf", lockedFile)
        val lockedEvents = compressionEngine.compressPdf(
            pdfUri = lockedUri,
            level = CompressionLevel.LOW,
            outputFileName = "locked_out.pdf"
        ).toList()
        val error = lockedEvents.last() as WorkResult.Error
        assertTrue(error.message.contains("password-protected", ignoreCase = true))
        assertWorkTempEmpty()
    }

    @Test
    fun `renderEngine emits password error on encrypted PDF and guards invalid thumbnail inputs`() = runTest(testDispatcher) {
        val lockedFile = File(fixturesDir, "locked_render.pdf")
        PDDocument().use { doc ->
            doc.addPage(PDPage(PDRectangle.A4))
            doc.protect(StandardProtectionPolicy("owner", "secret", AccessPermission()))
            doc.save(lockedFile)
        }
        val lockedUri = safProvider.register("locked_render", "locked_render.pdf", lockedFile)

        val events = renderEngine.convertPdfToImages(
            pdfUri = lockedUri,
            pageIndices = null,
            format = ImageOutputFormat.JPG,
            scale = RenderScale.STANDARD,
            outputFolderName = "Locked"
        ).toList()

        val error = events.last() as WorkResult.Error
        assertTrue(error.message.contains("password-protected", ignoreCase = true))
        assertNull(renderEngine.renderPageThumbnail(File(fixturesDir, "missing.pdf"), pageIndex = 0))
        assertNull(renderEngine.renderPageThumbnail(lockedFile, pageIndex = -1))
        assertNull(renderEngine.renderPageThumbnail(lockedFile, pageIndex = 0, targetWidthPx = 0))
        assertWorkTempEmpty()
    }

    private fun createTestJpeg(
        name: String,
        width: Int,
        height: Int,
        exifOrientation: Int
    ): Uri {
        val file = File(fixturesDir, name)
        val bitmap = createGradientBitmap(width, height)
        try {
            FileOutputStream(file).use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out)
            }
        } finally {
            bitmap.recycle()
        }
        val exif = ExifInterface(file.absolutePath)
        exif.setAttribute(ExifInterface.TAG_ORIENTATION, exifOrientation.toString())
        exif.saveAttributes()
        return safProvider.register(name.substringBeforeLast('.'), name, file)
    }

    private fun createGradientBitmap(width: Int, height: Int): Bitmap {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bmp.setHasAlpha(false)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.rgb(40, 120, 210))
        return bmp
    }

    private fun createVariedPhotoBitmap(width: Int, height: Int): Bitmap {
        val pixels = IntArray(width * height)
        var seed = 0x1234567
        for (i in pixels.indices) {
            seed = seed * 1664525 + 1013904223
            val r = ((i % width) * 255 / width) xor ((seed ushr 16) and 0x3F)
            val g = ((i / width) * 255 / height) xor ((seed ushr 8) and 0x3F)
            val b = (seed and 0xFF)
            pixels[i] = Color.rgb(r and 0xFF, g and 0xFF, b and 0xFF)
        }
        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888).apply {
            setHasAlpha(false)
        }
    }

    private fun assertWorkTempEmpty() {
        val workTemp = File(context.cacheDir, "work_temp")
        val remaining = workTemp.listFiles()?.toList().orEmpty()
        assertTrue("Expected work_temp to be empty, found $remaining", remaining.isEmpty())
    }

    class LocalTestSafProvider : ContentProvider() {
        companion object {
            const val AUTHORITY = "com.offlinepdf.app.test.media.saf"
        }

        private val files = mutableMapOf<String, Pair<String, File>>()

        fun register(id: String, displayName: String, file: File): Uri {
            files[id] = displayName to file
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

        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?
        ): Int = 0
    }

    class LocalTestMediaProvider : ContentProvider() {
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
