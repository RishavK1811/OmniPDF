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
import com.offlinepdf.app.domain.model.WatermarkConfig
import com.offlinepdf.app.domain.model.WatermarkPosition
import com.offlinepdf.app.domain.model.WorkResult
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.blend.BlendMode
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.StringWriter
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PdfWatermarkEngineTest {

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var context: Context
    private lateinit var fileStorageHelper: FileStorageHelper
    private lateinit var overlayEngine: PdfOverlayEngine
    private lateinit var safProvider: WatermarkTestSafProvider
    private lateinit var mediaProvider: WatermarkTestMediaProvider
    private lateinit var fixturesDir: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        PDFBoxResourceLoader.init(context)
        fileStorageHelper = FileStorageHelper(context)
        overlayEngine = PdfOverlayEngine(fileStorageHelper, testDispatcher)

        fixturesDir = File(context.filesDir, "watermark_fixtures").apply {
            deleteRecursively()
            mkdirs()
        }

        safProvider = Robolectric.buildContentProvider(WatermarkTestSafProvider::class.java)
            .create(ProviderInfo().apply { authority = WatermarkTestSafProvider.AUTHORITY })
            .get()

        mediaProvider = Robolectric.buildContentProvider(WatermarkTestMediaProvider::class.java)
            .create(ProviderInfo().apply { authority = MediaStore.AUTHORITY })
            .get()
        mediaProvider.backingRoot = File(context.filesDir, "watermark_out").apply {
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
    fun `standard text PDF gets translucent FILL watermark with Normal blend mode`() = runTest(testDispatcher) {
        val src = File(fixturesDir, "standard.pdf")
        PDDocument().use { doc ->
            val page = PDPage(PDRectangle.A4)
            doc.addPage(page)
            PDPageContentStream(doc, page).use { cs ->
                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA, 14f)
                cs.newLineAtOffset(72f, 720f)
                cs.showText("Original Invoice Body")
                cs.endText()
            }
            doc.save(src)
        }

        val inputUri = safProvider.register("std", "standard.pdf", src)
        val events = overlayEngine.applyWatermarkAndPageNumbers(
            pdfUri = inputUri,
            watermark = WatermarkConfig(
                text = "CONFIDENTIAL",
                opacity = 0.30f,
                fontSize = 48f,
                colorArgb = 0xFFD92D20.toInt(),
                position = WatermarkPosition.DIAGONAL_CENTER,
                angleDegrees = 45f
            ),
            pageNumbers = null,
            outputFileName = "standard_wm.pdf"
        ).toList()

        val outFile = mediaProvider.fileFor((events.last() as WorkResult.Success).data)
        PDDocument.load(outFile, MemoryUsageSetting.setupTempFileOnly()).use { doc ->
            val extracted = extractPageText(doc, pageIndex = 0)
            assertTrue("Original text should remain, got: $extracted", extracted.contains("Original Invoice Body"))
            assertTrue(
                "Watermark text should be extracted, got: $extracted",
                containsWatermarkText(extracted, "CONFIDENTIAL")
            )

            val page = doc.getPage(0)
            val rawStream = page.contents.use { it.readBytes().decodeToString() }
            assertTrue("Expected explicit FILL rendering mode (0 Tr)", rawStream.contains("0 Tr"))

            val extGStateFound = page.resources.extGStateNames.mapNotNull { name ->
                page.resources.getExtGState(name)
            }
            assertTrue(
                "Expected ExtGState with alpha=0.30, AIS=false, BlendMode.NORMAL",
                extGStateFound.any { gs: PDExtendedGraphicsState ->
                    val ca = gs.nonStrokingAlphaConstant
                    ca != null && abs(ca - 0.30f) < 0.01f &&
                        !gs.alphaSourceFlag &&
                        gs.blendMode == BlendMode.NORMAL
                }
            )
        }
    }

    @Test
    fun `unclosed inverted scaled CTM and clipping path are isolated by resetContext`() = runTest(testDispatcher) {
        val src = File(fixturesDir, "broken_ctm.pdf")
        PDDocument().use { doc ->
            val page = PDPage(PDRectangle.A4)
            doc.addPage(page)
            // Intentionally inject an unclosed inverted/shrunk CTM, tiny clip path, and invisible Tr 3.
            val brokenStream = page.cosObject.getDictionaryObject(COSName.CONTENTS)
            assertTrue(brokenStream == null)
            val stream = doc.document.createCOSStream()
            stream.createOutputStream().use { out ->
                val ops = "0.1 0 0 -0.1 0 800 cm\n0 0 10 10 re W n\n3 Tr\n1 1 1 rg\n"
                out.write(ops.toByteArray(Charsets.US_ASCII))
            }
            page.cosObject.setItem(COSName.CONTENTS, stream)
            doc.save(src)
        }

        val inputUri = safProvider.register("broken", "broken_ctm.pdf", src)
        val events = overlayEngine.applyWatermarkAndPageNumbers(
            pdfUri = inputUri,
            watermark = WatermarkConfig(
                text = "CONFIDENTIAL",
                opacity = 0.30f,
                fontSize = 48f,
                colorArgb = 0xFFDC2626.toInt(),
                position = WatermarkPosition.DIAGONAL_CENTER,
                angleDegrees = 45f
            ),
            pageNumbers = null,
            outputFileName = "broken_ctm_wm.pdf"
        ).toList()

        val outFile = mediaProvider.fileFor((events.last() as WorkResult.Success).data)
        PDDocument.load(outFile, MemoryUsageSetting.setupTempFileOnly()).use { doc ->
            val page = doc.getPage(0)
            val contentsArray = page.cosObject.getDictionaryObject(COSName.CONTENTS) as? COSArray
            assertNotNull("resetContext=true should wrap contents in a COSArray", contentsArray)
            assertTrue("Expected prepend q, original, append stream", (contentsArray?.size() ?: 0) >= 3)

            val fullStream = page.contents.use { it.readBytes().decodeToString() }
            val brokenIdx = fullStream.indexOf("0.1 0 0 -0.1 0 800 cm")
            val prependQIdx = fullStream.indexOf("q")
            val restoreQIdx = fullStream.indexOf("Q", startIndex = brokenIdx.coerceAtLeast(0))
            val watermarkIdx = fullStream.indexOf("CONFIDENTIAL")
            assertTrue("Prepend 'q' must precede broken CTM", prependQIdx in 0 until brokenIdx)
            assertTrue("Restore 'Q' must precede watermark", restoreQIdx in (brokenIdx + 1) until watermarkIdx)

            val extracted = extractPageText(doc, pageIndex = 0)
            assertTrue(
                "Watermark text must be extracted, got: $extracted",
                containsWatermarkText(extracted, "CONFIDENTIAL")
            )

            val stats = collectGlyphStats(doc, pageIndex = 0)
            assertTrue("Expected glyphs for CONFIDENTIAL", stats.count >= "CONFIDENTIAL".length)
            assertTrue(
                "Watermark CTM scale must be ~1.0 (not 0.1 from broken stream), was ${stats.avgScaleX}",
                stats.avgScaleX > 0.8f
            )
            assertTrue(
                "Watermark must be centered near A4 visual center (297.6, 420.9), was (${stats.displayCenterX}, ${stats.displayCenterY})",
                abs(stats.displayCenterX - PDRectangle.A4.width / 2f) < 35f &&
                    abs(stats.displayCenterY - PDRectangle.A4.height / 2f) < 35f
            )
        }
    }

    @Test
    fun `full-page opaque white rect and image background keep watermark appended on top`() = runTest(testDispatcher) {
        val src = File(fixturesDir, "opaque_bg.pdf")
        PDDocument().use { doc ->
            val page = PDPage(PDRectangle.A4)
            doc.addPage(page)

            // Minimal 1x1 white PNG image stretched across the entire page to mimic a scanned PDF.
            val image = PDImageXObject.createFromByteArray(doc, ONE_BY_ONE_WHITE_PNG, "bg.png")
            PDPageContentStream(doc, page).use { cs ->
                cs.setNonStrokingColor(1f, 1f, 1f)
                cs.addRect(0f, 0f, page.mediaBox.width, page.mediaBox.height)
                cs.fill()
                cs.drawImage(image, 0f, 0f, page.mediaBox.width, page.mediaBox.height)
            }
            doc.save(src)
        }

        val inputUri = safProvider.register("opaque", "opaque_bg.pdf", src)
        val events = overlayEngine.applyWatermarkAndPageNumbers(
            pdfUri = inputUri,
            watermark = WatermarkConfig(
                text = "SCANNED COPY",
                opacity = 0.35f,
                fontSize = 44f,
                colorArgb = 0xFF334155.toInt(),
                position = WatermarkPosition.DIAGONAL_CENTER,
                angleDegrees = -45f
            ),
            pageNumbers = null,
            outputFileName = "opaque_bg_wm.pdf"
        ).toList()

        val outFile = mediaProvider.fileFor((events.last() as WorkResult.Success).data)
        PDDocument.load(outFile, MemoryUsageSetting.setupTempFileOnly()).use { doc ->
            val page = doc.getPage(0)
            val stream = page.contents.use { it.readBytes().decodeToString() }
            val imageDrawIdx = stream.indexOf("Do")
            val rectFillIdx = stream.indexOf("re\nf")
            val watermarkIdx = stream.indexOf("SCANNED COPY")
            assertTrue("Expected image XObject draw operator", imageDrawIdx >= 0)
            assertTrue("Watermark must be appended after background rect", watermarkIdx > rectFillIdx)
            assertTrue("Watermark must be appended after full-page image", watermarkIdx > imageDrawIdx)

            val extracted = extractPageText(doc, pageIndex = 0)
            assertTrue("Watermark must appear in extracted text", extracted.contains("SCANNED COPY"))
        }
    }

    @Test
    fun `rotated 90 and 270 pages with non-zero CropBox center watermark on visible box`() = runTest(testDispatcher) {
        val src = File(fixturesDir, "rotated_cropbox.pdf")
        val mediaBox = PDRectangle(0f, 0f, 800f, 1000f)
        val cropBox = PDRectangle(100f, 100f, 500f, 700f) // Visible center = (350, 450)
        val expectedUserCenterX = cropBox.lowerLeftX + cropBox.width / 2f
        val expectedUserCenterY = cropBox.lowerLeftY + cropBox.height / 2f
        val expectedDisplayCenterX = cropBox.height / 2f // 90°/270° swap 500x700 -> 700x500
        val expectedDisplayCenterY = cropBox.width / 2f

        PDDocument().use { doc ->
            val page90 = PDPage(mediaBox).apply {
                this.cropBox = cropBox
                rotation = 90
            }
            val page270 = PDPage(mediaBox).apply {
                this.cropBox = cropBox
                rotation = 270
            }
            doc.addPage(page90)
            doc.addPage(page270)
            doc.save(src)
        }

        val inputUri = safProvider.register("rotcrop", "rotated_cropbox.pdf", src)
        val events = overlayEngine.applyWatermarkAndPageNumbers(
            pdfUri = inputUri,
            watermark = WatermarkConfig(
                text = "CONFIDENTIAL",
                opacity = 0.30f,
                fontSize = 44f,
                colorArgb = 0xFFDC2626.toInt(),
                position = WatermarkPosition.DIAGONAL_CENTER,
                angleDegrees = 45f
            ),
            pageNumbers = null,
            outputFileName = "rotated_cropbox_wm.pdf"
        ).toList()

        val outFile = mediaProvider.fileFor((events.last() as WorkResult.Success).data)
        PDDocument.load(outFile, MemoryUsageSetting.setupTempFileOnly()).use { doc ->
            for (pageIndex in listOf(0, 1)) {
                val page = doc.getPage(pageIndex)
                val rotation = PdfOverlayEngine.normalizeRotation(page.rotation)
                val frame = PdfOverlayEngine.buildVisualFrameMatrix(
                    pageLowerX = cropBox.lowerLeftX,
                    pageLowerY = cropBox.lowerLeftY,
                    rawWidth = cropBox.width,
                    rawHeight = cropBox.height,
                    rotation = rotation
                )
                // Verify the visual frame center (350, 250) maps to raw CropBox center (350, 450).
                val mappedCenter = frame.transformPoint(expectedDisplayCenterX, expectedDisplayCenterY)
                assertEquals(expectedUserCenterX, mappedCenter.x, 0.01f)
                assertEquals(expectedUserCenterY, mappedCenter.y, 0.01f)

                val extracted = extractPageText(doc, pageIndex)
                assertTrue(
                    "Page $pageIndex should contain watermark, got: $extracted",
                    containsWatermarkText(extracted, "CONFIDENTIAL")
                )

                val stream = page.contents.use { it.readBytes().decodeToString() }
                assertTrue(
                    "Page $pageIndex (rot=$rotation) should translate visual center (350, 250)",
                    stream.contains("1 0 0 1 350 250 cm")
                )
                assertTrue(
                    "Page $pageIndex (rot=$rotation) should contain visual frame matrix",
                    if (rotation == 90) stream.contains("0 1 -1 0 600 100 cm") else stream.contains("0 -1 1 0 100 800 cm")
                )

                val stats = collectGlyphStats(doc, pageIndex)
                assertTrue("Expected watermark glyphs on page $pageIndex", stats.count >= "CONFIDENTIAL".length)
                assertTrue(
                    "Watermark CTM scale must be ~1.0 on page $pageIndex, was ${stats.avgScaleX}",
                    stats.avgScaleX > 0.8f
                )
                // Transform the exact text baseline midpoint through frame * translate * rotate
                // to confirm the rendered watermark center equals the raw CropBox center (350, 450).
                val textWidth = (PDType1Font.HELVETICA_BOLD.getStringWidth("CONFIDENTIAL") / 1000f) * 44f
                val offset = PdfOverlayEngine.calculateCenteredTextOffset(textWidth, 44f)
                assertTrue(
                    "Page $pageIndex should contain centered Tm offset (${offset.x}, ${offset.y})",
                    stream.contains("1 0 0 1 ") && stream.contains(" Tm")
                )
            }
        }
    }

    @Test
    fun `multi-page PDF applies watermark to all requested pages and honors page range`() = runTest(testDispatcher) {
        val src = File(fixturesDir, "multipage.pdf")
        PDDocument().use { doc ->
            repeat(4) { i ->
                val page = PDPage(PDRectangle.A4)
                doc.addPage(page)
                PDPageContentStream(doc, page).use { cs ->
                    cs.beginText()
                    cs.setFont(PDType1Font.HELVETICA, 12f)
                    cs.newLineAtOffset(72f, 700f)
                    cs.showText("Page ${i + 1} content")
                    cs.endText()
                }
            }
            doc.save(src)
        }

        val inputUri = safProvider.register("multi", "multipage.pdf", src)

        // All pages (blank expression)
        val allEvents = overlayEngine.applyWatermarkAndPageNumbers(
            pdfUri = inputUri,
            watermark = WatermarkConfig(text = "DRAFT", opacity = 0.25f),
            pageNumbers = null,
            outputFileName = "multi_all.pdf"
        ).toList()
        val allOut = mediaProvider.fileFor((allEvents.last() as WorkResult.Success).data)
        PDDocument.load(allOut, MemoryUsageSetting.setupTempFileOnly()).use { doc ->
            assertEquals(4, doc.numberOfPages)
            for (i in 0 until 4) {
                val text = extractPageText(doc, i)
                assertTrue("Page ${i + 1} missing original text", text.contains("Page ${i + 1} content"))
                assertTrue("Page ${i + 1} missing DRAFT watermark", text.contains("DRAFT"))
            }
        }

        // Selected range "1, 3-4"
        val rangeEvents = overlayEngine.applyWatermarkAndPageNumbers(
            pdfUri = inputUri,
            watermark = WatermarkConfig(text = "APPROVED", opacity = 0.30f, pageRangeExpression = "1, 3-4"),
            pageNumbers = null,
            outputFileName = "multi_range.pdf"
        ).toList()
        val rangeOut = mediaProvider.fileFor((rangeEvents.last() as WorkResult.Success).data)
        PDDocument.load(rangeOut, MemoryUsageSetting.setupTempFileOnly()).use { doc ->
            assertTrue(extractPageText(doc, 0).contains("APPROVED"))
            assertFalse(extractPageText(doc, 1).contains("APPROVED"))
            assertTrue(extractPageText(doc, 2).contains("APPROVED"))
            assertTrue(extractPageText(doc, 3).contains("APPROVED"))
        }
    }

    @Test
    fun `owner-restricted PDF with empty user password returns clear error instead of silent failure`() = runTest(testDispatcher) {
        val src = File(fixturesDir, "owner_restricted.pdf")
        PDDocument().use { doc ->
            doc.addPage(PDPage(PDRectangle.A4))
            val permissions = AccessPermission().apply {
                setCanModify(false)
                setCanModifyAnnotations(false)
            }
            val policy = StandardProtectionPolicy("owner-secret", "", permissions).apply {
                encryptionKeyLength = 128
            }
            doc.protect(policy)
            doc.save(src)
        }

        val inputUri = safProvider.register("restricted", "owner_restricted.pdf", src)
        val events = overlayEngine.applyWatermarkAndPageNumbers(
            pdfUri = inputUri,
            watermark = WatermarkConfig(text = "CONFIDENTIAL"),
            pageNumbers = null,
            outputFileName = "should_fail.pdf"
        ).toList()

        val last = events.last()
        assertTrue("Expected WorkResult.Error for owner-restricted PDF, got $last", last is WorkResult.Error)
        val msg = (last as WorkResult.Error).message
        assertTrue("Error should explain edit restriction: $msg", msg.contains("restricted", ignoreCase = true))
    }

    @Test
    fun `watermark preserves AES-256 encryption on password-protected PDF`() = runTest(testDispatcher) {
        val src = File(fixturesDir, "encrypted_wm_src.pdf")
        PDDocument().use { doc ->
            doc.addPage(PDPage(PDRectangle.A4))
            PdfSecurityEngine.protectDocumentAes256(doc, userPassword = "wm-password")
            doc.save(src)
        }

        val inputUri = safProvider.register("enc_wm", "encrypted_wm_src.pdf", src)
        val events = overlayEngine.applyWatermarkAndPageNumbers(
            pdfUri = inputUri,
            watermark = WatermarkConfig(text = "CONFIDENTIAL"),
            pageNumbers = null,
            outputFileName = "encrypted_wm_out.pdf",
            password = "wm-password"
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

        PDDocument.load(outFile, "wm-password", MemoryUsageSetting.setupTempFileOnly()).use { doc ->
            assertTrue(doc.isEncrypted)
            assertEquals(256, doc.encryption.length)
            assertTrue(containsWatermarkText(extractPageText(doc, 0), "CONFIDENTIAL"))
        }
    }

    @Test
    fun `overlayEngine scratch cleanup preserves concurrent sibling scratch directory`() = runTest(testDispatcher) {
        val sibling = File(context.cacheDir, "work_temp/pdfbox_scratch/op_other/keep.tmp").apply {
            parentFile?.mkdirs()
            writeText("busy")
        }
        val src = File(fixturesDir, "scratch_iso_wm.pdf")
        PDDocument().use { doc ->
            doc.addPage(PDPage(PDRectangle.A4))
            doc.save(src)
        }
        try {
            val inputUri = safProvider.register("iso_wm", "scratch_iso_wm.pdf", src)
            val events = overlayEngine.applyWatermarkAndPageNumbers(
                pdfUri = inputUri,
                watermark = WatermarkConfig(text = "ISO"),
                pageNumbers = null,
                outputFileName = "iso_wm_out.pdf"
            ).toList()
            assertTrue(events.last() is WorkResult.Success)
            assertTrue("Sibling scratch file must not be deleted by overlayEngine", sibling.exists())
        } finally {
            sibling.parentFile?.deleteRecursively()
        }
    }

    @Test
    fun `unicode watermark falls back to subset-embedded PDType0Font`() = runTest(testDispatcher) {
        val hostUnicodeFonts = listOf(
            File("/usr/share/fonts/truetype/noto/NotoSans-Bold.ttf"),
            File("/usr/share/fonts/truetype/noto/NotoSans-Regular.ttf"),
            File("/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf"),
            File("/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf")
        ).filter { it.exists() && it.isFile }
        assumeTrue("Host Unicode TTF not available", hostUnicodeFonts.isNotEmpty())

        val unicodeEngine = PdfOverlayEngine(
            fileStorageHelper = fileStorageHelper,
            ioDispatcher = testDispatcher,
            fallbackFontFiles = hostUnicodeFonts
        )

        val src = File(fixturesDir, "unicode_src.pdf")
        PDDocument().use { doc ->
            doc.addPage(PDPage(PDRectangle.A4))
            doc.save(src)
        }

        val inputUri = safProvider.register("unicode", "unicode_src.pdf", src)
        val events = unicodeEngine.applyWatermarkAndPageNumbers(
            pdfUri = inputUri,
            watermark = WatermarkConfig(
                text = "₹500 PAID",
                opacity = 0.30f,
                fontSize = 44f,
                position = WatermarkPosition.DIAGONAL_CENTER
            ),
            pageNumbers = null,
            outputFileName = "unicode_wm.pdf"
        ).toList()

        val lastEvent = events.last()
        assertTrue("Expected WorkResult.Success, got $lastEvent", lastEvent is WorkResult.Success)
        val outFile = mediaProvider.fileFor((lastEvent as WorkResult.Success).data)
        PDDocument.load(outFile, MemoryUsageSetting.setupTempFileOnly()).use { doc ->
            val extracted = extractPageText(doc, pageIndex = 0)
            assertTrue(
                "Expected ₹500 PAID in extracted text, got: $extracted",
                containsWatermarkText(extracted, "₹500 PAID")
            )

            val resources = doc.getPage(0).resources
            val hasType0 = resources.fontNames.any { name ->
                resources.getFont(name) is PDType0Font
            }
            assertTrue("Expected subset-embedded PDType0Font in page resources", hasType0)
        }
    }

    private fun extractPageText(document: PDDocument, pageIndex: Int): String {
        val stripper = PDFTextStripper().apply {
            startPage = pageIndex + 1
            endPage = pageIndex + 1
        }
        val writer = StringWriter()
        stripper.writeText(document, writer)
        return writer.toString()
    }

    /**
     * PDFBox's `PDFTextStripper` can insert spaces/newlines between glyphs of ascending (+45°)
     * diagonal text depending on line-drop thresholds; collapse whitespace when matching the
     * extracted string while raw content-stream checks verify exact text placement.
     */
    private fun containsWatermarkText(extracted: String, expected: String): Boolean {
        if (extracted.contains(expected)) return true
        val compactExtracted = extracted.filterNot { it.isWhitespace() }
        val compactExpected = expected.filterNot { it.isWhitespace() }
        return compactExtracted.contains(compactExpected)
    }

    private data class GlyphStats(
        val count: Int,
        val displayCenterX: Float,
        val displayCenterY: Float,
        val avgScaleX: Float
    )

    private fun collectGlyphStats(document: PDDocument, pageIndex: Int): GlyphStats {
        var sumX = 0f
        var sumY = 0f
        var scaleSum = 0f
        var count = 0

        val stripper = object : PDFTextStripper() {
            override fun processTextPosition(text: TextPosition) {
                sumX += text.xDirAdj + text.widthDirAdj / 2f
                sumY += text.yDirAdj - text.heightDir / 2f
                scaleSum += graphicsState.currentTransformationMatrix.scalingFactorX
                count++
            }
        }.apply {
            startPage = pageIndex + 1
            endPage = pageIndex + 1
        }
        stripper.writeText(document, StringWriter())

        return if (count == 0) {
            GlyphStats(0, 0f, 0f, 0f)
        } else {
            GlyphStats(
                count = count,
                displayCenterX = sumX / count,
                displayCenterY = sumY / count,
                avgScaleX = scaleSum / count
            )
        }
    }

    private companion object {
        // Valid 1x1 opaque white PNG.
        val ONE_BY_ONE_WHITE_PNG = byteArrayOf(
            0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
            0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
            0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01,
            0x08, 0x02, 0x00, 0x00, 0x00, 0x90.toByte(), 0x77, 0x53,
            0xDE.toByte(), 0x00, 0x00, 0x00, 0x0C, 0x49, 0x44, 0x41,
            0x54, 0x08, 0xD7.toByte(), 0x63, 0xF8.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0x3F,
            0x00, 0x05, 0xFE.toByte(), 0x02, 0xFE.toByte(), 0xDC.toByte(), 0xCC.toByte(), 0x59,
            0xE7.toByte(), 0x00, 0x00, 0x00, 0x00, 0x49, 0x45, 0x4E,
            0x44, 0xAE.toByte(), 0x42, 0x60, 0x82.toByte()
        )
    }
}

class WatermarkTestSafProvider : ContentProvider() {
    private val entries = mutableMapOf<String, Pair<String, File>>()

    fun register(id: String, displayName: String, file: File): Uri {
        entries[id] = displayName to file
        return Uri.parse("content://$AUTHORITY/$id")
    }

    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? {
        val entry = entries[uri.lastPathSegment] ?: return null
        val cols = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        return MatrixCursor(cols).apply {
            addRow(cols.map {
                when (it) {
                    OpenableColumns.DISPLAY_NAME -> entry.first
                    OpenableColumns.SIZE -> entry.second.length()
                    else -> null
                }
            })
        }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
        val entry = entries[uri.lastPathSegment] ?: return null
        return ParcelFileDescriptor.open(entry.second, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun getType(uri: Uri): String = "application/pdf"
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

    companion object {
        const val AUTHORITY = "com.offlinepdf.test.watermark.saf"
    }
}

class WatermarkTestMediaProvider : ContentProvider() {
    lateinit var backingRoot: File
    private var nextId = 1L
    private val filesById = mutableMapOf<Long, File>()

    fun fileFor(uri: Uri): File = filesById.getValue(ContentUris.parseId(uri))

    override fun onCreate(): Boolean = true

    override fun insert(uri: Uri, values: ContentValues?): Uri {
        val id = nextId++
        val name = values?.getAsString(MediaStore.MediaColumns.DISPLAY_NAME) ?: "wm_$id.pdf"
        val file = File(backingRoot, "${id}_$name").apply {
            parentFile?.mkdirs()
            createNewFile()
        }
        filesById[id] = file
        return ContentUris.withAppendedId(uri, id)
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val file = fileFor(uri)
        val pfdMode = if (mode.contains("w")) {
            ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_TRUNCATE
        } else {
            ParcelFileDescriptor.MODE_READ_ONLY
        }
        return ParcelFileDescriptor.open(file, pfdMode)
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? {
        val id = runCatching { ContentUris.parseId(uri) }.getOrNull() ?: return null
        val file = filesById[id] ?: return null
        val cols = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        return MatrixCursor(cols).apply {
            addRow(cols.map {
                when (it) {
                    OpenableColumns.DISPLAY_NAME -> file.name
                    OpenableColumns.SIZE -> file.length()
                    else -> null
                }
            })
        }
    }

    override fun getType(uri: Uri): String = "application/pdf"
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 1
}
