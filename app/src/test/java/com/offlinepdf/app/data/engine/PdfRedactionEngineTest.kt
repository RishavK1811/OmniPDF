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
import com.offlinepdf.app.domain.model.RedactionBox
import com.offlinepdf.app.domain.model.RedactionHistoryState
import com.offlinepdf.app.domain.model.WorkResult
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDDocumentInformation
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDMetadata
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import java.io.ByteArrayInputStream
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
class PdfRedactionEngineTest {

    private lateinit var context: Context
    private lateinit var fileStorageHelper: FileStorageHelper
    private lateinit var redactionEngine: PdfRedactionEngine
    private lateinit var mediaProvider: RedactTestMediaProvider
    private lateinit var fixturesDir: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        PDFBoxResourceLoader.init(context)
        fileStorageHelper = FileStorageHelper(context)
        redactionEngine = PdfRedactionEngine(fileStorageHelper)

        fixturesDir = File(context.filesDir, "redact_fixtures").apply {
            deleteRecursively()
            mkdirs()
        }

        mediaProvider = Robolectric.buildContentProvider(RedactTestMediaProvider::class.java)
            .create(ProviderInfo().apply { authority = MediaStore.AUTHORITY })
            .get()
        mediaProvider.backingRoot = File(context.filesDir, "redact_out").apply {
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
    fun `redactPdf irreversibly flattens redacted page keeps untouched page searchable and strips metadata`() = runTest {
        val sourceFile = File(fixturesDir, "sensitive_source.pdf")
        PDDocument().use { doc ->
            doc.documentInformation = PDDocumentInformation().apply {
                author = "Rishav Secret"
                creator = "Confidential App"
                title = "Internal PAN Sheet"
                subject = "Tax"
            }

            val page1 = PDPage(PDRectangle.A4)
            doc.addPage(page1)
            PDPageContentStream(doc, page1).use { cs ->
                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA_BOLD, 16f)
                cs.newLineAtOffset(72f, 700f)
                cs.showText("SECRET_PAN_ABCDE1234F")
                cs.endText()
            }

            val page2 = PDPage(PDRectangle.A4)
            doc.addPage(page2)
            PDPageContentStream(doc, page2).use { cs ->
                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA, 14f)
                cs.newLineAtOffset(72f, 700f)
                cs.showText("PUBLIC_PAGE_TWO")
                cs.endText()
            }

            doc.save(sourceFile)
        }
        val originalBytes = sourceFile.readBytes()

        val events = redactionEngine.redactPdf(
            sourcePdfFile = sourceFile,
            sourceUri = null,
            password = null,
            redactionsByPage = mapOf(
                0 to listOf(NormalizedRect(left = 0.08f, top = 0.10f, right = 0.70f, bottom = 0.25f))
            ),
            stripMetadata = true,
            outputFileName = "OmniPDF_Redacted_test.pdf"
        ).toList()

        val success = events.last() as WorkResult.Success
        val outFile = mediaProvider.fileFor(success.data)
        assertTrue(outFile.exists())
        assertTrue(originalBytes.contentEquals(sourceFile.readBytes()))

        PDDocument.load(outFile, MemoryUsageSetting.setupTempFileOnly()).use { outDoc ->
            assertEquals(2, outDoc.numberOfPages)

            // Page 1 must have zero selectable text (flattening removes text streams completely)
            val page1Text = PDFTextStripper().apply {
                startPage = 1
                endPage = 1
            }.getText(outDoc).trim()
            assertFalse(page1Text.contains("SECRET_PAN_ABCDE1234F"))
            assertEquals("", page1Text)

            // Page 2 remains untouched crisp vector text
            val page2Text = PDFTextStripper().apply {
                startPage = 2
                endPage = 2
            }.getText(outDoc).trim()
            assertTrue(page2Text.contains("PUBLIC_PAGE_TWO"))

            // Hidden metadata must be scrubbed
            val info = outDoc.documentInformation
            assertTrue(info.author.isNullOrEmpty())
            assertTrue(info.creator.isNullOrEmpty())
            assertTrue(info.title.isNullOrEmpty())
            assertTrue(info.subject.isNullOrEmpty())
            assertNull(outDoc.documentCatalog.metadata)
        }

