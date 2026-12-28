package com.offlinepdf.app.data.engine

import android.net.Uri
import com.offlinepdf.app.OfflinePdfApp
import com.offlinepdf.app.data.repository.FileStorageHelper
import com.offlinepdf.app.di.IoDispatcher
import com.offlinepdf.app.domain.model.PageNumberConfig
import com.offlinepdf.app.domain.model.PageNumberPosition
import com.offlinepdf.app.domain.model.WatermarkConfig
import com.offlinepdf.app.domain.model.WatermarkPosition
import com.offlinepdf.app.domain.model.WorkResult
import com.tom_roush.fontbox.ttf.TTFParser
import com.tom_roush.fontbox.ttf.TrueTypeFont
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.blend.BlendMode
import com.tom_roush.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState
import com.tom_roush.pdfbox.pdmodel.graphics.state.RenderingMode
import com.tom_roush.pdfbox.util.Matrix
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import java.io.File
import java.util.TreeSet
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Offline PDF overlay engine for applying translucent watermarks (single, tiled grid, header, footer)
 * and page numbers with isolated per-page graphics context (`resetContext = true`).
 */
@Singleton
class PdfOverlayEngine private constructor(
    private val fileStorageHelper: FileStorageHelper,
    private val ioDispatcher: CoroutineDispatcher,
    private val fallbackFontFiles: List<File>?,
    @Suppress("UNUSED_PARAMETER") marker: Boolean
) {
    @Inject
    constructor(
        fileStorageHelper: FileStorageHelper,
        @IoDispatcher ioDispatcher: CoroutineDispatcher
    ) : this(
        fileStorageHelper = fileStorageHelper,
        ioDispatcher = ioDispatcher,
        fallbackFontFiles = null,
        marker = false
    )

    internal constructor(
        fileStorageHelper: FileStorageHelper,
        ioDispatcher: CoroutineDispatcher,
        fallbackFontFiles: List<File>
    ) : this(
        fileStorageHelper = fileStorageHelper,
        ioDispatcher = ioDispatcher,
        fallbackFontFiles = fallbackFontFiles.toList(),
        marker = true
    )

    fun applyWatermarkAndPageNumbers(
        pdfUri: Uri,
        watermark: WatermarkConfig?,
        pageNumbers: PageNumberConfig?,
        outputFileName: String,
        password: String? = null
    ): Flow<WorkResult<Uri>> = flow {
        if (watermark == null && pageNumbers == null) {
            emit(WorkResult.Error("Select a watermark or page numbering option."))
            return@flow
        }

        val normalizedText = watermark?.text?.let(::normalizeWatermarkText).orEmpty()
        if (pageNumbers == null && normalizedText.isBlank()) {
            emit(WorkResult.Error("Enter watermark text or enable page numbers."))
            return@flow
        }

        var tempInputFile: File? = null
        var tempOutputFile: File? = null
        var document: PDDocument? = null
        var isolatedScratch: FileStorageHelper.IsolatedPdfBoxScratch? = null
        val parsedTtfsToClose = mutableListOf<TrueTypeFont>()

        try {
            currentCoroutineContext().ensureActive()
            emit(WorkResult.Progress(percent = 5, message = "Loading PDF..."))

            tempInputFile = fileStorageHelper.copyUriToTempFile(pdfUri, prefix = "overlay_in_")
            if (!tempInputFile.exists() || !tempInputFile.isFile || tempInputFile.length() <= 0L) {
                emit(WorkResult.Error("The selected file is empty or corrupted."))
                return@flow
            }

            currentCoroutineContext().ensureActive()
            OfflinePdfApp.awaitPdfBoxInit()
            val scratch = fileStorageHelper.openIsolatedPdfBoxScratch().also { isolatedScratch = it }
            document = if (!password.isNullOrEmpty()) {
                PDDocument.load(tempInputFile, password, scratch.memoryUsageSetting)
            } else {
                PDDocument.load(tempInputFile, scratch.memoryUsageSetting)
            }
            val wasEncrypted = document.isEncrypted
            val originalPermission = if (wasEncrypted) {
                val permission = runCatching { document.currentAccessPermission }.getOrNull()
                if (permission == null || !permission.canModify()) {
                    emit(WorkResult.Error(RESTRICTED_PDF_ERROR))
                    return@flow
                }
                PdfSecurityEngine.copyWritableAccessPermission(permission)
            } else {
                null
            }

            val totalPages = document.numberOfPages
            if (totalPages <= 0) {
                emit(WorkResult.Error("The selected PDF contains no pages."))
                return@flow
            }
            if (totalPages > PdfBoxEngine.MAX_PDF_PAGES) {
                emit(WorkResult.Error("This PDF exceeds the ${PdfBoxEngine.MAX_PDF_PAGES}-page safety limit."))
                return@flow
            }

            val watermarkFont: PDFont? = if (watermark != null && normalizedText.isNotEmpty()) {
                resolveWatermarkFont(
                    document = document,
                    text = normalizedText,
                    parsedTtfsToClose = parsedTtfsToClose
                )
            } else {
                null
            }
            if (watermark != null && pageNumbers == null && watermarkFont == null) {
                emit(WorkResult.Error(UNSUPPORTED_FONT_ERROR))
                return@flow
            }

            val watermarkPageIndices = if (watermark != null && watermarkFont != null) {
                parsePageIndices(watermark.pageRangeExpression, totalPages)
            } else {
                emptySet()
            }

            if (watermark != null &&
                watermark.pageRangeExpression.isNotBlank() &&
                watermarkPageIndices.isEmpty() &&
                pageNumbers == null
            ) {
                emit(WorkResult.Error("No valid pages matched the page range (1-$totalPages)."))
                return@flow
            }

            for (index in 0 until totalPages) {
                currentCoroutineContext().ensureActive()
                val applyWatermarkOnPage = watermark != null &&
                    watermarkFont != null &&
                    index in watermarkPageIndices

                if (!applyWatermarkOnPage && pageNumbers == null) {
                    val percent = 10 + (((index + 1) * 75) / totalPages)
                    emit(
                        WorkResult.Progress(
                            percent = percent.coerceIn(10, 85),
                            message = "Updated page ${index + 1} of $totalPages..."
                        )
                    )
                    continue
                }

                val page = document.getPage(index)
                val box = resolveVisiblePageBox(page.cropBox, page.mediaBox)
                val pageLowerX = minOf(box.lowerLeftX, box.upperRightX)
                val pageLowerY = minOf(box.lowerLeftY, box.upperRightY)
                val rawWidth = abs(box.upperRightX - box.lowerLeftX)
                val rawHeight = abs(box.upperRightY - box.lowerLeftY)
                val rotation = normalizeRotation(page.rotation)
                val (visualWidth, visualHeight) = visualPageDimensions(rawWidth, rawHeight, rotation)

                PDPageContentStream(
                    document,
                    page,
                    PDPageContentStream.AppendMode.APPEND,
                    true,
                    true
                ).use { contentStream ->
                    if (applyWatermarkOnPage) {
                        drawWatermark(
                            contentStream = contentStream,
                            font = watermarkFont,
                            watermark = watermark,
                            text = normalizedText,
                            pageLowerX = pageLowerX,
                            pageLowerY = pageLowerY,
                            rawWidth = rawWidth,
                            rawHeight = rawHeight,
                            rotation = rotation,
                            visualWidth = visualWidth,
                            visualHeight = visualHeight,
                            hasPageNumbers = pageNumbers != null
                        )
                    }

                    if (pageNumbers != null) {
                        drawPageNumber(
                            contentStream = contentStream,
                            config = pageNumbers,
                            pageIndex = index,
                            totalPages = totalPages,
                            pageLowerX = pageLowerX,
                            pageLowerY = pageLowerY,
                            rawWidth = rawWidth,
                            rawHeight = rawHeight,
                            rotation = rotation,
                            visualWidth = visualWidth
                        )
                    }
                }

                val percent = 10 + (((index + 1) * 75) / totalPages)
                emit(
                    WorkResult.Progress(
                        percent = percent.coerceIn(10, 85),
                        message = "Updated page ${index + 1} of $totalPages..."
                    )
                )
            }

            currentCoroutineContext().ensureActive()
            if (wasEncrypted) {
                PdfSecurityEngine.protectDocumentAes256(
                    document = document,
                    userPassword = password.orEmpty(),
                    accessPermission = originalPermission ?: AccessPermission()
                )
            }
            emit(WorkResult.Progress(percent = 90, message = "Saving PDF..."))

            // PDDocument.save() subsets registered PDType0Fonts once automatically; do not
            // subset manually here or PDFBox throws on the second pass.
            tempOutputFile = File.createTempFile("overlay_out_", ".pdf", tempInputFile.parentFile)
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
            emit(WorkResult.Error(GENERIC_OVERLAY_ERROR, t))
        } finally {
            runCatching { document?.close() }
            withContext(NonCancellable + ioDispatcher) {
                isolatedScratch?.close()
            }
            parsedTtfsToClose.forEach { ttf -> runCatching { ttf.close() } }
            tempOutputFile?.delete()
            tempInputFile?.delete()
        }
    }.flowOn(ioDispatcher)

    private fun drawWatermark(
        contentStream: PDPageContentStream,
        font: PDFont,
        watermark: WatermarkConfig,
        text: String,
        pageLowerX: Float,
        pageLowerY: Float,
        rawWidth: Float,
        rawHeight: Float,
        rotation: Int,
        visualWidth: Float,
        visualHeight: Float,
        hasPageNumbers: Boolean
    ) {
        if (!visualWidth.isFinite() || !visualHeight.isFinite() || visualWidth <= 0f || visualHeight <= 0f) {
            return
        }
        val baseFontSize = WatermarkConfig.clampFontSize(watermark.fontSize)
        val opacity = WatermarkConfig.clampOpacity(watermark.opacity)
        val angleRad = Math.toRadians(WatermarkConfig.clampAngleDegrees(watermark.angleDegrees).toDouble())
        val (red, green, blue) = extractRgb(watermark.colorArgb)
        val rawTextWidthPerPt = runCatching { font.getStringWidth(text) / 1000f }
            .getOrNull()
            ?.takeIf { it.isFinite() && it > 0f }
            ?: (text.length * 0.55f)

        val graphicsState = PDExtendedGraphicsState().apply {
            nonStrokingAlphaConstant = opacity
            strokingAlphaConstant = opacity
            alphaSourceFlag = false
            blendMode = BlendMode.NORMAL
        }

        contentStream.saveGraphicsState()
        contentStream.transform(buildVisualFrameMatrix(pageLowerX, pageLowerY, rawWidth, rawHeight, rotation))
        contentStream.setGraphicsStateParameters(graphicsState)
        contentStream.setNonStrokingColor(red / 255f, green / 255f, blue / 255f)
        contentStream.setStrokingColor(red / 255f, green / 255f, blue / 255f)

        when (watermark.position) {
            WatermarkPosition.DIAGONAL_CENTER -> {
                val effectiveFontSize = autoScaleFontSizeForDiagonal(
                    requestedFontSize = baseFontSize,
                    textWidthPerPt = rawTextWidthPerPt,
                    pageWidth = visualWidth,
                    pageHeight = visualHeight
                )
                val textWidth = rawTextWidthPerPt * effectiveFontSize
                val center = calculateDiagonalCenter(pageWidth = visualWidth, pageHeight = visualHeight)
                val offset = calculateCenteredTextOffset(textWidth = textWidth, fontSize = effectiveFontSize)

                contentStream.saveGraphicsState()
                contentStream.transform(Matrix.getTranslateInstance(center.x, center.y))
                contentStream.transform(Matrix.getRotateInstance(angleRad, 0f, 0f))
                writeIsolatedText(contentStream, font, effectiveFontSize, offset.x, offset.y, text)
                contentStream.restoreGraphicsState()
            }

            WatermarkPosition.TILED_GRID -> {
                val maxTileDim = maxOf(visualWidth, visualHeight) * 0.72f
                val effectiveFontSize = if (rawTextWidthPerPt > 0f && rawTextWidthPerPt * baseFontSize > maxTileDim) {
                    (maxTileDim / rawTextWidthPerPt).coerceAtLeast(WatermarkConfig.MIN_FONT_SIZE)
                } else {
                    baseFontSize
                }
                val textWidth = rawTextWidthPerPt * effectiveFontSize
                val stepX = (textWidth + maxOf(effectiveFontSize * 2.2f, 64f)).coerceAtLeast(100f)
                val stepY = maxOf(effectiveFontSize * 3.8f, 96f)
                val offset = calculateCenteredTextOffset(textWidth = textWidth, fontSize = effectiveFontSize)

                var rowIndex = 0
                var y = -stepY * 0.5f
                while (y <= visualHeight + stepY * 0.5f) {
                    val staggerX = if (rowIndex % 2 == 1) stepX * 0.5f else 0f
                    var x = -stepX + staggerX
                    while (x <= visualWidth + stepX) {
                        contentStream.saveGraphicsState()
                        contentStream.transform(Matrix.getTranslateInstance(x, y))
                        contentStream.transform(Matrix.getRotateInstance(angleRad, 0f, 0f))
                        writeIsolatedText(contentStream, font, effectiveFontSize, offset.x, offset.y, text)
                        contentStream.restoreGraphicsState()
                        x += stepX
                    }
                    rowIndex++
                    y += stepY
                }
            }

            WatermarkPosition.TOP_HEADER,
            WatermarkPosition.BOTTOM_FOOTER -> {
                val textWidth = rawTextWidthPerPt * baseFontSize
                val origin = calculateWatermarkOrigin(
                    position = watermark.position,
                    pageWidth = visualWidth,
                    pageHeight = visualHeight,
                    textWidth = textWidth,
                    fontSize = baseFontSize,
                    hasBottomPageNumbers = hasPageNumbers
                )
                writeIsolatedText(contentStream, font, baseFontSize, origin.x, origin.y, text)
            }
        }

        contentStream.restoreGraphicsState()
    }

    private fun drawPageNumber(
        contentStream: PDPageContentStream,
        config: PageNumberConfig,
        pageIndex: Int,
        totalPages: Int,
        pageLowerX: Float,
        pageLowerY: Float,
        rawWidth: Float,
        rawHeight: Float,
        rotation: Int,
        visualWidth: Float
    ) {
        val font = PDType1Font.HELVETICA
        val label = config.formatLabel(pageIndex = pageIndex, totalPages = totalPages)
        val textWidth = (font.getStringWidth(label) / 1000f) * PAGE_NUMBER_FONT_SIZE
        val origin = calculatePageNumberOrigin(
            position = config.position,
            pageWidth = visualWidth,
            textWidth = textWidth
        )

        val opaqueState = PDExtendedGraphicsState().apply {
            nonStrokingAlphaConstant = 1.0f
            strokingAlphaConstant = 1.0f
            alphaSourceFlag = false
            blendMode = BlendMode.NORMAL
        }
        contentStream.saveGraphicsState()
        contentStream.transform(buildVisualFrameMatrix(pageLowerX, pageLowerY, rawWidth, rawHeight, rotation))
        contentStream.setGraphicsStateParameters(opaqueState)
        contentStream.setNonStrokingColor(30 / 255f, 41 / 255f, 59 / 255f)
        contentStream.setStrokingColor(30 / 255f, 41 / 255f, 59 / 255f)
        writeIsolatedText(contentStream, font, PAGE_NUMBER_FONT_SIZE, origin.x, origin.y, label)
        contentStream.restoreGraphicsState()
    }

    private fun writeIsolatedText(
        contentStream: PDPageContentStream,
        font: PDFont,
        fontSize: Float,
        offsetX: Float,
        offsetY: Float,
        text: String
    ) {
        contentStream.beginText()
        contentStream.setRenderingMode(RenderingMode.FILL)
        contentStream.setCharacterSpacing(0f)
        contentStream.setWordSpacing(0f)
        contentStream.setHorizontalScaling(100f)
        contentStream.setTextRise(0f)
        contentStream.setFont(font, fontSize)
        contentStream.setTextMatrix(Matrix.getTranslateInstance(offsetX, offsetY))
        contentStream.showText(text)
        contentStream.endText()
    }

    private fun resolveWatermarkFont(
        document: PDDocument,
        text: String,
        parsedTtfsToClose: MutableList<TrueTypeFont>
    ): PDFont? {
        val standardFont = PDType1Font.HELVETICA_BOLD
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

        return null
    }

    data class Point2D(val x: Float, val y: Float)

    data class RgbColor(val red: Int, val green: Int, val blue: Int)

    companion object {
        const val PAGE_NUMBER_FONT_SIZE = 11f
        const val PAGE_NUMBER_BOTTOM_Y = 24f
        const val PAGE_NUMBER_RIGHT_MARGIN = 32f
        const val HEADER_TOP_MARGIN = 24f
        const val FOOTER_BASE_Y = 24f
        const val FOOTER_ABOVE_PAGE_NUMBER_Y = 48f
        private const val DIAGONAL_MAX_FIT_RATIO = 0.85f
        private const val LOCKED_PDF_ERROR =
            "This PDF is password-protected. Unlock it first."
        private const val RESTRICTED_PDF_ERROR =
            "This PDF is restricted from editing. Unlock it with the owner password first."
        private const val UNSUPPORTED_FONT_ERROR =
            "Watermark text contains characters unsupported by available offline fonts."
        private const val GENERIC_OVERLAY_ERROR =
            "Failed to apply PDF overlay. The file may be corrupted or use unsupported features."

        private val ANDROID_DEVANAGARI_FONT_PATHS = listOf(
            "/system/fonts/NotoSansDevanagari-Regular.ttf",
            "/system/fonts/NotoSansDevanagariUI-Regular.ttf",
            "/system/fonts/NotoSerifDevanagari-Regular.ttf"
        )
        private val ANDROID_LATIN_BOLD_FONT_PATHS = listOf(
            "/system/fonts/Roboto-Bold.ttf",
            "/system/fonts/NotoSans-Bold.ttf"
        )
        private val ANDROID_LATIN_REGULAR_FONT_PATHS = listOf(
            "/system/fonts/Roboto-Regular.ttf",
            "/system/fonts/NotoSans-Regular.ttf",
            "/system/fonts/NotoSansSymbols-Regular.ttf",
            "/system/fonts/NotoSansSymbols2-Regular.ttf",
            "/system/fonts/DroidSans.ttf"
        )

        /**
         * Normalizes whitespace and smart punctuation while preserving printable Unicode text
         * (e.g., Devanagari, currency symbols such as `₹`, and accented characters) so the engine
         * can use `PDType1Font` when possible or fall back to subset-embedded `PDType0Font`.
         * Strips control characters, format chars, and non-text symbols (e.g., emojis).
         */
        fun normalizeWatermarkText(raw: String): String {
            val whitespaceNormalized = raw.replace(Regex("[\\r\\n\\t]+"), " ").trim()
            if (whitespaceNormalized.isEmpty()) return ""

            val builder = StringBuilder(whitespaceNormalized.length)
            var index = 0
            while (index < whitespaceNormalized.length) {
                val cp = whitespaceNormalized.codePointAt(index)
                index += Character.charCount(cp)
                when (cp) {
                    0x2013, 0x2014, 0x2212 -> builder.append('-')
                    0x2018, 0x2019, 0x2032 -> builder.append('\'')
                    0x201C, 0x201D, 0x2033 -> builder.append('"')
                    0x2026 -> builder.append("...")
                    0x00A0 -> builder.append(' ')
                    0x2022 -> builder.append('-')
                    else -> {
                        if (isPrintableWatermarkCodePoint(cp)) {
                            builder.appendCodePoint(cp)
                        }
                    }
                }
            }
            return builder.toString().replace(Regex(" {2,}"), " ").trim()
        }

        private fun isPrintableWatermarkCodePoint(cp: Int): Boolean {
            if (cp == 0x20) return true
            if (cp < 0x20 || cp in 0x7F..0x9F || cp > 0xFFFF) return false
            return when (Character.getType(cp)) {
                Character.CONTROL.toInt(),
                Character.FORMAT.toInt(),
                Character.PRIVATE_USE.toInt(),
                Character.SURROGATE.toInt(),
                Character.UNASSIGNED.toInt(),
                Character.OTHER_SYMBOL.toInt() -> false
                else -> true
            }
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

        private fun resolveSystemFontCandidates(
            text: String,
            injectedCandidates: List<File>?
        ): List<File> {
            val prefersDevanagari = containsDevanagari(text)
            if (injectedCandidates != null) {
                if (!prefersDevanagari) return injectedCandidates
                val (devanagariFirst, rest) = injectedCandidates.partition {
                    it.name.contains("devanagari", ignoreCase = true)
                }
                return devanagariFirst + rest
            }

            val orderedPaths = buildList {
                if (prefersDevanagari) {
                    addAll(ANDROID_DEVANAGARI_FONT_PATHS)
                }
                addAll(ANDROID_LATIN_BOLD_FONT_PATHS)
                addAll(ANDROID_LATIN_REGULAR_FONT_PATHS)
                if (!prefersDevanagari) {
                    addAll(ANDROID_DEVANAGARI_FONT_PATHS)
                }
            }
            return orderedPaths.distinct().map(::File)
        }

        private fun isSafeReadableFontFile(file: File): Boolean {
            if (file.path.contains("..")) return false
            val lower = file.name.lowercase()
            if (!lower.endsWith(".ttf") && !lower.endsWith(".otf")) return false
            return runCatching { file.exists() && file.isFile && file.canRead() }.getOrDefault(false)
        }

        private fun ttfCoversAllCodePoints(ttf: TrueTypeFont, text: String): Boolean {
            val cmap = runCatching { ttf.unicodeCmapLookup }.getOrNull() ?: return false
            var index = 0
            while (index < text.length) {
                val cp = text.codePointAt(index)
                index += Character.charCount(cp)
                if (cmap.getGlyphId(cp) == 0) {
                    return false
                }
            }
            return true
        }

        private fun canEncodeWithFont(font: PDType1Font, text: String): Boolean {
            if (text.isEmpty()) return false
            return runCatching { font.encode(text) }.getOrNull()?.isNotEmpty() == true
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

        internal fun resolveVisiblePageBox(
            cropBox: PDRectangle?,
            mediaBox: PDRectangle?
        ): PDRectangle {
            val candidate = cropBox?.takeIf {
                it.width.isFinite() && it.height.isFinite() &&
                    abs(it.width) > 0f && abs(it.height) > 0f
            } ?: mediaBox?.takeIf {
                it.width.isFinite() && it.height.isFinite() &&
                    abs(it.width) > 0f && abs(it.height) > 0f
            }
            return candidate ?: PDRectangle.A4
        }

        /**
         * Normalizes smart punctuation (`–`/`—` -> `-`, curly quotes -> straight quotes, `…` -> `...`,
         * non-breaking space -> space) and strips unsupported non-WinAnsi characters so
         * `PDType1Font.HELVETICA_BOLD` never throws [IllegalArgumentException].
         */
        fun sanitizeWatermarkText(raw: String): String {
            val whitespaceNormalized = raw.replace(Regex("[\\r\\n\\t]+"), " ").trim()
            if (whitespaceNormalized.isEmpty()) return ""

            val builder = StringBuilder(whitespaceNormalized.length)
            for (ch in whitespaceNormalized) {
                when (ch) {
                    '\u2013', '\u2014', '\u2212' -> builder.append('-')
                    '\u2018', '\u2019', '\u2032' -> builder.append('\'')
                    '\u201C', '\u201D', '\u2033' -> builder.append('"')
                    '\u2026' -> builder.append("...")
                    '\u00A0' -> builder.append(' ')
                    '\u2022' -> builder.append('-')
                    else -> {
                        val code = ch.code
                        if (code in 0x20..0x7E || code in 0xA1..0xFF) {
                            builder.append(ch)
                        }
                    }
                }
            }
            return builder.toString().replace(Regex(" {2,}"), " ").trim()
        }

        /**
         * Parses a 1-based page range expression (e.g. `"1-3, 5"`) into sorted 0-based page indices.
         * A blank expression selects all pages `0 until totalPages`.
         * Out-of-bounds values are clamped or skipped safely.
         */
        fun parsePageIndices(expression: String, totalPages: Int): Set<Int> {
            if (totalPages <= 0) return emptySet()
            val trimmed = expression.trim()
            if (trimmed.isEmpty()) {
                return (0 until totalPages).toCollection(TreeSet())
            }

            val result = TreeSet<Int>()
            val normalizedExpr = trimmed
                .replace('\u2013', '-')
                .replace('\u2014', '-')

            for (rawToken in normalizedExpr.split(',')) {
                val token = rawToken.trim()
                if (token.isEmpty()) continue
                if ('-' in token) {
                    val parts = token.split('-')
                    if (parts.size != 2) continue
                    val rawStart = parts[0].trim().toIntOrNull() ?: continue
                    val rawEnd = parts[1].trim().toIntOrNull() ?: continue
                    val low = minOf(rawStart, rawEnd).coerceAtLeast(1)
                    val high = maxOf(rawStart, rawEnd).coerceAtMost(totalPages)
                    if (low <= high) {
                        for (page in low..high) {
                            result.add(page - 1)
                        }
                    }
                } else {
                    val page = token.toIntOrNull() ?: continue
                    if (page in 1..totalPages) {
                        result.add(page - 1)
                    }
                }
            }
            return result
        }

        fun normalizeRotation(rotationDegrees: Int): Int {
            val mod = ((rotationDegrees % 360) + 360) % 360
            return when {
                mod in 45..134 -> 90
                mod in 135..224 -> 180
                mod in 225..314 -> 270
                else -> 0
            }
        }

        fun visualPageDimensions(rawWidth: Float, rawHeight: Float, rotation: Int): Pair<Float, Float> {
            return when (normalizeRotation(rotation)) {
                90, 270 -> rawHeight to rawWidth
                else -> rawWidth to rawHeight
            }
        }

        internal fun buildVisualFrameMatrix(
            pageLowerX: Float,
            pageLowerY: Float,
            rawWidth: Float,
            rawHeight: Float,
            rotation: Int
        ): Matrix {
            return when (normalizeRotation(rotation)) {
                90 -> Matrix.concatenate(
                    Matrix.getTranslateInstance(pageLowerX + rawWidth, pageLowerY),
                    Matrix.getRotateInstance(Math.toRadians(90.0), 0f, 0f)
                )

                180 -> Matrix.concatenate(
                    Matrix.getTranslateInstance(pageLowerX + rawWidth, pageLowerY + rawHeight),
                    Matrix.getRotateInstance(Math.toRadians(180.0), 0f, 0f)
                )

                270 -> Matrix.concatenate(
                    Matrix.getTranslateInstance(pageLowerX, pageLowerY + rawHeight),
                    Matrix.getRotateInstance(Math.toRadians(-90.0), 0f, 0f)
                )

                else -> Matrix.getTranslateInstance(pageLowerX, pageLowerY)
            }
        }

        internal fun autoScaleFontSizeForDiagonal(
            requestedFontSize: Float,
            textWidthPerPt: Float,
            pageWidth: Float,
            pageHeight: Float
        ): Float {
            if (textWidthPerPt <= 0f) return requestedFontSize
            val maxDiagonalWidth = hypot(pageWidth.toDouble(), pageHeight.toDouble()).toFloat() *
                DIAGONAL_MAX_FIT_RATIO
            val actualWidth = textWidthPerPt * requestedFontSize
            return if (actualWidth > maxDiagonalWidth && maxDiagonalWidth > 0f) {
                (maxDiagonalWidth / textWidthPerPt).coerceAtLeast(WatermarkConfig.MIN_FONT_SIZE)
            } else {
                requestedFontSize
            }
        }

        fun extractRgb(colorArgb: Int): RgbColor {
            return RgbColor(
                red = (colorArgb ushr 16) and 0xFF,
                green = (colorArgb ushr 8) and 0xFF,
                blue = colorArgb and 0xFF
            )
        }

        fun calculateDiagonalCenter(
            pageWidth: Float,
            pageHeight: Float,
            pageLowerX: Float = 0f,
            pageLowerY: Float = 0f
        ): Point2D {
            return Point2D(
                x = pageLowerX + (pageWidth / 2f),
                y = pageLowerY + (pageHeight / 2f)
            )
        }

        fun calculateCenteredTextOffset(textWidth: Float, fontSize: Float): Point2D {
            return Point2D(
                x = -textWidth / 2f,
                y = -(fontSize * 0.35f)
            )
        }

        fun calculateWatermarkOrigin(
            position: WatermarkPosition,
            pageWidth: Float,
            pageHeight: Float,
            textWidth: Float,
            fontSize: Float,
            pageLowerX: Float = 0f,
            pageLowerY: Float = 0f,
            hasBottomPageNumbers: Boolean = false
        ): Point2D {
            return when (position) {
                WatermarkPosition.DIAGONAL_CENTER,
                WatermarkPosition.TILED_GRID -> calculateDiagonalCenter(
                    pageWidth = pageWidth,
                    pageHeight = pageHeight,
                    pageLowerX = pageLowerX,
                    pageLowerY = pageLowerY
                )

                WatermarkPosition.TOP_HEADER -> Point2D(
                    x = pageLowerX + ((pageWidth - textWidth) / 2f),
                    y = (pageLowerY + pageHeight - fontSize - HEADER_TOP_MARGIN)
                        .coerceAtLeast(pageLowerY + 12f)
                )

                WatermarkPosition.BOTTOM_FOOTER -> {
                    val baselineOffset = if (hasBottomPageNumbers) {
                        FOOTER_ABOVE_PAGE_NUMBER_Y
                    } else {
                        FOOTER_BASE_Y
                    }
                    Point2D(
                        x = pageLowerX + ((pageWidth - textWidth) / 2f),
                        y = pageLowerY + baselineOffset
                    )
                }
            }
        }

        fun calculatePageNumberOrigin(
            position: PageNumberPosition,
            pageWidth: Float,
            textWidth: Float,
            pageLowerX: Float = 0f,
            pageLowerY: Float = 0f
        ): Point2D {
            val x = when (position) {
                PageNumberPosition.BOTTOM_CENTER -> pageLowerX + ((pageWidth - textWidth) / 2f)
                PageNumberPosition.BOTTOM_RIGHT ->
                    (pageLowerX + pageWidth - textWidth - PAGE_NUMBER_RIGHT_MARGIN)
                        .coerceAtLeast(pageLowerX + 16f)
            }
            return Point2D(x = x, y = pageLowerY + PAGE_NUMBER_BOTTOM_Y)
        }
    }
}
