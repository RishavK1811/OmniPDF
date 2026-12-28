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
import com.offlinepdf.app.domain.model.PageNumberConfig
import com.offlinepdf.app.domain.model.PageNumberPosition
import com.offlinepdf.app.domain.model.WatermarkConfig
import com.offlinepdf.app.domain.model.WatermarkPosition
import com.offlinepdf.app.domain.model.WorkResult
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDDocumentInformation
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.common.PDMetadata
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.pdmodel.encryption.StandardSecurityHandler
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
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
class SecurityAndOverlayEnginesTest {

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var context: Context
    private lateinit var fileStorageHelper: FileStorageHelper
    private lateinit var securityEngine: PdfSecurityEngine
    private lateinit var overlayEngine: PdfOverlayEngine
    private lateinit var safProvider: SecTestSafProvider
    private lateinit var mediaProvider: SecTestMediaProvider
    private lateinit var fixturesDir: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        PDFBoxResourceLoader.init(context)
        fileStorageHelper = FileStorageHelper(context)
        securityEngine = PdfSecurityEngine(fileStorageHelper, testDispatcher)
        overlayEngine = PdfOverlayEngine(fileStorageHelper, testDispatcher)

        fixturesDir = File(context.filesDir, "sec_overlay_fixtures").apply {
            deleteRecursively()
            mkdirs()
        }

        safProvider = Robolectric.buildContentProvider(SecTestSafProvider::class.java)
            .create(ProviderInfo().apply { authority = SecTestSafProvider.AUTHORITY })
            .get()

