package com.offlinepdf.app

import androidx.test.core.app.ApplicationProvider
import com.offlinepdf.app.data.engine.DirectTextEditRequest
import com.offlinepdf.app.data.engine.DirectTextEditResult
import com.offlinepdf.app.data.engine.PageEditabilityStatus
import com.offlinepdf.app.data.engine.PdfDirectTextEditEngine
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.contentstream.operator.Operator
import com.tom_roush.pdfbox.cos.COSArray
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
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class PdfDirectTextEditEngineEdgeCaseTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var engine: PdfDirectTextEditEngine

    private val testUnicodeFonts: List<File> = listOf(
        File("/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf"),
        File("/usr/share/fonts/truetype/noto/NotoSansDevanagari-Regular.ttf")
    ).filter { it.exists() && it.canRead() }

    @Before
    fun setUp() {
        PDFBoxResourceLoader.init(ApplicationProvider.getApplicationContext())
        engine = PdfDirectTextEditEngine(fallbackFontFiles = testUnicodeFonts)
    }

    @Test
    fun `fragmented TJ kerning array and adjacent Tj runs merge into one logical span and replace cleanly`() = runTest {
        val input = createRawStreamPdf(
            fileName = "fragmented_invoice.pdf",
            rawCommands = """
                BT
                /F1 12 Tf
                72 700 Td
                [(In) -15 (vo) 10 (ice)] TJ
                0 -24 Td
                (Re) Tj
                14.0 0 Td
                (ce) Tj
                13.0 0 Td
                (ipt) Tj
                0 -24 Td
                (Unrelated Line) Tj
                ET
            """.trimIndent()
        )
        val output = File(tempFolder.root, "fragmented_invoice_out.pdf")

        val analysis = engine.analyzePage(sourcePdfFile = input, pageIndex = 0)
        assertEquals(PageEditabilityStatus.EDITABLE, analysis.status)
        assertEquals("Expected 3 merged logical spans, got ${analysis.spans.map { it.text }}", 3, analysis.spans.size)

        val invoiceSpan = analysis.spans[0]
        assertEquals("Invoice", invoiceSpan.text)

        val receiptSpan = analysis.spans[1]
        assertEquals("Receipt", receiptSpan.text)
        assertEquals(3, receiptSpan.mergedOperatorIndices.size)

        // Replace the 3-operator merged "Receipt" span and verify zero stray fragments ("ce"/"ipt") remain.
        val midOutput = File(tempFolder.root, "fragmented_invoice_mid.pdf")
        val edit1 = engine.applyEdit(
            sourcePdfFile = input,
            outputFile = midOutput,
            request = DirectTextEditRequest(
                pageIndex = 0,
                targetSpanId = receiptSpan.id,
                newText = "Statement"
            )
        )
        assertTrue("Expected Success, got $edit1", edit1 is DirectTextEditResult.Success)
        val midText = extractText(midOutput)
        assertTrue(midText.contains("Statement"))
        assertFalse("Old fragment must be removed: $midText", midText.contains("Receipt"))
        assertFalse("Tail fragment 'ipt' must be removed: $midText", midText.contains("ipt"))
        assertTrue(midText.contains("Invoice"))
        assertTrue(midText.contains("Unrelated Line"))

        // Also replace the fragmented TJ "Invoice" span.
        val invoiceMidSpan = engine.analyzePage(sourcePdfFile = midOutput, pageIndex = 0).spans.first { it.text == "Invoice" }
        val edit2 = engine.applyEdit(
            sourcePdfFile = midOutput,
            outputFile = output,
            request = DirectTextEditRequest(
                pageIndex = 0,
                targetSpanId = invoiceMidSpan.id,
                newText = "Bill"
            )
        )
        assertTrue("Expected Success, got $edit2", edit2 is DirectTextEditResult.Success)
        val finalText = extractText(output)
        assertTrue(finalText.contains("Bill"))
        assertTrue(finalText.contains("Statement"))
        assertTrue(finalText.contains("Unrelated Line"))
        assertFalse(finalText.contains("Invoice"))
        assertFalse(finalText.contains("vo"))
        assertFalse(finalText.contains("ice"))
    }

    @Test
    fun `longer text on multi-column line shifts neighbor right without overlapping or shifting next line`() = runTest {
        val input = createRawStreamPdf(
            fileName = "multi_col_shift.pdf",
            rawCommands = """
                BT
                /F1 12 Tf
                72 700 Td
                (Item) Tj
                120 0 Td
                (500.00) Tj
                -120 -24 Td
                (Row Two) Tj
                ET
            """.trimIndent()
        )
        val output = File(tempFolder.root, "multi_col_shift_out.pdf")

        val beforeSpans = engine.analyzePage(sourcePdfFile = input, pageIndex = 0).spans
        assertEquals(3, beforeSpans.size)
        val itemSpan = beforeSpans[0]
        val priceBefore = beforeSpans[1]
        val rowTwoBefore = beforeSpans[2]

        val result = engine.applyEdit(
            sourcePdfFile = input,
            outputFile = output,
            request = DirectTextEditRequest(
                pageIndex = 0,
                targetSpanId = itemSpan.id,
                newText = "Extended Professional Consulting Service"
            )
        )
        assertTrue("Expected Success, got $result", result is DirectTextEditResult.Success)

        val afterSpans = engine.analyzePage(sourcePdfFile = output, pageIndex = 0).spans
        assertEquals(3, afterSpans.size)
        val editedAfter = afterSpans[0]
        val priceAfter = afterSpans[1]
        val rowTwoAfter = afterSpans[2]

        assertTrue(
            "Expected neighbor to shift rightward: before=${priceBefore.pdfBounds.left}, after=${priceAfter.pdfBounds.left}",
            priceAfter.pdfBounds.left > priceBefore.pdfBounds.left
        )
        assertTrue(
            "Edited span must not overlap neighbor: editedRight=${editedAfter.pdfBounds.right}, neighborLeft=${priceAfter.pdfBounds.left}",
            editedAfter.pdfBounds.right <= priceAfter.pdfBounds.left + 0.5f
        )
        assertTrue(
            "Neighbor must remain within page width (612pt): right=${priceAfter.pdfBounds.right}",
            priceAfter.pdfBounds.right <= 612f
        )
        assertEquals(
            "Next line X must remain anchored via compensation",
            rowTwoBefore.pdfBounds.left,
            rowTwoAfter.pdfBounds.left,
            1.0f
        )
    }

    @Test
    fun `longer text at right margin applies clamped Tz horizontal scaling between 80 and 100 percent`() = runTest {
        val input = createRawStreamPdf(
            fileName = "margin_tz.pdf",
            rawCommands = """
                BT
                /F1 12 Tf
                430 700 Td
                (Short Label) Tj
                ET
            """.trimIndent()
        )
        val output = File(tempFolder.root, "margin_tz_out.pdf")

        val span = engine.analyzePage(sourcePdfFile = input, pageIndex = 0).spans.single()
        val result = engine.applyEdit(
            sourcePdfFile = input,
            outputFile = output,
            request = DirectTextEditRequest(
                pageIndex = 0,
                targetSpanId = span.id,
                newText = "Much Longer Label Near Right Edge"
            )
        )
        assertTrue("Expected Success, got $result", result is DirectTextEditResult.Success)

        val operators = parseOperatorSequence(output)
        val tzOps = operators.filter { it.first.name == "Tz" }
        assertTrue("Expected Tz compression + restore operators, found ${tzOps.size}", tzOps.size >= 2)
        val compressedTz = (tzOps.first().second.first() as COSNumber).floatValue()
        val restoredTz = (tzOps.last().second.first() as COSNumber).floatValue()
        assertTrue("Compressed Tz ($compressedTz) must be in [80, 100)", compressedTz in 80f..99.9f)
        assertEquals("Tz must be restored to 100%", 100f, restoredTz, 0.01f)
    }

    @Test
    fun `Form XObject text is extracted edited directly and verified via PDFTextStripper`() = runTest {
        val input = createNestedFormXObjectPdf("form_edit.pdf")
        val output = File(tempFolder.root, "form_edit_out.pdf")

        val analysis = engine.analyzePage(sourcePdfFile = input, pageIndex = 0)
        assertEquals(PageEditabilityStatus.EDITABLE, analysis.status)
        val formSpan = analysis.spans.firstOrNull { it.text.contains("Nested Form Header") }
        assertNotNull("Expected span inside Form XObject, got ${analysis.spans}", formSpan)
        assertTrue("Expected non-empty streamPath for Form XObject span", formSpan!!.streamPath.isNotEmpty())

        val result = engine.applyEdit(
            sourcePdfFile = input,
            outputFile = output,
            request = DirectTextEditRequest(
                pageIndex = 0,
                targetSpanId = formSpan.id,
                newText = "Updated Form Title"
            )
        )
        assertTrue("Expected Success, got $result", result is DirectTextEditResult.Success)

        val extracted = extractText(output)
        assertTrue("Expected updated text in: $extracted", extracted.contains("Updated Form Title"))
        assertFalse("Old form text must be removed from: $extracted", extracted.contains("Nested Form Header"))
        assertTrue("Root page text must remain intact: $extracted", extracted.contains("Root Body Line"))
    }

    @Test
    fun `cyclic and deeply nested Form XObject bomb terminates cleanly via recursion guard`() = runTest {
        // Case 1: Self-referential cyclic Form XObject (Fm0 -> Fm0)
        val cyclicFile = File(tempFolder.root, "cyclic_xobj.pdf")
        PDDocument().use { doc ->
            val page = PDPage(PDRectangle.LETTER)
            doc.addPage(page)

            val form = PDFormXObject(doc).apply {
                bBox = PDRectangle(0f, 0f, 200f, 100f)
                resources = PDResources()
            }
            // Self-cycle inside form resources
            form.resources.put(COSName.getPDFName("Self"), form)
            form.contentStream.createOutputStream(COSName.FLATE_DECODE).use { out ->
                out.write("/Self Do\n".toByteArray(Charsets.ISO_8859_1))
            }

            val pageResources = PDResources().apply {
                put(COSName.getPDFName("Self"), form)
            }
            page.resources = pageResources
            val pageStream = PDStream(doc)
            pageStream.createOutputStream(COSName.FLATE_DECODE).use { out ->
                out.write("/Self Do\n".toByteArray(Charsets.ISO_8859_1))
            }
            page.setContents(pageStream)
            doc.save(cyclicFile)
        }

        val cyclicAnalysis = engine.analyzePage(sourcePdfFile = cyclicFile, pageIndex = 0)
        assertEquals(PageEditabilityStatus.ENCRYPTED_OR_UNSUPPORTED, cyclicAnalysis.status)
        assertTrue(cyclicAnalysis.hasUnsupportedTextStreams)

        // Case 2: Deep nesting beyond MAX_XOBJECT_DEPTH (depth 8 > 5)
        val deepFile = File(tempFolder.root, "deep_xobj.pdf")
        PDDocument().use { doc ->
            val page = PDPage(PDRectangle.LETTER)
            doc.addPage(page)

            var inner: PDFormXObject? = null
            for (level in 8 downTo 1) {
                val form = PDFormXObject(doc).apply {
                    bBox = PDRectangle(0f, 0f, 200f, 100f)
                    resources = PDResources()
                }
                val content = if (inner == null) {
                    form.resources.put(COSName.getPDFName("F1"), PDType1Font.HELVETICA)
                    "BT /F1 12 Tf 10 10 Td (Too Deep) Tj ET"
                } else {
                    form.resources.put(COSName.getPDFName("N$level"), inner)
                    "/N$level Do"
                }
                form.contentStream.createOutputStream(COSName.FLATE_DECODE).use { out ->
                    out.write(content.toByteArray(Charsets.ISO_8859_1))
                }
                inner = form
            }

            val pageResources = PDResources().apply {
                put(COSName.getPDFName("RootForm"), inner!!)
            }
            page.resources = pageResources
            val pageStream = PDStream(doc)
            pageStream.createOutputStream(COSName.FLATE_DECODE).use { out ->
                out.write("/RootForm Do".toByteArray(Charsets.ISO_8859_1))
            }
            page.setContents(pageStream)
            doc.save(deepFile)
        }

        val deepAnalysis = engine.analyzePage(sourcePdfFile = deepFile, pageIndex = 0)
        assertEquals(PageEditabilityStatus.ENCRYPTED_OR_UNSUPPORTED, deepAnalysis.status)
        assertTrue(deepAnalysis.spans.isEmpty())
        assertTrue(deepAnalysis.hasUnsupportedTextStreams)
    }

    @Test
    fun `Indian rupee symbol triggers subset-embedded PDType0Font fallback and extracts cleanly`() = runTest {
        assertTrue("Host must have DejaVuSans.ttf for Unicode rupee test", testUnicodeFonts.any { it.name.contains("DejaVu") })

        val input = createRawStreamPdf(
            fileName = "rupee_invoice.pdf",
            rawCommands = """
                BT
                /F1 12 Tf
                72 700 Td
                (Total: 500) Tj
                0 -24 Td
                (Thank You) Tj
                ET
            """.trimIndent()
        )
        val output = File(tempFolder.root, "rupee_invoice_out.pdf")

        val span = engine.analyzePage(sourcePdfFile = input, pageIndex = 0).spans.first { it.text == "Total: 500" }
        val result = engine.applyEdit(
            sourcePdfFile = input,
            outputFile = output,
            request = DirectTextEditRequest(
                pageIndex = 0,
                targetSpanId = span.id,
                newText = "Total: \u20B9 500"
            )
        )

        assertTrue("Expected FontFallbackUsed, got $result", result is DirectTextEditResult.FontFallbackUsed)
        val fallbackResult = result as DirectTextEditResult.FontFallbackUsed
        assertTrue("Expected Type0 TTF fallback font name, got ${fallbackResult.fallbackFontName}",
            fallbackResult.fallbackFontName.contains("DejaVu", ignoreCase = true)
        )

        val extracted = extractText(output)
        assertTrue("Expected rupee text in: $extracted", extracted.contains("\u20B9 500"))
        assertTrue("Sibling line must remain intact: $extracted", extracted.contains("Thank You"))

        // Verify original font Tf was restored right after the edited Tj operator
        val operators = parseOperatorSequence(output)
        val tjIdx = operators.indexOfFirst { (op, _) -> op.name == "Tj" }
        assertTrue(tjIdx > 0 && tjIdx < operators.lastIndex)
        assertEquals("Tf", operators[tjIdx - 1].first.name)
        assertTrue((operators[tjIdx - 1].second[0] as COSName).name.startsWith("OmniFB_"))
        assertEquals("Tf", operators[tjIdx + 1].first.name)
        assertEquals("F1", (operators[tjIdx + 1].second[0] as COSName).name)
    }

    @Test
    fun `Devanagari text triggers Devanagari TrueType subset fallback cleanly`() = runTest {
        assertTrue(
            "Host must have NotoSansDevanagari-Regular.ttf",
            testUnicodeFonts.any { it.name.contains("Devanagari", ignoreCase = true) }
        )
        assertTrue(PdfDirectTextEditEngine.containsDevanagari("\u0928\u092E\u0938\u094D\u0924\u0947"))

        val input = createRawStreamPdf(
            fileName = "devanagari_in.pdf",
            rawCommands = """
                BT
                /F1 14 Tf
                72 700 Td
                (Greeting) Tj
                ET
            """.trimIndent()
        )
        val output = File(tempFolder.root, "devanagari_out.pdf")

        val span = engine.analyzePage(sourcePdfFile = input, pageIndex = 0).spans.single()
        val result = engine.applyEdit(
            sourcePdfFile = input,
            outputFile = output,
            request = DirectTextEditRequest(
                pageIndex = 0,
                targetSpanId = span.id,
                newText = "\u0928\u092E\u0938\u094D\u0924\u0947"
            )
        )

        assertTrue("Expected FontFallbackUsed, got $result", result is DirectTextEditResult.FontFallbackUsed)
        val fallback = result as DirectTextEditResult.FontFallbackUsed
        assertTrue(fallback.fallbackFontName.contains("Devanagari", ignoreCase = true))
        val extracted = extractText(output)
        assertTrue("Expected Devanagari codepoints in extracted text", extracted.contains("\u0928"))
        assertFalse(extracted.contains("Greeting"))
    }

    @Test
    fun `color operators rg and RG remain intact around edited span`() = runTest {
        val input = createRawStreamPdf(
            fileName = "color_preserve.pdf",
            rawCommands = """
                q
                0.85 0.12 0.20 rg
                0.10 0.20 0.70 RG
                BT
                /F1 14 Tf
                72 700 Td
                (Colored Heading) Tj
                0 -24 Td
                0.0 0.0 0.0 rg
                (Body Paragraph) Tj
                ET
                Q
            """.trimIndent()
        )
        val output = File(tempFolder.root, "color_preserve_out.pdf")

        val headingSpan = engine.analyzePage(sourcePdfFile = input, pageIndex = 0).spans.first { it.text == "Colored Heading" }
        val result = engine.applyEdit(
            sourcePdfFile = input,
            outputFile = output,
            request = DirectTextEditRequest(
                pageIndex = 0,
                targetSpanId = headingSpan.id,
                newText = "Edited Red Heading"
            )
        )
        assertTrue("Expected Success, got $result", result is DirectTextEditResult.Success)

        val operators = parseOperatorSequence(output)
        val rgOps = operators.filter { it.first.name == "rg" }
        val strokeRgOps = operators.filter { it.first.name == "RG" }
        assertEquals(2, rgOps.size)
        assertEquals(1, strokeRgOps.size)
        assertEquals(0.85f, (rgOps[0].second[0] as COSNumber).floatValue(), 0.001f)
        assertEquals(0.12f, (rgOps[0].second[1] as COSNumber).floatValue(), 0.001f)
        assertEquals(0.20f, (rgOps[0].second[2] as COSNumber).floatValue(), 0.001f)
        assertEquals(0.70f, (strokeRgOps[0].second[2] as COSNumber).floatValue(), 0.001f)

        val extracted = extractText(output)
        assertTrue(extracted.contains("Edited Red Heading"))
        assertTrue(extracted.contains("Body Paragraph"))
        assertFalse(extracted.contains("Colored Heading"))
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

    private fun createNestedFormXObjectPdf(fileName: String): File {
        val file = File(tempFolder.root, fileName)
        PDDocument().use { doc ->
            val page = PDPage(PDRectangle.LETTER)
            doc.addPage(page)

            val form = PDFormXObject(doc).apply {
                bBox = PDRectangle(0f, 0f, 400f, 120f)
                resources = PDResources().apply {
                    put(COSName.getPDFName("F1"), PDType1Font.HELVETICA)
                }
            }
            form.contentStream.createOutputStream(COSName.FLATE_DECODE).use { out ->
                out.write(
                    """
                    BT
                    /F1 14 Tf
                    20 60 Td
                    (Nested Form Header) Tj
                    ET
                    """.trimIndent().toByteArray(Charsets.ISO_8859_1)
                )
            }

            PDPageContentStream(doc, page).use { cs ->
                cs.drawForm(form)
                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA, 12f)
                cs.newLineAtOffset(72f, 300f)
                cs.showText("Root Body Line")
                cs.endText()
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
}
