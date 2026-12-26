package com.offlinepdf.app.data.engine

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import androidx.core.graphics.scale
import androidx.exifinterface.media.ExifInterface
import com.offlinepdf.app.data.repository.FileStorageHelper
import com.offlinepdf.app.di.IoDispatcher
import com.offlinepdf.app.domain.model.MarginOption
import com.offlinepdf.app.domain.model.PageSizeOption
import com.offlinepdf.app.domain.model.WorkResult
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt

/**
 * Offline Image-to-PDF engine with bounded decoding, EXIF orientation normalization,
 * and immediate bitmap recycling to prevent OOM on large photo batches.
 */
@Singleton
class ImageToPdfEngine @Inject constructor(
    private val fileStorageHelper: FileStorageHelper,
    @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher
) {

    fun convertImagesToPdf(
        imageUris: List<Uri>,
        pageSize: PageSizeOption,
        margin: MarginOption,
        jpegQuality: Int,
        outputFileName: String
    ): Flow<WorkResult<Uri>> = flow {
        if (imageUris.isEmpty()) {
            emit(WorkResult.Error("Select at least 1 image to convert."))
            return@flow
        }
        if (imageUris.size > MAX_IMAGES_BATCH) {
            emit(WorkResult.Error("Select at most $MAX_IMAGES_BATCH images per PDF."))
            return@flow
        }

        val clampedQuality = jpegQuality.coerceIn(40, 100) / 100f
        var document: PDDocument? = null
        var isolatedScratch: FileStorageHelper.IsolatedPdfBoxScratch? = null
        var activeTempImageFile: File? = null
        var tempOutputFile: File? = null
        var workTempDir: File? = null

        try {
            currentCoroutineContext().ensureActive()
            emit(
                WorkResult.Progress(
                    percent = 5,
                    message = "Preparing ${imageUris.size} image(s)..."
                )
            )

            val scratch = fileStorageHelper.openIsolatedPdfBoxScratch().also { isolatedScratch = it }
            document = PDDocument(scratch.memoryUsageSetting)

            imageUris.forEachIndexed { index, uri ->
                currentCoroutineContext().ensureActive()

                var decodedBitmap: Bitmap? = null
                var uprightBitmap: Bitmap? = null
                var tempImageFile: File? = null

                try {
                    tempImageFile = fileStorageHelper.copyUriToTempFile(uri, prefix = "img_in_")
                    activeTempImageFile = tempImageFile
                    if (workTempDir == null) {
                        workTempDir = tempImageFile.parentFile
                    }

                    if (tempImageFile.length() <= 0L) {
                        emit(WorkResult.Error("Image ${index + 1} is empty (0 bytes)."))
                        return@flow
                    }

                    val boundsOptions = BitmapFactory.Options().apply {
                        inJustDecodeBounds = true
                    }
                    BitmapFactory.decodeFile(tempImageFile.absolutePath, boundsOptions)
                    val rawWidth = boundsOptions.outWidth
                    val rawHeight = boundsOptions.outHeight
                    if (rawWidth <= 0 || rawHeight <= 0) {
                        emit(WorkResult.Error("Unable to decode image ${index + 1}."))
                        return@flow
                    }
                    if (!isWithinAllowedDimensions(rawWidth, rawHeight)) {
                        emit(
                            WorkResult.Error(
                                "Image ${index + 1} exceeds the maximum allowed dimensions (${MAX_RAW_IMAGE_DIMENSION}px)."
                            )
                        )
                        return@flow
                    }

                    val sampleSize = calculateInSampleSize(rawWidth, rawHeight, MAX_IMAGE_EDGE_PX)
                    val decodeOptions = BitmapFactory.Options().apply {
                        inSampleSize = sampleSize
                        inPreferredConfig = Bitmap.Config.ARGB_8888
                    }
                    decodedBitmap = BitmapFactory.decodeFile(tempImageFile.absolutePath, decodeOptions)
                        ?: run {
                            emit(WorkResult.Error("Failed to decode image ${index + 1}."))
                            return@flow
                        }

                    val boundedBitmap = ensureMaxLongestEdge(decodedBitmap, MAX_IMAGE_EDGE_PX)
                    if (boundedBitmap !== decodedBitmap) {
                        decodedBitmap.recycle()
                        decodedBitmap = boundedBitmap
                    }

                    val orientation = readExifOrientation(tempImageFile)
                    uprightBitmap = applyExifOrientation(boundedBitmap, orientation)
                    if (uprightBitmap !== boundedBitmap) {
                        boundedBitmap.recycle()
                        decodedBitmap = null
                    }

                    val pageDimensions = calculatePageDimensions(
                        imageWidth = uprightBitmap.width,
                        imageHeight = uprightBitmap.height,
                        pageSize = pageSize
                    )
                    val drawRect = calculateDrawRect(
                        imageWidth = uprightBitmap.width,
                        imageHeight = uprightBitmap.height,
                        pageWidth = pageDimensions.width,
                        pageHeight = pageDimensions.height,
                        marginPoints = margin.points
                    )

                    val page = PDPage(PDRectangle(pageDimensions.width, pageDimensions.height))
                    document.addPage(page)

                    val pdImage = JPEGFactory.createFromImage(document, uprightBitmap, clampedQuality)
                    PDPageContentStream(document, page).use { contentStream ->
                        contentStream.drawImage(
                            pdImage,
                            drawRect.x,
                            drawRect.y,
                            drawRect.width,
                            drawRect.height
                        )
                    }

                    val percent = 10 + (((index + 1) * 75) / imageUris.size)
                    emit(
                        WorkResult.Progress(
                            percent = percent.coerceIn(10, 85),
                            message = "Processed image ${index + 1} of ${imageUris.size}..."
                        )
                    )
                } finally {
                    uprightBitmap?.let { bmp ->
                        if (!bmp.isRecycled) bmp.recycle()
                    }
                    decodedBitmap?.let { bmp ->
                        if (bmp !== uprightBitmap && !bmp.isRecycled) bmp.recycle()
                    }
                    tempImageFile?.delete()
                    activeTempImageFile = null
                }
            }

            currentCoroutineContext().ensureActive()
            emit(WorkResult.Progress(percent = 90, message = "Saving PDF..."))

            tempOutputFile = File.createTempFile("img2pdf_out_", ".pdf", workTempDir)
            document.save(tempOutputFile)
            document.close()
            document = null

            val savedUri = fileStorageHelper.savePdfToDownloads(tempOutputFile, outputFileName)
            emit(WorkResult.Success(savedUri))
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            emit(WorkResult.Error(t.message ?: "Failed to convert images to PDF.", t))
        } finally {
            runCatching { document?.close() }
            withContext(NonCancellable + Dispatchers.IO) {
                isolatedScratch?.close()
            }
            activeTempImageFile?.delete()
            tempOutputFile?.delete()
        }
    }.flowOn(ioDispatcher)

    private fun readExifOrientation(imageFile: File): Int {
        return runCatching {
            ExifInterface(imageFile.absolutePath).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL
            )
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
    }

    private fun applyExifOrientation(bitmap: Bitmap, orientation: Int): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postRotate(270f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            else -> return bitmap
        }
        if (matrix.isIdentity) return bitmap
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }

    private fun ensureMaxLongestEdge(bitmap: Bitmap, maxEdge: Int): Bitmap {
        val longest = maxOf(bitmap.width, bitmap.height)
        if (longest <= maxEdge || longest <= 0) return bitmap
        val scale = maxEdge.toFloat() / longest.toFloat()
        val targetW = (bitmap.width * scale).roundToInt().coerceIn(1, maxEdge)
        val targetH = (bitmap.height * scale).roundToInt().coerceIn(1, maxEdge)
        return bitmap.scale(targetW, targetH)
    }

    data class PageDimensions(val width: Float, val height: Float)

    data class DrawRect(val x: Float, val y: Float, val width: Float, val height: Float)

    companion object {
        const val MAX_IMAGE_EDGE_PX = 2480
        const val MAX_RAW_IMAGE_DIMENSION = 25_000
        const val MAX_IMAGES_BATCH = 200
        const val A4_WIDTH_PT = 595f

        fun isWithinAllowedDimensions(width: Int, height: Int): Boolean {
            return width in 1..MAX_RAW_IMAGE_DIMENSION &&
                height in 1..MAX_RAW_IMAGE_DIMENSION
        }
        const val A4_HEIGHT_PT = 842f
        const val LETTER_WIDTH_PT = 612f
        const val LETTER_HEIGHT_PT = 792f
        const val FIT_TO_IMAGE_LONG_EDGE_PT = 842f

        /**
         * Computes the smallest power-of-2 sample size such that the decoded longest edge
         * does not exceed [maxLongestEdge].
         */
        fun calculateInSampleSize(
            width: Int,
            height: Int,
            maxLongestEdge: Int = MAX_IMAGE_EDGE_PX
        ): Int {
            if (width <= 0 || height <= 0 || maxLongestEdge <= 0) return 1
            val longestEdge = maxOf(width, height)
            var inSampleSize = 1
            while ((longestEdge + inSampleSize - 1) / inSampleSize > maxLongestEdge) {
                inSampleSize *= 2
            }
            return inSampleSize
        }

        /**
         * Resolves PDF page point dimensions for [pageSize] and upright image dimensions.
         */
        fun calculatePageDimensions(
            imageWidth: Int,
            imageHeight: Int,
            pageSize: PageSizeOption
        ): PageDimensions {
            return when (pageSize) {
                PageSizeOption.A4 -> PageDimensions(A4_WIDTH_PT, A4_HEIGHT_PT)
                PageSizeOption.LETTER -> PageDimensions(LETTER_WIDTH_PT, LETTER_HEIGHT_PT)
                PageSizeOption.FIT_TO_IMAGE -> {
                    val safeW = imageWidth.coerceAtLeast(1).toFloat()
                    val safeH = imageHeight.coerceAtLeast(1).toFloat()
                    val longestSide = maxOf(safeW, safeH)
                    val scale = FIT_TO_IMAGE_LONG_EDGE_PT / longestSide
                    PageDimensions(
                        width = safeW * scale,
                        height = safeH * scale
                    )
                }
            }
        }

        /**
         * Calculates centered, aspect-ratio-preserving PDF draw coordinates inside [marginPoints].
         */
        fun calculateDrawRect(
            imageWidth: Int,
            imageHeight: Int,
            pageWidth: Float,
            pageHeight: Float,
            marginPoints: Float
        ): DrawRect {
            val safeImageW = imageWidth.coerceAtLeast(1).toFloat()
            val safeImageH = imageHeight.coerceAtLeast(1).toFloat()
            val safePageW = pageWidth.coerceAtLeast(1f)
            val safePageH = pageHeight.coerceAtLeast(1f)

            val maxAllowedMargin = ((minOf(safePageW, safePageH) - 1f) / 2f).coerceAtLeast(0f)
            val effectiveMargin = marginPoints.coerceIn(0f, maxAllowedMargin)
            val availW = (safePageW - 2f * effectiveMargin).coerceAtLeast(1f)
            val availH = (safePageH - 2f * effectiveMargin).coerceAtLeast(1f)

            val scale = minOf(availW / safeImageW, availH / safeImageH)
            val drawW = safeImageW * scale
            val drawH = safeImageH * scale
            val x = (safePageW - drawW) / 2f
            val y = (safePageH - drawH) / 2f
            return DrawRect(x = x, y = y, width = drawW, height = drawH)
        }
    }
}
