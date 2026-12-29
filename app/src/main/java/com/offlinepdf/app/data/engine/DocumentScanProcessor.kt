package com.offlinepdf.app.data.engine

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.net.Uri
import androidx.core.graphics.createBitmap
import androidx.core.graphics.scale
import androidx.exifinterface.media.ExifInterface
import com.offlinepdf.app.OfflinePdfApp
import com.offlinepdf.app.data.repository.FileStorageHelper
import com.offlinepdf.app.domain.model.NormalizedPoint
import com.offlinepdf.app.domain.model.WorkResult
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.hypot
import kotlin.math.roundToInt

enum class ScanFilter(val label: String) {
    ORIGINAL("Original"),
    MAGIC_COLOR("Magic"),
    WHITEBOARD("Whiteboard"),
    BW_DOCUMENT("B&W")
}

data class ScanCorners(
    val topLeft: NormalizedPoint = NormalizedPoint(0.08f, 0.08f),
    val topRight: NormalizedPoint = NormalizedPoint(0.92f, 0.08f),
    val bottomRight: NormalizedPoint = NormalizedPoint(0.92f, 0.92f),
    val bottomLeft: NormalizedPoint = NormalizedPoint(0.08f, 0.92f)
) {
    fun clamped(): ScanCorners = ScanCorners(
        topLeft = clampPoint(topLeft),
        topRight = clampPoint(topRight),
        bottomRight = clampPoint(bottomRight),
        bottomLeft = clampPoint(bottomLeft)
    )

    /**
     * Rotates all 4 normalized corner positions 90 degrees clockwise to match a 90° CW image rotation.
     */
    fun rotatedClockwise90(): ScanCorners {
        fun rot(p: NormalizedPoint) = NormalizedPoint(x = (1f - p.y).coerceIn(0f, 1f), y = p.x.coerceIn(0f, 1f))
        return ScanCorners(
            topLeft = rot(bottomLeft),
            topRight = rot(topLeft),
            bottomRight = rot(topRight),
            bottomLeft = rot(bottomRight)
        )
    }

    /**
     * Checks that the 4 corners form a strictly convex non-degenerate quad in clockwise screen order.
     */
    fun isValidConvexQuad(): Boolean {
        val pts = listOf(topLeft, topRight, bottomRight, bottomLeft)
        if (pts.any { !it.x.isFinite() || !it.y.isFinite() }) return false
        var sign = 0f
        for (i in pts.indices) {
            val a = pts[i]
            val b = pts[(i + 1) % 4]
            val c = pts[(i + 2) % 4]
            val cross = (b.x - a.x) * (c.y - b.y) - (b.y - a.y) * (c.x - b.x)
            if (!cross.isFinite() || cross == 0f) return false
            if (sign == 0f) {
                sign = cross
            } else if ((cross > 0f) != (sign > 0f)) {
                return false
            }
        }
        return true
    }

    companion object {
        val DEFAULT = ScanCorners()
        val FULL = ScanCorners(
            topLeft = NormalizedPoint(0f, 0f),
            topRight = NormalizedPoint(1f, 0f),
            bottomRight = NormalizedPoint(1f, 1f),
            bottomLeft = NormalizedPoint(0f, 1f)
        )

        private fun clampPoint(p: NormalizedPoint) = NormalizedPoint(
            x = if (p.x.isFinite()) p.x.coerceIn(0f, 1f) else 0f,
            y = if (p.y.isFinite()) p.y.coerceIn(0f, 1f) else 0f
        )
    }
}

/**
 * 100% offline document scan processing engine: EXIF-aware bounded decode,
 * 4-corner perspective rectification via [Matrix.setPolyToPoly], pure [ColorMatrix] filters,
 * and multi-page PDF assembly via PDFBox-Android.
 */