        val workTemp = File(context.cacheDir, "work_temp")
        val remaining = workTemp.walkTopDown()
            .filter { it != workTemp && !(it.isDirectory && it.name == "pdfbox_scratch" && it.list().isNullOrEmpty()) }
            .toList()
        assertTrue("Expected work_temp to be empty, found $remaining", remaining.isEmpty())
    }

    @Test
    fun `redactPdf preserves AES-256 encryption and deeply scrubs unredacted page metadata`() = runTest {
        val sourceFile = File(fixturesDir, "encrypted_redact.pdf")
        val xmpBytes = "<x:xmpmeta xmlns:x=\"adobe:ns:meta/\"></x:xmpmeta>".toByteArray()
        PDDocument().use { doc ->
            doc.documentInformation = PDDocumentInformation().apply {
                author = "Secret Author"
                setCustomMetadataValue("InternalId", "9999")
            }
            doc.documentCatalog.metadata = PDMetadata(doc, ByteArrayInputStream(xmpBytes))
            doc.documentCatalog.cosObject.setItem(COSName.PIECE_INFO, COSDictionary())

            val page1 = PDPage(PDRectangle.A4)
            doc.addPage(page1)
            PDPageContentStream(doc, page1).use { cs ->
                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA_BOLD, 16f)
                cs.newLineAtOffset(72f, 700f)
                cs.showText("SECRET_LINE")
                cs.endText()
            }

            val page2 = PDPage(PDRectangle.A4)
            page2.metadata = PDMetadata(doc, ByteArrayInputStream(xmpBytes))
            page2.cosObject.setItem(COSName.PIECE_INFO, COSDictionary())
            val form = PDFormXObject(doc)
            form.cosObject.setItem(COSName.METADATA, PDMetadata(doc, ByteArrayInputStream(xmpBytes)).cosObject)
            page2.resources = PDResources().apply { put(COSName.getPDFName("UnredactedForm"), form) }
            doc.addPage(page2)

            PdfSecurityEngine.protectDocumentAes256(doc, userPassword = "redact-password")
            doc.save(sourceFile)
        }

        val events = redactionEngine.redactPdf(
            sourcePdfFile = sourceFile,
            sourceUri = null,
            password = "redact-password",
            redactionsByPage = mapOf(
                0 to listOf(NormalizedRect(left = 0.05f, top = 0.10f, right = 0.70f, bottom = 0.25f))
            ),
            stripMetadata = true,
            outputFileName = "OmniPDF_Redacted_enc.pdf"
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
            PDDocument.load(outFile, "wrong-pw", MemoryUsageSetting.setupTempFileOnly()).use {
                fail("Expected InvalidPasswordException with wrong password")
            }
        } catch (_: InvalidPasswordException) {
            // Expected
        }

        PDDocument.load(outFile, "redact-password", MemoryUsageSetting.setupTempFileOnly()).use { outDoc ->
            assertTrue(outDoc.isEncrypted)
            assertEquals(256, outDoc.encryption.length)
            assertTrue(outDoc.documentInformation.metadataKeys.isEmpty())
            assertNull(outDoc.documentCatalog.metadata)
            assertNull(outDoc.documentCatalog.cosObject.getDictionaryObject(COSName.PIECE_INFO))

            val unredactedPage = outDoc.getPage(1)
            assertNull(unredactedPage.metadata)
            assertNull(unredactedPage.cosObject.getDictionaryObject(COSName.PIECE_INFO))
            val xObj = unredactedPage.resources.getXObject(COSName.getPDFName("UnredactedForm")).cosObject
            assertNull(xObj.getDictionaryObject(COSName.METADATA))
        }
    }

    @Test
    fun `redactPdf scratch cleanup preserves concurrent sibling scratch directory`() = runTest {
        val sibling = File(context.cacheDir, "work_temp/pdfbox_scratch/op_other/keep.tmp").apply {
            parentFile?.mkdirs()
            writeText("busy")
        }
        val src = File(fixturesDir, "scratch_iso_redact.pdf")
        PDDocument().use { doc ->
            doc.addPage(PDPage(PDRectangle.A4))
            doc.save(src)
        }
        try {
            val events = redactionEngine.redactPdf(
                sourcePdfFile = src,
                sourceUri = null,
                password = null,
                redactionsByPage = mapOf(0 to listOf(NormalizedRect(0.1f, 0.1f, 0.4f, 0.2f))),
                outputFileName = "iso_redact_out.pdf"
            ).toList()
            assertTrue(events.last() is WorkResult.Success)
            assertTrue("Sibling scratch file must not be deleted by redactionEngine", sibling.exists())
        } finally {
            sibling.parentFile?.deleteRecursively()
        }
    }

    @Test
    fun `RedactionHistoryState handles add remove clearPage undo and redo`() {
        val b1 = RedactionBox(id = "r1", pageIndex = 0, rect = NormalizedRect(0.1f, 0.1f, 0.4f, 0.2f))
        val b2 = RedactionBox(id = "r2", pageIndex = 1, rect = NormalizedRect(0.2f, 0.3f, 0.5f, 0.4f))

        var history = RedactionHistoryState()
            .addBox(b1)
            .addBox(b2)
        assertEquals(2, history.boxes.size)
        assertTrue(history.canUndo)

        history = history.clearPage(0)
        assertEquals(listOf(b2), history.boxes)

        history = history.undo()
        assertEquals(2, history.boxes.size)
        assertTrue(history.canRedo)

        history = history.redo()
        assertEquals(listOf(b2), history.boxes)

        history = history.removeBox("r2")
        assertTrue(history.boxes.isEmpty())
    }

    class RedactTestMediaProvider : ContentProvider() {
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
