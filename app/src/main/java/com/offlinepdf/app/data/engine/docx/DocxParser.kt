package com.offlinepdf.app.data.engine.docx

import android.util.Xml
import kotlinx.coroutines.CancellationException
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException
import uniffi.omnipdf_core.DocxCancelFlag
import uniffi.omnipdf_core.DocxException
import uniffi.omnipdf_core.DocxParseLimits
import uniffi.omnipdf_core.NativeDocxAlignment
import uniffi.omnipdf_core.NativeDocxBlock
import uniffi.omnipdf_core.NativeDocxParagraph
import uniffi.omnipdf_core.parseDocxFile
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.PushbackInputStream
import java.nio.file.Files
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipInputStream

/**
 * Lightweight, hardened OOXML `.docx` parser backed strictly by built-in Android APIs
 * (`ZipInputStream` and `XmlPullParser`).
 *
 * Security guarantees:
 * - Magic-byte screening for legacy `.doc` (OLE2 `D0 CF 11 E0`) and non-ZIP files.
 * - Zip-bomb limits on total uncompressed bytes, single XML/media bytes, entry count, and ratio.
 * - Zip-slip / path-traversal rejection on ZIP entries and relationship targets.
 * - XXE-safe XML parsing (`FEATURE_PROCESS_DOCDECL = false`, fail-closed, token-level
 *   `DOCDECL` / custom `ENTITY_REF` rejection via `nextToken()`).
 * - Zero document text logged to Logcat.
 */
