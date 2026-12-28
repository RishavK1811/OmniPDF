package com.offlinepdf.app.data.engine

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.core.graphics.createBitmap
import com.offlinepdf.app.OfflinePdfApp
import com.offlinepdf.app.data.repository.FileStorageHelper
import com.offlinepdf.app.di.IoDispatcher
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt

enum class CropPaddingPreset(val ratio: Float, val label: String) {
    TIGHT(0.02f, "Tight (2%)"),
    COMFORTABLE(0.04f, "Comfortable (4%)"),
    GENEROUS(0.07f, "Generous (7%)")
}

enum class MarginCropMode(val label: String) {
    PER_PAGE("Per Page"),
    UNIFORM_DOCUMENT("Uniform Book")
}

data class NormalizedCropBox(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
) {
    val width: Float get() = (right - left).coerceIn(0f, 1f)
    val height: Float get() = (bottom - top).coerceIn(0f, 1f)
    val areaRatio: Float get() = (width * height).coerceIn(0f, 1f)

    fun expandedBy(paddingRatio: Float): NormalizedCropBox {
        val pad = paddingRatio.coerceAtLeast(0f)
        return NormalizedCropBox(
            left = (left - pad).coerceIn(0f, 1f),
            top = (top - pad).coerceIn(0f, 1f),
            right = (right + pad).coerceIn(0f, 1f),
            bottom = (bottom + pad).coerceIn(0f, 1f)
        )
    }

    fun trimmedPercent(): Int {
        return ((1f - areaRatio) * 100f).roundToInt().coerceIn(0, 99)
    }

    companion object {
        val FULL = NormalizedCropBox(0f, 0f, 1f, 1f)

        fun union(boxes: Collection<NormalizedCropBox>): NormalizedCropBox? {
            if (boxes.isEmpty()) return null
            var minL = 1f
            var minT = 1f
            var maxR = 0f
            var maxB = 0f
            for (b in boxes) {
                if (b.left < minL) minL = b.left
                if (b.top < minT) minT = b.top
                if (b.right > maxR) maxR = b.right
                if (b.bottom > maxB) maxB = b.bottom
            }
            if (maxR <= minL || maxB <= minT) return null
            return NormalizedCropBox(
                left = minL.coerceIn(0f, 1f),
                top = minT.coerceIn(0f, 1f),
                right = maxR.coerceIn(0f, 1f),
                bottom = maxB.coerceIn(0f, 1f)
            )
        }
    }
}

data class MarginCropConfig(
    val mode: MarginCropMode = MarginCropMode.PER_PAGE,
    val paddingRatio: Float = CropPaddingPreset.COMFORTABLE.ratio,
    val pageRangeExpression: String = "",
    val sensitivityThreshold: Int = PdfMarginCropEngine.DEFAULT_WHITE_THRESHOLD
)

data class MarginCropPreview(
    val bitmap: Bitmap,
    val fileName: String,
    val fileSizeBytes: Long,
    val pageCount: Int,
    val detectedCrop: NormalizedCropBox?,
    val trimmedPercent: Int
)

sealed interface MarginCropPreviewResult {
    data class Success(val preview: MarginCropPreview) : MarginCropPreviewResult
    data class PasswordRequired(
        val fileName: String,
        val fileSizeBytes: Long,
        val incorrectPassword: Boolean
    ) : MarginCropPreviewResult

    data class Error(val message: String) : MarginCropPreviewResult
}

data class MarginCropProgress(
    val currentPage: Int,
    val totalPages: Int,
    val statusText: String
)

data class MarginCropOutput(
    val outputUri: Uri,
    val fileName: String,
    val croppedPagesCount: Int,
    val skippedBlankPagesCount: Int,
    val averageTrimmedPercent: Int
)

/**
 * Non-destructive PDF margin auto-crop engine that analyzes lightweight rendered thumbnails
 * and updates ONLY each target page's PDF `cropBox` so vector text, links, and bookmarks stay intact.
 */