        mediaProvider = Robolectric.buildContentProvider(SecTestMediaProvider::class.java)
            .create(ProviderInfo().apply { authority = MediaStore.AUTHORITY })
            .get()
        mediaProvider.backingRoot = File(context.filesDir, "sec_overlay_out").apply {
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
    fun `lockPdf encrypts with AES-256 and unlockPdf removes protection`() = runTest(testDispatcher) {
        val inputUri = createPlainPdfUri("secret_src.pdf", pages = 2)

        val lockEvents = securityEngine.lockPdf(
            pdfUri = inputUri,
            userPassword = "open-password",
            ownerPassword = "owner-password",
            outputFileName = "locked_aes256.pdf"
        ).toList()

        val lockedUri = (lockEvents.last() as WorkResult.Success).data
        val lockedFile = mediaProvider.fileFor(lockedUri)

        try {
            PDDocument.load(lockedFile, MemoryUsageSetting.setupTempFileOnly()).use {
                fail("Expected InvalidPasswordException without password")
            }
        } catch (_: InvalidPasswordException) {
            // Expected
        }

        PDDocument.load(lockedFile, "open-password", MemoryUsageSetting.setupTempFileOnly()).use { doc ->
            assertTrue(doc.isEncrypted)
            assertEquals(256, doc.encryption.length)
            assertEquals(2, doc.numberOfPages)
        }

        val lockedInputUri = safProvider.register("locked_in", "locked_aes256.pdf", lockedFile)
        val wrongUnlock = securityEngine.unlockPdf(
            pdfUri = lockedInputUri,
            password = "wrong-password",
            outputFileName = "fail.pdf"
        ).toList()
        val wrongError = wrongUnlock.last() as WorkResult.Error
        assertTrue(wrongError.message.contains("Incorrect password", ignoreCase = true))

        val unlockEvents = securityEngine.unlockPdf(
            pdfUri = lockedInputUri,
            password = "open-password",
            outputFileName = "unlocked.pdf"
        ).toList()
        val unlockedFile = mediaProvider.fileFor((unlockEvents.last() as WorkResult.Success).data)
        PDDocument.load(unlockedFile, MemoryUsageSetting.setupTempFileOnly()).use { unlockedDoc ->
            assertFalse(unlockedDoc.isEncrypted)
            assertEquals(2, unlockedDoc.numberOfPages)
        }

        val decryptedTemp = securityEngine.decryptToTempFile(lockedInputUri, "open-password")
        assertTrue(decryptedTemp.isSuccess)
        val tempViewFile = decryptedTemp.getOrThrow()
        try {
            assertEquals("work_temp", tempViewFile.parentFile?.name)
            PDDocument.load(tempViewFile, MemoryUsageSetting.setupTempFileOnly()).use { doc ->
                assertFalse(doc.isEncrypted)
                assertEquals(2, doc.numberOfPages)
            }
        } finally {
            tempViewFile.delete()
        }
        assertWorkTempEmpty()
    }

    @Test
    fun `lockPdf rejects blank password and already encrypted PDF`() = runTest(testDispatcher) {
        val plainUri = createPlainPdfUri("plain.pdf", pages = 1)
        val blankEvents = securityEngine.lockPdf(
            pdfUri = plainUri,
            userPassword = "   ",
            outputFileName = "blank.pdf"
        ).toList()
        assertTrue(blankEvents.last() is WorkResult.Error)

        val lockedResult = securityEngine.lockPdf(
            pdfUri = plainUri,
            userPassword = "pw1",
            outputFileName = "first_lock.pdf"
        ).toList()
        val firstLockedUri = safProvider.register(
            "relock",
            "first_lock.pdf",
            mediaProvider.fileFor((lockedResult.last() as WorkResult.Success).data)
        )
        val secondLock = securityEngine.lockPdf(
            pdfUri = firstLockedUri,
            userPassword = "pw2",
            outputFileName = "second_lock.pdf"
        ).toList()
        val error = secondLock.last() as WorkResult.Error
        assertTrue(error.message.contains("already password-protected", ignoreCase = true))
        assertWorkTempEmpty()
    }

    @Test
    fun `stripMetadata clears document information and XMP metadata stream`() = runTest(testDispatcher) {
        val file = File(fixturesDir, "meta_src.pdf")
        PDDocument().use { doc ->
            doc.addPage(PDPage(PDRectangle.A4))
            doc.documentInformation = PDDocumentInformation().apply {
                title = "Confidential Contract"
                author = "Alice"
                subject = "Internal"
                creator = "Editor"
                producer = "Producer"
            }
            val xmpXml = "<x:xmpmeta xmlns:x=\"adobe:ns:meta/\"></x:xmpmeta>".toByteArray()
            doc.documentCatalog.metadata = PDMetadata(doc, ByteArrayInputStream(xmpXml))
            doc.save(file)
        }
        val uri = safProvider.register("meta_src", "meta_src.pdf", file)

        val events = securityEngine.stripMetadata(uri, "stripped.pdf").toList()
        val outFile = mediaProvider.fileFor((events.last() as WorkResult.Success).data)

        PDDocument.load(outFile, MemoryUsageSetting.setupTempFileOnly()).use { cleaned ->
            assertNull(cleaned.documentInformation.title)
            assertNull(cleaned.documentInformation.author)
            assertNull(cleaned.documentInformation.subject)
            assertNull(cleaned.documentCatalog.metadata)
            assertEquals(1, cleaned.numberOfPages)
        }
        assertWorkTempEmpty()
    }

    @Test
    fun `lockPdf with blank ownerPassword generates distinct random owner secret`() = runTest(testDispatcher) {
        val inputUri = createPlainPdfUri("random_owner_src.pdf", pages = 1)

        val lockEvents = securityEngine.lockPdf(
            pdfUri = inputUri,
            userPassword = "user-only-secret",
            ownerPassword = "",
            outputFileName = "random_owner.pdf"
        ).toList()

        val lockedFile = mediaProvider.fileFor((lockEvents.last() as WorkResult.Success).data)
        try {
            PDDocument.load(lockedFile, MemoryUsageSetting.setupTempFileOnly()).use {
                fail("Expected InvalidPasswordException without password")
            }
        } catch (_: InvalidPasswordException) {
            // Expected
        }

        PDDocument.load(lockedFile, "user-only-secret", MemoryUsageSetting.setupTempFileOnly()).use { doc ->
            assertTrue(doc.isEncrypted)
            assertEquals(256, doc.encryption.length)
            val enc = doc.encryption
            val idArray = doc.document.documentID
            val docIdBytes = (idArray?.getObject(0) as? com.tom_roush.pdfbox.cos.COSString)?.bytes ?: ByteArray(0)
            val handler = StandardSecurityHandler()
            val pwBytes = "user-only-secret".toByteArray(Charsets.UTF_8)
            assertFalse(
                "User password must NOT match generated owner password hash",
                handler.isOwnerPassword(
                    pwBytes,
                    enc.userKey,
                    enc.ownerKey,
                    enc.permissions,
                    docIdBytes,
                    enc.revision,
                    enc.length / 8,
                    enc.isEncryptMetaData
                )
            )
            assertTrue(
                "User password must match user password hash",
                handler.isUserPassword(
                    pwBytes,
                    enc.userKey,
                    enc.ownerKey,
                    enc.permissions,
                    docIdBytes,
                    enc.revision,
                    enc.length / 8,
                    enc.isEncryptMetaData
                )
            )
        }

        // Also confirm through PDDocument.load that restricted permissions stay enforced (not owner bypass)
        val restrictedFile = File(fixturesDir, "restricted_random_owner.pdf")
        PDDocument().use { doc ->
            doc.addPage(PDPage(PDRectangle.A4))
            val restricted = AccessPermission().apply { setCanPrint(false) }
            PdfSecurityEngine.protectDocumentAes256(
                document = doc,
                userPassword = "user-only-secret",
                ownerPassword = "",
                accessPermission = restricted
            )
            doc.save(restrictedFile)
        }
        PDDocument.load(restrictedFile, "user-only-secret", MemoryUsageSetting.setupTempFileOnly()).use { doc ->
            assertTrue(doc.isEncrypted)
            assertEquals(256, doc.encryption.length)
            assertFalse(doc.currentAccessPermission.isOwnerPermission)
            assertFalse(doc.currentAccessPermission.canPrint())
        }

        // Random owner password generator must produce distinct 256-bit hex secrets
        val ownerA = PdfSecurityEngine.generateRandomOwnerPassword()
        val ownerB = PdfSecurityEngine.generateRandomOwnerPassword()
        assertEquals(64, ownerA.length)
        assertEquals(64, ownerB.length)
        assertFalse(ownerA == ownerB)
        assertWorkTempEmpty()
    }

    @Test
    fun `stripMetadata deeply scrubs custom Info PieceInfo page XObject Font annotation metadata and cycles`() =
        runTest(testDispatcher) {
            val file = File(fixturesDir, "deep_meta_src.pdf")
            PDDocument().use { doc ->
                val page = PDPage(PDRectangle.A4)
                doc.addPage(page)

                doc.documentInformation = PDDocumentInformation().apply {
                    title = "Secret"
                    setCustomMetadataValue("CustomKey", "CustomVal")
                }
                val xmpBytes = "<x:xmpmeta xmlns:x=\"adobe:ns:meta/\"></x:xmpmeta>".toByteArray()
                doc.documentCatalog.metadata = PDMetadata(doc, ByteArrayInputStream(xmpBytes))
                doc.documentCatalog.cosObject.setItem(COSName.PIECE_INFO, COSDictionary())

                page.metadata = PDMetadata(doc, ByteArrayInputStream(xmpBytes))
                page.cosObject.setItem(COSName.PIECE_INFO, COSDictionary())

                val formA = PDFormXObject(doc)
                formA.cosObject.setItem(COSName.METADATA, PDMetadata(doc, ByteArrayInputStream(xmpBytes)).cosObject)
                val formB = PDFormXObject(doc)
                formB.cosObject.setItem(COSName.METADATA, PDMetadata(doc, ByteArrayInputStream(xmpBytes)).cosObject)
                // Create a cyclic COS reference: formA -> formB -> formA
                formA.resources = PDResources().apply { put(COSName.getPDFName("FB"), formB) }
                formB.resources = PDResources().apply { put(COSName.getPDFName("FA"), formA) }

                page.resources = PDResources().apply {
                    put(COSName.getPDFName("FA"), formA)
                }
                val fontsDict = COSDictionary().apply {
                    setItem(
                        COSName.getPDFName("F1"),
                        COSDictionary().apply {
                            setItem(COSName.TYPE, COSName.FONT)
                            setItem(COSName.SUBTYPE, COSName.TYPE1)
                            setItem(COSName.BASE_FONT, COSName.getPDFName("Helvetica"))
                            setItem(COSName.METADATA, PDMetadata(doc, ByteArrayInputStream(xmpBytes)).cosObject)
                        }
                    )
                }
                page.resources.cosObject.setItem(COSName.FONT, fontsDict)

                val annotDict = COSDictionary().apply {
                    setItem(COSName.TYPE, COSName.ANNOT)
                    setItem(COSName.SUBTYPE, COSName.getPDFName("Text"))
                    setItem(COSName.METADATA, PDMetadata(doc, ByteArrayInputStream(xmpBytes)).cosObject)
                }
                page.cosObject.setItem(COSName.ANNOTS, COSArray().apply { add(annotDict) })

                doc.save(file)
            }
            val uri = safProvider.register("deep_meta_src", "deep_meta_src.pdf", file)

            val events = securityEngine.stripMetadata(uri, "deep_stripped.pdf").toList()
            val outFile = mediaProvider.fileFor((events.last() as WorkResult.Success).data)

            PDDocument.load(outFile, MemoryUsageSetting.setupTempFileOnly()).use { cleaned ->
                assertTrue(cleaned.documentInformation.metadataKeys.isEmpty())
                assertNull(cleaned.documentCatalog.metadata)
                assertNull(cleaned.documentCatalog.cosObject.getDictionaryObject(COSName.PIECE_INFO))

                val page = cleaned.getPage(0)
                assertNull(page.metadata)
                assertNull(page.cosObject.getDictionaryObject(COSName.PIECE_INFO))

                val formADict = page.resources.getXObject(COSName.getPDFName("FA")).cosObject
                assertNull(formADict.getDictionaryObject(COSName.METADATA))
                val formARes = formADict.getDictionaryObject(COSName.RESOURCES) as COSDictionary
                val formBDict = (formARes.getDictionaryObject(COSName.XOBJECT) as COSDictionary)
                    .getDictionaryObject(COSName.getPDFName("FB")) as COSDictionary
                assertNull(formBDict.getDictionaryObject(COSName.METADATA))

                val fonts = page.resources.cosObject.getDictionaryObject(COSName.FONT) as COSDictionary
                val f1 = fonts.getDictionaryObject(COSName.getPDFName("F1")) as COSDictionary
                assertNull(f1.getDictionaryObject(COSName.METADATA))

                val annots = page.cosObject.getDictionaryObject(COSName.ANNOTS) as COSArray
                val annot = annots.getObject(0) as COSDictionary
                assertNull(annot.getDictionaryObject(COSName.METADATA))
            }
            assertWorkTempEmpty()
        }

    @Test
    fun `applyWatermarkAndPageNumbers overlays watermark and page numbers across pages`() = runTest(testDispatcher) {
        val inputUri = createPlainPdfUri("overlay_src.pdf", pages = 3)

        val emptyOverlay = overlayEngine.applyWatermarkAndPageNumbers(
            pdfUri = inputUri,
            watermark = null,
            pageNumbers = null,
            outputFileName = "none.pdf"
        ).toList()
        assertTrue(emptyOverlay.last() is WorkResult.Error)

        val events = overlayEngine.applyWatermarkAndPageNumbers(
            pdfUri = inputUri,
            watermark = WatermarkConfig(
                text = "CONFIDENTIAL",
                opacity = 0.25f,
                fontSize = 44f,
                position = WatermarkPosition.DIAGONAL_CENTER
            ),
            pageNumbers = PageNumberConfig(
                position = PageNumberPosition.BOTTOM_CENTER,
                startNumber = 1,
                includeTotalPages = true
            ),
            outputFileName = "stamped.pdf"
        ).toList()

        assertTrue(events.any { it is WorkResult.Progress })
        val outFile = mediaProvider.fileFor((events.last() as WorkResult.Success).data)
        PDDocument.load(outFile, MemoryUsageSetting.setupTempFileOnly()).use { stamped ->
            assertEquals(3, stamped.numberOfPages)
            for (i in 0 until 3) {
                val streamText = stamped.getPage(i).contents.use { it.readBytes().decodeToString() }
                assertTrue(streamText.contains("CONFIDENTIAL"))
                assertTrue(streamText.contains("${i + 1} / 3"))
            }
        }
        assertWorkTempEmpty()
    }

    @Test
    fun `applyWatermark supports single and TILED_GRID modes on rotated page and skips unselected pages`() = runTest(testDispatcher) {
        val file = File(fixturesDir, "rotated_two_page.pdf")
        PDDocument().use { doc ->
            doc.addPage(PDPage(PDRectangle.A4))
            val rotatedPage = PDPage(PDRectangle.A4).apply {
                rotation = 90
            }
            doc.addPage(rotatedPage)
            doc.save(file)
        }
        val inputUri = safProvider.register("rotated_two_page", "rotated_two_page.pdf", file)

        // Single diagonal center stamp on page 2 (90° rotated) only
        val singleEvents = overlayEngine.applyWatermarkAndPageNumbers(
            pdfUri = inputUri,
            watermark = WatermarkConfig(
                text = "FOR BANK KYC \u2014 19 DEC 2026",
                opacity = 0.30f,
                fontSize = 48f,
                colorArgb = 0xFFD92D20.toInt(),
                position = WatermarkPosition.DIAGONAL_CENTER,
                angleDegrees = -35f,
                pageRangeExpression = "2"
            ),
            pageNumbers = null,
            outputFileName = "single_rotated.pdf"
        ).toList()

        val singleFile = mediaProvider.fileFor((singleEvents.last() as WorkResult.Success).data)
        PDDocument.load(singleFile, MemoryUsageSetting.setupTempFileOnly()).use { doc ->
            assertEquals(2, doc.numberOfPages)
            val page1Stream = doc.getPage(0).contents?.use { it.readBytes().decodeToString() }.orEmpty()
            val page2Stream = doc.getPage(1).contents?.use { it.readBytes().decodeToString() }.orEmpty()
            assertFalse("Expected page 1 to stay untouched", page1Stream.contains("BANK KYC"))
            assertTrue("Expected normalized stamp on page 2", page2Stream.contains("FOR BANK KYC - 19 DEC 2026"))
        }

        // TILED_GRID stamp on page 2 (90° rotated) only
        val tiledEvents = overlayEngine.applyWatermarkAndPageNumbers(
            pdfUri = inputUri,
            watermark = WatermarkConfig(
                text = "SELF ATTESTED",
                opacity = 0.25f,
                fontSize = 28f,
                colorArgb = 0xFF1D4ED8.toInt(),
                position = WatermarkPosition.TILED_GRID,
                angleDegrees = -45f,
                pageRangeExpression = "2"
            ),
            pageNumbers = null,
            outputFileName = "tiled_rotated.pdf"
        ).toList()

        val tiledFile = mediaProvider.fileFor((tiledEvents.last() as WorkResult.Success).data)
        PDDocument.load(tiledFile, MemoryUsageSetting.setupTempFileOnly()).use { doc ->
            assertEquals(2, doc.numberOfPages)
            val page1Stream = doc.getPage(0).contents?.use { it.readBytes().decodeToString() }.orEmpty()
            val page2Stream = doc.getPage(1).contents?.use { it.readBytes().decodeToString() }.orEmpty()
            assertFalse("Expected page 1 to stay untouched", page1Stream.contains("SELF ATTESTED"))
            val occurrences = page2Stream.split("SELF ATTESTED").size - 1
            assertTrue("Expected multiple tiled occurrences on page 2, found $occurrences", occurrences >= 3)
        }
        assertWorkTempEmpty()
    }

    private fun createPlainPdfUri(name: String, pages: Int): Uri {
        val file = File(fixturesDir, name)
        PDDocument().use { doc ->
            repeat(pages) {
                doc.addPage(PDPage(PDRectangle.A4))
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

    class SecTestSafProvider : ContentProvider() {
        companion object {
            const val AUTHORITY = "com.offlinepdf.app.test.sec.saf"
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

    class SecTestMediaProvider : ContentProvider() {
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