class DocxParser(
    private val maxTotalUncompressedBytes: Long = DocxSecurityLimits.MAX_TOTAL_UNCOMPRESSED_BYTES,
    private val maxSingleXmlBytes: Long = DocxSecurityLimits.MAX_SINGLE_XML_BYTES,
    private val maxSingleMediaBytes: Long = DocxSecurityLimits.MAX_SINGLE_MEDIA_BYTES,
    private val maxTotalMediaBytes: Long = DocxSecurityLimits.MAX_TOTAL_MEDIA_BYTES,
    private val maxEntryCount: Int = DocxSecurityLimits.MAX_ENTRY_COUNT,
    private val maxCompressionRatio: Double = DocxSecurityLimits.MAX_COMPRESSION_RATIO,
    private val pullParserFactory: () -> XmlPullParser = { Xml.newPullParser() }
) {

    private data class StyleDefinition(
        val styleId: String,
        val basedOn: String? = null,
        val headingLevel: Int? = null,
        val isTitle: Boolean = false,
        val isSubtitle: Boolean = false,
        val bold: Boolean? = null,
        val italic: Boolean? = null,
        val fontSizePt: Float? = null,
        val colorArgb: Int? = null,
        val alignment: DocxAlignment? = null
    )

    private data class RunStyle(
        val bold: Boolean = false,
        val italic: Boolean = false,
        val underline: Boolean = false,
        val strikethrough: Boolean = false,
        val fontSizeSp: Float? = null,
        val colorArgb: Int? = null
    )

    internal data class ParsedDocxResult(
        val document: DocxDocument,
        val extractedMediaFiles: Map<String, File>
    )

    /**
     * Parses a `.docx` stream under strict size and safety bounds, routing through the hardened
     * Rust (`zip` + `quick-xml`) parser when available and falling back to
     * [parseKotlinReference] only on [UnsatisfiedLinkError].
     * Throws [DocxParseException] with a clean user-facing message on invalid or unsafe files.
     */
    fun parse(
        inputStream: InputStream,
        checkCancellation: (() -> Unit)? = null
    ): DocxDocument {
        checkCancellation?.invoke()
        lastParseUsedRust = false

        var tempDocxFile: File? = null
        var tempMediaDir: File? = null
        var cancelFlag: DocxCancelFlag? = null

        val rustDoc = try {
            val stagedFile = Files.createTempFile("docx_in_", ".docx").toFile().also { tempDocxFile = it }
            val mediaDir = Files.createTempDirectory("docx_media_").toFile().also { tempMediaDir = it }

            var written = 0L
            val buffer = ByteArray(COPY_BUFFER_SIZE)
            FileOutputStream(stagedFile).use { fos ->
                while (true) {
                    checkCancellation?.invoke()
                    val read = inputStream.read(buffer)
                    if (read <= 0) break
                    written += read
                    if (written > maxTotalUncompressedBytes) {
                        throw DocxParseException(
                            "This document is too large to convert safely on this device."
                        )
                    }
                    fos.write(buffer, 0, read)
                }
                fos.flush()
            }

            checkCancellation?.invoke()
            val flag = DocxCancelFlag().also { cancelFlag = it }
            val nativeDoc = parseDocxFile(
                docxPath = stagedFile.absolutePath,
                mediaOutDir = mediaDir.absolutePath,
                limits = buildNativeLimits(),
                cancelFlag = flag
            )
            lastParseUsedRust = true
            val (doc, extractedFiles) = convertNativeDocument(nativeDoc)
            val mediaBytes = LinkedHashMap<String, ByteArray>()
            for ((mediaPath, file) in extractedFiles) {
                checkCancellation?.invoke()
                if (file.isFile && file.length() <= maxSingleMediaBytes) {
                    mediaBytes[mediaPath] = file.readBytes()
                }
            }
            doc.copy(mediaBytes = mediaBytes)
        } catch (_: UnsatisfiedLinkError) {
            tempDocxFile?.let { file ->
                if (file.isFile && file.length() > 0L) {
                    file.inputStream().use { stagedIn ->
                        return parseKotlinReference(stagedIn, checkCancellation)
                    }
                }
            }
            return parseKotlinReference(inputStream, checkCancellation)
        } catch (e: DocxException.Cancelled) {
            throw CancellationException(e.message?.takeIf { it.isNotBlank() } ?: "Operation cancelled.")
        } catch (e: DocxException) {
            throw DocxParseException(
                e.message?.takeIf { it.isNotBlank() } ?: "Unable to read the selected Word document.",
                e
            )
        } catch (e: CancellationException) {
            cancelFlag?.cancel()
            throw e
        } finally {
            try {
                cancelFlag?.close()
            } catch (_: Throwable) {
            }
            tempDocxFile?.delete()
            tempMediaDir?.deleteRecursively()
        }

        return rustDoc
    }

    /**
     * Parses a staged `.docx` [File] directly in Rust, writing referenced `word/media/` assets
     * into [mediaOutDir] so raw image bytes never cross JNI/UniFFI or sit on the JVM heap.
     * Falls back to [parseKotlinReference] only on [UnsatisfiedLinkError].
     */
    internal fun parseFileWithMediaFiles(
        docxFile: File,
        mediaOutDir: File,
        cancelFlag: DocxCancelFlag? = null,
        checkCancellation: (() -> Unit)? = null
    ): ParsedDocxResult {
        checkCancellation?.invoke()
        lastParseUsedRust = false
        return try {
            val nativeDoc = parseDocxFile(
                docxPath = docxFile.absolutePath,
                mediaOutDir = mediaOutDir.absolutePath,
                limits = buildNativeLimits(),
                cancelFlag = cancelFlag
            )
            lastParseUsedRust = true
            val (doc, extractedFiles) = convertNativeDocument(nativeDoc)
            ParsedDocxResult(document = doc, extractedMediaFiles = extractedFiles)
        } catch (_: UnsatisfiedLinkError) {
            val fallbackDoc = docxFile.inputStream().use { stream ->
                parseKotlinReference(stream, checkCancellation)
            }
            ParsedDocxResult(document = fallbackDoc, extractedMediaFiles = emptyMap())
        } catch (e: DocxException.Cancelled) {
            throw CancellationException(e.message?.takeIf { it.isNotBlank() } ?: "Operation cancelled.")
        } catch (e: DocxException) {
            throw DocxParseException(
                e.message?.takeIf { it.isNotBlank() } ?: "Unable to read the selected Word document.",
                e
            )
        }
    }

    private fun buildNativeLimits(): DocxParseLimits = DocxParseLimits(
        maxTotalUncompressedBytes = maxTotalUncompressedBytes.coerceAtLeast(0L).toULong(),
        maxSingleXmlBytes = maxSingleXmlBytes.coerceAtLeast(0L).toULong(),
        maxSingleMediaBytes = maxSingleMediaBytes.coerceAtLeast(0L).toULong(),
        maxTotalMediaBytes = maxTotalMediaBytes.coerceAtLeast(0L).toULong(),
        maxEntryCount = maxEntryCount.coerceAtLeast(0).toUInt(),
        maxCompressionRatio = maxCompressionRatio
    )

    private fun convertNativeDocument(nativeDoc: uniffi.omnipdf_core.NativeDocxDocument): Pair<DocxDocument, Map<String, File>> {
        val extractedFiles = LinkedHashMap<String, File>()
        val blocks = nativeDoc.blocks.map { block ->
            when (block) {
                is NativeDocxBlock.Paragraph -> convertNativeParagraph(block.data)
                is NativeDocxBlock.Table -> DocxBlock.Table(
                    rows = block.rows.map { row ->
                        DocxTableRow(
                            cells = row.cells.map { cell ->
                                DocxTableCell(
                                    paragraphs = cell.paragraphs.map { convertNativeParagraph(it) },
                                    gridSpan = cell.gridSpan
                                )
                            }
                        )
                    }
                )
                is NativeDocxBlock.Image -> {
                    block.extractedPath?.let { extracted ->
                        val file = File(extracted)
                        if (file.isFile) {
                            extractedFiles[block.mediaPath] = file
                        }
                    }
                    DocxBlock.Image(
                        mediaPath = block.mediaPath,
                        altText = block.altText,
                        widthPt = block.widthPt,
                        heightPt = block.heightPt
                    )
                }
                is NativeDocxBlock.PageBreak -> DocxBlock.PageBreak
            }
        }
        return DocxDocument(blocks = blocks, mediaBytes = emptyMap()) to extractedFiles
    }

    private fun convertNativeParagraph(p: NativeDocxParagraph): DocxBlock.Paragraph =
        DocxBlock.Paragraph(
            runs = p.runs.map { r ->
                DocxInlineRun(
                    text = r.text,
                    bold = r.bold,
                    italic = r.italic,
                    underline = r.underline,
                    strikethrough = r.strikethrough,
                    fontSizeSp = r.fontSizeSp,
                    colorArgb = r.colorArgb
                )
            },
            headingLevel = p.headingLevel,
            isTitle = p.isTitle,
            isSubtitle = p.isSubtitle,
            alignment = when (p.alignment) {
                NativeDocxAlignment.LEFT -> DocxAlignment.LEFT
                NativeDocxAlignment.CENTER -> DocxAlignment.CENTER
                NativeDocxAlignment.RIGHT -> DocxAlignment.RIGHT
                NativeDocxAlignment.JUSTIFY -> DocxAlignment.JUSTIFY
            },
            listInfo = p.listInfo?.let { info ->
                DocxListInfo(
                    isOrdered = info.isOrdered,
                    ordinal = info.ordinal,
                    level = info.level
                )
            },
            spacingBeforePt = p.spacingBeforePt,
            spacingAfterPt = p.spacingAfterPt
        )

    /**
     * Pure-Kotlin reference parser retained for `UnsatisfiedLinkError` fallback and side-by-side
     * parity verification against the Rust parser.
     */
    internal fun parseKotlinReference(
        inputStream: InputStream,
        checkCancellation: (() -> Unit)? = null
    ): DocxDocument {
        checkCancellation?.invoke()
        val pushback = PushbackInputStream(inputStream, MAGIC_HEADER_READ_BYTES)
        verifyMagicBytes(pushback)

        var documentXml: ByteArray? = null
        var relsXml: ByteArray? = null
        var stylesXml: ByteArray? = null
        var numberingXml: ByteArray? = null
        val rawMedia = LinkedHashMap<String, ByteArray>()

        var entryCount = 0
        var totalUncompressedBytes = 0L
        var totalMediaBytes = 0L

        try {
            ZipInputStream(pushback).use { zip ->
                while (true) {
                    checkCancellation?.invoke()
                    val entry: ZipEntry = zip.nextEntry ?: break
                    entryCount++
                    if (entryCount > maxEntryCount) {
                        throw DocxParseException(
                            "This document contains too many embedded entries and was blocked for safety."
                        )
                    }

                    val normalizedName = validateAndNormalizeZipPath(entry.name)
                    if (isEncryptedPackageEntry(normalizedName)) {
                        throw DocxParseException(ENCRYPTED_DOCX_MESSAGE)
                    }
                    if (entry.isDirectory) {
                        zip.closeEntry()
                        continue
                    }

                    val lower = normalizedName.lowercase(Locale.US)
                    val isXmlPart = lower == DOCUMENT_XML_PATH ||
                        lower == DOCUMENT_RELS_PATH ||
                        lower == STYLES_XML_PATH ||
                        lower == NUMBERING_XML_PATH
                    val isMediaPart = lower.startsWith(MEDIA_PREFIX) && isSupportedMediaExtension(lower)

                    when {
                        isXmlPart -> {
                            val bytes = readEntryBounded(
                                zip = zip,
                                entry = entry,
                                maxEntryBytes = maxSingleXmlBytes,
                                currentTotalBytes = totalUncompressedBytes,
                                checkCancellation = checkCancellation
                            )
                            totalUncompressedBytes += bytes.size
                            when (lower) {
                                DOCUMENT_XML_PATH -> documentXml = bytes
                                DOCUMENT_RELS_PATH -> relsXml = bytes
                                STYLES_XML_PATH -> stylesXml = bytes
                                NUMBERING_XML_PATH -> numberingXml = bytes
                            }
                        }

                        isMediaPart -> {
                            val bytes = readEntryBounded(
                                zip = zip,
                                entry = entry,
                                maxEntryBytes = maxSingleMediaBytes,
                                currentTotalBytes = totalUncompressedBytes,
                                checkCancellation = checkCancellation
                            )
                            totalUncompressedBytes += bytes.size
                            if (totalMediaBytes + bytes.size <= maxTotalMediaBytes) {
                                rawMedia[normalizedName] = bytes
                                totalMediaBytes += bytes.size
                            }
                        }

                        else -> {
                            // Still drain bounded to guard against hidden zip bombs in skipped entries.
                            val skippedBytes = drainEntryBounded(
                                zip = zip,
                                entry = entry,
                                currentTotalBytes = totalUncompressedBytes,
                                checkCancellation = checkCancellation
                            )
                            totalUncompressedBytes += skippedBytes
                        }
                    }

                    zip.closeEntry()
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: DocxParseException) {
            throw e
        } catch (e: ZipException) {
            throw DocxParseException("This file appears to be corrupted or is not a valid .docx archive.", e)
        } catch (e: EOFException) {
            throw DocxParseException("This file ended unexpectedly and may be incomplete or corrupted.", e)
        } catch (e: IOException) {
            throw DocxParseException("Unable to read the selected Word document.", e)
        }

        val docBytes = documentXml
            ?: throw DocxParseException("This file does not contain readable Word document content.")

        val relsMap = relsXml?.let { parseRelationships(it, checkCancellation) }.orEmpty()
        val stylesMap = stylesXml?.let { parseStyles(it, checkCancellation) }.orEmpty()
        val numberingMap = numberingXml?.let { parseNumbering(it, checkCancellation) }.orEmpty()

        val blocks = parseDocumentBody(
            xmlBytes = docBytes,
            relsMap = relsMap,
            stylesMap = stylesMap,
            numberingMap = numberingMap,
            checkCancellation = checkCancellation
        )

        // Retain only media entries actually referenced by parsed Image blocks.
        val referencedPaths = blocks.filterIsInstance<DocxBlock.Image>().map { it.mediaPath }.toSet()
        val mediaByLower = rawMedia.entries.associate { it.key.lowercase(Locale.US) to it.value }
        val retainedMedia = LinkedHashMap<String, ByteArray>()
        for (path in referencedPaths) {
            val bytes = rawMedia[path] ?: mediaByLower[path.lowercase(Locale.US)]
            if (bytes != null) {
                retainedMedia[path] = bytes
            }
        }

        return DocxDocument(
            blocks = blocks,
            mediaBytes = retainedMedia
        )
    }

    private fun verifyMagicBytes(pushback: PushbackInputStream) {
        val header = ByteArray(MAGIC_HEADER_READ_BYTES)
        var read = 0
        while (read < MAGIC_HEADER_READ_BYTES) {
            val n = pushback.read(header, read, MAGIC_HEADER_READ_BYTES - read)
            if (n <= 0) break
            read += n
        }
        if (read < 4) {
            throw DocxParseException("The selected file is empty or too short to be a valid .docx document.")
        }

        val isOle2 = read >= 4 &&
            header[0] == 0xD0.toByte() &&
            header[1] == 0xCF.toByte() &&
            header[2] == 0x11.toByte() &&
            header[3] == 0xE0.toByte()
        if (isOle2) {
            throw DocxParseException(LEGACY_OR_ENCRYPTED_MESSAGE)
        }

        val isZip = header[0] == 0x50.toByte() &&
            header[1] == 0x4B.toByte() &&
            (
                (header[2] == 0x03.toByte() && header[3] == 0x04.toByte()) ||
                    (header[2] == 0x05.toByte() && header[3] == 0x06.toByte()) ||
                    (header[2] == 0x07.toByte() && header[3] == 0x08.toByte())
                )
        if (!isZip) {
            throw DocxParseException("This file isn't a valid .docx Word document.")
        }

        pushback.unread(header, 0, read)
    }

    private fun readEntryBounded(
        zip: ZipInputStream,
        entry: ZipEntry,
        maxEntryBytes: Long,
        currentTotalBytes: Long,
        checkCancellation: (() -> Unit)?
    ): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(COPY_BUFFER_SIZE)
        var entryBytes = 0L
        val compressedSize = entry.compressedSize

        while (true) {
            checkCancellation?.invoke()
            val read = zip.read(buffer)
            if (read <= 0) break
            entryBytes += read
            if (entryBytes > maxEntryBytes) {
                throw DocxParseException(
                    "This document exceeds the safe embedded file size limit."
                )
            }
            if (currentTotalBytes + entryBytes > maxTotalUncompressedBytes) {
                throw DocxParseException(
                    "This document is too large to convert safely on this device."
                )
            }
            checkCompressionRatio(entryBytes, compressedSize)
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    private fun drainEntryBounded(
        zip: ZipInputStream,
        entry: ZipEntry,
        currentTotalBytes: Long,
        checkCancellation: (() -> Unit)?
    ): Long {
        val buffer = ByteArray(COPY_BUFFER_SIZE)
        var entryBytes = 0L
        val compressedSize = entry.compressedSize

        while (true) {
            checkCancellation?.invoke()
            val read = zip.read(buffer)
            if (read <= 0) break
            entryBytes += read
            if (currentTotalBytes + entryBytes > maxTotalUncompressedBytes) {
                throw DocxParseException(
                    "This document is too large to convert safely on this device."
                )
            }
            checkCompressionRatio(entryBytes, compressedSize)
        }
        return entryBytes
    }

    private fun checkCompressionRatio(uncompressedBytes: Long, compressedSize: Long) {
        if (compressedSize > 0L && uncompressedBytes > DocxSecurityLimits.RATIO_CHECK_MIN_BYTES) {
            val ratio = uncompressedBytes.toDouble() / compressedSize.toDouble()
            if (ratio > maxCompressionRatio) {
                throw DocxParseException(
                    "This archive has an unsafe compression ratio and was blocked for safety."
                )
            }
        }
    }

    private fun createSafeParser(xmlBytes: ByteArray): XmlPullParser {
        val parser = pullParserFactory()
        try {
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
        } catch (t: Throwable) {
            throw DocxParseException(
                "XML security protections are unavailable on this device.",
                t
            )
        }
        runCatching { parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false) }
        runCatching { parser.setFeature(XmlPullParser.FEATURE_VALIDATION, false) }
        runCatching {
            parser.setFeature("http://xml.org/sax/features/external-general-entities", false)
        }
        runCatching {
            parser.setFeature("http://xml.org/sax/features/external-parameter-entities", false)
        }
        // Pass null encoding so XMLPullParser auto-detects UTF-8 / UTF-16 BOM / prolog.
        parser.setInput(ByteArrayInputStream(xmlBytes), null)
        return parser
    }

    private fun nextSafeToken(
        parser: XmlPullParser,
        checkCancellation: (() -> Unit)?
    ): Int {
        while (true) {
            checkCancellation?.invoke()
            val token = parser.nextToken()
            when (token) {
                XmlPullParser.DOCDECL -> {
                    throw DocxParseException(UNSAFE_XML_DECLARATION_MESSAGE)
                }

                XmlPullParser.ENTITY_REF -> {
                    val entityName = parser.name
                    val isNumericRef = entityName != null && entityName.startsWith("#")
                    val isAllowedNamed = entityName != null && entityName in STANDARD_XML_ENTITIES
                    if (!isNumericRef && !isAllowedNamed) {
                        throw DocxParseException(UNSAFE_XML_DECLARATION_MESSAGE)
                    }
                    return token
                }

                XmlPullParser.COMMENT,
                XmlPullParser.IGNORABLE_WHITESPACE,
                XmlPullParser.PROCESSING_INSTRUCTION -> continue

                else -> return token
            }
        }
    }

    private fun parseRelationships(
        xmlBytes: ByteArray,
        checkCancellation: (() -> Unit)?
    ): Map<String, String> {
        val result = HashMap<String, String>()
        val parser = try {
            createSafeParser(xmlBytes)
        } catch (e: DocxParseException) {
            throw e
        } catch (_: Throwable) {
            return emptyMap()
        }

        try {
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG && localName(parser.name) == "Relationship") {
                    val id = attrValue(parser, "Id")
                    val target = attrValue(parser, "Target")
                    val targetMode = attrValue(parser, "TargetMode")
                    if (!id.isNullOrBlank() &&
                        !target.isNullOrBlank() &&
                        !targetMode.equals("External", ignoreCase = true)
                    ) {
                        val resolved = resolveAndValidateRelTarget(target)
                        if (resolved != null) {
                            result[id] = resolved
                        }
                    }
                }
                event = nextSafeToken(parser, checkCancellation)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: DocxParseException) {
            throw e
        } catch (_: XmlPullParserException) {
            return emptyMap()
        } catch (_: IOException) {
            return emptyMap()
        }
        return result
    }

    private fun resolveAndValidateRelTarget(rawTarget: String): String? {
        val trimmed = rawTarget.trim()
        if (trimmed.contains("://") || trimmed.startsWith("mailto:", ignoreCase = true)) {
            return null
        }
        if (trimmed.contains('\u0000')) {
            throw DocxParseException("This document contains an invalid internal link path.")
        }
        val normalized = trimmed.replace('\\', '/')
        if (normalized.startsWith("/") || WINDOWS_DRIVE_REGEX.containsMatchIn(normalized)) {
            throw DocxParseException("This document contains an unsafe absolute reference path.")
        }
        val segments = normalized.split('/')
        if (segments.any { it == ".." }) {
            throw DocxParseException("This document contains an unsafe path traversal reference.")
        }
        val cleanRelative = segments.filter { it.isNotEmpty() && it != "." }.joinToString("/")
        if (cleanRelative.isEmpty()) return null

        return if (cleanRelative.lowercase(Locale.US).startsWith("word/")) {
            cleanRelative
        } else {
            "word/$cleanRelative"
        }
    }

    private fun parseStyles(
        xmlBytes: ByteArray,
        checkCancellation: (() -> Unit)?
    ): Map<String, StyleDefinition> {
        val styles = HashMap<String, StyleDefinition>()
        val parser = try {
            createSafeParser(xmlBytes)
        } catch (e: DocxParseException) {
            throw e
        } catch (_: Throwable) {
            return emptyMap()
        }

        try {
            var currentId: String? = null
            var styleName: String? = null
            var basedOn: String? = null
            var bold: Boolean? = null
            var italic: Boolean? = null
            var fontSizePt: Float? = null
            var colorArgb: Int? = null
            var alignment: DocxAlignment? = null
            var inStyle = false
            var inPPr = false
            var inRPr = false

            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                when (event) {
                    XmlPullParser.START_TAG -> {
                        when (localName(parser.name)) {
                            "style" -> {
                                val type = attrValue(parser, "type")
                                if (type == null || type.equals("paragraph", ignoreCase = true)) {
                                    inStyle = true
                                    currentId = attrValue(parser, "styleId")
                                    styleName = null
                                    basedOn = null
                                    bold = null
                                    italic = null
                                    fontSizePt = null
                                    colorArgb = null
                                    alignment = null
                                }
                            }

                            "name" -> if (inStyle && !inPPr && !inRPr) {
                                styleName = attrValue(parser, "val")
                            }

                            "basedOn" -> if (inStyle && !inPPr && !inRPr) {
                                basedOn = attrValue(parser, "val")
                            }

                            "pPr" -> if (inStyle) inPPr = true
                            "rPr" -> if (inStyle) inRPr = true

                            "jc" -> if (inStyle && inPPr) {
                                alignment = parseAlignment(attrValue(parser, "val"))
                            }

                            "b" -> if (inStyle && inRPr) {
                                bold = parseToggleVal(attrValue(parser, "val"))
                            }

                            "i" -> if (inStyle && inRPr) {
                                italic = parseToggleVal(attrValue(parser, "val"))
                            }

                            "sz" -> if (inStyle && inRPr) {
                                fontSizePt = attrValue(parser, "val")?.toFloatOrNull()?.div(2f)
                            }

                            "color" -> if (inStyle && inRPr) {
                                colorArgb = parseHexColor(attrValue(parser, "val"))
                            }
                        }
                    }

                    XmlPullParser.END_TAG -> {
                        when (localName(parser.name)) {
                            "pPr" -> inPPr = false
                            "rPr" -> inRPr = false
                            "style" -> {
                                if (inStyle && !currentId.isNullOrBlank()) {
                                    val (headingLevel, isTitle, isSubtitle) =
                                        classifyStyle(currentId, styleName)
                                    styles[currentId] = StyleDefinition(
                                        styleId = currentId,
                                        basedOn = basedOn,
                                        headingLevel = headingLevel,
                                        isTitle = isTitle,
                                        isSubtitle = isSubtitle,
                                        bold = bold,
                                        italic = italic,
                                        fontSizePt = fontSizePt,
                                        colorArgb = colorArgb,
                                        alignment = alignment
                                    )
                                }
                                inStyle = false
                                inPPr = false
                                inRPr = false
                                currentId = null
                            }
                        }
                    }
                }
                event = nextSafeToken(parser, checkCancellation)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: DocxParseException) {
            throw e
        } catch (_: Throwable) {
            return emptyMap()
        }

        return styles
    }

    /**
     * Returns a map of `numId` -> `isOrdered` (true for numbered lists, false for bullet lists).
     */
    private fun parseNumbering(
        xmlBytes: ByteArray,
        checkCancellation: (() -> Unit)?
    ): Map<String, Boolean> {
        val abstractIsOrdered = HashMap<String, Boolean>()
        val numToAbstract = HashMap<String, String>()

        val parser = try {
            createSafeParser(xmlBytes)
        } catch (e: DocxParseException) {
            throw e
        } catch (_: Throwable) {
            return emptyMap()
        }

        try {
            var currentAbstractId: String? = null
            var currentNumId: String? = null
            var currentLevel: String? = null

            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                when (event) {
                    XmlPullParser.START_TAG -> {
                        when (localName(parser.name)) {
                            "abstractNum" -> currentAbstractId = attrValue(parser, "abstractNumId")
                            "lvl" -> if (currentAbstractId != null) {
                                currentLevel = attrValue(parser, "ilvl")
                            }

                            "numFmt" -> {
                                if (currentAbstractId != null && (currentLevel == null || currentLevel == "0")) {
                                    val fmt = attrValue(parser, "val")?.lowercase(Locale.US)
                                    val isOrdered = fmt != null && fmt != "bullet" && fmt != "none"
                                    abstractIsOrdered[currentAbstractId] = isOrdered
                                }
                            }

                            "num" -> currentNumId = attrValue(parser, "numId")
                            "abstractNumId" -> if (currentNumId != null) {
                                val ref = attrValue(parser, "val")
                                if (!ref.isNullOrBlank()) {
                                    numToAbstract[currentNumId] = ref
                                }
                            }
                        }
                    }

                    XmlPullParser.END_TAG -> {
                        when (localName(parser.name)) {
                            "lvl" -> currentLevel = null
                            "abstractNum" -> currentAbstractId = null
                            "num" -> currentNumId = null
                        }
                    }
                }
                event = nextSafeToken(parser, checkCancellation)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: DocxParseException) {
            throw e
        } catch (_: Throwable) {
            return emptyMap()
        }

        val resolved = HashMap<String, Boolean>()
        for ((numId, abstractId) in numToAbstract) {
            resolved[numId] = abstractIsOrdered[abstractId] ?: false
        }
        return resolved
    }

    private fun parseDocumentBody(
        xmlBytes: ByteArray,
        relsMap: Map<String, String>,
        stylesMap: Map<String, StyleDefinition>,
        numberingMap: Map<String, Boolean>,
        checkCancellation: (() -> Unit)?
    ): List<DocxBlock> {
        val parser = try {
            createSafeParser(xmlBytes)
        } catch (e: DocxParseException) {
            throw e
        } catch (t: Throwable) {
            throw DocxParseException("Unable to parse Word document XML.", t)
        }

        val blocks = mutableListOf<DocxBlock>()
        val listCounters = HashMap<String, Int>()

        try {
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG) {
                    when (localName(parser.name)) {
                        "p" -> parseParagraphElement(
                            parser = parser,
                            relsMap = relsMap,
                            stylesMap = stylesMap,
                            numberingMap = numberingMap,
                            listCounters = listCounters,
                            outBlocks = blocks,
                            checkCancellation = checkCancellation
                        )

                        "tbl" -> {
                            val table = parseTableElement(
                                parser = parser,
                                relsMap = relsMap,
                                stylesMap = stylesMap,
                                numberingMap = numberingMap,
                                listCounters = listCounters,
                                checkCancellation = checkCancellation
                            )
                            if (table.rows.isNotEmpty()) {
                                blocks += table
                            }
                        }
                    }
                }
                event = nextSafeToken(parser, checkCancellation)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: DocxParseException) {
            throw e
        } catch (e: XmlPullParserException) {
            throw DocxParseException("The Word document contains malformed XML content.", e)
        } catch (e: IOException) {
            throw DocxParseException("Failed while reading Word document content.", e)
        }

        return blocks
    }

    private fun parseParagraphElement(
        parser: XmlPullParser,
        relsMap: Map<String, String>,
        stylesMap: Map<String, StyleDefinition>,
        numberingMap: Map<String, Boolean>,
        listCounters: MutableMap<String, Int>,
        outBlocks: MutableList<DocxBlock>,
        checkCancellation: (() -> Unit)?
    ) {
        val runs = mutableListOf<DocxInlineRun>()
        val pendingImages = mutableListOf<DocxBlock.Image>()
        var styleId: String? = null
        var alignment: DocxAlignment? = null
        var numId: String? = null
        var numLevel = 0
        var spacingBeforePt: Float? = null
        var spacingAfterPt: Float? = null
        var paragraphCharCount = 0

        var inPPr = false
        var inNumPr = false
        var inRun = false
        var inRunPr = false
        var inText = false
        var inDrawing = false
        var inFallback = false
        var currentRunStyle = RunStyle()
        var currentImageWidthPt: Float? = null
        var currentImageHeightPt: Float? = null
        var currentImageAlt: String? = null
        var currentImageRelId: String? = null
        var pendingPageBreakBeforeFlush = false

        val startDepth = parser.depth

        fun flushParagraph(includeListInfo: Boolean) {
            val resolvedStyle = resolveStyleChain(styleId, stylesMap)
            val headingLevel = resolvedStyle?.headingLevel ?: styleId?.let { classifyStyle(it, null).first }
            val isTitle = resolvedStyle?.isTitle == true || styleId?.let { classifyStyle(it, null).second } == true
            val isSubtitle = resolvedStyle?.isSubtitle == true || styleId?.let { classifyStyle(it, null).third } == true

            val listInfo = if (includeListInfo && !numId.isNullOrBlank()) {
                val isOrdered = numberingMap[numId] ?: false
                val counterKey = "$numId:$numLevel"
                val nextOrdinal = (listCounters[counterKey] ?: 0) + 1
                listCounters[counterKey] = nextOrdinal
                DocxListInfo(
                    isOrdered = isOrdered,
                    ordinal = nextOrdinal,
                    level = numLevel
                )
            } else {
                null
            }

            if (runs.isNotEmpty() || listInfo != null) {
                val finalRuns = runs.map { run ->
                    run.copy(
                        bold = run.bold || (resolvedStyle?.bold == true && !run.bold),
                        italic = run.italic || (resolvedStyle?.italic == true && !run.italic),
                        fontSizeSp = run.fontSizeSp ?: resolvedStyle?.fontSizePt,
                        colorArgb = run.colorArgb ?: resolvedStyle?.colorArgb
                    )
                }
                outBlocks += DocxBlock.Paragraph(
                    runs = finalRuns,
                    headingLevel = headingLevel,
                    isTitle = isTitle,
                    isSubtitle = isSubtitle,
                    alignment = alignment ?: resolvedStyle?.alignment ?: DocxAlignment.LEFT,
                    listInfo = listInfo,
                    spacingBeforePt = spacingBeforePt,
                    spacingAfterPt = spacingAfterPt
                )
                runs.clear()
                paragraphCharCount = 0
            }
        }

        fun appendBoundedText(rawText: String, includeListInfoOnSplit: () -> Boolean) {
            var offset = 0
            while (offset < rawText.length) {
                val remaining = MAX_PARAGRAPH_CHARS - paragraphCharCount
                if (remaining <= 0) {
                    flushParagraph(includeListInfo = includeListInfoOnSplit())
                    pendingPageBreakBeforeFlush = true
                    continue
                }
                val chunkEnd = (offset + remaining).coerceAtMost(rawText.length)
                val slice = rawText.substring(offset, chunkEnd)
                runs += currentRunStyle.toRun(slice)
                paragraphCharCount += slice.length
                offset = chunkEnd
                if (paragraphCharCount >= MAX_PARAGRAPH_CHARS && offset < rawText.length) {
                    flushParagraph(includeListInfo = includeListInfoOnSplit())
                    pendingPageBreakBeforeFlush = true
                }
            }
        }

        while (true) {
            val event = nextSafeToken(parser, checkCancellation)
            if (event == XmlPullParser.END_DOCUMENT) break
            when (event) {
                XmlPullParser.START_TAG -> {
                    val tag = localName(parser.name)
                    if (tag == "Fallback") {
                        inFallback = true
                        continue
                    }
                    if (inFallback) continue

                    when (tag) {
                        "pPr" -> if (!inRun) inPPr = true
                        "pStyle" -> if (inPPr) {
                            styleId = attrValue(parser, "val")
                        }

                        "jc" -> if (inPPr) {
                            alignment = parseAlignment(attrValue(parser, "val"))
                        }

                        "spacing" -> if (inPPr) {
                            spacingBeforePt = attrValue(parser, "before")?.toFloatOrNull()
                                ?.takeIf { it.isFinite() }
                                ?.div(20f)
                                ?.coerceIn(0f, MAX_SPACING_PT)
                            spacingAfterPt = attrValue(parser, "after")?.toFloatOrNull()
                                ?.takeIf { it.isFinite() }
                                ?.div(20f)
                                ?.coerceIn(0f, MAX_SPACING_PT)
                        }

                        "numPr" -> if (inPPr) inNumPr = true
                        "ilvl" -> if (inNumPr) {
                            numLevel = (attrValue(parser, "val")?.toIntOrNull() ?: 0).coerceIn(0, 6)
                        }

                        "numId" -> if (inNumPr) {
                            val v = attrValue(parser, "val")
                            if (v != null && v != "0") {
                                numId = v
                            }
                        }

                        "r" -> if (!inPPr) {
                            inRun = true
                            currentRunStyle = RunStyle()
                        }

                        "rPr" -> if (inRun) inRunPr = true
                        "b" -> if (inRunPr) {
                            currentRunStyle = currentRunStyle.copy(bold = parseToggleVal(attrValue(parser, "val")))
                        }

                        "i" -> if (inRunPr) {
                            currentRunStyle = currentRunStyle.copy(italic = parseToggleVal(attrValue(parser, "val")))
                        }

                        "u" -> if (inRunPr) {
                            val uVal = attrValue(parser, "val")
                            currentRunStyle = currentRunStyle.copy(
                                underline = !uVal.equals("none", ignoreCase = true)
                            )
                        }

                        "strike", "dstrike" -> if (inRunPr) {
                            currentRunStyle = currentRunStyle.copy(
                                strikethrough = parseToggleVal(attrValue(parser, "val"))
                            )
                        }

                        "sz" -> if (inRunPr) {
                            val pt = attrValue(parser, "val")?.toFloatOrNull()?.div(2f)
                            if (pt != null && pt > 0f) {
                                currentRunStyle = currentRunStyle.copy(fontSizeSp = pt)
                            }
                        }

                        "color" -> if (inRunPr) {
                            parseHexColor(attrValue(parser, "val"))?.let { color ->
                                currentRunStyle = currentRunStyle.copy(colorArgb = color)
                            }
                        }

                        "t" -> if (inRun && !inRunPr && !inDrawing) inText = true
                        "tab" -> if (inRun && !inRunPr && !inDrawing) {
                            runs += currentRunStyle.toRun("\t")
                        }

                        "br" -> if (inRun && !inRunPr && !inDrawing) {
                            val brType = attrValue(parser, "type")
                            if (brType.equals("page", ignoreCase = true)) {
                                if (runs.isNotEmpty()) {
                                    flushParagraph(includeListInfo = !pendingPageBreakBeforeFlush)
                                }
                                outBlocks += DocxBlock.PageBreak
                                pendingPageBreakBeforeFlush = true
                            } else {
                                runs += currentRunStyle.toRun("\n")
                            }
                        }

                        "lastRenderedPageBreak" -> if (!inPPr && !inDrawing) {
                            if (runs.isNotEmpty()) {
                                flushParagraph(includeListInfo = !pendingPageBreakBeforeFlush)
                            }
                            outBlocks += DocxBlock.PageBreak
                            pendingPageBreakBeforeFlush = true
                        }

                        "drawing" -> if (inRun) {
                            inDrawing = true
                            currentImageWidthPt = null
                            currentImageHeightPt = null
                            currentImageAlt = null
                            currentImageRelId = null
                        }

                        "extent" -> if (inDrawing) {
                            val cx = attrValue(parser, "cx")?.toDoubleOrNull()
                            val cy = attrValue(parser, "cy")?.toDoubleOrNull()
                            if (cx != null && cx.isFinite() && cx > 0.0) {
                                currentImageWidthPt = (cx.coerceAtMost(MAX_IMAGE_EMU) / EMU_PER_POINT).toFloat()
                            }
                            if (cy != null && cy.isFinite() && cy > 0.0) {
                                currentImageHeightPt = (cy.coerceAtMost(MAX_IMAGE_EMU) / EMU_PER_POINT).toFloat()
                            }
                        }

                        "docPr" -> if (inDrawing) {
                            currentImageAlt = attrValue(parser, "descr") ?: attrValue(parser, "name")
                        }

                        "blip" -> if (inDrawing) {
                            val embedId = attrValue(parser, "embed")
                            if (!embedId.isNullOrBlank()) {
                                currentImageRelId = embedId
                            }
                        }

                        "imagedata" -> if (inRun && !inDrawing) {
                            val relId = attrValue(parser, "id")
                            val path = relId?.let { relsMap[it] }
                            if (path != null) {
                                pendingImages += DocxBlock.Image(mediaPath = path)
                            }
                        }
                    }
                }

                XmlPullParser.TEXT,
                XmlPullParser.CDSECT,
                XmlPullParser.ENTITY_REF -> {
                    if (inText && !inFallback) {
                        val txt = parser.text
                        if (!txt.isNullOrEmpty()) {
                            appendBoundedText(txt) { !pendingPageBreakBeforeFlush }
                        }
                    }
                }

                XmlPullParser.END_TAG -> {
                    val tag = localName(parser.name)
                    if (tag == "Fallback") {
                        inFallback = false
                        continue
                    }
                    if (inFallback) continue

                    when (tag) {
                        "t" -> inText = false
                        "rPr" -> inRunPr = false
                        "numPr" -> inNumPr = false
                        "pPr" -> inPPr = false
                        "drawing" -> {
                            val relId = currentImageRelId
                            val path = relId?.let { relsMap[it] }
                            if (path != null) {
                                pendingImages += DocxBlock.Image(
                                    mediaPath = path,
                                    altText = currentImageAlt,
                                    widthPt = currentImageWidthPt,
                                    heightPt = currentImageHeightPt
                                )
                            }
                            inDrawing = false
                        }

                        "r" -> inRun = false
                        "p" -> if (parser.depth == startDepth) {
                            flushParagraph(includeListInfo = !pendingPageBreakBeforeFlush)
                            if (pendingImages.isNotEmpty()) {
                                outBlocks.addAll(pendingImages)
                            }
                            return
                        }
                    }
                }
            }
        }
    }

    private fun parseTableElement(
        parser: XmlPullParser,
        relsMap: Map<String, String>,
        stylesMap: Map<String, StyleDefinition>,
        numberingMap: Map<String, Boolean>,
        listCounters: MutableMap<String, Int>,
        checkCancellation: (() -> Unit)?
    ): DocxBlock.Table {
        val rows = mutableListOf<DocxTableRow>()
        val startDepth = parser.depth

        while (true) {
            val event = nextSafeToken(parser, checkCancellation)
            if (event == XmlPullParser.END_DOCUMENT) break
            when (event) {
                XmlPullParser.START_TAG -> {
                    if (localName(parser.name) == "tr") {
                        val row = parseTableRowElement(
                            parser = parser,
                            relsMap = relsMap,
                            stylesMap = stylesMap,
                            numberingMap = numberingMap,
                            listCounters = listCounters,
                            checkCancellation = checkCancellation
                        )
                        if (row.cells.isNotEmpty()) {
                            rows += row
                        }
                    }
                }

                XmlPullParser.END_TAG -> {
                    if (localName(parser.name) == "tbl" && parser.depth == startDepth) {
                        break
                    }
                }
            }
        }
        return DocxBlock.Table(rows = rows)
    }

    private fun parseTableRowElement(
        parser: XmlPullParser,
        relsMap: Map<String, String>,
        stylesMap: Map<String, StyleDefinition>,
        numberingMap: Map<String, Boolean>,
        listCounters: MutableMap<String, Int>,
        checkCancellation: (() -> Unit)?
    ): DocxTableRow {
        val cells = mutableListOf<DocxTableCell>()
        val startDepth = parser.depth

        while (true) {
            val event = nextSafeToken(parser, checkCancellation)
            if (event == XmlPullParser.END_DOCUMENT) break
            when (event) {
                XmlPullParser.START_TAG -> {
                    if (localName(parser.name) == "tc") {
                        cells += parseTableCellElement(
                            parser = parser,
                            relsMap = relsMap,
                            stylesMap = stylesMap,
                            numberingMap = numberingMap,
                            listCounters = listCounters,
                            checkCancellation = checkCancellation
                        )
                    }
                }

                XmlPullParser.END_TAG -> {
                    if (localName(parser.name) == "tr" && parser.depth == startDepth) {
                        break
                    }
                }
            }
        }
        return DocxTableRow(cells = cells)
    }

    private fun parseTableCellElement(
        parser: XmlPullParser,
        relsMap: Map<String, String>,
        stylesMap: Map<String, StyleDefinition>,
        numberingMap: Map<String, Boolean>,
        listCounters: MutableMap<String, Int>,
        checkCancellation: (() -> Unit)?
    ): DocxTableCell {
        val cellBlocks = mutableListOf<DocxBlock>()
        var gridSpan = 1
        val startDepth = parser.depth

        while (true) {
            val event = nextSafeToken(parser, checkCancellation)
            if (event == XmlPullParser.END_DOCUMENT) break
            when (event) {
                XmlPullParser.START_TAG -> {
                    when (localName(parser.name)) {
                        "gridSpan" -> {
                            gridSpan = (attrValue(parser, "val")?.toIntOrNull() ?: 1).coerceIn(1, 32)
                        }

                        "p" -> parseParagraphElement(
                            parser = parser,
                            relsMap = relsMap,
                            stylesMap = stylesMap,
                            numberingMap = numberingMap,
                            listCounters = listCounters,
                            outBlocks = cellBlocks,
                            checkCancellation = checkCancellation
                        )
                    }
                }

                XmlPullParser.END_TAG -> {
                    if (localName(parser.name) == "tc" && parser.depth == startDepth) {
                        break
                    }
                }
            }
        }
        return DocxTableCell(
            paragraphs = cellBlocks.filterIsInstance<DocxBlock.Paragraph>(),
            gridSpan = gridSpan
        )
    }

    private fun resolveStyleChain(
        styleId: String?,
        stylesMap: Map<String, StyleDefinition>
    ): StyleDefinition? {
        if (styleId.isNullOrBlank()) return null
        var current = stylesMap[styleId] ?: return null
        var headingLevel = current.headingLevel
        var isTitle = current.isTitle
        var isSubtitle = current.isSubtitle
        var bold = current.bold
        var italic = current.italic
        var fontSizePt = current.fontSizePt
        var colorArgb = current.colorArgb
        var alignment = current.alignment

        val visited = HashSet<String>()
        var nextId = current.basedOn
        while (!nextId.isNullOrBlank() && visited.add(nextId)) {
            val parent = stylesMap[nextId] ?: break
            if (headingLevel == null) headingLevel = parent.headingLevel
            if (!isTitle) isTitle = parent.isTitle
            if (!isSubtitle) isSubtitle = parent.isSubtitle
            if (bold == null) bold = parent.bold
            if (italic == null) italic = parent.italic
            if (fontSizePt == null) fontSizePt = parent.fontSizePt
            if (colorArgb == null) colorArgb = parent.colorArgb
            if (alignment == null) alignment = parent.alignment
            nextId = parent.basedOn
        }

        return current.copy(
            headingLevel = headingLevel,
            isTitle = isTitle,
            isSubtitle = isSubtitle,
            bold = bold,
            italic = italic,
            fontSizePt = fontSizePt,
            colorArgb = colorArgb,
            alignment = alignment
        )
    }

    private fun RunStyle.toRun(text: String): DocxInlineRun = DocxInlineRun(
        text = text,
        bold = bold,
        italic = italic,
        underline = underline,
        strikethrough = strikethrough,
        fontSizeSp = fontSizeSp,
        colorArgb = colorArgb
    )

    companion object {
        @Volatile
        internal var lastParseUsedRust: Boolean = false
            private set

        internal fun isRustBackendAvailable(): Boolean {
            return try {
                uniffi.omnipdf_core.rustEngineVersion().startsWith("omnipdf-core/")
            } catch (_: UnsatisfiedLinkError) {
                false
            }
        }

        private const val DOCUMENT_XML_PATH = "word/document.xml"
        private const val DOCUMENT_RELS_PATH = "word/_rels/document.xml.rels"
        private const val STYLES_XML_PATH = "word/styles.xml"
        private const val NUMBERING_XML_PATH = "word/numbering.xml"
        private const val MEDIA_PREFIX = "word/media/"
        private const val EMU_PER_POINT = 12700.0
        const val MAX_IMAGE_EMU = 100_000_000.0
        const val MAX_SPACING_PT = 200f
        const val MAX_PARAGRAPH_CHARS = 50_000
        private const val COPY_BUFFER_SIZE = 16 * 1024
        private const val MAGIC_HEADER_READ_BYTES = 8
        private const val UNSAFE_XML_DECLARATION_MESSAGE =
            "This document contains unsupported XML declarations and was blocked for safety."
        private val STANDARD_XML_ENTITIES = setOf("amp", "lt", "gt", "quot", "apos")

        private const val LEGACY_OR_ENCRYPTED_MESSAGE =
            "Legacy .doc and password-protected Word files aren't supported. Please save as an unprotected .docx and try again."
        private const val ENCRYPTED_DOCX_MESSAGE =
            "Password-protected .docx files aren't supported. Please remove the password in Word and try again."

        private val WINDOWS_DRIVE_REGEX = Regex("^[a-zA-Z]:")
        private val SUPPORTED_MEDIA_EXTENSIONS = setOf(".png", ".jpg", ".jpeg", ".webp", ".bmp", ".gif")

        /**
         * Validates and normalizes a ZIP entry path, rejecting any Zip Slip / traversal attempt.
         */
        fun validateAndNormalizeZipPath(entryName: String): String {
            if (entryName.isBlank() || entryName.contains('\u0000')) {
                throw DocxParseException("This document contains an invalid archive entry name.")
            }
            val normalized = entryName.replace('\\', '/')
            if (normalized.startsWith("/") || WINDOWS_DRIVE_REGEX.containsMatchIn(normalized)) {
                throw DocxParseException("This document contains an unsafe absolute path entry.")
            }
            val segments = normalized.split('/')
            if (segments.any { it == ".." }) {
                throw DocxParseException("This document contains an unsafe path traversal entry.")
            }
            return segments.filter { it.isNotEmpty() && it != "." }.joinToString("/")
        }

        private fun isEncryptedPackageEntry(normalizedPath: String): Boolean {
            val lower = normalizedPath.lowercase(Locale.US)
            return lower == "encryptioninfo" ||
                lower == "encryptedpackage" ||
                lower.endsWith("/encryptioninfo") ||
                lower.endsWith("/encryptedpackage")
        }

        private fun isSupportedMediaExtension(lowerPath: String): Boolean =
            SUPPORTED_MEDIA_EXTENSIONS.any { lowerPath.endsWith(it) }

        private fun localName(rawName: String?): String {
            if (rawName == null) return ""
            val colon = rawName.indexOf(':')
            return if (colon >= 0) rawName.substring(colon + 1) else rawName
        }

        private fun attrValue(parser: XmlPullParser, localAttr: String): String? {
            for (i in 0 until parser.attributeCount) {
                val name = parser.getAttributeName(i)
                if (localName(name) == localAttr) {
                    return parser.getAttributeValue(i)
                }
            }
            return null
        }

        private fun parseToggleVal(raw: String?): Boolean {
            if (raw == null) return true
            return !raw.equals("false", ignoreCase = true) && raw != "0"
        }

        private fun parseAlignment(raw: String?): DocxAlignment = when (raw?.lowercase(Locale.US)) {
            "center" -> DocxAlignment.CENTER
            "right", "end" -> DocxAlignment.RIGHT
            "both", "distribute", "justify" -> DocxAlignment.JUSTIFY
            else -> DocxAlignment.LEFT
        }

        private fun parseHexColor(raw: String?): Int? {
            if (raw.isNullOrBlank() || raw.equals("auto", ignoreCase = true)) return null
            val clean = raw.removePrefix("#").trim()
            if (clean.length != 6) return null
            val rgb = clean.toIntOrNull(16) ?: return null
            return (0xFF shl 24) or rgb
        }

        private fun classifyStyle(styleId: String?, styleName: String?): Triple<Int?, Boolean, Boolean> {
            val candidates = listOfNotNull(styleId, styleName)
            for (raw in candidates) {
                val compact = raw.replace(" ", "").lowercase(Locale.US)
                if (compact == "title") return Triple(null, true, false)
                if (compact == "subtitle") return Triple(null, false, true)
                if (compact.startsWith("heading")) {
                    val level = compact.removePrefix("heading").toIntOrNull()
                    if (level != null && level in 1..6) {
                        return Triple(level, false, false)
                    }
                }
            }
            return Triple(null, false, false)
        }
    }
}
