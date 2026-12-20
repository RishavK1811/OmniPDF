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
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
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
import java.util.TreeSet
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.hypot

/**
 * Offline PDF overlay engine for applying translucent watermarks (single, tiled grid, header, footer)
 * and page numbers with isolated per-page graphics context (`resetContext = true`).
 */
@Singleton
class PdfOverlayEngine @Inject constructor(
    private val fileStorageHelper: FileStorageHelper,
    @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher
) {

    fun applyWatermarkAndPageNumbers(
        pdfUri: Uri,
        watermark: WatermarkConfig?,
        pageNumbers: PageNumberConfig?,
        outputFileName: String
    ): Flow<WorkResult<Uri>> = flow {
        if (watermark == null && pageNumbers == null) {
            emit(WorkResult.Error("Select a watermark or page numbering option."))
            return@flow
        }

        val preSanitizedText = watermark?.text?.let(::sanitizeWatermarkText).orEmpty()
        if (pageNumbers == null && preSanitizedText.isBlank()) {
            emit(WorkResult.Error("Enter watermark text or enable page numbers."))
            return@flow
        }

        var tempInputFile: File? = null
        var tempOutputFile: File? = null
        var document: PDDocument? = null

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
            document = PDDocument.load(tempInputFile, fileStorageHelper.newPdfBoxMemorySetting())
            if (document.isEncrypted) {
                emit(WorkResult.Error(LOCKED_PDF_ERROR))
                return@flow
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

            val fontReadyText = if (preSanitizedText.isNotEmpty()) {
                sanitizeForType1Font(preSanitizedText, PDType1Font.HELVETICA_BOLD)
            } else {
                ""
            }
            if (watermark != null && pageNumbers == null && fontReadyText.isBlank()) {
                emit(WorkResult.Error("Watermark text contains no supported characters."))
                return@flow
            }

            val watermarkPageIndices = if (watermark != null && fontReadyText.isNotBlank()) {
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
                    fontReadyText.isNotBlank() &&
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
                val box = page.cropBox ?: page.mediaBox
                val pageLowerX = box.lowerLeftX
                val pageLowerY = box.lowerLeftY
                val rawWidth = box.width
                val rawHeight = box.height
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
                            watermark = watermark,
                            text = fontReadyText,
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
            emit(WorkResult.Progress(percent = 90, message = "Saving PDF..."))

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
            emit(WorkResult.Error(t.message ?: "Failed to apply PDF overlay.", t))
        } finally {
            runCatching { document?.close() }
            tempOutputFile?.delete()
            tempInputFile?.delete()
        }
    }.flowOn(ioDispatcher)

    private fun drawWatermark(
        contentStream: PDPageContentStream,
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
        val font = PDType1Font.HELVETICA_BOLD
        val baseFontSize = WatermarkConfig.clampFontSize(watermark.fontSize)
        val opacity = WatermarkConfig.clampOpacity(watermark.opacity)
        val angleRad = Math.toRadians(WatermarkConfig.clampAngleDegrees(watermark.angleDegrees).toDouble())
        val (red, green, blue) = extractRgb(watermark.colorArgb)
        val rawTextWidthPerPt = font.getStringWidth(text) / 1000f

        val graphicsState = PDExtendedGraphicsState().apply {
            nonStrokingAlphaConstant = opacity
        }

        contentStream.saveGraphicsState()
        contentStream.transform(buildVisualFrameMatrix(pageLowerX, pageLowerY, rawWidth, rawHeight, rotation))
        contentStream.setGraphicsStateParameters(graphicsState)
        contentStream.setNonStrokingColor(red / 255f, green / 255f, blue / 255f)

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
                contentStream.beginText()
                contentStream.setFont(font, effectiveFontSize)
                contentStream.newLineAtOffset(offset.x, offset.y)
                contentStream.showText(text)
                contentStream.endText()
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
                        contentStream.beginText()
                        contentStream.setFont(font, effectiveFontSize)
                        contentStream.newLineAtOffset(offset.x, offset.y)
                        contentStream.showText(text)
                        contentStream.endText()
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
                contentStream.beginText()
                contentStream.setFont(font, baseFontSize)
                contentStream.newLineAtOffset(origin.x, origin.y)
                contentStream.showText(text)
                contentStream.endText()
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
        }
        contentStream.saveGraphicsState()
        contentStream.transform(buildVisualFrameMatrix(pageLowerX, pageLowerY, rawWidth, rawHeight, rotation))
        contentStream.setGraphicsStateParameters(opaqueState)
        contentStream.setNonStrokingColor(30 / 255f, 41 / 255f, 59 / 255f)
        contentStream.beginText()
        contentStream.setFont(font, PAGE_NUMBER_FONT_SIZE)
        contentStream.newLineAtOffset(origin.x, origin.y)
        contentStream.showText(label)
        contentStream.endText()
        contentStream.restoreGraphicsState()
    }

    private fun sanitizeForType1Font(rawText: String, font: PDType1Font): String {
        val normalized = sanitizeWatermarkText(rawText)
        if (normalized.isEmpty()) return ""
        val builder = StringBuilder(normalized.length)
        for (ch in normalized) {
            if (runCatching { font.getStringWidth(ch.toString()) }.isSuccess) {
                builder.append(ch)
            }
        }
        return builder.toString().trim()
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