@Singleton
class PdfMarginCropEngine internal constructor(
    private val fileStorageHelper: FileStorageHelper,
    private val ioDispatcher: CoroutineDispatcher,
    private val defaultDispatcher: CoroutineDispatcher,
    private val pageRendererOverride: ((File, Int, Int) -> Bitmap)? = null
) {

    @Inject
    constructor(
        fileStorageHelper: FileStorageHelper,
        @IoDispatcher ioDispatcher: CoroutineDispatcher
    ) : this(
        fileStorageHelper = fileStorageHelper,
        ioDispatcher = ioDispatcher,
        defaultDispatcher = Dispatchers.Default,
        pageRendererOverride = null
    )

    suspend fun previewPageCrop(
        pdfUri: Uri,
        password: String? = null,
        pageIndex: Int = 0,
        config: MarginCropConfig = MarginCropConfig()
    ): MarginCropPreviewResult = withContext(defaultDispatcher) {
        var tempInputFile: File? = null
        var tempDecryptedFile: File? = null
        var document: PDDocument? = null
        var pfd: ParcelFileDescriptor? = null
        var renderer: PdfRenderer? = null

        try {
            currentCoroutineContext().ensureActive()
            OfflinePdfApp.awaitPdfBoxInit()

            tempInputFile = withContext(ioDispatcher) {
                fileStorageHelper.copyUriToTempFile(pdfUri, prefix = "crop_prev_")
            }
            val fileMeta = withContext(ioDispatcher) {
                fileStorageHelper.getFileMetadata(pdfUri)
            }
            val fileSize = tempInputFile.length()
            if (!tempInputFile.exists() || !tempInputFile.isFile || fileSize <= 0L) {
                return@withContext MarginCropPreviewResult.Error("The selected file is empty or corrupted.")
            }

            document = try {
                if (password.isNullOrEmpty()) {
                    PDDocument.load(tempInputFile, fileStorageHelper.newPdfBoxMemorySetting())
                } else {
                    PDDocument.load(tempInputFile, password, fileStorageHelper.newPdfBoxMemorySetting())
                }
            } catch (_: InvalidPasswordException) {
                return@withContext MarginCropPreviewResult.PasswordRequired(
                    fileName = fileMeta.displayName,
                    fileSizeBytes = fileSize,
                    incorrectPassword = !password.isNullOrEmpty()
                )
            }

            if (document.isEncrypted && password.isNullOrEmpty()) {
                return@withContext MarginCropPreviewResult.PasswordRequired(
                    fileName = fileMeta.displayName,
                    fileSizeBytes = fileSize,
                    incorrectPassword = false
                )
            }

            val pageCount = document.numberOfPages
            if (pageCount <= 0) {
                return@withContext MarginCropPreviewResult.Error("The selected PDF contains no pages.")
            }
            if (pageCount > PdfBoxEngine.MAX_PDF_PAGES) {
                return@withContext MarginCropPreviewResult.Error(
                    "This PDF exceeds the ${PdfBoxEngine.MAX_PDF_PAGES}-page safety limit."
                )
            }

            val renderSourceFile = if (document.isEncrypted) {
                val decrypted = File.createTempFile("crop_dec_", ".pdf", tempInputFile.parentFile)
                tempDecryptedFile = decrypted
                document.isAllSecurityToBeRemoved = true
                document.save(decrypted)
                decrypted
            } else {
                tempInputFile
            }
            document.close()
            document = null

            val safePageIndex = pageIndex.coerceIn(0, pageCount - 1)
            val previewBitmap = if (pageRendererOverride != null) {
                pageRendererOverride.invoke(renderSourceFile, safePageIndex, PREVIEW_MAX_DIMENSION_PX)
            } else {
                pfd = ParcelFileDescriptor.open(renderSourceFile, ParcelFileDescriptor.MODE_READ_ONLY)
                renderer = PdfRenderer(pfd)
                renderAnalysisBitmap(renderer, safePageIndex, PREVIEW_MAX_DIMENSION_PX)
            }

            val detected = detectContentBounds(
                bitmap = previewBitmap,
                paddingRatio = config.paddingRatio,
                whiteThreshold = config.sensitivityThreshold
            )
            val trimmed = detected?.trimmedPercent() ?: 0

            MarginCropPreviewResult.Success(
                MarginCropPreview(
                    bitmap = previewBitmap,
                    fileName = fileMeta.displayName,
                    fileSizeBytes = fileSize,
                    pageCount = pageCount,
                    detectedCrop = detected,
                    trimmedPercent = trimmed
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            MarginCropPreviewResult.Error(t.message ?: "Failed to preview PDF margins.")
        } finally {
            runCatching { renderer?.close() }
            runCatching { pfd?.close() }
            runCatching { document?.close() }
            tempDecryptedFile?.delete()
            tempInputFile?.delete()
        }
    }

    suspend fun cropMargins(
        pdfUri: Uri,
        password: String? = null,
        config: MarginCropConfig,
        onProgress: (MarginCropProgress) -> Unit = {}
    ): Result<MarginCropOutput> = withContext(defaultDispatcher) {
        var tempInputFile: File? = null
        var tempDecryptedFile: File? = null
        var tempOutputFile: File? = null
        var document: PDDocument? = null
        var pfd: ParcelFileDescriptor? = null
        var renderer: PdfRenderer? = null

        try {
            currentCoroutineContext().ensureActive()
            OfflinePdfApp.awaitPdfBoxInit()

            tempInputFile = withContext(ioDispatcher) {
                fileStorageHelper.copyUriToTempFile(pdfUri, prefix = "crop_in_")
            }
            if (!tempInputFile.exists() || !tempInputFile.isFile || tempInputFile.length() <= 0L) {
                return@withContext Result.failure(
                    IllegalArgumentException("The selected file is empty or corrupted.")
                )
            }

            document = if (password.isNullOrEmpty()) {
                PDDocument.load(tempInputFile, fileStorageHelper.newPdfBoxMemorySetting())
            } else {
                PDDocument.load(tempInputFile, password, fileStorageHelper.newPdfBoxMemorySetting())
            }

            val totalPages = document.numberOfPages
            if (totalPages <= 0) {
                return@withContext Result.failure(
                    IllegalArgumentException("The selected PDF contains no pages.")
                )
            }
            if (totalPages > PdfBoxEngine.MAX_PDF_PAGES) {
                return@withContext Result.failure(
                    IllegalArgumentException("This PDF exceeds the ${PdfBoxEngine.MAX_PDF_PAGES}-page safety limit.")
                )
            }

            val targetIndices = PdfOverlayEngine.parsePageIndices(config.pageRangeExpression, totalPages)
                .sorted()
            if (targetIndices.isEmpty()) {
                return@withContext Result.failure(
                    IllegalArgumentException("No valid pages found in range (1-$totalPages).")
                )
            }

            val wasEncrypted = document.isEncrypted
            val originalPermission = if (wasEncrypted) {
                PdfSecurityEngine.copyWritableAccessPermission(
                    runCatching { document.currentAccessPermission }.getOrNull()
                )
            } else {
                null
            }

            val renderSourceFile = if (wasEncrypted) {
                val decrypted = File.createTempFile("crop_render_", ".pdf", tempInputFile.parentFile)
                tempDecryptedFile = decrypted
                document.isAllSecurityToBeRemoved = true
                document.save(decrypted)
                decrypted
            } else {
                tempInputFile
            }

            if (pageRendererOverride == null) {
                pfd = ParcelFileDescriptor.open(renderSourceFile, ParcelFileDescriptor.MODE_READ_ONLY)
                renderer = PdfRenderer(pfd)
            }

            val detectedByPage = linkedMapOf<Int, NormalizedCropBox>()
            var blankCount = 0

            targetIndices.forEachIndexed { pos, pageIdx ->
                currentCoroutineContext().ensureActive()
                onProgress(
                    MarginCropProgress(
                        currentPage = pos + 1,
                        totalPages = targetIndices.size,
                        statusText = "Analyzing page ${pageIdx + 1} (${pos + 1}/${targetIndices.size})..."
                    )
                )

                var analysisBitmap: Bitmap? = null
                try {
                    analysisBitmap = if (pageRendererOverride != null) {
                        pageRendererOverride.invoke(renderSourceFile, pageIdx, ANALYSIS_MAX_DIMENSION_PX)
                    } else {
                        renderAnalysisBitmap(renderer!!, pageIdx, ANALYSIS_MAX_DIMENSION_PX)
                    }

                    val detected = detectContentBounds(
                        bitmap = analysisBitmap,
                        paddingRatio = config.paddingRatio,
                        whiteThreshold = config.sensitivityThreshold
                    )
                    if (detected != null) {
                        detectedByPage[pageIdx] = detected
                    } else {
                        blankCount += 1
                    }
                } finally {
                    analysisBitmap?.let { bmp ->
                        if (!bmp.isRecycled) bmp.recycle()
                    }
                }
            }

            val uniformBox = if (config.mode == MarginCropMode.UNIFORM_DOCUMENT) {
                NormalizedCropBox.union(detectedByPage.values)
            } else {
                null
            }

            var croppedCount = 0
            var totalTrimmedPercent = 0

            for (pageIdx in targetIndices) {
                currentCoroutineContext().ensureActive()
                val visualCrop = when (config.mode) {
                    MarginCropMode.PER_PAGE -> detectedByPage[pageIdx]
                    MarginCropMode.UNIFORM_DOCUMENT -> if (detectedByPage.containsKey(pageIdx)) uniformBox else null
                } ?: continue

                val page = document.getPage(pageIdx)
                val baseBox = page.cropBox ?: page.mediaBox ?: continue
                val newCropBox = mapVisualCropToPdfRect(
                    baseBox = baseBox,
                    rotationDegrees = page.rotation,
                    visualCrop = visualCrop
                )
                page.cropBox = newCropBox
                croppedCount += 1
                totalTrimmedPercent += visualCrop.trimmedPercent()
            }

            val averageTrimmed = if (croppedCount > 0) {
                (totalTrimmedPercent.toFloat() / croppedCount.toFloat()).roundToInt()
            } else {
                0
            }

            onProgress(
                MarginCropProgress(
                    currentPage = targetIndices.size,
                    totalPages = targetIndices.size,
                    statusText = "Saving cropped PDF..."
                )
            )

            if (wasEncrypted) {
                PdfSecurityEngine.protectDocumentAes256(
                    document = document,
                    userPassword = password.orEmpty(),
                    accessPermission = originalPermission ?: AccessPermission()
                )
            }

            tempOutputFile = File.createTempFile("crop_out_", ".pdf", tempInputFile.parentFile)
            document.save(tempOutputFile)
            document.close()
            document = null

            val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val outputFileName = "OmniPDF_Cropped_$timestamp.pdf"
            val savedUri = withContext(ioDispatcher) {
                fileStorageHelper.savePdfToDownloads(tempOutputFile, outputFileName)
            }

            Result.success(
                MarginCropOutput(
                    outputUri = savedUri,
                    fileName = outputFileName,
                    croppedPagesCount = croppedCount,
                    skippedBlankPagesCount = blankCount,
                    averageTrimmedPercent = averageTrimmed
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: InvalidPasswordException) {
            Result.failure(IllegalArgumentException(INCORRECT_PASSWORD_ERROR, e))
        } catch (t: Throwable) {
            Result.failure(t)
        } finally {
            runCatching { renderer?.close() }
            runCatching { pfd?.close() }
            runCatching { document?.close() }
            tempOutputFile?.delete()
            tempDecryptedFile?.delete()
            tempInputFile?.delete()
        }
    }

    private fun renderAnalysisBitmap(
        renderer: PdfRenderer,
        pageIndex: Int,
        maxDimensionPx: Int
    ): Bitmap {
        return renderer.openPage(pageIndex).use { page ->
            val safeW = page.width.coerceAtLeast(1)
            val safeH = page.height.coerceAtLeast(1)
            val scale = maxDimensionPx.toFloat() / maxOf(safeW, safeH).toFloat()
            val (targetW, targetH) = NativePdfRenderEngine.calculateRenderDimensions(
                pageWidthPt = safeW,
                pageHeightPt = safeH,
                scaleMultiplier = scale,
                maxEdgePx = maxDimensionPx
            )
            val bitmap = createBitmap(targetW, targetH)
            Canvas(bitmap).drawColor(Color.WHITE)
            page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            bitmap
        }
    }

    companion object {
        const val DEFAULT_WHITE_THRESHOLD = 242
        const val ANALYSIS_MAX_DIMENSION_PX = 560
        const val PREVIEW_MAX_DIMENSION_PX = 640
        const val MIN_CROP_SIZE_PT = 36f
        private const val INCORRECT_PASSWORD_ERROR = "Incorrect password. Please try again."

        /**
         * Detects tight non-white content bounds inside [bitmap], ignores isolated 1-pixel noise
         * specks, expands by [paddingRatio], and returns `null` for completely blank pages.
         */
        fun detectContentBounds(
            bitmap: Bitmap,
            paddingRatio: Float = CropPaddingPreset.COMFORTABLE.ratio,
            whiteThreshold: Int = DEFAULT_WHITE_THRESHOLD
        ): NormalizedCropBox? {
            val width = bitmap.width
            val height = bitmap.height
            if (width <= 0 || height <= 0) return null

            val threshold = whiteThreshold.coerceIn(1, 255)
            val pixels = IntArray(width * height)
            bitmap.getPixels(pixels, 0, width, 0, 0, width, height)

            fun isInk(x: Int, y: Int): Boolean {
                val color = pixels[y * width + x]
                val a = (color ushr 24) and 0xFF
                if (a < 16) return false
                val r = (color ushr 16) and 0xFF
                val g = (color ushr 8) and 0xFF
                val b = color and 0xFF
                return r < threshold || g < threshold || b < threshold
            }

            fun hasNeighborInk(x: Int, y: Int): Boolean {
                val minNx = (x - 1).coerceAtLeast(0)
                val maxNx = (x + 1).coerceAtMost(width - 1)
                val minNy = (y - 1).coerceAtLeast(0)
                val maxNy = (y + 1).coerceAtMost(height - 1)
                for (ny in minNy..maxNy) {
                    for (nx in minNx..maxNx) {
                        if (nx == x && ny == y) continue
                        if (isInk(nx, ny)) return true
                    }
                }
                return false
            }

            var minX = width
            var minY = height
            var maxX = -1
            var maxY = -1

            for (y in 0 until height) {
                for (x in 0 until width) {
                    if (isInk(x, y) && hasNeighborInk(x, y)) {
                        if (x < minX) minX = x
                        if (y < minY) minY = y
                        if (x > maxX) maxX = x
                        if (y > maxY) maxY = y
                    }
                }
            }

            if (maxX < minX || maxY < minY) return null

            val rawBox = NormalizedCropBox(
                left = minX.toFloat() / width.toFloat(),
                top = minY.toFloat() / height.toFloat(),
                right = (maxX + 1).toFloat() / width.toFloat(),
                bottom = (maxY + 1).toFloat() / height.toFloat()
            )
            return rawBox.expandedBy(paddingRatio)
        }

        /**
         * Maps a normalized visual crop rectangle (`0..1`, top-left origin) onto the unrotated
         * PDF [baseBox] coordinates (bottom-left origin), handling non-zero `lowerLeftX/Y`
         * and clockwise `/Rotate` values (`0`, `90`, `180`, `270`).
         */
        fun mapVisualCropToPdfRect(
            baseBox: PDRectangle,
            rotationDegrees: Int,
            visualCrop: NormalizedCropBox
        ): PDRectangle {
            val lx = baseBox.lowerLeftX
            val ly = baseBox.lowerLeftY
            val w = baseBox.width.coerceAtLeast(1f)
            val h = baseBox.height.coerceAtLeast(1f)

            val vL = visualCrop.left.coerceIn(0f, 1f)
            val vR = visualCrop.right.coerceIn(vL, 1f)
            val vT = visualCrop.top.coerceIn(0f, 1f)
            val vB = visualCrop.bottom.coerceIn(vT, 1f)

            val rot = PdfOverlayEngine.normalizeRotation(rotationDegrees)
            val rawX0: Float
            val rawX1: Float
            val rawY0: Float
            val rawY1: Float

            when (rot) {
                90 -> {
                    rawX0 = lx + vT * w
                    rawX1 = lx + vB * w
                    rawY0 = ly + vL * h
                    rawY1 = ly + vR * h
                }

                180 -> {
                    rawX0 = lx + (1f - vR) * w
                    rawX1 = lx + (1f - vL) * w
                    rawY0 = ly + vT * h
                    rawY1 = ly + vB * h
                }

                270 -> {
                    rawX0 = lx + (1f - vB) * w
                    rawX1 = lx + (1f - vT) * w
                    rawY0 = ly + (1f - vR) * h
                    rawY1 = ly + (1f - vL) * h
                }

                else -> {
                    rawX0 = lx + vL * w
                    rawX1 = lx + vR * w
                    rawY0 = ly + (1f - vB) * h
                    rawY1 = ly + (1f - vT) * h
                }
            }

            val (x0, x1) = clampSpan(rawX0, rawX1, lx, lx + w, minOf(MIN_CROP_SIZE_PT, w))
            val (y0, y1) = clampSpan(rawY0, rawY1, ly, ly + h, minOf(MIN_CROP_SIZE_PT, h))
            return PDRectangle(x0, y0, x1 - x0, y1 - y0)
        }

        private fun clampSpan(
            start: Float,
            end: Float,
            minBound: Float,
            maxBound: Float,
            minSize: Float
        ): Pair<Float, Float> {
            var s = minOf(start, end).coerceIn(minBound, maxBound)
            var e = maxOf(start, end).coerceIn(minBound, maxBound)
            if (e - s < minSize) {
                val center = (s + e) / 2f
                s = (center - minSize / 2f).coerceAtLeast(minBound)
                e = (s + minSize).coerceAtMost(maxBound)
                if (e - s < minSize) {
                    s = (e - minSize).coerceAtLeast(minBound)
                }
            }
            return s to e
        }
    }
}
