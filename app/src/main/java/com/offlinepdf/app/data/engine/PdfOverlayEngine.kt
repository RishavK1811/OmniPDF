package com.offlinepdf.app.data.engine

import android.net.Uri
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
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Offline PDF overlay engine for applying translucent watermarks and page numbers
 * with isolated per-page graphics context (`resetContext = true`).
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

        val sanitizedWatermarkText = watermark?.text
            ?.let { sanitizeForType1Font(it, PDType1Font.HELVETICA_BOLD) }
            .orEmpty()
        if (pageNumbers == null && sanitizedWatermarkText.isBlank()) {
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

            document = PDDocument.load(tempInputFile, MemoryUsageSetting.setupTempFileOnly())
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

            for (index in 0 until totalPages) {
                currentCoroutineContext().ensureActive()
                val page = document.getPage(index)
                val box = page.cropBox ?: page.mediaBox
                val pageLowerX = box.lowerLeftX
                val pageLowerY = box.lowerLeftY
                val pageWidth = box.width
                val pageHeight = box.height

                PDPageContentStream(
                    document,
                    page,
                    PDPageContentStream.AppendMode.APPEND,
                    true,
                    true
                ).use { contentStream ->
                    if (watermark != null && sanitizedWatermarkText.isNotBlank()) {
                        drawWatermark(
                            contentStream = contentStream,
                            watermark = watermark,
                            text = sanitizedWatermarkText,
                            pageLowerX = pageLowerX,
                            pageLowerY = pageLowerY,
                            pageWidth = pageWidth,
                            pageHeight = pageHeight,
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
                            pageWidth = pageWidth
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
        pageWidth: Float,
        pageHeight: Float,
        hasPageNumbers: Boolean
    ) {
        val font = PDType1Font.HELVETICA_BOLD
        val fontSize = WatermarkConfig.clampFontSize(watermark.fontSize)
        val opacity = WatermarkConfig.clampOpacity(watermark.opacity)
        val textWidth = (font.getStringWidth(text) / 1000f) * fontSize
        val (red, green, blue) = extractRgb(watermark.colorArgb)

        val graphicsState = PDExtendedGraphicsState().apply {
            nonStrokingAlphaConstant = opacity
        }

        contentStream.saveGraphicsState()
        contentStream.setGraphicsStateParameters(graphicsState)
        contentStream.setNonStrokingColor(red / 255f, green / 255f, blue / 255f)

        when (watermark.position) {
            WatermarkPosition.DIAGONAL_CENTER -> {
                val center = calculateDiagonalCenter(
                    pageWidth = pageWidth,
                    pageHeight = pageHeight,
                    pageLowerX = pageLowerX,
                    pageLowerY = pageLowerY
                )
                val offset = calculateCenteredTextOffset(textWidth = textWidth, fontSize = fontSize)
                contentStream.transform(Matrix.getTranslateInstance(center.x, center.y))
                contentStream.beginText()
                contentStream.setFont(font, fontSize)
                contentStream.setTextMatrix(Matrix.getRotateInstance(Math.toRadians(45.0), 0f, 0f))
                contentStream.newLineAtOffset(offset.x, offset.y)
                contentStream.showText(text)
                contentStream.endText()
            }

            WatermarkPosition.TOP_HEADER,
            WatermarkPosition.BOTTOM_FOOTER -> {
                val origin = calculateWatermarkOrigin(
                    position = watermark.position,
                    pageWidth = pageWidth,
                    pageHeight = pageHeight,
                    textWidth = textWidth,
                    fontSize = fontSize,
                    pageLowerX = pageLowerX,
                    pageLowerY = pageLowerY,
                    hasBottomPageNumbers = hasPageNumbers
                )
                contentStream.beginText()
                contentStream.setFont(font, fontSize)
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
        pageWidth: Float
    ) {
        val font = PDType1Font.HELVETICA
        val label = config.formatLabel(pageIndex = pageIndex, totalPages = totalPages)
        val textWidth = (font.getStringWidth(label) / 1000f) * PAGE_NUMBER_FONT_SIZE
        val origin = calculatePageNumberOrigin(
            position = config.position,
            pageWidth = pageWidth,
            textWidth = textWidth,
            pageLowerX = pageLowerX,
            pageLowerY = pageLowerY
        )

        val opaqueState = PDExtendedGraphicsState().apply {
            nonStrokingAlphaConstant = 1.0f
        }
        contentStream.saveGraphicsState()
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
        val normalized = rawText.replace(Regex("[\\r\\n\\t]+"), " ").trim()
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
        private const val LOCKED_PDF_ERROR =
            "This PDF is password-protected. Unlock it first."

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
                WatermarkPosition.DIAGONAL_CENTER -> calculateDiagonalCenter(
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
