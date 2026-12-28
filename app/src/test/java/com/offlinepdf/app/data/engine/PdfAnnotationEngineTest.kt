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
import androidx.test.core.app.ApplicationProvider
import com.offlinepdf.app.data.repository.FileStorageHelper
import com.offlinepdf.app.domain.model.AnnotationHistoryState
import com.offlinepdf.app.domain.model.NormalizedPoint
import com.offlinepdf.app.domain.model.PdfAnnotation
import com.offlinepdf.app.domain.model.WorkResult
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.text.PDFTextStripper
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
class PdfAnnotationEngineTest {

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var context: Context
    private lateinit var fileStorageHelper: FileStorageHelper
    private lateinit var annotationEngine: PdfAnnotationEngine
    private lateinit var mediaProvider: AnnotTestMediaProvider
    private lateinit var fixturesDir: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        PDFBoxResourceLoader.init(context)
        fileStorageHelper = FileStorageHelper(context)
        annotationEngine = PdfAnnotationEngine(fileStorageHelper, testDispatcher)

        fixturesDir = File(context.filesDir, "annot_fixtures").apply {
            deleteRecursively()
            mkdirs()
        }

        mediaProvider = Robolectric.buildContentProvider(AnnotTestMediaProvider::class.java)
            .create(ProviderInfo().apply { authority = MediaStore.AUTHORITY })
            .get()
        mediaProvider.backingRoot = File(context.filesDir, "annot_out").apply {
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
    fun `mapNormalizedToPdfPoint handles 0 90 180 270 rotations and CropBox offset`() {
        val bx = 20f
        val by = 40f
        val bw = 600f
        val bh = 800f

        // Rotation 0: visual top-left (0,0) -> (bx, by+bh), bottom-right (1,1) -> (bx+bw, by)
        val r0TopLeft = PdfAnnotationEngine.mapNormalizedToPdfPoint(0f, 0f, bx, by, bw, bh, 0)
        val r0BottomRight = PdfAnnotationEngine.mapNormalizedToPdfPoint(1f, 1f, bx, by, bw, bh, 0)
        assertEquals(bx, r0TopLeft.x, 0.01f)
        assertEquals(by + bh, r0TopLeft.y, 0.01f)
        assertEquals(bx + bw, r0BottomRight.x, 0.01f)
        assertEquals(by, r0BottomRight.y, 0.01f)

        // Rotation 90 CW: visual top-left (0,0) -> (bx, by), visual top-right (1,0) -> (bx, by+bh)
        val r90TopLeft = PdfAnnotationEngine.mapNormalizedToPdfPoint(0f, 0f, bx, by, bw, bh, 90)
        val r90TopRight = PdfAnnotationEngine.mapNormalizedToPdfPoint(1f, 0f, bx, by, bw, bh, 90)
        val r90BottomLeft = PdfAnnotationEngine.mapNormalizedToPdfPoint(0f, 1f, bx, by, bw, bh, 90)
        assertEquals(bx, r90TopLeft.x, 0.01f)
        assertEquals(by, r90TopLeft.y, 0.01f)
        assertEquals(bx, r90TopRight.x, 0.01f)
        assertEquals(by + bh, r90TopRight.y, 0.01f)
        assertEquals(bx + bw, r90BottomLeft.x, 0.01f)
        assertEquals(by, r90BottomLeft.y, 0.01f)

        // Rotation 180: visual top-left (0,0) -> (bx+bw, by), visual bottom-right (1,1) -> (bx, by+bh)
        val r180TopLeft = PdfAnnotationEngine.mapNormalizedToPdfPoint(0f, 0f, bx, by, bw, bh, 180)
        val r180BottomRight = PdfAnnotationEngine.mapNormalizedToPdfPoint(1f, 1f, bx, by, bw, bh, 180)
        assertEquals(bx + bw, r180TopLeft.x, 0.01f)
        assertEquals(by, r180TopLeft.y, 0.01f)
        assertEquals(bx, r180BottomRight.x, 0.01f)
        assertEquals(by + bh, r180BottomRight.y, 0.01f)

        // Rotation 270 CW: visual top-left (0,0) -> (bx+bw, by+bh), visual bottom-right (1,1) -> (bx, by)
        val r270TopLeft = PdfAnnotationEngine.mapNormalizedToPdfPoint(0f, 0f, bx, by, bw, bh, 270)
        val r270BottomRight = PdfAnnotationEngine.mapNormalizedToPdfPoint(1f, 1f, bx, by, bw, bh, 270)
        assertEquals(bx + bw, r270TopLeft.x, 0.01f)
        assertEquals(by + bh, r270TopLeft.y, 0.01f)
        assertEquals(bx, r270BottomRight.x, 0.01f)
        assertEquals(by, r270BottomRight.y, 0.01f)

        assertEquals(800f, PdfAnnotationEngine.visualPageWidth(bw, bh, 90), 0.01f)
        assertEquals(600f, PdfAnnotationEngine.visualPageHeight(bw, bh, 270), 0.01f)
    }

    @Test
    fun `AnnotationHistoryState tracks undo redo and clears redo branch on new edit`() {
        val stroke1 = PdfAnnotation.StrokeAnnotation(
            id = "s1",
            pageIndex = 0,
            points = listOf(NormalizedPoint(0.1f, 0.1f), NormalizedPoint(0.3f, 0.3f)),
            colorArgb = 0xFFFF0000.toInt(),
            strokeWidthNormalized = 0.01f,
            isHighlighter = false
        )
        val text1 = PdfAnnotation.TextAnnotation(
            id = "t1",
            pageIndex = 0,
            xNormalized = 0.2f,
            yNormalized = 0.5f,
            text = "Hello",
            colorArgb = 0xFF000000.toInt(),
            fontSizeSp = 16f,
            fontSizeNormalized = 0.03f
        )

        var history = AnnotationHistoryState()
        assertFalse(history.canUndo)
        assertFalse(history.canRedo)

        history = history.addAnnotation(stroke1).addAnnotation(text1)
        assertEquals(2, history.annotations.size)
        assertTrue(history.canUndo)

        history = history.undo()
        assertEquals(listOf(stroke1), history.annotations)
        assertTrue(history.canRedo)

        history = history.redo()
        assertEquals(listOf(stroke1, text1), history.annotations)
        assertFalse(history.canRedo)

        // Undo once and commit a different edit -> redo stack must clear
        history = history.undo().removeByIds(setOf("s1"))
        assertTrue(history.annotations.isEmpty())
        assertFalse(history.canRedo)
    }

    @Test
    fun `sanitizeMultilineForType1Font handles multiline and unsupported characters safely`() {
        val lines = PdfAnnotationEngine.sanitizeMultilineForType1Font("Line 1 — ok\nLine 2 ✅")
        assertEquals(2, lines.size)
        assertEquals("Line 1 - ok", lines[0])
        assertTrue(lines[1].startsWith("Line 2 "))
    }

    @Test
    fun `saveAnnotatedPdf embeds strokes highlights and multiline text onto rotated pdf copy`() = runTest(testDispatcher) {
        val sourceFile = File(fixturesDir, "rotated_source.pdf")
        PDDocument().use { doc ->
            val page = PDPage(PDRectangle.A4).apply { rotation = 90 }
            doc.addPage(page)
            doc.save(sourceFile)
        }
        val originalLength = sourceFile.length()

        val annotations = listOf(
            PdfAnnotation.StrokeAnnotation(
                pageIndex = 0,
                points = listOf(
                    NormalizedPoint(0.1f, 0.1f),
                    NormalizedPoint(0.3f, 0.2f),
                    NormalizedPoint(0.6f, 0.15f)
                ),
                colorArgb = 0xFFFF3B30.toInt(),
                strokeWidthNormalized = 0.01f,
                isHighlighter = false
            ),
            PdfAnnotation.StrokeAnnotation(
                pageIndex = 0,
                points = listOf(
                    NormalizedPoint(0.2f, 0.5f),
                    NormalizedPoint(0.8f, 0.5f)
                ),
                colorArgb = 0xFFFFEB3B.toInt(),
                strokeWidthNormalized = 0.05f,
                isHighlighter = true
            ),
            PdfAnnotation.TextAnnotation(
                pageIndex = 0,
                xNormalized = 0.15f,
                yNormalized = 0.7f,
                text = "Signed Copy\nLine Two",
                colorArgb = 0xFF007AFF.toInt(),
                fontSizeSp = 18f,
                fontSizeNormalized = 0.03f
            )
        )

        val events = annotationEngine.saveAnnotatedPdf(
            sourcePdfFile = sourceFile,
            sourceUri = null,
            annotations = annotations,
            outputFileName = "OmniPDF_Edited_test.pdf"
        ).toList()

        val success = events.last() as WorkResult.Success
        val outFile = mediaProvider.fileFor(success.data)
        assertTrue(outFile.exists())
        assertEquals(originalLength, sourceFile.length())

        PDDocument.load(outFile, MemoryUsageSetting.setupTempFileOnly()).use { outDoc ->
            assertEquals(1, outDoc.numberOfPages)
            val extracted = PDFTextStripper().getText(outDoc)
            assertTrue(extracted.contains("Signed Copy"))
            assertTrue(extracted.contains("Line Two"))
        }
    }

    @Test
    fun `annotationEngine skips NaN coordinates decimates long strokes enforces max count and supports Unicode fallback`() =
        runTest(testDispatcher) {
            val rawStroke = List(5_000) { i -> NormalizedPoint(i / 5_000f, 0.5f) }
            val decimated = PdfAnnotationEngine.decimateStrokePoints(rawStroke, PdfAnnotationEngine.MAX_POINTS_PER_STROKE)
            assertEquals(PdfAnnotationEngine.MAX_POINTS_PER_STROKE, decimated.size)
            assertEquals(rawStroke.first(), decimated.first())
            assertEquals(rawStroke.last(), decimated.last())

            val sourceFile = File(fixturesDir, "annot_hardening.pdf")
            PDDocument().use { doc ->
                doc.addPage(PDPage(PDRectangle.A4))
                doc.save(sourceFile)
            }

            // Exceeding MAX_ANNOTATIONS_PER_SAVE must return Error
            val tooMany = List(PdfAnnotationEngine.MAX_ANNOTATIONS_PER_SAVE + 1) {
                PdfAnnotation.TextAnnotation(
                    pageIndex = 0,
                    xNormalized = 0.1f,
                    yNormalized = 0.1f,
                    text = "x",
                    colorArgb = 0xFF000000.toInt(),
                    fontSizeSp = 12f,
                    fontSizeNormalized = 0.02f
                )
            }
            val limitEvents = annotationEngine.saveAnnotatedPdf(sourceFile, null, tooMany).toList()
            assertTrue(limitEvents.last() is WorkResult.Error)

            // NaN coordinates + >2000 point stroke + non-WinAnsi Unicode text must succeed cleanly
            val hostFonts = listOf(
                File("/usr/share/fonts/truetype/noto/NotoSans-Regular.ttf"),
                File("/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf")
            ).filter { it.exists() && it.isFile }
            val unicodeEngine = PdfAnnotationEngine(
                fileStorageHelper = fileStorageHelper,
                ioDispatcher = testDispatcher,
                fallbackFontFiles = hostFonts.ifEmpty { null }
            )
            val annotations = listOf(
                PdfAnnotation.StrokeAnnotation(
                    pageIndex = 0,
                    points = listOf(NormalizedPoint(Float.NaN, 0.2f), NormalizedPoint(0.2f, Float.POSITIVE_INFINITY)),
                    colorArgb = 0xFF000000.toInt(),
                    strokeWidthNormalized = Float.NaN,
                    isHighlighter = false
                ),
                PdfAnnotation.StrokeAnnotation(
                    pageIndex = 0,
                    points = rawStroke,
                    colorArgb = 0xFFFF0000.toInt(),
                    strokeWidthNormalized = 0.01f,
                    isHighlighter = false
                ),
                PdfAnnotation.TextAnnotation(
                    pageIndex = 0,
                    xNormalized = Float.NaN,
                    yNormalized = 0.2f,
                    text = "ShouldSkip",
                    colorArgb = 0xFF000000.toInt(),
                    fontSizeSp = 12f,
                    fontSizeNormalized = 0.02f
                ),
                PdfAnnotation.TextAnnotation(
                    pageIndex = 0,
                    xNormalized = 0.15f,
                    yNormalized = 0.3f,
                    text = "₹500 café",
                    colorArgb = 0xFF1D4ED8.toInt(),
                    fontSizeSp = 16f,
                    fontSizeNormalized = 0.03f
                )
            )
            val events = unicodeEngine.saveAnnotatedPdf(sourceFile, null, annotations, "hardened_annot.pdf").toList()
            val outFile = mediaProvider.fileFor((events.last() as WorkResult.Success).data)
            PDDocument.load(outFile, MemoryUsageSetting.setupTempFileOnly()).use { outDoc ->
                val text = PDFTextStripper().getText(outDoc)
                assertFalse("NaN text annotation must be skipped", text.contains("ShouldSkip"))
                if (hostFonts.isNotEmpty()) {
                    assertTrue("Expected Unicode text preserved, got: $text", text.contains("₹500"))
                } else {
                    assertTrue(text.contains("500"))
                }
            }
        }

    class AnnotTestMediaProvider : ContentProvider() {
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
