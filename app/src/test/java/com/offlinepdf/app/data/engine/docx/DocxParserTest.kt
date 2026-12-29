package com.offlinepdf.app.data.engine.docx

import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import uniffi.omnipdf_core.DocxCancelFlag
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DocxParserTest {

    private val parser = DocxParser()

    @Test
    fun `parses headings, inline formatting, lists, tables, page breaks, and Unicode`() {
        val stylesXml = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <w:styles xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
              <w:style w:type="paragraph" w:styleId="Title">
                <w:name w:val="Title"/>
              </w:style>
              <w:style w:type="paragraph" w:styleId="Heading1">
                <w:name w:val="heading 1"/>
              </w:style>
            </w:styles>
        """.trimIndent()

        val numberingXml = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <w:numbering xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
              <w:abstractNum w:abstractNumId="1">
                <w:lvl w:ilvl="0"><w:numFmt w:val="bullet"/></w:lvl>
              </w:abstractNum>
              <w:abstractNum w:abstractNumId="2">
                <w:lvl w:ilvl="0"><w:numFmt w:val="decimal"/></w:lvl>
              </w:abstractNum>
              <w:num w:numId="10"><w:abstractNumId w:val="1"/></w:num>
              <w:num w:numId="20"><w:abstractNumId w:val="2"/></w:num>
            </w:numbering>
        """.trimIndent()

        val documentXml = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
              <w:body>
                <w:p>
                  <w:pPr><w:pStyle w:val="Title"/><w:jc w:val="center"/></w:pPr>
                  <w:r><w:t>Quarterly Report</w:t></w:r>
                </w:p>
                <w:p>
                  <w:pPr><w:pStyle w:val="Heading1"/></w:pPr>
                  <w:r><w:t>Summary</w:t></w:r>
                </w:p>
                <w:p>
                  <w:r><w:rPr><w:b/></w:rPr><w:t>Bold </w:t></w:r>
                  <w:r><w:rPr><w:i/></w:rPr><w:t>Italic </w:t></w:r>
                  <w:r><w:rPr><w:u w:val="single"/><w:color w:val="FF0000"/><w:sz w:val="28"/></w:rPr><w:t>Underline ₹500 नमस्ते</w:t></w:r>
                </w:p>
                <w:p>
                  <w:pPr><w:numPr><w:ilvl w:val="0"/><w:numId w:val="10"/></w:numPr></w:pPr>
                  <w:r><w:t>First bullet</w:t></w:r>
                </w:p>
                <w:p>
                  <w:pPr><w:numPr><w:ilvl w:val="0"/><w:numId w:val="20"/></w:numPr></w:pPr>
                  <w:r><w:t>Step one</w:t></w:r>
                </w:p>
                <w:p>
                  <w:pPr><w:numPr><w:ilvl w:val="0"/><w:numId w:val="20"/></w:numPr></w:pPr>
                  <w:r><w:t>Step two</w:t></w:r>
                </w:p>
                <w:p>
                  <w:r><w:br w:type="page"/></w:r>
                </w:p>
                <w:tbl>
                  <w:tr>
                    <w:tc><w:p><w:r><w:t>Item</w:t></w:r></w:p></w:tc>
                    <w:tc><w:p><w:r><w:t>Amount</w:t></w:r></w:p></w:tc>
                  </w:tr>
                  <w:tr>
                    <w:tc><w:p><w:r><w:t>Book</w:t></w:r></w:p></w:tc>
                    <w:tc><w:p><w:r><w:t>₹250</w:t></w:r></w:p></w:tc>
                  </w:tr>
                </w:tbl>
              </w:body>
            </w:document>
        """.trimIndent()

        val docxBytes = buildZip(
            mapOf(
                "word/styles.xml" to stylesXml.toByteArray(Charsets.UTF_8),
                "word/numbering.xml" to numberingXml.toByteArray(Charsets.UTF_8),
                "word/document.xml" to documentXml.toByteArray(Charsets.UTF_8)
            )
        )

        val doc = parser.parse(ByteArrayInputStream(docxBytes))
        val blocks = doc.blocks

        // Title
        val title = blocks[0] as DocxBlock.Paragraph
        assertTrue(title.isTitle)
        assertEquals(DocxAlignment.CENTER, title.alignment)
        assertEquals("Quarterly Report", title.runs.joinToString("") { it.text })

        // Heading 1
        val h1 = blocks[1] as DocxBlock.Paragraph
        assertEquals(1, h1.headingLevel)
        assertEquals("Summary", h1.runs.joinToString("") { it.text })

        // Inline styles + Unicode (₹ + Hindi)
        val styled = blocks[2] as DocxBlock.Paragraph
        assertEquals(3, styled.runs.size)
        assertTrue(styled.runs[0].bold)
        assertTrue(styled.runs[1].italic)
        assertTrue(styled.runs[2].underline)
        assertEquals(14f, styled.runs[2].fontSizeSp!!, 0.01f)
        assertEquals(0xFFFF0000.toInt(), styled.runs[2].colorArgb)
        assertTrue(styled.runs[2].text.contains("₹500"))
        assertTrue(styled.runs[2].text.contains("नमस्ते"))

        // Bullet & numbered lists
        val bullet = blocks[3] as DocxBlock.Paragraph
        assertNotNull(bullet.listInfo)
        assertFalse(bullet.listInfo!!.isOrdered)
        assertEquals(1, bullet.listInfo!!.ordinal)

        val step1 = blocks[4] as DocxBlock.Paragraph
        assertTrue(step1.listInfo!!.isOrdered)
        assertEquals(1, step1.listInfo!!.ordinal)

        val step2 = blocks[5] as DocxBlock.Paragraph
        assertTrue(step2.listInfo!!.isOrdered)
        assertEquals(2, step2.listInfo!!.ordinal)

        // Page break
        assertTrue(blocks[6] is DocxBlock.PageBreak)

        // Table
        val table = blocks[7] as DocxBlock.Table
        assertEquals(2, table.rows.size)
        assertEquals("Item", table.rows[0].cells[0].paragraphs[0].runs.joinToString("") { it.text })
        assertEquals("₹250", table.rows[1].cells[1].paragraphs[0].runs.joinToString("") { it.text })
    }

    @Test
    fun `zip bomb protection rejects excessive entry count and oversized XML`() {
        val strictEntryParser = DocxParser(maxEntryCount = 5)
        val manyEntries = (1..10).associate { i ->
            "word/extra_$i.xml" to "<x/>".toByteArray(Charsets.UTF_8)
        } + ("word/document.xml" to "<w:document/>".toByteArray(Charsets.UTF_8))
        val manyZip = buildZip(manyEntries)

        val entryError = runCatching { strictEntryParser.parse(ByteArrayInputStream(manyZip)) }
            .exceptionOrNull()
        assertTrue(entryError is DocxParseException)

        val strictSizeParser = DocxParser(maxSingleXmlBytes = 1024L)
        val bigXml = "<w:document><w:body>${"A".repeat(4096)}</w:body></w:document>"
        val bigZip = buildZip(mapOf("word/document.xml" to bigXml.toByteArray(Charsets.UTF_8)))

        val sizeError = runCatching { strictSizeParser.parse(ByteArrayInputStream(bigZip)) }
            .exceptionOrNull()
        assertTrue(sizeError is DocxParseException)
    }

    @Test
    fun `zip slip protection rejects traversal entries and traversal relationships`() {
        val evilEntryZip = buildZip(
            mapOf(
                "../../evil.xml" to "<evil/>".toByteArray(Charsets.UTF_8),
                "word/document.xml" to "<w:document/>".toByteArray(Charsets.UTF_8)
            )
        )
        val entryErr = runCatching { parser.parse(ByteArrayInputStream(evilEntryZip)) }
            .exceptionOrNull()
        assertTrue(entryErr is DocxParseException)

        val evilRels = """
            <?xml version="1.0" encoding="UTF-8"?>
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
              <Relationship Id="rId1" Type="image" Target="../../etc/passwd"/>
            </Relationships>
        """.trimIndent()
        val evilRelsZip = buildZip(
            mapOf(
                "word/_rels/document.xml.rels" to evilRels.toByteArray(Charsets.UTF_8),
                "word/document.xml" to "<w:document><w:body/></w:document>".toByteArray(Charsets.UTF_8)
            )
        )
        val relErr = runCatching { parser.parse(ByteArrayInputStream(evilRelsZip)) }
            .exceptionOrNull()
        assertTrue(relErr is DocxParseException)
    }

    @Test
    fun `xxe doctype declaration is rejected safely`() {
        val xxeXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <!DOCTYPE foo [<!ENTITY xxe SYSTEM "file:///etc/passwd">]>
            <w:document><w:body><w:p><w:r><w:t>&xxe;</w:t></w:r></w:p></w:body></w:document>
        """.trimIndent()
        val zip = buildZip(mapOf("word/document.xml" to xxeXml.toByteArray(Charsets.UTF_8)))

        val err = runCatching { parser.parse(ByteArrayInputStream(zip)) }.exceptionOrNull()
        assertTrue(err is DocxParseException)
    }

    @Test
    fun `legacy doc, encrypted docx, and corrupt files fail with controlled errors`() {
        // Legacy OLE2 .doc magic bytes (D0 CF 11 E0 A1 B1 1A E1)
        val legacyDoc = byteArrayOf(
            0xD0.toByte(), 0xCF.toByte(), 0x11.toByte(), 0xE0.toByte(),
            0xA1.toByte(), 0xB1.toByte(), 0x1A.toByte(), 0xE1.toByte(),
            0, 0, 0, 0
        )
        val legacyErr = runCatching { parser.parse(ByteArrayInputStream(legacyDoc)) }
            .exceptionOrNull()
        assertTrue(legacyErr is DocxParseException)

        // Encrypted OOXML package containing EncryptionInfo
        val encryptedZip = buildZip(
            mapOf("EncryptionInfo" to byteArrayOf(1, 2, 3, 4))
        )
        val encryptedErr = runCatching { parser.parse(ByteArrayInputStream(encryptedZip)) }
            .exceptionOrNull()
        assertTrue(encryptedErr is DocxParseException)

        // Random corrupt bytes
        val corrupt = byteArrayOf(0x01, 0x02, 0x03, 0x04, 0x05, 0x06)
        val corruptErr = runCatching { parser.parse(ByteArrayInputStream(corrupt)) }
            .exceptionOrNull()
        assertTrue(corruptErr is DocxParseException)
    }

    @Test
    fun `rejects UTF-16 and comment-padded DOCTYPE while allowing literal DOCTYPE text and entities`() {
        // 1. UTF-16LE with BOM containing DOCTYPE
        val utf16Xml = """
            <?xml version="1.0" encoding="UTF-16"?>
            <!DOCTYPE foo [<!ENTITY xxe SYSTEM "file:///etc/passwd">]>
            <w:document><w:body><w:p><w:r><w:t>&xxe;</w:t></w:r></w:p></w:body></w:document>
        """.trimIndent()
        val utf16Bytes = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + utf16Xml.toByteArray(Charsets.UTF_16LE)
        val utf16Err = runCatching {
            parser.parse(ByteArrayInputStream(buildZip(mapOf("word/document.xml" to utf16Bytes))))
        }.exceptionOrNull()
        assertTrue("Expected DocxParseException for UTF-16 DOCTYPE, got $utf16Err", utf16Err is DocxParseException)

        // 2. Comment-padded (>4 KB) DOCTYPE bypass attempt
        val padding = "<!-- " + "x".repeat(5000) + " -->\n"
        val paddedXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            $padding<!DOCTYPE foo [<!ENTITY xxe "boom">]>
            <w:document><w:body><w:p><w:r><w:t>&xxe;</w:t></w:r></w:p></w:body></w:document>
        """.trimIndent()
        val paddedErr = runCatching {
            parser.parse(ByteArrayInputStream(buildZip(mapOf("word/document.xml" to paddedXml.toByteArray(Charsets.UTF_8)))))
        }.exceptionOrNull()
        assertTrue("Expected DocxParseException for >4 KB padded DOCTYPE, got $paddedErr", paddedErr is DocxParseException)

        // 3. Legitimate body text mentioning <!DOCTYPE plus standard/numeric XML entities
        val safeXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
              <w:body>
                <w:p><w:r><w:t>Example: &lt;!DOCTYPE html&gt; &amp; &quot;ok&quot; &#x20B9;10</w:t></w:r></w:p>
                <w:p><w:r><w:t><![CDATA[Raw <!DOCTYPE note>]]></w:t></w:r></w:p>
              </w:body>
            </w:document>
        """.trimIndent()
        val doc = parser.parse(ByteArrayInputStream(buildZip(mapOf("word/document.xml" to safeXml.toByteArray(Charsets.UTF_8)))))
        val p1 = (doc.blocks[0] as DocxBlock.Paragraph).runs.joinToString("") { it.text }
        val p2 = (doc.blocks[1] as DocxBlock.Paragraph).runs.joinToString("") { it.text }
        assertEquals("Example: <!DOCTYPE html> & \"ok\" ₹10", p1)
        assertEquals("Raw <!DOCTYPE note>", p2)
    }

    @Test
    fun `clamps infinite image extent and extreme spacing and splits huge paragraphs`() {
        val relsXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
              <Relationship Id="rId1" Type="image" Target="media/img.png"/>
            </Relationships>
        """.trimIndent()
        val hugeText = "A".repeat(DocxParser.MAX_PARAGRAPH_CHARS + 250)
        val xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"
                        xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
                        xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"
                        xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
              <w:body>
                <w:p>
                  <w:pPr><w:spacing w:before="-500" w:after="999999"/></w:pPr>
                  <w:r>
                    <w:drawing>
                      <wp:inline>
                        <wp:extent cx="1e309" cy="-42"/>
                        <a:graphic><a:graphicData><pic:pic xmlns:pic="http://schemas.openxmlformats.org/drawingml/2006/picture">
                          <pic:blipFill><a:blip r:embed="rId1"/></pic:blipFill>
                        </pic:pic></a:graphicData></a:graphic>
                      </wp:inline>
                    </w:drawing>
                  </w:r>
                  <w:r><w:t>$hugeText</w:t></w:r>
                </w:p>
              </w:body>
            </w:document>
        """.trimIndent()
        val zip = buildZip(
            mapOf(
                "word/_rels/document.xml.rels" to relsXml.toByteArray(Charsets.UTF_8),
                "word/document.xml" to xml.toByteArray(Charsets.UTF_8),
                "word/media/img.png" to byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47)
            )
        )

        val doc = parser.parse(ByteArrayInputStream(zip))
        val paragraphs = doc.blocks.filterIsInstance<DocxBlock.Paragraph>()
        assertEquals(2, paragraphs.size)
        assertEquals(DocxParser.MAX_PARAGRAPH_CHARS, paragraphs[0].runs.sumOf { it.text.length })
        assertEquals(250, paragraphs[1].runs.sumOf { it.text.length })
        assertEquals(0f, paragraphs[0].spacingBeforePt!!, 0.001f)
        assertEquals(DocxParser.MAX_SPACING_PT, paragraphs[0].spacingAfterPt!!, 0.001f)

        val image = doc.blocks.filterIsInstance<DocxBlock.Image>().single()
        assertNull("Infinite cx must be rejected", image.widthPt)
        assertNull("Negative cy must be rejected", image.heightPt)
    }

    @Test
    fun `checkCancellation aborts parsing promptly`() {
        val xml = "<w:document><w:body><w:p><w:r><w:t>Hello</w:t></w:r></w:p></w:body></w:document>"
        val zip = buildZip(mapOf("word/document.xml" to xml.toByteArray(Charsets.UTF_8)))
        var ticks = 0
        val err = runCatching {
            parser.parse(ByteArrayInputStream(zip)) {
                ticks++
                if (ticks >= 2) throw CancellationException("cancelled")
            }
        }.exceptionOrNull()
        assertTrue("Expected CancellationException, got $err", err is CancellationException)
    }

    @Test
    fun `rust DOCX parser is active and matches kotlin reference across headings, tables, lists, images, and Unicode`() {
        assertTrue("Rust backend must be active", DocxParser.isRustBackendAvailable())

        val stylesXml = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <w:styles xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
              <w:style w:type="paragraph" w:styleId="Title">
                <w:name w:val="Title"/>
                <w:rPr><w:b/><w:sz w:val="36"/></w:rPr>
              </w:style>
              <w:style w:type="paragraph" w:styleId="Subtitle">
                <w:name w:val="Subtitle"/>
                <w:rPr><w:i/><w:color w:val="475569"/></w:rPr>
              </w:style>
              <w:style w:type="paragraph" w:styleId="Heading1">
                <w:name w:val="heading 1"/>
                <w:pPr><w:jc w:val="left"/></w:pPr>
              </w:style>
              <w:style w:type="paragraph" w:styleId="HeadingChild">
                <w:name w:val="Custom Heading Child"/>
                <w:basedOn w:val="Heading1"/>
              </w:style>
            </w:styles>
        """.trimIndent()

        val numberingXml = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <w:numbering xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
              <w:abstractNum w:abstractNumId="1">
                <w:lvl w:ilvl="0"><w:numFmt w:val="bullet"/></w:lvl>
              </w:abstractNum>
              <w:abstractNum w:abstractNumId="2">
                <w:lvl w:ilvl="0"><w:numFmt w:val="decimal"/></w:lvl>
              </w:abstractNum>
              <w:num w:numId="10"><w:abstractNumId w:val="1"/></w:num>
              <w:num w:numId="20"><w:abstractNumId w:val="2"/></w:num>
            </w:numbering>
        """.trimIndent()

        val relsXml = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
              <Relationship Id="rIdPng" Type="image" Target="media/sample.png"/>
              <Relationship Id="rIdJpg" Type="image" Target="media/photo.jpg"/>
            </Relationships>
        """.trimIndent()

        val documentXml = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"
                        xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
                        xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"
                        xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
              <w:body>
                <w:p>
                  <w:pPr><w:pStyle w:val="Title"/><w:jc w:val="center"/><w:spacing w:before="120" w:after="240"/></w:pPr>
                  <w:r><w:t>OmniPDF रिपोर्ट</w:t></w:r>
                </w:p>
                <w:p>
                  <w:pPr><w:pStyle w:val="Subtitle"/></w:pPr>
                  <w:r><w:t>हिंदी और English ₹1,250 ✅</w:t></w:r>
                </w:p>
                <w:p>
                  <w:pPr><w:pStyle w:val="HeadingChild"/></w:pPr>
                  <w:r><w:t>अनुभाग 1: सारांश</w:t></w:r>
                </w:p>
                <w:p>
                  <w:r><w:rPr><w:b/><w:i/></w:rPr><w:t>BoldItalic </w:t></w:r>
                  <w:r><w:rPr><w:u w:val="single"/><w:strike/><w:color w:val="0EA5E9"/><w:sz w:val="26"/></w:rPr><w:t>Styled नमस्ते</w:t></w:r>
                </w:p>
                <w:p>
                  <w:pPr><w:numPr><w:ilvl w:val="0"/><w:numId w:val="10"/></w:numPr></w:pPr>
                  <w:r><w:t>Bullet item</w:t></w:r>
                </w:p>
                <w:p>
                  <w:pPr><w:numPr><w:ilvl w:val="1"/><w:numId w:val="20"/></w:numPr></w:pPr>
                  <w:r><w:t>Numbered step 1</w:t></w:r>
                </w:p>
                <w:p>
                  <w:pPr><w:numPr><w:ilvl w:val="1"/><w:numId w:val="20"/></w:numPr></w:pPr>
                  <w:r><w:t>Numbered step 2</w:t></w:r>
                </w:p>
                <w:tbl>
                  <w:tr>
                    <w:tc><w:tcPr><w:gridSpan w:val="2"/></w:tcPr><w:p><w:r><w:t>Header Span</w:t></w:r></w:p></w:tc>
                  </w:tr>
                  <w:tr>
                    <w:tc><w:p><w:r><w:t>Row A</w:t></w:r></w:p><w:p><w:r><w:t>Line 2</w:t></w:r></w:p></w:tc>
                    <w:tc><w:p><w:r><w:t>₹500</w:t></w:r></w:p></w:tc>
                  </w:tr>
                </w:tbl>
                <w:p>
                  <w:r>
                    <w:drawing>
                      <wp:inline>
                        <wp:extent cx="1270000" cy="635000"/>
                        <wp:docPr id="1" name="Logo" descr="Sample PNG"/>
                        <a:graphic><a:graphicData><pic:pic xmlns:pic="http://schemas.openxmlformats.org/drawingml/2006/picture">
                          <pic:blipFill><a:blip r:embed="rIdPng"/></pic:blipFill>
                        </pic:pic></a:graphicData></a:graphic>
                      </wp:inline>
                    </w:drawing>
                  </w:r>
                  <w:r>
                    <w:drawing>
                      <wp:inline>
                        <wp:extent cx="2540000" cy="1905000"/>
                        <wp:docPr id="2" name="Photo"/>
                        <a:graphic><a:graphicData><pic:pic xmlns:pic="http://schemas.openxmlformats.org/drawingml/2006/picture">
                          <pic:blipFill><a:blip r:embed="rIdJpg"/></pic:blipFill>
                        </pic:pic></a:graphicData></a:graphic>
                      </wp:inline>
                    </w:drawing>
                  </w:r>
                </w:p>
                <w:p>
                  <w:r><w:br w:type="page"/></w:r>
                </w:p>
                <w:p>
                  <w:r><w:t>Page 2 text</w:t></w:r>
                </w:p>
              </w:body>
            </w:document>
        """.trimIndent()

        val pngBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3, 4)
        val jpgBytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 5, 6, 7, 8)
        val docxBytes = buildZip(
            mapOf(
                "word/styles.xml" to stylesXml.toByteArray(Charsets.UTF_8),
                "word/numbering.xml" to numberingXml.toByteArray(Charsets.UTF_8),
                "word/_rels/document.xml.rels" to relsXml.toByteArray(Charsets.UTF_8),
                "word/document.xml" to documentXml.toByteArray(Charsets.UTF_8),
                "word/media/sample.png" to pngBytes,
                "word/media/photo.jpg" to jpgBytes
            )
        )

        val rustDoc = parser.parse(ByteArrayInputStream(docxBytes))
        assertTrue("Expected Rust backend to parse DOCX", DocxParser.lastParseUsedRust)
        val kotlinDoc = parser.parseKotlinReference(ByteArrayInputStream(docxBytes))

        assertEquals(kotlinDoc.blocks, rustDoc.blocks)
        assertEquals(kotlinDoc.mediaBytes.keys, rustDoc.mediaBytes.keys)
        assertTrue(rustDoc.mediaBytes.getValue("word/media/sample.png").contentEquals(pngBytes))
        assertTrue(rustDoc.mediaBytes.getValue("word/media/photo.jpg").contentEquals(jpgBytes))

        // Verify file-based extraction avoids JVM mediaBytes map and writes exact bytes to scoped dir
        val tempDir = Files.createTempDirectory("docx_parity_media_").toFile()
        val stagedDocx = Files.createTempFile(tempDir.toPath(), "in_", ".docx").toFile()
        val mediaOut = tempDir.resolve("media")
        try {
            stagedDocx.writeBytes(docxBytes)
            val parsedResult = parser.parseFileWithMediaFiles(stagedDocx, mediaOut)
            assertTrue(DocxParser.lastParseUsedRust)
            assertTrue(parsedResult.document.mediaBytes.isEmpty())
            assertEquals(2, parsedResult.extractedMediaFiles.size)
            assertTrue(parsedResult.extractedMediaFiles.getValue("word/media/sample.png").readBytes().contentEquals(pngBytes))
            assertTrue(parsedResult.extractedMediaFiles.getValue("word/media/photo.jpg").readBytes().contentEquals(jpgBytes))

            // Verify DocxCancelFlag maps to CancellationException cleanly
            val cancelFlag = DocxCancelFlag()
            try {
                cancelFlag.cancel()
                val cancelErr = runCatching {
                    parser.parseFileWithMediaFiles(stagedDocx, mediaOut, cancelFlag = cancelFlag)
                }.exceptionOrNull()
                assertTrue("Expected CancellationException, got $cancelErr", cancelErr is CancellationException)
            } finally {
                cancelFlag.close()
            }
        } finally {
            tempDir.deleteRecursively()
        }
    }

    private fun buildZip(entries: Map<String, ByteArray>): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zip ->
            for ((name, bytes) in entries) {
                val entry = ZipEntry(name)
                zip.putNextEntry(entry)
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return baos.toByteArray()
    }
}
