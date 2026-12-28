package com.offlinepdf.app.data.engine

import android.net.Uri
import com.offlinepdf.app.data.repository.FileStorageHelper
import com.offlinepdf.app.di.IoDispatcher
import com.offlinepdf.app.domain.model.PdfAnnotation
import com.offlinepdf.app.domain.model.WorkResult
import com.tom_roush.fontbox.ttf.TTFParser
import com.tom_roush.fontbox.ttf.TrueTypeFont
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState
import com.tom_roush.pdfbox.util.Matrix
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Offline PDF annotation save engine backed by PDFBox-Android.
 * Embeds normalized pen strokes, translucent highlighter strokes, and multiline text annotations
 * into a new exported PDF copy without modifying the original document.
 */
@Singleton
class PdfAnnotationEngine internal constructor(
    private val fileStorageHelper: FileStorageHelper,
    private val ioDispatcher: CoroutineDispatcher,
    private val fallbackFontFiles: List<File>?
) {

    @Inject
    constructor(
        fileStorageHelper: FileStorageHelper,
        @IoDispatcher ioDispatcher: CoroutineDispatcher
    ) : this(
        fileStorageHelper = fileStorageHelper,
        ioDispatcher = ioDispatcher,
        fallbackFontFiles = null
    )

    fun saveAnnotatedPdf(
        sourcePdfFile: File?,
        sourceUri: Uri?,
        annotations: List<PdfAnnotation>,
        outputFileName: String = defaultEditedFileName()
    ): Flow<WorkResult<Uri>> = flow {
        if (annotations.isEmpty()) {
            emit(WorkResult.Error("Add at least one annotation before saving."))
            return@flow
        }
        if (annotations.size > MAX_ANNOTATIONS_PER_SAVE) {
            emit(WorkResult.Error("Too many annotations (maximum $MAX_ANNOTATIONS_PER_SAVE per save)."))
            return@flow
        }

        var tempInputFile: File? = null
        var tempOutputFile: File? = null
        var document: PDDocument? = null
        val parsedTtfsToClose = mutableListOf<TrueTypeFont>()

        try {
            currentCoroutineContext().ensureActive()
            emit(WorkResult.Progress(percent = 10, message = "Preparing document..."))

            tempInputFile = when {
                sourcePdfFile != null && sourcePdfFile.exists() && sourcePdfFile.length() > 0L -> {
                    fileStorageHelper.copyUriToTempFile(Uri.fromFile(sourcePdfFile), prefix = "annot_in_")
                }

                sourceUri != null -> {
                    fileStorageHelper.copyUriToTempFile(sourceUri, prefix = "annot_in_")
                }

                else -> {
                    emit(WorkResult.Error("No source PDF available to save."))
                    return@flow
                }
            }

            if (!tempInputFile.exists() || !tempInputFile.isFile || tempInputFile.length() <= 0L) {
                emit(WorkResult.Error("The source PDF file is empty or unreadable."))
                return@flow
            }

            document = PDDocument.load(tempInputFile, fileStorageHelper.newPdfBoxMemorySetting())
            if (document.isEncrypted) {
                emit(WorkResult.Error(LOCKED_PDF_ERROR))
                return@flow
            }

            val totalPages = document.numberOfPages
            if (totalPages <= 0) {
                emit(WorkResult.Error("The PDF contains no pages."))
                return@flow
            }
            if (totalPages > PdfBoxEngine.MAX_PDF_PAGES) {
                emit(WorkResult.Error("This PDF exceeds the ${PdfBoxEngine.MAX_PDF_PAGES}-page safety limit."))
                return@flow
            }

            val byPage = annotations.groupBy { it.pageIndex }
            val annotatedPages = byPage.keys.filter { it in 0 until totalPages }.sorted()

            annotatedPages.forEachIndexed { idx, pageIndex ->
                currentCoroutineContext().ensureActive()
                val page = document.getPage(pageIndex)
                val box = page.cropBox ?: page.mediaBox
                val rotation = normalizeRotation(page.rotation)
                val pageAnnotations = byPage[pageIndex].orEmpty()

                PDPageContentStream(
                    document,
                    page,
                    PDPageContentStream.AppendMode.APPEND,
                    true,
                    true
                ).use { contentStream ->
                    for (annotation in pageAnnotations) {
                        when (annotation) {
                            is PdfAnnotation.StrokeAnnotation -> drawStroke(
                                contentStream = contentStream,
                                stroke = annotation,
                                boxLowerX = box.lowerLeftX,
                                boxLowerY = box.lowerLeftY,
                                boxWidth = box.width,
                                boxHeight = box.height,
                                rotation = rotation
                            )

                            is PdfAnnotation.TextAnnotation -> drawText(
                                document = document,
                                contentStream = contentStream,
                                textAnnotation = annotation,
                                boxLowerX = box.lowerLeftX,
                                boxLowerY = box.lowerLeftY,
                                boxWidth = box.width,
                                boxHeight = box.height,
                                rotation = rotation,
                                parsedTtfsToClose = parsedTtfsToClose
                            )
                        }
                    }
                }

                val percent = 20 + (((idx + 1) * 65) / annotatedPages.size.coerceAtLeast(1))
                emit(
                    WorkResult.Progress(
                        percent = percent.coerceIn(20, 85),
                        message = "Embedding annotations (${idx + 1}/${annotatedPages.size})..."
                    )
                )
            }

            currentCoroutineContext().ensureActive()
            emit(WorkResult.Progress(percent = 90, message = "Exporting edited PDF..."))

            tempOutputFile = File.createTempFile(
                "annot_out_",
                ".pdf",
                tempInputFile.parentFile
            )
            document.save(tempOutputFile)
            document.close()
            document = null

            val savedUri = fileStorageHelper.savePdfToDownloads(tempOutputFile, outputFileName)
            emit(WorkResult.Success(savedUri))
        } catch (e: CancellationException) {
            throw e
        } catch (e: InvalidPasswordException) {
            emit(WorkResult.Error(LOCKED_PDF_ERROR, e))
        } catch (t: Throwable) {
            emit(WorkResult.Error(t.message ?: "Failed to save annotated PDF.", t))
        } finally {
            runCatching { document?.close() }
            parsedTtfsToClose.forEach { ttf -> runCatching { ttf.close() } }
            tempOutputFile?.delete()
            tempInputFile?.delete()
        }
    }.flowOn(ioDispatcher)

    private fun drawStroke(
        contentStream: PDPageContentStream,
        stroke: PdfAnnotation.StrokeAnnotation,
        boxLowerX: Float,
        boxLowerY: Float,
        boxWidth: Float,
        boxHeight: Float,
        rotation: Int
    ) {
        val finitePoints = stroke.points.filter { it.x.isFinite() && it.y.isFinite() }
        if (finitePoints.isEmpty()) return
        if (!boxWidth.isFinite() || !boxHeight.isFinite() || boxWidth <= 0f || boxHeight <= 0f) return

        val boundedPoints = decimateStrokePoints(finitePoints, MAX_POINTS_PER_STROKE)
        val visualWidthPt = visualPageWidth(boxWidth, boxHeight, rotation).coerceAtLeast(1f)
        val safeWidthNorm = stroke.strokeWidthNormalized.takeIf { it.isFinite() && it > 0f } ?: 0.005f
        val lineWidthPt = (safeWidthNorm * visualWidthPt).coerceIn(0.5f, 120f)
        val (red, green, blue) = PdfOverlayEngine.extractRgb(stroke.colorArgb)
        val alpha = (stroke.alpha.takeIf { it.isFinite() } ?: 1.0f).coerceIn(0.05f, 1.0f)

        val graphicsState = PDExtendedGraphicsState().apply {
            strokingAlphaConstant = alpha
            nonStrokingAlphaConstant = alpha
        }

        val pdfPoints = boundedPoints.map { pt ->
            mapNormalizedToPdfPoint(
                nx = pt.x,
                ny = pt.y,
                boxLowerX = boxLowerX,
                boxLowerY = boxLowerY,
                boxWidth = boxWidth,
                boxHeight = boxHeight,
                rotation = rotation
            )
        }

        contentStream.saveGraphicsState()
        contentStream.setGraphicsStateParameters(graphicsState)
        contentStream.setStrokingColor(red / 255f, green / 255f, blue / 255f)
        contentStream.setNonStrokingColor(red / 255f, green / 255f, blue / 255f)
        contentStream.setLineWidth(lineWidthPt)
        contentStream.setLineJoinStyle(LINE_JOIN_ROUND)
        contentStream.setLineCapStyle(
            if (stroke.isHighlighter) LINE_CAP_BUTT else LINE_CAP_ROUND
        )

        if (pdfPoints.size == 1) {
            val p = pdfPoints[0]
            if (stroke.isHighlighter) {
                val halfStub = (lineWidthPt * 0.25f).coerceAtLeast(1f)
                contentStream.moveTo(p.x - halfStub, p.y)
                contentStream.lineTo(p.x + halfStub, p.y)
            } else {
                contentStream.moveTo(p.x, p.y)
                contentStream.lineTo(p.x + 0.01f, p.y)
            }
            contentStream.stroke()
        } else {
            var curX = pdfPoints[0].x
            var curY = pdfPoints[0].y
            contentStream.moveTo(curX, curY)

            for (i in 1 until pdfPoints.size - 1) {
                val ctrl = pdfPoints[i]
                val next = pdfPoints[i + 1]
                val midX = (ctrl.x + next.x) / 2f
                val midY = (ctrl.y + next.y) / 2f

                // Exact quadratic-to-cubic Bezier degree elevation.
                val c1x = curX + (2f / 3f) * (ctrl.x - curX)
                val c1y = curY + (2f / 3f) * (ctrl.y - curY)
                val c2x = midX + (2f / 3f) * (ctrl.x - midX)
                val c2y = midY + (2f / 3f) * (ctrl.y - midY)

                contentStream.curveTo(c1x, c1y, c2x, c2y, midX, midY)
                curX = midX
                curY = midY
            }

            val last = pdfPoints.last()
            contentStream.lineTo(last.x, last.y)
            contentStream.stroke()
        }

        contentStream.restoreGraphicsState()
    }

    private fun drawText(
        document: PDDocument,
        contentStream: PDPageContentStream,
        textAnnotation: PdfAnnotation.TextAnnotation,
        boxLowerX: Float,
        boxLowerY: Float,
        boxWidth: Float,
        boxHeight: Float,
        rotation: Int,
        parsedTtfsToClose: MutableList<TrueTypeFont>
    ) {
        if (!textAnnotation.xNormalized.isFinite() ||
            !textAnnotation.yNormalized.isFinite() ||
            !textAnnotation.fontSizeNormalized.isFinite() ||
            textAnnotation.fontSizeNormalized <= 0f ||
            !boxWidth.isFinite() || !boxHeight.isFinite() ||
            boxWidth <= 0f || boxHeight <= 0f
        ) {
            return
        }

        val rawLines = textAnnotation.text
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .replace("\t", "  ")
            .split('\n')
            .map { line -> line.filter { it.code >= 32 } }
        if (rawLines.all { it.isBlank() }) return

        val nonBlankCombined = rawLines.filter { it.isNotBlank() }.joinToString("")
        val resolvedFont = resolveTextAnnotationFont(
            document = document,
            text = nonBlankCombined,
            parsedTtfsToClose = parsedTtfsToClose
        )
        val lines = if (resolvedFont is PDType1Font) {
            sanitizeMultilineForType1Font(textAnnotation.text, resolvedFont)
        } else {
            rawLines
        }
        if (lines.isEmpty()) return

        val visualWidthPt = visualPageWidth(boxWidth, boxHeight, rotation).coerceAtLeast(1f)
        val visualHeightPt = visualPageHeight(boxWidth, boxHeight, rotation).coerceAtLeast(1f)
        val fontSizePt = (textAnnotation.fontSizeNormalized * visualWidthPt).coerceIn(6f, 144f)
        val lineHeightPt = fontSizePt * TEXT_LINE_HEIGHT_MULTIPLIER
        val ascentPt = fontSizePt * TEXT_ASCENT_FACTOR

        val (red, green, blue) = PdfOverlayEngine.extractRgb(textAnnotation.colorArgb)
        val opaqueState = PDExtendedGraphicsState().apply {
            nonStrokingAlphaConstant = 1.0f
        }

        contentStream.saveGraphicsState()
        contentStream.setGraphicsStateParameters(opaqueState)
        contentStream.setNonStrokingColor(red / 255f, green / 255f, blue / 255f)

        val rotationRad = Math.toRadians(rotation.toDouble())
        lines.forEachIndexed { lineIndex, line ->
            if (line.isNotEmpty()) {
                val baselineNy = textAnnotation.yNormalized +
                    ((ascentPt + (lineIndex * lineHeightPt)) / visualHeightPt)
                val origin = mapNormalizedToPdfPoint(
                    nx = textAnnotation.xNormalized,
                    ny = baselineNy,
                    boxLowerX = boxLowerX,
                    boxLowerY = boxLowerY,
                    boxWidth = boxWidth,
                    boxHeight = boxHeight,
                    rotation = rotation
                )

                val lineFont: PDFont
                val lineText: String
                if (runCatching { resolvedFont.encode(line) }.getOrNull()?.isNotEmpty() == true) {
                    lineFont = resolvedFont
                    lineText = line
                } else {
                    lineFont = PDType1Font.HELVETICA
                    lineText = sanitizeMultilineForType1Font(line, lineFont).firstOrNull().orEmpty()
                }
                if (lineText.isNotEmpty()) {
                    contentStream.beginText()
                    contentStream.setFont(lineFont, fontSizePt)
                    contentStream.setTextMatrix(Matrix.getRotateInstance(rotationRad, origin.x, origin.y))
                    contentStream.showText(lineText)
                    contentStream.endText()
                }
            }
        }

        contentStream.restoreGraphicsState()
    }

    private fun resolveTextAnnotationFont(
        document: PDDocument,
        text: String,
        parsedTtfsToClose: MutableList<TrueTypeFont>
    ): PDFont {
        val standardFont = PDType1Font.HELVETICA
        if (canEncodeWithFont(standardFont, text)) {
            return standardFont
        }

        val candidates = resolveSystemFontCandidates(text, fallbackFontFiles)
        for (fontFile in candidates) {
            if (!isSafeReadableFontFile(fontFile)) continue
            val parsedTtf = runCatching { TTFParser().parse(fontFile) }.getOrNull() ?: continue
            if (!ttfCoversAllCodePoints(parsedTtf, text)) {
                runCatching { parsedTtf.close() }
                continue
            }

            val type0Font = runCatching {
                PDType0Font.load(document, parsedTtf, true)
            }.getOrElse {
                runCatching { parsedTtf.close() }
                null
            } ?: continue

            val encoded = runCatching { type0Font.encode(text) }.getOrNull()
            if (encoded == null || encoded.isEmpty()) {
                runCatching { parsedTtf.close() }
                continue
            }

            parsedTtfsToClose.add(parsedTtf)
            addCodePointsToSubset(type0Font, text)
            return type0Font
        }

        return standardFont
    }

    data class PdfPoint(val x: Float, val y: Float)

    companion object {
        const val MAX_ANNOTATIONS_PER_SAVE = 500
        const val MAX_POINTS_PER_STROKE = 2_000
        private const val LINE_CAP_BUTT = 0
        private const val LINE_CAP_ROUND = 1
        private const val LINE_JOIN_ROUND = 1
        private const val TEXT_LINE_HEIGHT_MULTIPLIER = 1.25f
        private const val TEXT_ASCENT_FACTOR = 0.85f
        private const val LOCKED_PDF_ERROR =
            "This PDF is password-protected. Unlock it first."

        private val ANDROID_DEVANAGARI_FONT_PATHS = listOf(
            "/system/fonts/NotoSansDevanagari-Regular.ttf",
            "/system/fonts/NotoSansDevanagariUI-Regular.ttf",
            "/system/fonts/NotoSerifDevanagari-Regular.ttf"
        )
        private val ANDROID_LATIN_FONT_PATHS = listOf(
            "/system/fonts/Roboto-Regular.ttf",
            "/system/fonts/NotoSans-Regular.ttf",
            "/system/fonts/NotoSansSymbols-Regular.ttf",
            "/system/fonts/NotoSansSymbols2-Regular.ttf",
            "/system/fonts/DroidSans.ttf"
        )

        internal fun <T> decimateStrokePoints(points: List<T>, maxPoints: Int = MAX_POINTS_PER_STROKE): List<T> {
            if (maxPoints <= 0) return emptyList()
            if (points.size <= maxPoints) return points
            if (maxPoints == 1) return listOf(points.first())
            val result = ArrayList<T>(maxPoints)
            val lastIndex = points.lastIndex
            val steps = maxPoints - 1
            for (i in 0 until maxPoints) {
                val srcIdx = ((i.toLong() * lastIndex.toLong()) / steps.toLong()).toInt().coerceIn(0, lastIndex)
                result.add(points[srcIdx])
            }
            return result
        }

        private fun canEncodeWithFont(font: PDFont, text: String): Boolean {
            return runCatching {
                val bytes = font.encode(text)
                bytes != null && bytes.isNotEmpty()
            }.getOrDefault(false)
        }

        private fun containsDevanagari(text: String): Boolean {
            var i = 0
            while (i < text.length) {
                val cp = text.codePointAt(i)
                if (cp in 0x0900..0x097F) return true
                i += Character.charCount(cp)
            }
            return false
        }

        private fun resolveSystemFontCandidates(text: String, injected: List<File>?): List<File> {
            val prefersDevanagari = containsDevanagari(text)
            if (injected != null) {
                if (!prefersDevanagari) return injected
                val (devanagariFirst, rest) = injected.partition {
                    it.name.contains("devanagari", ignoreCase = true)
                }
                return devanagariFirst + rest
            }
            val paths = buildList {
                if (prefersDevanagari) addAll(ANDROID_DEVANAGARI_FONT_PATHS)
                addAll(ANDROID_LATIN_FONT_PATHS)
                if (!prefersDevanagari) addAll(ANDROID_DEVANAGARI_FONT_PATHS)
            }
            return paths.distinct().map(::File)
        }

        private fun isSafeReadableFontFile(file: File): Boolean {
            if (file.path.contains("..")) return false
            val lower = file.name.lowercase(Locale.US)
            if (!lower.endsWith(".ttf") && !lower.endsWith(".otf")) return false
            return runCatching { file.exists() && file.isFile && file.canRead() }.getOrDefault(false)
        }

        private fun ttfCoversAllCodePoints(ttf: TrueTypeFont, text: String): Boolean {
            val cmap = runCatching { ttf.unicodeCmapLookup }.getOrNull() ?: return false
            var index = 0
            while (index < text.length) {
                val cp = text.codePointAt(index)
                index += Character.charCount(cp)
                if (cmap.getGlyphId(cp) == 0) return false
            }
            return true
        }

        private fun addCodePointsToSubset(font: PDFont, text: String) {
            if (!runCatching { font.willBeSubset() }.getOrDefault(false)) return
            var index = 0
            while (index < text.length) {
                val cp = text.codePointAt(index)
                runCatching { font.addToSubset(cp) }
                index += Character.charCount(cp)
            }
        }

        fun defaultEditedFileName(nowMs: Long = System.currentTimeMillis()): String {
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(nowMs))
            return "OmniPDF_Edited_$stamp.pdf"
        }

        fun normalizeRotation(rotation: Int): Int {
            return (((rotation % 360) + 360) % 360).let { deg ->
                when {
                    deg in 45..134 -> 90
                    deg in 135..224 -> 180
                    deg in 225..314 -> 270
                    else -> 0
                }
            }
        }

        fun visualPageWidth(boxWidth: Float, boxHeight: Float, rotation: Int): Float {
            return when (normalizeRotation(rotation)) {
                90, 270 -> boxHeight
                else -> boxWidth
            }
        }

        fun visualPageHeight(boxWidth: Float, boxHeight: Float, rotation: Int): Float {
            return when (normalizeRotation(rotation)) {
                90, 270 -> boxWidth
                else -> boxHeight
            }
        }

        /**
         * Maps normalized visual page coordinates (`0f..1f`, top-left origin) into unrotated
         * PDF user-space coordinates accounting for `CropBox`/`MediaBox` origin, bottom-left Y-axis
         * inversion, and page rotation (0 / 90 / 180 / 270 clockwise).
         */
        fun mapNormalizedToPdfPoint(
            nx: Float,
            ny: Float,
            boxLowerX: Float,
            boxLowerY: Float,
            boxWidth: Float,
            boxHeight: Float,
            rotation: Int
        ): PdfPoint {
            val cx = (nx.takeIf { it.isFinite() } ?: 0f).coerceIn(0f, 1f)
            val cy = (ny.takeIf { it.isFinite() } ?: 0f).coerceIn(0f, 1f)
            return when (normalizeRotation(rotation)) {
                90 -> PdfPoint(
                    x = boxLowerX + (cy * boxWidth),
                    y = boxLowerY + (cx * boxHeight)
                )

                180 -> PdfPoint(
                    x = boxLowerX + ((1f - cx) * boxWidth),
                    y = boxLowerY + (cy * boxHeight)
                )

                270 -> PdfPoint(
                    x = boxLowerX + ((1f - cy) * boxWidth),
                    y = boxLowerY + ((1f - cx) * boxHeight)
                )

                else -> PdfPoint(
                    x = boxLowerX + (cx * boxWidth),
                    y = boxLowerY + ((1f - cy) * boxHeight)
                )
            }
        }

        /**
         * Sanitizes multiline user input for PDF Type 1 `WinAnsiEncoding` fonts, replacing common
         * typographic characters and safely substituting unsupported glyphs with `?` so rendering never throws.
         */
        fun sanitizeMultilineForType1Font(
            rawText: String,
            font: PDType1Font = PDType1Font.HELVETICA
        ): List<String> {
            val normalized = rawText
                .replace("\r\n", "\n")
                .replace('\r', '\n')
                .replace("\t", "  ")
            if (normalized.isBlank()) return emptyList()

            return normalized.split('\n').map { line ->
                val mapped = line
                    .replace('\u2013', '-')
                    .replace('\u2014', '-')
                    .replace('\u2018', '\'')
                    .replace('\u2019', '\'')
                    .replace('\u201C', '"')
                    .replace('\u201D', '"')
                    .replace('\u2022', '*')
                    .replace("\u2026", "...")

                val builder = StringBuilder(mapped.length)
                for (ch in mapped) {
                    if (ch.code < 32) continue
                    val supported = runCatching { font.getStringWidth(ch.toString()) }.isSuccess
                    builder.append(if (supported) ch else '?')
                }
                builder.toString()
            }
        }
    }
}
