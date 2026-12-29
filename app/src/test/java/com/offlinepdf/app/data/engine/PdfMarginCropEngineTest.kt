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
import android.graphics.Paint
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.core.graphics.createBitmap
import androidx.test.core.app.ApplicationProvider
import com.offlinepdf.app.data.repository.FileStorageHelper
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PdfMarginCropEngineTest {

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var context: Context
    private lateinit var fileStorageHelper: FileStorageHelper
    private lateinit var safProvider: CropTestSafProvider
    private lateinit var mediaProvider: CropTestMediaProvider
    private lateinit var fixturesDir: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        PDFBoxResourceLoader.init(context)
        fileStorageHelper = FileStorageHelper(context)

        fixturesDir = File(context.filesDir, "crop_fixtures").apply {
            deleteRecursively()
            mkdirs()
        }

        safProvider = Robolectric.buildContentProvider(CropTestSafProvider::class.java)
            .create(ProviderInfo().apply { authority = CropTestSafProvider.AUTHORITY })
            .get()

        mediaProvider = Robolectric.buildContentProvider(CropTestMediaProvider::class.java)
            .create(ProviderInfo().apply { authority = MediaStore.AUTHORITY })
            .get()
        mediaProvider.backingRoot = File(context.filesDir, "crop_out").apply {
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
    fun `detectContentBounds finds centered block ignores isolated pixel noise and returns null when blank`() {
        // Blank white bitmap returns null
        val blank = createBitmap(200, 300)
        Canvas(blank).drawColor(Color.WHITE)
        assertNull(PdfMarginCropEngine.detectContentBounds(blank, paddingRatio = 0.04f))
        blank.recycle()

        // Centered dark block with an isolated 1px corner speck
        val bmp = createBitmap(200, 200)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.WHITE)
        bmp.setPixel(2, 2, Color.BLACK) // isolated 1px noise speck
        val paint = Paint().apply { color = Color.BLACK }
        canvas.drawRect(60f, 50f, 140f, 150f, paint) // visual: L=0.30, T=0.25, R=0.70, B=0.75

        val detected = PdfMarginCropEngine.detectContentBounds(bmp, paddingRatio = 0.05f)
        bmp.recycle()

        assertNotNull(detected)
        assertEquals(0.25f, detected!!.left, 0.02f)
        assertEquals(0.20f, detected.top, 0.02f)
        assertEquals(0.75f, detected.right, 0.02f)
        assertEquals(0.80f, detected.bottom, 0.02f)
    }

    @Test
    fun `mapVisualCropToPdfRect handles 0 90 180 270 rotations with non-zero offsets and min floor`() {
        val baseBox = PDRectangle(50f, 100f, 600f, 800f)
        val crop = NormalizedCropBox(left = 0.1f, top = 0.2f, right = 0.7f, bottom = 0.9f)

        // 0°: X = 50 + [60..420], Y = 100 + [80..640]
        val r0 = PdfMarginCropEngine.mapVisualCropToPdfRect(baseBox, 0, crop)
        assertEquals(110f, r0.lowerLeftX, 0.01f)
        assertEquals(180f, r0.lowerLeftY, 0.01f)
        assertEquals(360f, r0.width, 0.01f)
        assertEquals(560f, r0.height, 0.01f)

        // 90° CW: X = 50 + [0.2..0.9]*600 = [170..590], Y = 100 + [0.1..0.7]*800 = [180..660]
        val r90 = PdfMarginCropEngine.mapVisualCropToPdfRect(baseBox, 90, crop)
        assertEquals(170f, r90.lowerLeftX, 0.01f)
        assertEquals(180f, r90.lowerLeftY, 0.01f)
        assertEquals(420f, r90.width, 0.01f)
        assertEquals(480f, r90.height, 0.01f)

        // 180°: X = 50 + [0.3..0.9]*600 = [230..590], Y = 100 + [0.2..0.9]*800 = [260..820]
        val r180 = PdfMarginCropEngine.mapVisualCropToPdfRect(baseBox, 180, crop)
        assertEquals(230f, r180.lowerLeftX, 0.01f)
        assertEquals(260f, r180.lowerLeftY, 0.01f)
        assertEquals(360f, r180.width, 0.01f)
        assertEquals(560f, r180.height, 0.01f)

        // 270° CW: X = 50 + [0.1..0.8]*600 = [110..530], Y = 100 + [0.3..0.9]*800 = [340..820]
        val r270 = PdfMarginCropEngine.mapVisualCropToPdfRect(baseBox, 270, crop)
        assertEquals(110f, r270.lowerLeftX, 0.01f)
        assertEquals(340f, r270.lowerLeftY, 0.01f)
        assertEquals(420f, r270.width, 0.01f)
        assertEquals(480f, r270.height, 0.01f)

        // Minimum 36pt floor safety
        val tinyCrop = NormalizedCropBox(left = 0.5f, top = 0.5f, right = 0.501f, bottom = 0.501f)
        val rTiny = PdfMarginCropEngine.mapVisualCropToPdfRect(baseBox, 0, tinyCrop)
        assertTrue(rTiny.width >= PdfMarginCropEngine.MIN_CROP_SIZE_PT - 0.01f)
        assertTrue(rTiny.height >= PdfMarginCropEngine.MIN_CROP_SIZE_PT - 0.01f)
    }

    @Test
    fun `cropMargins shrinks cropBox non-destructively skips blank page and preserves vector text`() =
        runTest(testDispatcher) {
            val inputFile = File(fixturesDir, "vector_margins.pdf")
            PDDocument().use { doc ->
                val page1 = PDPage(PDRectangle.A4)
                doc.addPage(page1)
                PDPageContentStream(doc, page1).use { cs ->
                    cs.beginText()
                    cs.setFont(PDType1Font.HELVETICA_BOLD, 16f)
                    cs.newLineAtOffset(180f, 420f)
                    cs.showText("VECTOR_STAYS_SHARP")
                    cs.endText()
                }
                val page2Blank = PDPage(PDRectangle.A4)
                doc.addPage(page2Blank)
                doc.save(inputFile)
            }
            val inputUri = safProvider.register("vector_margins", "vector_margins.pdf", inputFile)

            val engine = PdfMarginCropEngine(
                fileStorageHelper = fileStorageHelper,
                ioDispatcher = testDispatcher,
                defaultDispatcher = testDispatcher,
                pageRendererOverride = { _, pageIndex, maxDim ->
                    val bmp = createBitmap(maxDim, (maxDim * 1.4f).toInt())
                    val canvas = Canvas(bmp)
                    canvas.drawColor(Color.WHITE)
                    if (pageIndex == 0) {
                        val paint = Paint().apply { color = Color.BLACK }
                        canvas.drawRect(
                            bmp.width * 0.25f,
                            bmp.height * 0.35f,
                            bmp.width * 0.75f,
                            bmp.height * 0.65f,
                            paint
                        )
                    }
                    bmp
                }
            )

            val output = engine.cropMargins(
                pdfUri = inputUri,
                config = MarginCropConfig(
                    mode = MarginCropMode.PER_PAGE,
                    paddingRatio = CropPaddingPreset.COMFORTABLE.ratio
                )
            ).getOrThrow()

            assertEquals(1, output.croppedPagesCount)
            assertEquals(1, output.skippedBlankPagesCount)
            assertTrue(output.averageTrimmedPercent > 30)

            val outFile = mediaProvider.fileFor(output.outputUri)
            PDDocument.load(outFile, MemoryUsageSetting.setupTempFileOnly()).use { outDoc ->
                assertEquals(2, outDoc.numberOfPages)

                val p1 = outDoc.getPage(0)
                assertTrue(p1.cropBox.width < p1.mediaBox.width)
                assertTrue(p1.cropBox.height < p1.mediaBox.height)

                val p2 = outDoc.getPage(1)
                assertEquals(p2.mediaBox.width, p2.cropBox.width, 0.01f)
                assertEquals(p2.mediaBox.height, p2.cropBox.height, 0.01f)

                val extracted = PDFTextStripper().getText(outDoc)
                assertTrue("Expected vector text preserved, got: $extracted", extracted.contains("VECTOR_STAYS_SHARP"))
            }

            val workTemp = File(context.cacheDir, "work_temp")
            val leftovers = workTemp.walkTopDown()
                .filter { it != workTemp && !(it.isDirectory && it.name == "pdfbox_scratch" && it.list().isNullOrEmpty()) }
                .toList()
            assertTrue("Expected empty work_temp, found $leftovers", leftovers.isEmpty())
        }

    @Test
    fun `cropMargins preserves AES-256 encryption on password-protected PDF`() =
        runTest(testDispatcher) {
            val inputFile = File(fixturesDir, "encrypted_crop.pdf")
            PDDocument().use { doc ->
                val page = PDPage(PDRectangle.A4)
                doc.addPage(page)
                PDPageContentStream(doc, page).use { cs ->
                    cs.beginText()
                    cs.setFont(PDType1Font.HELVETICA_BOLD, 16f)
                    cs.newLineAtOffset(180f, 420f)
                    cs.showText("ENCRYPTED_VECTOR")
                    cs.endText()
                }
                PdfSecurityEngine.protectDocumentAes256(doc, userPassword = "crop-password")
                doc.save(inputFile)
            }
            val inputUri = safProvider.register("enc_crop", "encrypted_crop.pdf", inputFile)

            val engine = PdfMarginCropEngine(
                fileStorageHelper = fileStorageHelper,
                ioDispatcher = testDispatcher,
                defaultDispatcher = testDispatcher,
                pageRendererOverride = { _, _, maxDim ->
                    val bmp = createBitmap(maxDim, (maxDim * 1.4f).toInt())
                    val canvas = Canvas(bmp)
                    canvas.drawColor(Color.WHITE)
                    val paint = Paint().apply { color = Color.BLACK }
                    canvas.drawRect(
                        bmp.width * 0.25f,
                        bmp.height * 0.35f,
                        bmp.width * 0.75f,
                        bmp.height * 0.65f,
                        paint
                    )
                    bmp
                }
            )

            val output = engine.cropMargins(
                pdfUri = inputUri,
                password = "crop-password",
                config = MarginCropConfig(
                    mode = MarginCropMode.PER_PAGE,
                    paddingRatio = CropPaddingPreset.COMFORTABLE.ratio
                )
            ).getOrThrow()

            val outFile = mediaProvider.fileFor(output.outputUri)
            try {
                PDDocument.load(outFile, MemoryUsageSetting.setupTempFileOnly()).use {
                    fail("Expected InvalidPasswordException without password")
                }
            } catch (_: InvalidPasswordException) {
                // Expected
            }
            try {
                PDDocument.load(outFile, "wrong-password", MemoryUsageSetting.setupTempFileOnly()).use {
                    fail("Expected InvalidPasswordException with wrong password")
                }
            } catch (_: InvalidPasswordException) {
                // Expected
            }

            PDDocument.load(outFile, "crop-password", MemoryUsageSetting.setupTempFileOnly()).use { outDoc ->
                assertTrue(outDoc.isEncrypted)
                assertEquals(256, outDoc.encryption.length)
                val p1 = outDoc.getPage(0)
                assertTrue(p1.cropBox.width < p1.mediaBox.width)
                assertTrue(PDFTextStripper().getText(outDoc).contains("ENCRYPTED_VECTOR"))
            }
        }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `detectContentBounds handles blank, all-black, specks, asymmetric, 1x1, and noisy edges`() {
        fun detect(
            bmp: Bitmap,
            paddingRatio: Float = 0.04f,
            whiteThreshold: Int = PdfMarginCropEngine.DEFAULT_WHITE_THRESHOLD
        ): NormalizedCropBox? {
            return try {
                PdfMarginCropEngine.detectContentBounds(bmp, paddingRatio, whiteThreshold)
            } finally {
                if (!bmp.isRecycled) bmp.recycle()
            }
        }

        // 1. Blank white page -> null
        val blank = createBitmap(120, 180)
        Canvas(blank).drawColor(Color.WHITE)
        assertNull(detect(blank))

        // 2. All-black page -> [0, 0, 1, 1]
        val black = createBitmap(64, 96)
        Canvas(black).drawColor(Color.BLACK)
        assertEquals(NormalizedCropBox.FULL, detect(black))

        // 3. Centered rectangle with wide white margins + isolated 1px border specks
        val centered = createBitmap(200, 200)
        Canvas(centered).apply {
            drawColor(Color.WHITE)
            drawRect(60f, 50f, 140f, 150f, Paint().apply { color = Color.BLACK })
        }
        centered.setPixel(1, 1, Color.BLACK)
        centered.setPixel(198, 198, Color.BLACK)
        val centeredBox = detect(centered, paddingRatio = 0.05f)
        assertNotNull(centeredBox)
        assertEquals(0.25f, centeredBox!!.left, 0.02f)
        assertEquals(0.20f, centeredBox.top, 0.02f)
        assertEquals(0.75f, centeredBox.right, 0.02f)
        assertEquals(0.80f, centeredBox.bottom, 0.02f)

        // 4. Asymmetric / cropped margins (touching left/top edges only)
        val asymmetric = createBitmap(150, 210)
        Canvas(asymmetric).apply {
            drawColor(Color.WHITE)
            drawRect(0f, 0f, 70f, 95f, Paint().apply { color = Color.rgb(30, 30, 30) })
        }
        val asymBox = detect(asymmetric, paddingRatio = 0.02f)
        assertNotNull(asymBox)
        assertEquals(0f, asymBox!!.left, 1e-6f)
        assertEquals(0f, asymBox.top, 1e-6f)

        // 5. Tiny 1x1 bitmap -> null (no neighbor ink)
        val tiny = createBitmap(1, 1)
        tiny.setPixel(0, 0, Color.BLACK)
        assertNull(detect(tiny))

        // 6. Noisy off-white scan background + transparent pixels (alpha < 16 vs >= 16)
        val noisy = createBitmap(100, 120)
        for (y in 0 until 120) {
            for (x in 0 until 100) {
                val v = 242 + ((x * 7 + y * 11) % 14)
                noisy.setPixel(x, y, Color.rgb(v, v, v))
            }
        }
        noisy.setPixel(10, 10, Color.argb(15, 0, 0, 0))
        noisy.setPixel(11, 10, Color.argb(15, 0, 0, 0))
        assertNull(detect(noisy, whiteThreshold = 242))

        // Lower threshold treats the off-white background as content -> full bounds
        val noisyLower = createBitmap(100, 120)
        for (y in 0 until 120) {
            for (x in 0 until 100) {
                val v = 235 + ((x * 3 + y * 5) % 10)
                noisyLower.setPixel(x, y, Color.rgb(v, v, v))
            }
        }
        assertEquals(NormalizedCropBox.FULL, detect(noisyLower, whiteThreshold = 248))
    }

    class CropTestSafProvider : ContentProvider() {
        companion object {
            const val AUTHORITY = "com.offlinepdf.app.test.crop.saf"
        }

        private val files = mutableMapOf<String, Pair<String, File>>()

        fun register(id: String, displayName: String, file: File): Uri {
            files[id] = displayName to file
            return Uri.Builder()
                .scheme("content")
                .authority(AUTHORITY)
                .appendPath("files")
                .appendPath(id)
                .build()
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

        override fun getType(uri: Uri): String? = "application/pdf"
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
    }

    class CropTestMediaProvider : ContentProvider() {
        lateinit var backingRoot: File
        private var nextId = 1L
        private val urisToFiles = mutableMapOf<Long, File>()

        fun fileFor(uri: Uri): File {
            val id = ContentUris.parseId(uri)
            return urisToFiles.getValue(id)
        }

        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?
        ): Cursor? = MatrixCursor(arrayOf(MediaStore.MediaColumns.DISPLAY_NAME))

        override fun insert(uri: Uri, values: ContentValues?): Uri {
            val id = nextId++
            val name = values?.getAsString(MediaStore.MediaColumns.DISPLAY_NAME) ?: "out_$id.pdf"
            val file = File(backingRoot, name).apply {
                parentFile?.mkdirs()
                createNewFile()
            }
            urisToFiles[id] = file
            return ContentUris.withAppendedId(uri, id)
        }

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            val file = fileFor(uri)
            val pfdMode = if (mode.contains("w")) {
                ParcelFileDescriptor.MODE_WRITE_ONLY or
                    ParcelFileDescriptor.MODE_CREATE or
                    ParcelFileDescriptor.MODE_TRUNCATE
            } else {
                ParcelFileDescriptor.MODE_READ_ONLY
            }
            return ParcelFileDescriptor.open(file, pfdMode)
        }

        override fun getType(uri: Uri): String? = "application/pdf"
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 1
    }
}
