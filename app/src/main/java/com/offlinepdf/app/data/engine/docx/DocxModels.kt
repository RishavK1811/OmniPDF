package com.offlinepdf.app.data.engine.docx

/**
 * Security and memory bounds enforced strictly while streaming `.docx` ZIP archives.
 */
object DocxSecurityLimits {
    const val MAX_TOTAL_UNCOMPRESSED_BYTES: Long = 50L * 1024L * 1024L // 50 MB
    const val MAX_SINGLE_XML_BYTES: Long = 10L * 1024L * 1024L // 10 MB
    const val MAX_SINGLE_MEDIA_BYTES: Long = 12L * 1024L * 1024L // 12 MB
    const val MAX_TOTAL_MEDIA_BYTES: Long = 30L * 1024L * 1024L // 30 MB
    const val MAX_ENTRY_COUNT: Int = 500
    const val MAX_COMPRESSION_RATIO: Double = 100.0
    const val RATIO_CHECK_MIN_BYTES: Long = 64L * 1024L
    const val MAX_IMAGE_DECODE_WIDTH_PX: Int = 1200
}

/**
 * Controlled failure carrying a safe, user-facing message (never raw document text).
 */
class DocxParseException(
    val userMessage: String,
    cause: Throwable? = null
) : Exception(userMessage, cause)

enum class DocxAlignment {
    LEFT,
    CENTER,
    RIGHT,
    JUSTIFY
}

data class DocxInlineRun(
    val text: String,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false,
    val strikethrough: Boolean = false,
    val fontSizeSp: Float? = null,
    val colorArgb: Int? = null
)

data class DocxListInfo(
    val isOrdered: Boolean,
    val ordinal: Int,
    val level: Int = 0
)

sealed interface DocxBlock {
    data class Paragraph(
        val runs: List<DocxInlineRun>,
        val headingLevel: Int? = null,
        val isTitle: Boolean = false,
        val isSubtitle: Boolean = false,
        val alignment: DocxAlignment = DocxAlignment.LEFT,
        val listInfo: DocxListInfo? = null,
        val spacingBeforePt: Float? = null,
        val spacingAfterPt: Float? = null
    ) : DocxBlock

    data class Table(
        val rows: List<DocxTableRow>
    ) : DocxBlock

    data class Image(
        val mediaPath: String,
        val altText: String? = null,
        val widthPt: Float? = null,
        val heightPt: Float? = null
    ) : DocxBlock

    data object PageBreak : DocxBlock
}

data class DocxTableRow(
    val cells: List<DocxTableCell>
)

data class DocxTableCell(
    val paragraphs: List<DocxBlock.Paragraph>,
    val gridSpan: Int = 1
)

data class DocxDocument(
    val blocks: List<DocxBlock>,
    val mediaBytes: Map<String, ByteArray>
)