@Singleton
class DocumentScanProcessor @Inject constructor(
    private val fileStorageHelper: FileStorageHelper
) {

    suspend fun loadPreviewBitmap(
        file: File,
        maxDimension: Int = PREVIEW_MAX_EDGE_PX
    ): Bitmap? = withContext(Dispatchers.Default) {
        currentCoroutineContext().ensureActive()
        runCatching { decodeOrientedBitmap(file, maxDimension) }.getOrNull()
    }

    suspend fun renderFilteredPreview(
        source: Bitmap,
        filter: ScanFilter
    ): Bitmap = withContext(Dispatchers.Default) {
        currentCoroutineContext().ensureActive()
        applyFilter(source, filter)
    }

    suspend fun processAndSavePage(
        rawFile: File,
        corners: ScanCorners,
        filter: ScanFilter,
        rotationSteps: Int,
        outputFile: File,
        maxDimension: Int = MAX_SCAN_EDGE_PX
    ): Result<File> = withContext(Dispatchers.Default) {
        runCatching {
            currentCoroutineContext().ensureActive()
            var current = decodeOrientedBitmap(rawFile, maxDimension)
            var cropped: Bitmap? = null
            var filtered: Bitmap? = null

            try {
                val steps = ((rotationSteps % 4) + 4) % 4
                repeat(steps) {
                    currentCoroutineContext().ensureActive()
                    val rotated = rotate90(current)
                    if (rotated !== current && !current.isRecycled) {
                        current.recycle()
                    }
                    current = rotated
                }

                currentCoroutineContext().ensureActive()
                cropped = perspectiveCrop(current, corners, maxDimension)
                if (cropped !== current && !current.isRecycled) {
                    current.recycle()
                }
                current = cropped

                currentCoroutineContext().ensureActive()
                filtered = applyFilter(current, filter)
                if (filtered !== current && !current.isRecycled) {
                    current.recycle()
                }
                current = filtered

                outputFile.parentFile?.mkdirs()
                BufferedOutputStream(FileOutputStream(outputFile)).use { out ->
                    check(current.compress(Bitmap.CompressFormat.JPEG, 90, out)) {
                        "Failed to encode scanned page."
                    }
                    out.flush()
                }
                outputFile
            } finally {
                if (!current.isRecycled) current.recycle()
                cropped?.let { if (!it.isRecycled && it !== current) it.recycle() }
                filtered?.let { if (!it.isRecycled && it !== current) it.recycle() }
            }
        }
    }

    fun saveScannedPdf(
        pageFiles: List<File>,
        outputFileName: String = defaultScanFileName(),
        highQuality: Boolean = false
    ): Flow<WorkResult<Uri>> = flow {
        val validFiles = pageFiles.filter { it.exists() && it.isFile && it.length() > 0L }
        if (validFiles.isEmpty()) {
            emit(WorkResult.Error("Scan at least one page before saving."))
            return@flow
        }

        var document: PDDocument? = null
        var isolatedScratch: FileStorageHelper.IsolatedPdfBoxScratch? = null
        var tempOutputFile: File? = null

        try {
            currentCoroutineContext().ensureActive()
            emit(WorkResult.Progress(percent = 5, message = "Preparing ${validFiles.size} scanned page(s)..."))

            OfflinePdfApp.awaitPdfBoxInit()
            val scratch = fileStorageHelper.openIsolatedPdfBoxScratch().also { isolatedScratch = it }
            document = PDDocument(scratch.memoryUsageSetting)

            val maxDim = if (highQuality) HIGH_QUALITY_MAX_EDGE_PX else BALANCED_MAX_EDGE_PX
            val jpegQuality = if (highQuality) HIGH_QUALITY_JPEG else BALANCED_JPEG

            validFiles.forEachIndexed { index, pageFile ->
                currentCoroutineContext().ensureActive()
                var bitmap: Bitmap? = null
                try {
                    bitmap = decodeOrientedBitmap(pageFile, maxDimension = maxDim)
                    val isLandscape = bitmap.width > bitmap.height
                    val pageWidthPt = if (isLandscape) A4_LONG_PT else A4_SHORT_PT
                    val pageHeightPt = if (isLandscape) A4_SHORT_PT else A4_LONG_PT
                    val drawRect = fitRectInPage(
                        imageW = bitmap.width.toFloat(),
                        imageH = bitmap.height.toFloat(),
                        pageW = pageWidthPt,
                        pageH = pageHeightPt,
                        marginPt = SCAN_PAGE_MARGIN_PT
                    )

                    val page = PDPage(PDRectangle(pageWidthPt, pageHeightPt))
                    document.addPage(page)

                    val pdImage = JPEGFactory.createFromImage(document, bitmap, jpegQuality)
                    PDPageContentStream(document, page).use { cs ->
                        cs.drawImage(pdImage, drawRect.x, drawRect.y, drawRect.w, drawRect.h)
                    }
                } finally {
                    bitmap?.let { bmp ->
                        if (!bmp.isRecycled) bmp.recycle()
                    }
                }

                val percent = 10 + (((index + 1) * 75) / validFiles.size)
                emit(
                    WorkResult.Progress(
                        percent = percent.coerceIn(10, 85),
                        message = "Adding page ${index + 1} of ${validFiles.size}..."
                    )
                )
            }

            currentCoroutineContext().ensureActive()
            emit(WorkResult.Progress(percent = 90, message = "Saving scanned PDF..."))

            val workDir = validFiles.first().parentFile
            tempOutputFile = File.createTempFile("scan_out_", ".pdf", workDir)
            document.save(tempOutputFile)
            document.close()
            document = null

            val savedUri = fileStorageHelper.savePdfToDownloads(tempOutputFile, outputFileName)
            emit(WorkResult.Success(savedUri))
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            emit(WorkResult.Error(t.message ?: "Failed to save scanned PDF.", t))
        } finally {
            runCatching { document?.close() }
            withContext(NonCancellable + Dispatchers.IO) {
                isolatedScratch?.close()
            }
            tempOutputFile?.delete()
        }
    }.flowOn(Dispatchers.Default)

    private data class PageDrawRect(val x: Float, val y: Float, val w: Float, val h: Float)

    private fun fitRectInPage(
        imageW: Float,
        imageH: Float,
        pageW: Float,
        pageH: Float,
        marginPt: Float
    ): PageDrawRect {
        val availW = (pageW - marginPt * 2f).coerceAtLeast(1f)
        val availH = (pageH - marginPt * 2f).coerceAtLeast(1f)
        val scale = minOf(availW / imageW.coerceAtLeast(1f), availH / imageH.coerceAtLeast(1f))
        val drawW = imageW * scale
        val drawH = imageH * scale
        return PageDrawRect(
            x = (pageW - drawW) / 2f,
            y = (pageH - drawH) / 2f,
            w = drawW,
            h = drawH
        )
    }

    companion object {
        const val MAX_SCAN_EDGE_PX = 2200
        private const val PREVIEW_MAX_EDGE_PX = 1400
        private const val BALANCED_MAX_EDGE_PX = 1600
        private const val HIGH_QUALITY_MAX_EDGE_PX = 2200
        private const val BALANCED_JPEG = 0.78f
        private const val HIGH_QUALITY_JPEG = 0.90f
        private const val A4_SHORT_PT = 595f
        private const val A4_LONG_PT = 842f
        private const val SCAN_PAGE_MARGIN_PT = 12f

        fun defaultScanFileName(nowMs: Long = System.currentTimeMillis()): String {
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(nowMs))
            return "OmniPDF_Scan_$stamp.pdf"
        }

        /**
         * Decodes [file] with subsampling (`inSampleSize`) and EXIF rotation correction
         * so high-res camera photos never OOM or appear sideways.
         */
        fun decodeOrientedBitmap(file: File, maxDimension: Int = MAX_SCAN_EDGE_PX): Bitmap {
            val boundsOpts = BitmapFactory.Options().apply {
                inJustDecodeBounds = true
            }
            BitmapFactory.decodeFile(file.absolutePath, boundsOpts)
            val rawW = boundsOpts.outWidth
            val rawH = boundsOpts.outHeight
            check(ImageToPdfEngine.isWithinAllowedDimensions(rawW, rawH)) {
                "Image dimensions are invalid or exceed safe memory limits."
            }

            val sampleSize = ImageToPdfEngine.calculateInSampleSize(rawW, rawH, maxDimension)
            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val decoded = BitmapFactory.decodeFile(file.absolutePath, decodeOpts)
                ?: throw IllegalStateException("Failed to decode captured image.")

            val orientation = runCatching {
                ExifInterface(file.absolutePath).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL
                )
            }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

            val matrix = Matrix()
            when (orientation) {
                ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
                ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
                ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
                ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
                ExifInterface.ORIENTATION_TRANSPOSE -> {
                    matrix.postRotate(90f)
                    matrix.postScale(-1f, 1f)
                }
                ExifInterface.ORIENTATION_TRANSVERSE -> {
                    matrix.postRotate(270f)
                    matrix.postScale(-1f, 1f)
                }
            }

            val oriented = if (!matrix.isIdentity) {
                Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true).also {
                    if (it !== decoded && !decoded.isRecycled) decoded.recycle()
                }
            } else {
                decoded
            }

            val longest = maxOf(oriented.width, oriented.height)
            return if (longest > maxDimension && longest > 0) {
                val factor = maxDimension.toFloat() / longest.toFloat()
                val targetW = (oriented.width * factor).roundToInt().coerceIn(1, maxDimension)
                val targetH = (oriented.height * factor).roundToInt().coerceIn(1, maxDimension)
                oriented.scale(targetW, targetH).also {
                    if (it !== oriented && !oriented.isRecycled) oriented.recycle()
                }
            } else {
                oriented
            }
        }

        /**
         * Computes realistic rectified output dimensions from top/bottom and left/right edge lengths.
         */
        fun computeOutputDimensions(
            srcWidth: Int,
            srcHeight: Int,
            corners: ScanCorners,
            maxDimension: Int = MAX_SCAN_EDGE_PX
        ): Pair<Int, Int> {
            val safe = corners.clamped()
            val w = srcWidth.coerceAtLeast(1).toFloat()
            val h = srcHeight.coerceAtLeast(1).toFloat()

            val tlx = safe.topLeft.x * w
            val tly = safe.topLeft.y * h
            val trx = safe.topRight.x * w
            val tryY = safe.topRight.y * h
            val brx = safe.bottomRight.x * w
            val bry = safe.bottomRight.y * h
            val blx = safe.bottomLeft.x * w
            val bly = safe.bottomLeft.y * h

            val topWidth = hypot(trx - tlx, tryY - tly)
            val bottomWidth = hypot(brx - blx, bry - bly)
            val leftHeight = hypot(blx - tlx, bly - tly)
            val rightHeight = hypot(brx - trx, bry - tryY)

            val rawOutW = maxOf(topWidth, bottomWidth).coerceAtLeast(1f)
            val rawOutH = maxOf(leftHeight, rightHeight).coerceAtLeast(1f)
            val longest = maxOf(rawOutW, rawOutH)
            val maxCap = maxDimension.coerceAtLeast(1).toFloat()
            val clampFactor = if (longest > maxCap) maxCap / longest else 1f

            val outW = (rawOutW * clampFactor).roundToInt().coerceIn(1, maxDimension.coerceAtLeast(1))
            val outH = (rawOutH * clampFactor).roundToInt().coerceIn(1, maxDimension.coerceAtLeast(1))
            return outW to outH
        }

        /**
         * Applies a 4-point perspective warp via [Matrix.setPolyToPoly] to unwarp a skewed document photo
         * into a clean upright rectangle.
         */
        fun perspectiveCrop(
            source: Bitmap,
            corners: ScanCorners,
            maxDimension: Int = MAX_SCAN_EDGE_PX
        ): Bitmap {
            val safe = corners.clamped()
            val (dstW, dstH) = computeOutputDimensions(source.width, source.height, safe, maxDimension)
            val output = createBitmap(dstW, dstH)
            val canvas = Canvas(output)
            canvas.drawColor(Color.WHITE)

            val sw = source.width.toFloat()
            val sh = source.height.toFloat()
            val srcPoints = floatArrayOf(
                safe.topLeft.x * sw, safe.topLeft.y * sh,
                safe.topRight.x * sw, safe.topRight.y * sh,
                safe.bottomRight.x * sw, safe.bottomRight.y * sh,
                safe.bottomLeft.x * sw, safe.bottomLeft.y * sh
            )
            val dstPoints = floatArrayOf(
                0f, 0f,
                dstW.toFloat(), 0f,
                dstW.toFloat(), dstH.toFloat(),
                0f, dstH.toFloat()
            )

            val matrix = Matrix()
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            val mapped = if (safe.isValidConvexQuad()) {
                matrix.setPolyToPoly(srcPoints, 0, dstPoints, 0, 4)
            } else {
                false
            }
            if (mapped) {
                canvas.drawBitmap(source, matrix, paint)
            } else {
                val fallback = source.scale(dstW, dstH)
                canvas.drawBitmap(fallback, 0f, 0f, paint)
                if (fallback !== source && !fallback.isRecycled) fallback.recycle()
            }
            return output
        }

        /**
         * Applies a pure Android [ColorMatrix] scan enhancement filter directly on native Skia.
         */
        fun applyFilter(source: Bitmap, filter: ScanFilter): Bitmap {
            val output = createBitmap(source.width.coerceAtLeast(1), source.height.coerceAtLeast(1))
            val canvas = Canvas(output)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

            when (filter) {
                ScanFilter.ORIGINAL -> {
                    canvas.drawBitmap(source, 0f, 0f, paint)
                }

                ScanFilter.MAGIC_COLOR -> {
                    val colorMatrix = ColorMatrix().apply {
                        setSaturation(1.18f)
                    }
                    colorMatrix.postConcat(contrastBrightnessMatrix(contrast = 1.28f, brightness = 10f))
                    paint.colorFilter = ColorMatrixColorFilter(colorMatrix)
                    canvas.drawBitmap(source, 0f, 0f, paint)
                }

                ScanFilter.WHITEBOARD -> {
                    val colorMatrix = ColorMatrix().apply {
                        setSaturation(0.88f)
                    }
                    colorMatrix.postConcat(contrastBrightnessMatrix(contrast = 1.52f, brightness = 36f))
                    paint.colorFilter = ColorMatrixColorFilter(colorMatrix)
                    canvas.drawBitmap(source, 0f, 0f, paint)
                }

                ScanFilter.BW_DOCUMENT -> {
                    val colorMatrix = ColorMatrix().apply {
                        setSaturation(0f)
                    }
                    colorMatrix.postConcat(contrastBrightnessMatrix(contrast = 2.15f, brightness = -165f))
                    paint.colorFilter = ColorMatrixColorFilter(colorMatrix)
                    canvas.drawBitmap(source, 0f, 0f, paint)
                }
            }
            return output
        }

        /**
         * Rotates [source] 90 degrees clockwise.
         */
        fun rotate90(source: Bitmap): Bitmap {
            val matrix = Matrix().apply { postRotate(90f) }
            return Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
        }

        private fun contrastBrightnessMatrix(contrast: Float, brightness: Float): ColorMatrix {
            val translate = (1f - contrast) * 128f + brightness
            return ColorMatrix(
                floatArrayOf(
                    contrast, 0f, 0f, 0f, translate,
                    0f, contrast, 0f, 0f, translate,
                    0f, 0f, contrast, 0f, translate,
                    0f, 0f, 0f, 1f, 0f
                )
            )
        }
    }
}
