package com.offlinepdf.app.data.engine

import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.core.graphics.createBitmap
import androidx.core.net.toUri
import androidx.test.core.app.ApplicationProvider
import com.offlinepdf.app.data.repository.FileStorageHelper
import com.offlinepdf.app.data.security.SignatureVaultManager
import com.offlinepdf.app.domain.model.PlacedSignature
import com.offlinepdf.app.domain.model.WorkResult
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import kotlinx.coroutines.flow.toList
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
import java.io.File
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PdfSignatureEngineTest {

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var context: Context
    private lateinit var fileStorageHelper: FileStorageHelper
    private lateinit var vaultManager: SignatureVaultManager
    private lateinit var signatureEngine: PdfSignatureEngine
    private lateinit var safProvider: SigTestSafProvider
    private lateinit var mediaProvider: SigTestMediaProvider
    private lateinit var fixturesDir: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        PDFBoxResourceLoader.init(context)
        fileStorageHelper = FileStorageHelper(context)
        vaultManager = SignatureVaultManager(context, testDispatcher)
        signatureEngine = PdfSignatureEngine(fileStorageHelper, vaultManager)

        fixturesDir = File(context.filesDir, "sig_fixtures").apply {
            deleteRecursively()
            mkdirs()
        }
        File(context.filesDir, "signatures").deleteRecursively()

        safProvider = Robolectric.buildContentProvider(SigTestSafProvider::class.java)
            .create(ProviderInfo().apply { authority = SigTestSafProvider.AUTHORITY })
            .get()

        mediaProvider = Robolectric.buildContentProvider(SigTestMediaProvider::class.java)
            .create(ProviderInfo().apply { authority = MediaStore.AUTHORITY })
            .get()
        mediaProvider.backingRoot = File(context.filesDir, "sig_out").apply {
            deleteRecursively()
            mkdirs()
        }
    }

    @After
    fun tearDown() {
        fileStorageHelper.clearTempCache()
        File(context.filesDir, "signatures").deleteRecursively()
        fixturesDir.deleteRecursively()
        mediaProvider.backingRoot.deleteRecursively()
    }

    @Test
    fun `cropTransparentBounds trims transparent margins preserves strokes and returns null for blank bitmap`() {
        val blank = createBitmap(120, 80)
        assertNull(SignatureVaultManager.cropTransparentBounds(blank, paddingPx = 12))

        val bmp = createBitmap(200, 120)
        // Draw opaque stroke block from (60, 40) to (100, 59)
        for (y in 40..59) {
            for (x in 60..100) {
                bmp.setPixel(x, y, Color.BLACK)
            }
        }

        val cropped = SignatureVaultManager.cropTransparentBounds(bmp, paddingPx = 10)
        assertNotNull(cropped)
        // Expected width: (100 + 10) - (60 - 10) + 1 = 110 - 50 + 1 = 61
        // Expected height: (59 + 10) - (40 - 10) + 1 = 69 - 30 + 1 = 40
        assertEquals(61, cropped!!.width)
        assertEquals(40, cropped.height)
        // Corner padding pixel remains transparent; interior stroke pixel remains opaque
        assertEquals(0, Color.alpha(cropped.getPixel(0, 0)))
        assertEquals(255, Color.alpha(cropped.getPixel(10, 10)))
    }

    @Test
    fun `visual to PDF signature mapping stays exact across 0 90 180 and 270 degree rotations`() {
        val rawW = 595f
        val rawH = 842f
        val sig = PlacedSignature(
            pageIndex = 0,
            signatureId = "s1",
            normalizedLeft = 0.0f,
            normalizedTop = 0.0f,
            normalizedWidth = 0.25f,
            normalizedHeight = 0.20f
        )

        // 0°: visual (595 x 842), top-left box spans x=[0, 148.75], y=[673.6, 842]
        val rect0 = PdfSignatureEngine.mapNormalizedToVisualPdfRect(sig, rawW, rawH)!!
        assertEquals(0f, rect0.x, 0.01f)
        assertEquals(673.6f, rect0.y, 0.05f)
        assertEquals(148.75f, rect0.width, 0.05f)
        assertEquals(168.4f, rect0.height, 0.05f)

        val p0 = PdfSignatureEngine.mapVisualPointToRawPdfPoint(
            vx = rect0.x,
            vy = rect0.y,
            boxLowerX = 0f,
            boxLowerY = 0f,
            rawWidth = rawW,
            rawHeight = rawH,
            rotation = 0
        )
        assertEquals(0f, p0.x, 0.05f)
        assertEquals(673.6f, p0.y, 0.05f)

        // 90° CW: visual (842 x 595), top-left box spans vx=[0, 210.5], vy=[476, 595]
        val (visW90, visH90) = PdfOverlayEngine.visualPageDimensions(rawW, rawH, 90)
        val rect90 = PdfSignatureEngine.mapNormalizedToVisualPdfRect(sig, visW90, visH90)!!
        val p90BottomLeft = PdfSignatureEngine.mapVisualPointToRawPdfPoint(
            rect90.x, rect90.y, 0f, 0f, rawW, rawH, 90
        )
        val p90TopRight = PdfSignatureEngine.mapVisualPointToRawPdfPoint(
            rect90.x + rect90.width, rect90.y + rect90.height, 0f, 0f, rawW, rawH, 90
        )
        assertEquals(119f, p90BottomLeft.x, 0.05f)
        assertEquals(0f, p90BottomLeft.y, 0.05f)
        assertEquals(0f, p90TopRight.x, 0.05f)
        assertEquals(210.5f, p90TopRight.y, 0.05f)

        // Verify matrix agrees with mapVisualPointToRawPdfPoint for 180° and 270°
        for (rot in listOf(0, 90, 180, 270)) {
            val (vw, vh) = PdfOverlayEngine.visualPageDimensions(rawW, rawH, rot)
            val rect = PdfSignatureEngine.mapNormalizedToVisualPdfRect(sig, vw, vh)!!
            val mat = PdfOverlayEngine.buildVisualFrameMatrix(10f, 20f, rawW, rawH, rot)
            val matPt = mat.transformPoint(rect.x, rect.y)
            val purePt = PdfSignatureEngine.mapVisualPointToRawPdfPoint(
                rect.x, rect.y, 10f, 20f, rawW, rawH, rot
            )
            assertEquals("rot=$rot x mismatch", purePt.x, matPt.x, 0.05f)
            assertEquals("rot=$rot y mismatch", purePt.y, matPt.y, 0.05f)
        }

        // NaN / Infinity signature coordinates must return null
        val nanSig = sig.copy(normalizedLeft = Float.NaN)
        assertNull(PdfSignatureEngine.mapNormalizedToVisualPdfRect(nanSig, rawW, rawH))
        val infSig = sig.copy(normalizedWidth = Float.POSITIVE_INFINITY)
        assertNull(PdfSignatureEngine.mapNormalizedToVisualPdfRect(infSig, rawW, rawH))
    }

    @Test
    fun `PdfSignatureEngine embeds transparent signature PNG onto normal and 90-degree rotated pages cleanly`() =
        runTest(testDispatcher) {
            val sigBitmap = createBitmap(180, 80)
            for (y in 25..55) {
                for (x in 20..160) {
                    sigBitmap.setPixel(x, y, Color.rgb(29, 78, 216))
                }
            }
            val savedSig = vaultManager.saveSignature("Main Signature", sigBitmap).getOrThrow()
            assertEquals(1, vaultManager.listSignatures().size)

            val pdfFile = File(fixturesDir, "sign_two_page.pdf")
            PDDocument().use { doc ->
                doc.addPage(PDPage(PDRectangle.A4))
                doc.addPage(PDPage(PDRectangle.A4).apply { rotation = 90 })
                doc.save(pdfFile)
            }
            val inputUri = safProvider.register("sign_two_page", "sign_two_page.pdf", pdfFile)

            val placements = listOf(
                PlacedSignature(
                    pageIndex = 0,
                    signatureId = savedSig.id,
                    normalizedLeft = 0.50f,
                    normalizedTop = 0.72f,
                    normalizedWidth = 0.35f,
                    normalizedHeight = 0.12f
                ),
                PlacedSignature(
                    pageIndex = 1,
                    signatureId = savedSig.id,
                    normalizedLeft = 0.55f,
                    normalizedTop = 0.70f,
                    normalizedWidth = 0.30f,
                    normalizedHeight = 0.14f
                )
            )

            val events = signatureEngine.signPdf(
                sourcePdfFile = null,
                sourceUri = inputUri,
                placedSignatures = placements,
                outputFileName = "OmniPDF_Signed_Test.pdf"
            ).toList()

            assertTrue(events.any { it is WorkResult.Progress })
            val outUri = (events.last() as WorkResult.Success).data
            val outFile = mediaProvider.fileFor(outUri)

            PDDocument.load(outFile, MemoryUsageSetting.setupTempFileOnly()).use { signed ->
                assertEquals(2, signed.numberOfPages)
                for (pageIdx in 0 until 2) {
                    val page = signed.getPage(pageIdx)
                    val xObjNames = page.resources.xObjectNames.toList()
                    val hasImageXObject = xObjNames.any { name ->
                        page.resources.getXObject(name) is PDImageXObject
                    }
                    assertTrue("Expected embedded signature image on page ${pageIdx + 1}", hasImageXObject)
                }
            }

            assertTrue(vaultManager.deleteSignature(savedSig.id))
            assertTrue(vaultManager.listSignatures().isEmpty())
            assertWorkTempEmpty()
        }

    @Test
    fun `PdfSignatureEngine preserves AES-256 encryption on signed password-protected PDF`() =
        runTest(testDispatcher) {
            val sigBitmap = createBitmap(120, 60)
            for (y in 20..40) {
                for (x in 15..105) {
                    sigBitmap.setPixel(x, y, Color.BLACK)
                }
            }
            val savedSig = vaultManager.saveSignature("Encrypted Sig", sigBitmap).getOrThrow()

            val pdfFile = File(fixturesDir, "encrypted_sign.pdf")
            PDDocument().use { doc ->
                doc.addPage(PDPage(PDRectangle.A4))
                PdfSecurityEngine.protectDocumentAes256(doc, userPassword = "sign-password")
                doc.save(pdfFile)
            }
            val inputUri = safProvider.register("enc_sign", "encrypted_sign.pdf", pdfFile)

            val events = signatureEngine.signPdf(
                sourcePdfFile = null,
                sourceUri = inputUri,
                password = "sign-password",
                placedSignatures = listOf(
                    PlacedSignature(
                        pageIndex = 0,
                        signatureId = savedSig.id,
                        normalizedLeft = 0.5f,
                        normalizedTop = 0.7f,
                        normalizedWidth = 0.3f,
                        normalizedHeight = 0.1f
                    )
                ),
                outputFileName = "OmniPDF_Signed_Encrypted.pdf"
            ).toList()
            val outFile = mediaProvider.fileFor((events.last() as WorkResult.Success).data)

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

            PDDocument.load(outFile, "sign-password", MemoryUsageSetting.setupTempFileOnly()).use { signed ->
                assertTrue(signed.isEncrypted)
                assertEquals(256, signed.encryption.length)
                val page = signed.getPage(0)
                assertTrue(page.resources.xObjectNames.any { page.resources.getXObject(it) is PDImageXObject })
            }
            assertWorkTempEmpty()
        }

    private fun assertWorkTempEmpty() {
        val workTemp = File(context.cacheDir, "work_temp")
        val remaining = workTemp.walkTopDown()
            .filter { it != workTemp && !(it.isDirectory && it.name == "pdfbox_scratch" && it.list().isNullOrEmpty()) }
            .toList()
        assertTrue("Expected work_temp to be empty, found $remaining", remaining.isEmpty())
    }

    class SigTestSafProvider : ContentProvider() {
        companion object {
            const val AUTHORITY = "com.offlinepdf.app.test.sig.saf"
        }

        private val files = mutableMapOf<String, Pair<String, File>>()

        fun register(id: String, displayName: String, file: File): Uri {
            files[id] = displayName to file
            return "content://$AUTHORITY/files/$id".toUri()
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

    class SigTestMediaProvider : ContentProvider() {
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
