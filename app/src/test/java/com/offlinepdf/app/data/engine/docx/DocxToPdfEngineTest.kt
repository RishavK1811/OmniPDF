package com.offlinepdf.app.data.engine.docx

import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.test.core.app.ApplicationProvider
import com.offlinepdf.app.data.repository.FileStorageHelper
import com.offlinepdf.app.domain.model.WorkResult
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DocxToPdfEngineTest {

    @Test
    fun `computeInSampleSize scales tall images by height not only width`() {
        val sampleSize = DocxToPdfEngine.computeInSampleSize(
            rawWidth = 500,
            rawHeight = 10_000,
            maxEdge = DocxSecurityLimits.MAX_IMAGE_DECODE_WIDTH_PX
        )
        assertEquals(8, sampleSize)

        val wideSampleSize = DocxToPdfEngine.computeInSampleSize(
            rawWidth = 10_000,
            rawHeight = 500,
            maxEdge = DocxSecurityLimits.MAX_IMAGE_DECODE_WIDTH_PX
        )
        assertEquals(8, wideSampleSize)
    }

    @Test
    fun `decodeSampledBitmap downscales tall PNG to max edge and rejects oversized dimensions`() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val engine = DocxToPdfEngine(
            context = context,
            fileStorageHelper = FileStorageHelper(context),
            ioDispatcher = StandardTestDispatcher()
        )

        val tallBitmap = Bitmap.createBitmap(100, 2600, Bitmap.Config.ARGB_8888)
        val tallPngBytes = ByteArrayOutputStream().use { out ->
            tallBitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            tallBitmap.recycle()
            out.toByteArray()
        }

        val decoded = engine.decodeSampledBitmap(tallPngBytes)
        assertNotNull(decoded)
        try {
            assertTrue(
                "Expected height <= ${DocxSecurityLimits.MAX_IMAGE_DECODE_WIDTH_PX}, got ${decoded!!.height}",
                decoded.height <= DocxSecurityLimits.MAX_IMAGE_DECODE_WIDTH_PX
            )
            assertTrue(decoded.width in 1..DocxSecurityLimits.MAX_IMAGE_DECODE_WIDTH_PX)
        } finally {
            decoded?.recycle()
        }

        // Minimal PNG header claiming 20,000 x 20,000 pixels must be rejected before decode
        val bombPng = byteArrayOf(
            0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
            0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
            0x00, 0x00, 0x4E, 0x20, // width = 20000
            0x00, 0x00, 0x4E, 0x20, // height = 20000
            0x08, 0x02, 0x00, 0x00, 0x00,
            0x00, 0x00, 0x00, 0x00
        )
        assertNull(engine.decodeSampledBitmap(bombPng))
    }

    @Test
    fun `convertDocxToPdf extracts embedded PNG via Rust and cleans up temp media directory`() = runTest {
        val context: Context = ApplicationProvider.getApplicationContext()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val saf = Robolectric.buildContentProvider(DocxSafProvider::class.java)
            .create(ProviderInfo().apply { authority = DocxSafProvider.AUTHORITY })
            .get()
        val media = Robolectric.buildContentProvider(DocxMediaProvider::class.java)
            .create(ProviderInfo().apply { authority = MediaStore.AUTHORITY })
            .get()
        val outRoot = File(context.filesDir, "docx_engine_out").apply {
            deleteRecursively()
            mkdirs()
        }
        media.backingRoot = outRoot
        val fixturesDir = File(context.filesDir, "docx_engine_fixtures").apply {
            deleteRecursively()
            mkdirs()
        }
        val helper = FileStorageHelper(context)
        try {
            val bmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
            val pngBytes = ByteArrayOutputStream().use { out ->
                bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
                bmp.recycle()
                out.toByteArray()
            }
            val relsXml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                  <Relationship Id="rId1" Type="image" Target="media/img.png"/>
                </Relationships>
            """.trimIndent()
            val docXml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"
                            xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
                            xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"
                            xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
                  <w:body>
                    <w:p><w:r><w:t>Hello नमस्ते ₹100</w:t></w:r></w:p>
                    <w:p>
                      <w:r>
                        <w:drawing>
                          <wp:inline>
                            <wp:extent cx="635000" cy="635000"/>
                            <a:graphic><a:graphicData><pic:pic xmlns:pic="http://schemas.openxmlformats.org/drawingml/2006/picture">
                              <pic:blipFill><a:blip r:embed="rId1"/></pic:blipFill>
                            </pic:pic></a:graphicData></a:graphic>
                          </wp:inline>
                        </w:drawing>
                      </w:r>
                    </w:p>
                  </w:body>
                </w:document>
            """.trimIndent()
            val docxFile = File(fixturesDir, "sample.docx")
            ZipOutputStream(docxFile.outputStream()).use { zip ->
                listOf(
                    "word/_rels/document.xml.rels" to relsXml.toByteArray(Charsets.UTF_8),
                    "word/document.xml" to docXml.toByteArray(Charsets.UTF_8),
                    "word/media/img.png" to pngBytes
                ).forEach { (name, bytes) ->
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(bytes)
                    zip.closeEntry()
                }
            }
            val uri = saf.register("sample", "sample.docx", docxFile)
            val engine = DocxToPdfEngine(context, helper, dispatcher)
            val events = engine.convertDocxToPdf(uri, "SampleOut").toList()
            assertTrue(
                "Expected post-parse progress event, got $events",
                events.any { it is WorkResult.Progress && it.percent == 25 }
            )
            assertTrue("Expected Rust backend used", DocxParser.lastParseUsedRust)
            val terminal = events.last()
            val robolectricPdfUnavailable = terminal is WorkResult.Error &&
                terminal.throwable is IllegalStateException &&
                terminal.message == "document is closed!"
            assertTrue(
                "Expected Success (or Robolectric PdfDocument shadow limitation), got $events",
                terminal is WorkResult.Success || robolectricPdfUnavailable
            )

            val workTemp = File(context.cacheDir, "work_temp")
            val leftoverDocxArtifacts = workTemp.listFiles()
                ?.filter { it.name.startsWith("docx_") }
                .orEmpty()
            assertTrue("Expected no leftover docx_* temp files, found $leftoverDocxArtifacts", leftoverDocxArtifacts.isEmpty())
        } finally {
            helper.clearTempCache()
            fixturesDir.deleteRecursively()
            outRoot.deleteRecursively()
        }
    }

    class DocxSafProvider : ContentProvider() {
        companion object {
            const val AUTHORITY = "com.offlinepdf.app.test.docx.saf"
        }

        private val files = mutableMapOf<String, Pair<String, File>>()

        fun register(id: String, name: String, file: File): Uri {
            files[id] = name to file
            return Uri.Builder().scheme("content").authority(AUTHORITY).appendPath(id).build()
        }

        override fun onCreate(): Boolean = true
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? {
            val (name, file) = files[uri.lastPathSegment] ?: return null
            return MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)).apply {
                addRow(arrayOf<Any?>(name, file.length()))
            }
        }
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            val (_, file) = files[uri.lastPathSegment] ?: throw IOException("Missing $uri")
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        }
        override fun getType(uri: Uri): String? = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
    }

    class DocxMediaProvider : ContentProvider() {
        lateinit var backingRoot: File
        private var nextId = 1L
        private val files = mutableMapOf<Long, File>()

        override fun onCreate(): Boolean = true
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor =
            MatrixCursor(arrayOf(MediaStore.MediaColumns.DISPLAY_NAME))
        override fun insert(uri: Uri, values: ContentValues?): Uri {
            val id = nextId++
            val name = values?.getAsString(MediaStore.MediaColumns.DISPLAY_NAME) ?: "out_$id.pdf"
            val file = File(backingRoot, name).apply { parentFile?.mkdirs(); createNewFile() }
            files[id] = file
            return ContentUris.withAppendedId(uri, id)
        }
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            val file = files.getValue(ContentUris.parseId(uri))
            val pfdMode = if (mode.contains("w")) {
                ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE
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
