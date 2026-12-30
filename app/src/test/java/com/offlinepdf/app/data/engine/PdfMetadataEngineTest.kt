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
import androidx.core.net.toUri
import androidx.test.core.app.ApplicationProvider
import com.offlinepdf.app.data.repository.FileStorageHelper
import com.offlinepdf.app.domain.model.WorkResult
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.cos.COSArray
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
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PdfMetadataEngineTest {

    companion object {
        @JvmStatic
        @BeforeClass
        fun ensureNativeLoadedInSystemClassLoader() {
            runCatching {
                val cls = ClassLoader.getSystemClassLoader()
                    .loadClass("com.offlinepdf.app.data.engine.NativePdfMetaBridge")
                cls.getMethod("isAvailable").invoke(cls.getField("INSTANCE").get(null))
            }
        }
    }

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var context: Context
    private lateinit var fileStorageHelper: FileStorageHelper
    private lateinit var metadataEngine: PdfMetadataEngine
    private lateinit var safProvider: MetaTestSafProvider
    private lateinit var mediaProvider: MetaTestMediaProvider
    private lateinit var fixturesDir: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        PDFBoxResourceLoader.init(context)
        fileStorageHelper = FileStorageHelper(context)
        metadataEngine = PdfMetadataEngine(fileStorageHelper)

        fixturesDir = File(context.filesDir, "meta_insp_fixtures").apply {
            deleteRecursively()
            mkdirs()
        }

        safProvider = Robolectric.buildContentProvider(MetaTestSafProvider::class.java)
            .create(ProviderInfo().apply { authority = MetaTestSafProvider.AUTHORITY })
            .get()

        mediaProvider = Robolectric.buildContentProvider(MetaTestMediaProvider::class.java)
            .create(ProviderInfo().apply { authority = MediaStore.AUTHORITY })
            .get()
        mediaProvider.backingRoot = File(context.filesDir, "meta_insp_out").apply {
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
    fun `inspectMetadata detects all fields and scrubMetadata wipes metadata while keeping vector text`() =
        runTest(testDispatcher) {
            val sourceFile = File(fixturesDir, "rich_meta.pdf")
            PDDocument().use { doc ->
                val page = PDPage(PDRectangle.A4)
                doc.addPage(page)

                PDPageContentStream(doc, page).use { cs ->
                    cs.beginText()
                    cs.setFont(PDType1Font.HELVETICA, 14f)
                    cs.newLineAtOffset(72f, 720f)
                    cs.showText("KEEP_VECTOR_TEXT")
                    cs.endText()
                }

                doc.documentInformation = PDDocumentInformation().apply {
                    title = "Q4 Report"
                    author = "Jane Doe"
                    subject = "Confidential Summary"
                    keywords = "kyc, finance"
                    creator = "OmniEditor"
                    producer = "AcmePDF 3.0"
                    setCustomMetadataValue("InternalRef", "SECRET-42")
                }

                val xmpBytes = "<x:xmpmeta xmlns:x=\"adobe:ns:meta/\"></x:xmpmeta>".toByteArray()
                doc.documentCatalog.metadata = PDMetadata(doc, ByteArrayInputStream(xmpBytes))
                doc.save(sourceFile)
            }

            val inputUri = safProvider.register("rich_meta", "rich_meta.pdf", sourceFile)

            // 1. Inspect detects all standard/custom fields and XMP stream
            val initialResult = metadataEngine.inspectMetadata(inputUri)
            assertTrue(initialResult is MetadataInspectResult.Success)
            val report = (initialResult as MetadataInspectResult.Success).report
            assertEquals("Q4 Report", report.title)
            assertEquals("Jane Doe", report.author)
            assertEquals("Confidential Summary", report.subject)
            assertEquals("kyc, finance", report.keywords)
            assertEquals("OmniEditor", report.creator)
            assertEquals("AcmePDF 3.0", report.producer)
            assertEquals("SECRET-42", report.customFields["InternalRef"])
            assertTrue(report.hasXmpMetadata)
            assertTrue(report.hasSensitiveMetadata)
            assertWorkTempEmpty()

            // 2. Scrub metadata
            val wipeEvents = metadataEngine.scrubMetadata(
                uri = inputUri,
                outputFileName = "OmniPDF_CleanMetadata_Test.pdf"
            ).toList()
            assertTrue(wipeEvents.any { it is WorkResult.Progress })
            val cleanUri = (wipeEvents.last() as WorkResult.Success).data
            val cleanFile = mediaProvider.fileFor(cleanUri)

            // 3. Re-inspect output PDF via SAF wrapper
            val cleanInputUri = safProvider.register("clean_meta", "OmniPDF_CleanMetadata_Test.pdf", cleanFile)
            val cleanInspect = metadataEngine.inspectMetadata(cleanInputUri)
            assertTrue(cleanInspect is MetadataInspectResult.Success)
            val cleanReport = (cleanInspect as MetadataInspectResult.Success).report
            assertNull(cleanReport.title)
            assertNull(cleanReport.author)
            assertNull(cleanReport.subject)
            assertNull(cleanReport.keywords)
            assertNull(cleanReport.creator)
            assertNull(cleanReport.producer)
            assertTrue(cleanReport.customFields.isEmpty())
            assertFalse(cleanReport.hasXmpMetadata)
            assertFalse(cleanReport.hasSensitiveMetadata)

            // 4. Verify vector text was preserved (no flattening)
            PDDocument.load(cleanFile, MemoryUsageSetting.setupTempFileOnly()).use { doc ->
                assertEquals(1, doc.numberOfPages)
                val extracted = PDFTextStripper().getText(doc)
                assertTrue(
                    "Expected vector text to be preserved, got: $extracted",
                    extracted.contains("KEEP_VECTOR_TEXT")
                )
            }

            // 5. Verify temp cache cleaned up
            assertWorkTempEmpty()
        }

    @Test
    fun `scrubMetadata deeply strips nested metadata and preserves AES-256 encryption`() =
        runTest(testDispatcher) {
            val sourceFile = File(fixturesDir, "encrypted_meta.pdf")
            val xmpBytes = "<x:xmpmeta xmlns:x=\"adobe:ns:meta/\"></x:xmpmeta>".toByteArray()
            PDDocument().use { doc ->
                val page = PDPage(PDRectangle.A4)
                doc.addPage(page)

                doc.documentInformation = PDDocumentInformation().apply {
                    author = "Hidden Author"
                    setCustomMetadataValue("SecretTag", "TOP-SECRET")
                }
                doc.documentCatalog.metadata = PDMetadata(doc, ByteArrayInputStream(xmpBytes))
                doc.documentCatalog.cosObject.setItem(COSName.PIECE_INFO, COSDictionary())

                page.metadata = PDMetadata(doc, ByteArrayInputStream(xmpBytes))
                page.cosObject.setItem(COSName.PIECE_INFO, COSDictionary())

                val form = PDFormXObject(doc)
                form.cosObject.setItem(COSName.METADATA, PDMetadata(doc, ByteArrayInputStream(xmpBytes)).cosObject)
                page.resources = PDResources().apply { put(COSName.getPDFName("Fm1"), form) }

                val annot = COSDictionary().apply {
                    setItem(COSName.TYPE, COSName.ANNOT)
                    setItem(COSName.SUBTYPE, COSName.getPDFName("Text"))
                    setItem(COSName.METADATA, PDMetadata(doc, ByteArrayInputStream(xmpBytes)).cosObject)
                }
                page.cosObject.setItem(COSName.ANNOTS, COSArray().apply { add(annot) })

                PdfSecurityEngine.protectDocumentAes256(doc, userPassword = "meta-password")
                doc.save(sourceFile)
            }

            val inputUri = safProvider.register("enc_meta", "encrypted_meta.pdf", sourceFile)
            val wipeEvents = metadataEngine.scrubMetadata(
                uri = inputUri,
                password = "meta-password",
                outputFileName = "OmniPDF_CleanEncrypted.pdf"
            ).toList()
            val cleanFile = mediaProvider.fileFor((wipeEvents.last() as WorkResult.Success).data)

            try {
                PDDocument.load(cleanFile, MemoryUsageSetting.setupTempFileOnly()).use {
                    fail("Expected InvalidPasswordException without password")
                }
            } catch (_: InvalidPasswordException) {
                // Expected
            }
            try {
                PDDocument.load(cleanFile, "wrong-password", MemoryUsageSetting.setupTempFileOnly()).use {
                    fail("Expected InvalidPasswordException with wrong password")
                }
            } catch (_: InvalidPasswordException) {
                // Expected
            }

            PDDocument.load(cleanFile, "meta-password", MemoryUsageSetting.setupTempFileOnly()).use { doc ->
                assertTrue(doc.isEncrypted)
                assertEquals(256, doc.encryption.length)
                assertTrue(doc.documentInformation.metadataKeys.isEmpty())
                assertNull(doc.documentCatalog.metadata)
                assertNull(doc.documentCatalog.cosObject.getDictionaryObject(COSName.PIECE_INFO))

                val page = doc.getPage(0)
                assertNull(page.metadata)
                assertNull(page.cosObject.getDictionaryObject(COSName.PIECE_INFO))
                val xObjDict = page.resources.getXObject(COSName.getPDFName("Fm1")).cosObject
                assertNull(xObjDict.getDictionaryObject(COSName.METADATA))
                val annots = page.cosObject.getDictionaryObject(COSName.ANNOTS) as COSArray
                assertNull((annots.getObject(0) as COSDictionary).getDictionaryObject(COSName.METADATA))
            }
            assertWorkTempEmpty()
        }

    @Test
    fun `rust metadata read write scrub match PDFBox with Unicode Hindi UTF-16BE, AES-256 fallback, and corrupt handling`() =
        runTest(testDispatcher) {
            val sysBridge = runCatching {
                ClassLoader.getSystemClassLoader()
                    .loadClass("com.offlinepdf.app.data.engine.NativePdfMetaBridge")
            }.getOrNull()?.takeIf { cls ->
                cls.getMethod("isAvailable").invoke(cls.getField("INSTANCE").get(null)) == true
            }
            val direct = sysBridge == null && PdfMetadataEngine.isRustBackendAvailable()
            assertTrue("Expected Rust metadata backend available on host JVM", direct || sysBridge != null)

            fun rustReadRaw(path: String): ByteArray? = if (direct) {
                NativePdfMetaBridge.nativeReadMetadata(path)
            } else {
                sysBridge!!.getMethod("nativeReadMetadata", String::class.java)
                    .invoke(null, path) as ByteArray?
            }

            fun rustWrite(inPath: String, outPath: String, keys: Array<String>, vals: Array<String>): String? =
                if (direct) {
                    NativePdfMetaBridge.nativeWriteMetadata(inPath, outPath, keys, vals, 0L)
                } else {
                    sysBridge!!.getMethod(
                        "nativeWriteMetadata",
                        String::class.java,
                        String::class.java,
                        Array<String>::class.java,
                        Array<String>::class.java,
                        Long::class.javaPrimitiveType
                    ).invoke(null, inPath, outPath, keys, vals, 0L) as String?
                }

            fun rustScrub(inPath: String, outPath: String): String? = if (direct) {
                NativePdfMetaBridge.nativeScrubMetadata(inPath, outPath, 0L)
            } else {
                sysBridge!!.getMethod(
                    "nativeScrubMetadata",
                    String::class.java,
                    String::class.java,
                    Long::class.javaPrimitiveType
                ).invoke(null, inPath, outPath, 0L) as String?
            }

            val sourceFile = File(fixturesDir, "unicode_meta.pdf")
            val xmpBytes = "<x:xmpmeta xmlns:x=\"adobe:ns:meta/\">SECRET_XMP_TOKEN</x:xmpmeta>".toByteArray()
            PDDocument().use { doc ->
                val page = PDPage(PDRectangle.A4)
                doc.addPage(page)
                PDPageContentStream(doc, page).use { cs ->
                    cs.beginText()
                    cs.setFont(PDType1Font.HELVETICA, 12f)
                    cs.newLineAtOffset(48f, 760f)
                    cs.showText("VECTOR_KEEP_UNICODE")
                    cs.endText()
                }
                doc.documentInformation = PDDocumentInformation().apply {
                    title = "OmniPDF रिपोर्ट"
                    author = "ऋषभ कुमार"
                    subject = "Privacy Check"
                    keywords = "rust, offline, hindi"
                    creator = "OmniCreator"
                    producer = "OmniProducer"
                    setCustomMetadataValue("Dept", "सुरक्षा-42")
                }
                doc.documentCatalog.metadata = PDMetadata(doc, ByteArrayInputStream(xmpBytes))
                doc.save(sourceFile)
            }

            // 1. Read parity: Rust vs PDFBox
            val decoded = NativePdfMetaBridge.decodeMetadataResponse(rustReadRaw(sourceFile.absolutePath))
            assertTrue("Expected Ok metadata decode, got $decoded", decoded is NativePdfMetaBridge.ReadMetadataResponse.Ok)
            val rsData = (decoded as NativePdfMetaBridge.ReadMetadataResponse.Ok).data
            val ktResult = metadataEngine.inspectMetadataPdfBox(sourceFile, sourceFile.name, sourceFile.length())
            val ktReport = (ktResult as MetadataInspectResult.Success).report
            assertEquals(ktReport.title, rsData.title)
            assertEquals(ktReport.author, rsData.author)
            assertEquals(ktReport.subject, rsData.subject)
            assertEquals(ktReport.keywords, rsData.keywords)
            assertEquals(ktReport.creator, rsData.creator)
            assertEquals(ktReport.producer, rsData.producer)
            assertEquals(ktReport.customFields, rsData.customFields)
            assertEquals(ktReport.pageCount, rsData.pageCount)
            assertEquals(ktReport.hasXmpMetadata, rsData.hasXmpMetadata)

            // 2. Write parity: Rust writes UTF-16BE Hindi + clears Subject; PDFBox reloads & verifies
            val writtenFile = File(fixturesDir, "written_meta.pdf")
            assertEquals(
                null,
                rustWrite(
                    sourceFile.absolutePath,
                    writtenFile.absolutePath,
                    arrayOf("Title", "Subject", "Dept"),
                    arrayOf("नया शीर्षक 2026", "", "UpdatedDept")
                )
            )
            PDDocument.load(writtenFile, MemoryUsageSetting.setupTempFileOnly()).use { doc ->
                assertEquals("नया शीर्षक 2026", doc.documentInformation.title)
                assertNull(doc.documentInformation.subject)
                assertEquals("ऋषभ कुमार", doc.documentInformation.author)
                assertEquals("UpdatedDept", doc.documentInformation.getCustomMetadataValue("Dept"))
                assertNull(doc.documentCatalog.metadata)
            }

            // 3. Scrub parity: Rust wipes /Info + XMP; PDFBox verifies empty fields & preserved vector text
            val scrubbedFile = File(fixturesDir, "scrubbed_meta.pdf")
            assertEquals(null, rustScrub(sourceFile.absolutePath, scrubbedFile.absolutePath))
            PDDocument.load(scrubbedFile, MemoryUsageSetting.setupTempFileOnly()).use { doc ->
                assertEquals(1, doc.numberOfPages)
                assertNull(doc.documentInformation.title)
                assertNull(doc.documentInformation.author)
                assertTrue(doc.documentInformation.metadataKeys.isEmpty())
                assertNull(doc.documentCatalog.metadata)
                assertTrue(PDFTextStripper().getText(doc).contains("VECTOR_KEEP_UNICODE"))
            }
            assertFalse(scrubbedFile.readText(Charsets.ISO_8859_1).contains("SECRET_XMP_TOKEN"))

            // 4. AES-256 encrypted PDF triggers FallbackUnsupported and succeeds via PDFBox fallback
            val encFile = File(fixturesDir, "aes256_meta.pdf")
            PDDocument().use { doc ->
                doc.addPage(PDPage(PDRectangle.A4))
                doc.documentInformation = PDDocumentInformation().apply { title = "LockedTitle" }
                PdfSecurityEngine.protectDocumentAes256(doc, userPassword = "pw")
                doc.save(encFile)
            }
            assertTrue(
                NativePdfMetaBridge.decodeMetadataResponse(rustReadRaw(encFile.absolutePath))
                    is NativePdfMetaBridge.ReadMetadataResponse.Fallback
            )
            assertEquals("FALLBACK", rustScrub(encFile.absolutePath, File(fixturesDir, "enc_out.pdf").absolutePath))
            val encUri = safProvider.register("aes256_meta", "aes256_meta.pdf", encFile)
            assertTrue(metadataEngine.inspectMetadata(encUri) is MetadataInspectResult.PasswordRequired)
            val unlocked = metadataEngine.inspectMetadata(encUri, password = "pw") as MetadataInspectResult.Success
            assertEquals("LockedTitle", unlocked.report.title)

            // 5. Corrupt PDF fails cleanly with zero leftover temp files
            val corruptFile = File(fixturesDir, "corrupt_meta.pdf").apply { writeText("not a pdf") }
            assertTrue(
                NativePdfMetaBridge.decodeMetadataResponse(rustReadRaw(corruptFile.absolutePath))
                    is NativePdfMetaBridge.ReadMetadataResponse.Error
            )
            val corruptUri = safProvider.register("corrupt_meta", "corrupt_meta.pdf", corruptFile)
            assertTrue(metadataEngine.inspectMetadata(corruptUri) is MetadataInspectResult.Error)
            assertWorkTempEmpty()
        }

    private fun assertWorkTempEmpty() {
        val workTemp = File(context.cacheDir, "work_temp")
        val remaining = workTemp.walkTopDown()
            .filter { it != workTemp && !(it.isDirectory && it.name == "pdfbox_scratch" && it.list().isNullOrEmpty()) }
            .toList()
        assertTrue("Expected work_temp to be empty, found $remaining", remaining.isEmpty())
    }

    class MetaTestSafProvider : ContentProvider() {
        companion object {
            const val AUTHORITY = "com.offlinepdf.app.test.metainsp.saf"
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

    class MetaTestMediaProvider : ContentProvider() {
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
