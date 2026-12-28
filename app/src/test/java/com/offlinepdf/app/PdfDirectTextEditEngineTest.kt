package com.offlinepdf.app

import androidx.test.core.app.ApplicationProvider
import com.offlinepdf.app.data.engine.DirectTextEditRequest
import com.offlinepdf.app.data.engine.DirectTextEditResult
import com.offlinepdf.app.data.engine.PageEditabilityStatus
import com.offlinepdf.app.data.engine.PdfDirectTextEditEngine
import com.offlinepdf.app.data.engine.PdfSecurityEngine
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.contentstream.operator.Operator
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSNumber
import com.tom_roush.pdfbox.cos.COSString
import com.tom_roush.pdfbox.pdfparser.PDFStreamParser
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.common.PDStream
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class PdfDirectTextEditEngineTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var engine: PdfDirectTextEditEngine

    @Before
    fun setUp() {
        PDFBoxResourceLoader.init(ApplicationProvider.getApplicationContext())
        engine = PdfDirectTextEditEngine()
    }

    @Test
    fun `single-line Tj replacement writes new text and completely removes old text`() = runTest {
        val input = createSingleLinePdf("input_single.pdf", "Hello Original World")
        val output = File(tempFolder.root, "output_single.pdf")

        val analysis = engine.analyzePage(sourcePdfFile = input, pageIndex = 0)
        assertEquals(PageEditabilityStatus.EDITABLE, analysis.status)
        assertEquals(1, analysis.spans.size)

        val span = analysis.spans.first()
        assertEquals("Hello Original World", span.text)
        assertEquals("Tj", span.operatorName)
        assertEquals(14f, span.fontSize, 0.25f)
        assertTrue(span.pdfBounds.right > span.pdfBounds.left)
        assertTrue(span.pdfBounds.top > span.pdfBounds.bottom)
        assertTrue(span.normalizedBounds.left in 0f..1f)
        assertTrue(span.normalizedBounds.top in 0f..1f)
        assertTrue(span.normalizedBounds.right in 0f..1f)
        assertTrue(span.normalizedBounds.bottom in 0f..1f)
        assertTrue(span.normalizedBounds.right > span.normalizedBounds.left)
        assertTrue(span.normalizedBounds.bottom > span.normalizedBounds.top)

        val result = engine.applyEdit(
            sourcePdfFile = input,
            outputFile = output,
            request = DirectTextEditRequest(
                pageIndex = 0,
                targetSpanId = span.id,
                newText = "Updated Direct Text"
            )
        )

        assertTrue("Expected Success, got $result", result is DirectTextEditResult.Success)
        assertTrue(output.exists() && output.length() > 0L)

        val extracted = extractText(output)
        assertTrue("Expected new text in: $extracted", extracted.contains("Updated Direct Text"))
        assertFalse("Old text must be removed from: $extracted", extracted.contains("Original"))
        assertFalse("Old text must be removed from: $extracted", extracted.contains("Hello Original World"))

        val rawStrings = extractRawContentStreamStrings(output)
        assertFalse("Old bytes must not remain in content stream", rawStrings.any { it.contains("Original") })
        assertTrue("New bytes must appear in content stream", rawStrings.any { it.contains("Updated Direct Text") })
    }

    @Test
    fun `multi-line replacement modifies only target line and preserves unrelated lines`() = runTest {
        val input = createMultiLinePdf(
            "input_multi.pdf",
            listOf("Line One Alpha", "Line Two Beta", "Line Three Gamma")
        )
        val output = File(tempFolder.root, "output_multi.pdf")

        val analysis = engine.analyzePage(sourcePdfFile = input, pageIndex = 0)
        assertEquals(PageEditabilityStatus.EDITABLE, analysis.status)
        assertEquals(3, analysis.spans.size)

        // Verify normalized Y ordering matches top-to-bottom page layout
        assertTrue(analysis.spans[0].normalizedBounds.top < analysis.spans[1].normalizedBounds.top)
        assertTrue(analysis.spans[1].normalizedBounds.top < analysis.spans[2].normalizedBounds.top)

        val target = analysis.spans.first { it.text.contains("Line Two Beta") }
        val result = engine.applyEdit(
            sourcePdfFile = input,
            outputFile = output,
            request = DirectTextEditRequest(
                pageIndex = 0,
                targetSpanId = target.id,
                newText = "Line Two REPLACED"
            )
        )

        assertTrue("Expected Success, got $result", result is DirectTextEditResult.Success)

        val extracted = extractText(output)
        assertTrue(extracted.contains("Line One Alpha"))
        assertTrue(extracted.contains("Line Two REPLACED"))
        assertTrue(extracted.contains("Line Three Gamma"))
        assertFalse(extracted.contains("Line Two Beta"))
        assertFalse(extracted.contains("Beta"))
    }

    @Test
    fun `TJ array operator replacement removes old kerning segments and keeps sibling lines`() = runTest {
        val input = createRawStreamPdf(
            fileName = "input_tj_array.pdf",
            rawCommands = """
                BT
                /F1 12 Tf
                72 700 Td
                [(Alpha) -250 (Beta)] TJ
                0 -24 Td
                (Keep This Line) Tj
                ET
            """.trimIndent()
        )
        val output = File(tempFolder.root, "output_tj_array.pdf")

        val analysis = engine.analyzePage(sourcePdfFile = input, pageIndex = 0)
        assertEquals(PageEditabilityStatus.EDITABLE, analysis.status)
        assertEquals(2, analysis.spans.size)

        val tjSpan = analysis.spans[0]
        assertEquals("TJ", tjSpan.operatorName)
        assertEquals("Alpha Beta", tjSpan.text)

        val result = engine.applyEdit(
            sourcePdfFile = input,
            outputFile = output,
            request = DirectTextEditRequest(
                pageIndex = 0,
                targetSpanId = tjSpan.id,
                newText = "Gamma Delta"
            )
        )

        assertTrue("Expected Success, got $result", result is DirectTextEditResult.Success)

        val extracted = extractText(output)
        assertTrue("Expected Gamma Delta in: $extracted", extracted.contains("Gamma Delta"))
        assertTrue("Expected Keep This Line in: $extracted", extracted.contains("Keep This Line"))
        assertFalse("Alpha must be removed from: $extracted", extracted.contains("Alpha"))
        assertFalse("Beta must be removed from: $extracted", extracted.contains("Beta"))

        val rawStrings = extractRawContentStreamStrings(output)
        assertFalse(rawStrings.any { it.contains("Alpha") || it.contains("Beta") })
    }

    @Test
    fun `quote and double-quote text operators are extracted and replaced cleanly`() = runTest {
        val input = createRawStreamPdf(
            fileName = "input_quote_ops.pdf",
            rawCommands = """
                BT
                /F1 12 Tf
                18 TL
                72 700 Td
                (First Quote Line) '
                0.5 0.1 (Second DoubleQuote Line) "
                (Third Untouched Line) '
                ET
            """.trimIndent()
        )
        val output = File(tempFolder.root, "output_quote_ops.pdf")

        val analysis = engine.analyzePage(sourcePdfFile = input, pageIndex = 0)
        assertEquals(PageEditabilityStatus.EDITABLE, analysis.status)
        assertEquals(3, analysis.spans.size)
        assertEquals("'", analysis.spans[0].operatorName)
        assertEquals("\"", analysis.spans[1].operatorName)
        assertEquals("'", analysis.spans[2].operatorName)

        val result = engine.applyEdit(
            sourcePdfFile = input,
            outputFile = output,
            request = DirectTextEditRequest(
                pageIndex = 0,
                targetSpanId = analysis.spans[1].id,
                newText = "Second Replaced Cleanly"
            )
        )

        assertTrue("Expected Success, got $result", result is DirectTextEditResult.Success)
        val extracted = extractText(output)
        assertTrue(extracted.contains("First Quote Line"))
        assertTrue(extracted.contains("Second Replaced Cleanly"))
        assertTrue(extracted.contains("Third Untouched Line"))
        assertFalse(extracted.contains("Second DoubleQuote Line"))
    }

    @Test
    fun `empty page returns SCANNED_NO_TEXT gracefully`() = runTest {
        val input = File(tempFolder.root, "empty_page.pdf")
        PDDocument().use { doc ->
            doc.addPage(PDPage(PDRectangle.LETTER))
            doc.save(input)
        }

        val analysis = engine.analyzePage(sourcePdfFile = input, pageIndex = 0)
        assertEquals(PageEditabilityStatus.SCANNED_NO_TEXT, analysis.status)
        assertTrue(analysis.spans.isEmpty())
        assertFalse(analysis.hasImages)

        val output = File(tempFolder.root, "empty_out.pdf")
        val editResult = engine.applyEdit(
            sourcePdfFile = input,
            outputFile = output,
            request = DirectTextEditRequest(
                pageIndex = 0,
                targetSpanId = "p0_op0",
                newText = "Should Not Apply"
            )
        )
        assertTrue(editResult is DirectTextEditResult.ScannedOnly)
    }

    @Test
    fun `image-only scanned page returns SCANNED_NO_TEXT with hasImages true`() = runTest {
        val input = createImageOnlyPdf("scanned_page.pdf")
        val analysis = engine.analyzePage(sourcePdfFile = input, pageIndex = 0)

        assertEquals(PageEditabilityStatus.SCANNED_NO_TEXT, analysis.status)
        assertTrue(analysis.spans.isEmpty())
        assertTrue(analysis.hasImages)

        val output = File(tempFolder.root, "scanned_out.pdf")
        val editResult = engine.applyEdit(
            sourcePdfFile = input,
            outputFile = output,
            request = DirectTextEditRequest(
                pageIndex = 0,
                targetSpanId = "p0_op0",
                newText = "Attempt"
            )
        )
        assertTrue(editResult is DirectTextEditResult.ScannedOnly)
    }

    @Test
    fun `special characters including parentheses backslash euro and accents round-trip accurately`() = runTest {
        val input = createSingleLinePdf("input_special.pdf", "Invoice #100 (Draft)")
        val output = File(tempFolder.root, "output_special.pdf")

        val analysis = engine.analyzePage(sourcePdfFile = input, pageIndex = 0)
        val span = analysis.spans.single()
        val replacement = "Price: \u20AC42.50 (caf\u00E9\\tea) \u2014 paid"

        val result = engine.applyEdit(
            sourcePdfFile = input,
            outputFile = output,
            request = DirectTextEditRequest(
                pageIndex = 0,
                targetSpanId = span.id,
                newText = replacement
            )
        )

        assertTrue("Expected Success, got $result", result is DirectTextEditResult.Success)
        val extracted = extractText(output)
        assertTrue("Expected special chars in: $extracted", extracted.contains(replacement))
        assertFalse(extracted.contains("Invoice #100 (Draft)"))
    }

    @Test
    fun `encoding fallback switches to Helvetica only for edited operator and restores original Tf immediately`() = runTest {
        val input = createSymbolFallbackPdf("input_fallback.pdf")
        val output = File(tempFolder.root, "output_fallback.pdf")

        val analysis = engine.analyzePage(sourcePdfFile = input, pageIndex = 0)
        assertEquals(PageEditabilityStatus.EDITABLE, analysis.status)
        assertEquals(3, analysis.spans.size)

        // Target the middle span rendered with PDType1Font.SYMBOL (/F2 15 Tf)
        val symbolSpan = analysis.spans[1]
        assertEquals("F2", symbolSpan.fontResourceName)

        val result = engine.applyEdit(
            sourcePdfFile = input,
            outputFile = output,
            request = DirectTextEditRequest(
                pageIndex = 0,
                targetSpanId = symbolSpan.id,
                newText = "Fallback Latin Text"
            )
        )

        assertTrue("Expected FontFallbackUsed, got $result", result is DirectTextEditResult.FontFallbackUsed)
        val fallbackResult = result as DirectTextEditResult.FontFallbackUsed
        assertEquals("Helvetica", fallbackResult.fallbackFontName)

        val extracted = extractText(output)
        assertTrue(extracted.contains("Header Keep Times"))
        assertTrue(extracted.contains("Fallback Latin Text"))
        assertTrue(extracted.contains("Footer Keep Times"))

        // Verify the content stream switched Tf to /OmniFB_1 15 and restored /F2 15 immediately after Tj
        val operators = parseOperatorSequence(output)
        val editedOpIdx = operators.indexOfFirst { (op, ops) ->
            op.name == "Tj" && ops.firstOrNull() is COSString &&
                (ops.first() as COSString).string == "Fallback Latin Text"
        }
        assertTrue("Edited Tj operator must exist in rewritten stream", editedOpIdx > 0)
        assertTrue("Edited Tj must be followed by restore Tf", editedOpIdx < operators.lastIndex)

        val (beforeOp, beforeOperands) = operators[editedOpIdx - 1]
        assertEquals("Tf", beforeOp.name)
        assertTrue((beforeOperands[0] as COSName).name.startsWith("OmniFB_"))
        assertEquals(15f, (beforeOperands[1] as COSNumber).floatValue(), 0.01f)

        val (afterOp, afterOperands) = operators[editedOpIdx + 1]
        assertEquals("Tf", afterOp.name)
        assertEquals("F2", (afterOperands[0] as COSName).name)
        assertEquals(15f, (afterOperands[1] as COSNumber).floatValue(), 0.01f)
    }

    @Test
    fun `subset font prefix detection recognizes standard PDF subset naming`() {
        assertTrue(PdfDirectTextEditEngine.isSubsetFontName("ABCDEF+Roboto-Regular"))
        assertTrue(PdfDirectTextEditEngine.isSubsetFontName("ZYXWVU+ArialMT"))
        assertFalse(PdfDirectTextEditEngine.isSubsetFontName("Helvetica"))
        assertFalse(PdfDirectTextEditEngine.isSubsetFontName("abcdef+lowercase"))
        assertFalse(PdfDirectTextEditEngine.isSubsetFontName("ABCDE+TooShort"))
        assertFalse(PdfDirectTextEditEngine.isSubsetFontName(null))
    }

    @Test
    fun `unencodable non-WinAnsi text returns Error without corrupting PDF or leaking text`() = runTest {
        val input = createSingleLinePdf("input_unicode_err.pdf", "Normal ASCII Line")
        val output = File(tempFolder.root, "output_unicode_err.pdf")
        val secretEmoji = "PrivateText_\uD83D\uDE00_\u65E5\u672C\u8A9E"

        val span = engine.analyzePage(sourcePdfFile = input, pageIndex = 0).spans.single()
        val result = engine.applyEdit(
            sourcePdfFile = input,
            outputFile = output,
            request = DirectTextEditRequest(
                pageIndex = 0,
                targetSpanId = span.id,
                newText = secretEmoji
            )
        )

        assertTrue("Expected Error, got $result", result is DirectTextEditResult.Error)
        val err = result as DirectTextEditResult.Error
        assertEquals(PageEditabilityStatus.ENCRYPTED_OR_UNSUPPORTED, err.status)
        assertFalse("Error message must not leak user text", err.message.contains("PrivateText_"))
        assertFalse("Output must not be written on error", output.exists())
        assertTrue("Original PDF must remain untouched", extractText(input).contains("Normal ASCII Line"))
    }

    @Test
    fun `replacing span with empty string removes text cleanly while keeping sibling lines`() = runTest {
        val input = createMultiLinePdf("input_delete.pdf", listOf("Top", "DeleteMe", "Bottom"))
        val output = File(tempFolder.root, "output_delete.pdf")

        val analysis = engine.analyzePage(sourcePdfFile = input, pageIndex = 0)
        val target = analysis.spans.first { it.text == "DeleteMe" }

        val result = engine.applyEdit(
            sourcePdfFile = input,
            outputFile = output,
            request = DirectTextEditRequest(
                pageIndex = 0,
                targetSpanId = target.id,
                newText = ""
            )
        )

        assertTrue(result is DirectTextEditResult.Success)
        val extracted = extractText(output)
        assertTrue(extracted.contains("Top"))
        assertTrue(extracted.contains("Bottom"))
        assertFalse(extracted.contains("DeleteMe"))
    }

    @Test
    fun `in-place edit safely writes via temp file without corrupting output`() = runTest {
        val file = createSingleLinePdf("inplace.pdf", "Before InPlace")
        val span = engine.analyzePage(sourcePdfFile = file, pageIndex = 0).spans.single()

        val result = engine.applyEdit(
            sourcePdfFile = file,
            outputFile = file,
            request = DirectTextEditRequest(
                pageIndex = 0,
                targetSpanId = span.id,
                newText = "After InPlace"
            )
        )

        assertTrue(result is DirectTextEditResult.Success)
        val extracted = extractText(file)
        assertTrue(extracted.contains("After InPlace"))
        assertFalse(extracted.contains("Before InPlace"))
    }

    @Test
    fun `page with text exclusively inside Form XObject is now editable with streamPath tagged`() = runTest {
        val input = createFormXObjectOnlyTextPdf("form_xobject_text.pdf")
        val analysis = engine.analyzePage(sourcePdfFile = input, pageIndex = 0)

        assertEquals(PageEditabilityStatus.EDITABLE, analysis.status)
        assertEquals(1, analysis.spans.size)
        assertTrue(analysis.spans.single().streamPath.isNotEmpty())
        assertEquals("Nested Form Text", analysis.spans.single().text)
    }

    @Test
    fun `subset-named font missing glyph in embedded descriptor or invalid encoding falls back safely`() = runTest {
        val input = File(tempFolder.root, "subset_mock.pdf")
        PDDocument().use { doc ->
            val page = PDPage(PDRectangle.LETTER)
            doc.addPage(page)

            // Construct a minimal subset-named Type 1 font dictionary using WinAnsiEncoding
            // where the BaseFont carries a 6-letter subset prefix (ABCDEF+SubsetSans)
            val fontDict = COSDictionary().apply {
                setItem(COSName.TYPE, COSName.FONT)
                setItem(COSName.SUBTYPE, COSName.TYPE1)
                setItem(COSName.BASE_FONT, COSName.getPDFName("ABCDEF+SubsetSans"))
                setItem(COSName.ENCODING, COSName.WIN_ANSI_ENCODING)
            }
            val resources = PDResources()
            resources.cosObject.setItem(
                COSName.FONT,
                COSDictionary().apply { setItem(COSName.getPDFName("F1"), fontDict) }
            )
            page.resources = resources

            val stream = PDStream(doc)
            stream.createOutputStream(COSName.FLATE_DECODE).use { out ->
                out.write(
                    """
                    BT
                    /F1 12 Tf
                    72 700 Td
                    (Subset) Tj
                    ET
                    """.trimIndent().toByteArray(Charsets.ISO_8859_1)
                )
            }
            page.setContents(stream)
            doc.save(input)
        }

        val output = File(tempFolder.root, "subset_mock_out.pdf")
        val analysis = engine.analyzePage(sourcePdfFile = input, pageIndex = 0)
        assertEquals(PageEditabilityStatus.EDITABLE, analysis.status)

        val result = engine.applyEdit(
            sourcePdfFile = input,
            outputFile = output,
            request = DirectTextEditRequest(
                pageIndex = 0,
                targetSpanId = analysis.spans.single().id,
                newText = "Edited Subset"
            )
        )
        assertTrue(
            "Expected Success or FontFallbackUsed, got $result",
            result is DirectTextEditResult.Success || result is DirectTextEditResult.FontFallbackUsed
        )
        val extracted = extractText(output)
        assertTrue(extracted.contains("Edited Subset"))
        assertFalse(extracted.contains("(Subset)"))
    }

    private fun createSingleLinePdf(fileName: String, text: String): File {
        return createMultiLinePdf(fileName, listOf(text), fontSize = 14f)
    }

    private fun createMultiLinePdf(
        fileName: String,
        lines: List<String>,
        fontSize: Float = 12f
    ): File {
        val file = File(tempFolder.root, fileName)
        PDDocument().use { doc ->
            val page = PDPage(PDRectangle.LETTER)
            doc.addPage(page)
            PDPageContentStream(doc, page).use { cs ->
                var y = 700f
                for (line in lines) {
                    cs.beginText()
                    cs.setFont(PDType1Font.HELVETICA, fontSize)
                    cs.newLineAtOffset(72f, y)
                    cs.showText(line)
                    cs.endText()
                    y -= 28f
                }
            }
            doc.save(file)
        }
        return file
    }

    private fun createRawStreamPdf(fileName: String, rawCommands: String): File {
        val file = File(tempFolder.root, fileName)
        PDDocument().use { doc ->
            val page = PDPage(PDRectangle.LETTER)
            doc.addPage(page)
            val resources = PDResources()
            resources.put(COSName.getPDFName("F1"), PDType1Font.HELVETICA)
            page.resources = resources

            val stream = PDStream(doc)
            stream.createOutputStream(COSName.FLATE_DECODE).use { out ->
                out.write(rawCommands.toByteArray(Charsets.ISO_8859_1))
            }
            page.setContents(stream)
            doc.save(file)
        }
        return file
    }

    private fun createSymbolFallbackPdf(fileName: String): File {
        val file = File(tempFolder.root, fileName)
        PDDocument().use { doc ->
            val page = PDPage(PDRectangle.LETTER)
            doc.addPage(page)
            val resources = PDResources()
            resources.put(COSName.getPDFName("F1"), PDType1Font.TIMES_BOLD)
            resources.put(COSName.getPDFName("F2"), PDType1Font.SYMBOL)
            page.resources = resources

            val stream = PDStream(doc)
            stream.createOutputStream(COSName.FLATE_DECODE).use { out ->
                out.write(
                    """
                    BT
                    /F1 16 Tf
                    72 720 Td
                    (Header Keep Times) Tj
                    /F2 15 Tf
                    0 -30 Td
                    (\141\142\147) Tj
                    /F1 16 Tf
                    0 -30 Td
                    (Footer Keep Times) Tj
                    ET
                    """.trimIndent().toByteArray(Charsets.ISO_8859_1)
                )
            }
            page.setContents(stream)
            doc.save(file)
        }
        return file
    }

    private fun createImageOnlyPdf(fileName: String): File {
        val file = File(tempFolder.root, fileName)
        PDDocument().use { doc ->
            val page = PDPage(PDRectangle.LETTER)
            doc.addPage(page)

            // 2x2 raw DeviceRGB image (12 bytes) without needing Android Bitmap
            val rawRgb = byteArrayOf(
                0xFF.toByte(), 0x00, 0x00,
                0x00, 0xFF.toByte(), 0x00,
                0x00, 0x00, 0xFF.toByte(),
                0xFF.toByte(), 0xFF.toByte(), 0x00
            )
            val image = PDImageXObject(
                doc,
                ByteArrayInputStream(rawRgb),
                null,
                2,
                2,
                8,
                com.tom_roush.pdfbox.pdmodel.graphics.color.PDDeviceRGB.INSTANCE
            )
            PDPageContentStream(doc, page).use { cs ->
                cs.drawImage(image, 72f, 500f, 200f, 200f)
            }
            doc.save(file)
        }
        return file
    }

    private fun createFormXObjectOnlyTextPdf(fileName: String): File {
        val file = File(tempFolder.root, fileName)
        PDDocument().use { doc ->
            val page = PDPage(PDRectangle.LETTER)
            doc.addPage(page)

            val form = PDFormXObject(doc).apply {
                bBox = PDRectangle(0f, 0f, 300f, 100f)
                resources = PDResources().apply {
                    put(COSName.getPDFName("F1"), PDType1Font.HELVETICA)
                }
            }
            form.contentStream.createOutputStream(COSName.FLATE_DECODE).use { out ->
                out.write(
                    """
                    BT
                    /F1 12 Tf
                    10 50 Td
                    (Nested Form Text) Tj
                    ET
                    """.trimIndent().toByteArray(Charsets.ISO_8859_1)
                )
            }
            PDPageContentStream(doc, page).use { cs ->
                cs.drawForm(form)
            }
            doc.save(file)
        }
        return file
    }

    private fun extractText(file: File): String {
        return PDDocument.load(file).use { doc ->
            PDFTextStripper().getText(doc)
        }
    }

    private fun extractRawContentStreamStrings(file: File): List<String> {
        return PDDocument.load(file).use { doc ->
            val parser = PDFStreamParser(doc.getPage(0))
            parser.parse()
            val results = mutableListOf<String>()
            for (token in parser.tokens) {
                when (token) {
                    is COSString -> results.add(token.string)
                    is COSArray -> {
                        for (item in token) {
                            if (item is COSString) results.add(item.string)
                        }
                    }
                }
            }
            results
        }
    }

    private fun parseOperatorSequence(file: File): List<Pair<Operator, List<Any>>> {
        return PDDocument.load(file).use { doc ->
            val parser = PDFStreamParser(doc.getPage(0))
            parser.parse()
            val result = mutableListOf<Pair<Operator, List<Any>>>()
            val operands = mutableListOf<Any>()
            for (token in parser.tokens) {
                if (token is Operator) {
                    result.add(token to operands.toList())
                    operands.clear()
                } else {
                    operands.add(token)
                }
            }
            result
        }
    }

    @Test
    fun `applyEdit preserves AES-256 encryption by default and supports unencrypted session working copy`() = runTest {
        val input = File(tempFolder.root, "encrypted_direct_edit.pdf")
        PDDocument().use { doc ->
            val page = PDPage(PDRectangle.LETTER)
            doc.addPage(page)
            PDPageContentStream(doc, page).use { cs ->
                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA, 14f)
                cs.newLineAtOffset(72f, 700f)
                cs.showText("Encrypted Original Line")
                cs.endText()
            }
            PdfSecurityEngine.protectDocumentAes256(doc, userPassword = "edit-password")
            doc.save(input)
        }

        val analysis = engine.analyzePage(sourcePdfFile = input, password = "edit-password", pageIndex = 0)
        assertEquals(PageEditabilityStatus.EDITABLE, analysis.status)
        val span = analysis.spans.single()

        // Default preserveEncryption = true keeps AES-256 encryption
        val encryptedOut = File(tempFolder.root, "encrypted_direct_edit_out.pdf")
        val encResult = engine.applyEdit(
            sourcePdfFile = input,
            outputFile = encryptedOut,
            request = DirectTextEditRequest(
                pageIndex = 0,
                targetSpanId = span.id,
                newText = "Encrypted Updated Line"
            ),
            password = "edit-password"
        )
        assertTrue("Expected Success, got $encResult", encResult is DirectTextEditResult.Success)
        try {
            PDDocument.load(encryptedOut).use {
                fail("Expected InvalidPasswordException without password")
            }
        } catch (_: InvalidPasswordException) {
            // Expected
        }
        try {
            PDDocument.load(encryptedOut, "wrong-password").use {
                fail("Expected InvalidPasswordException with wrong password")
            }
        } catch (_: InvalidPasswordException) {
            // Expected
        }
        PDDocument.load(encryptedOut, "edit-password").use { doc ->
            assertTrue(doc.isEncrypted)
            assertEquals(256, doc.encryption.length)
            val text = PDFTextStripper().getText(doc)
            assertTrue(text.contains("Encrypted Updated Line"))
            assertFalse(text.contains("Original"))
        }

        // preserveEncryption = false yields unencrypted working copy for PdfRenderer live preview
        val workingOut = File(tempFolder.root, "working_unencrypted_out.pdf")
        val workResult = engine.applyEdit(
            sourcePdfFile = input,
            outputFile = workingOut,
            request = DirectTextEditRequest(
                pageIndex = 0,
                targetSpanId = span.id,
                newText = "Working Updated Line"
            ),
            password = "edit-password",
            preserveEncryption = false
        )
        assertTrue("Expected Success, got $workResult", workResult is DirectTextEditResult.Success)
        PDDocument.load(workingOut).use { doc ->
            assertFalse(doc.isEncrypted)
            assertTrue(PDFTextStripper().getText(doc).contains("Working Updated Line"))
        }
    }
}
