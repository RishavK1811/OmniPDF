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
import com.offlinepdf.app.domain.model.ImageOutputFormat
import com.offlinepdf.app.domain.model.RenderScale
import com.offlinepdf.app.domain.model.WorkResult
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt

/**
 * Offline PDF-to-Image and thumbnail rendering engine backed by Android's native [PdfRenderer].
 */
@Singleton
class NativePdfRenderEngine @Inject constructor(
    private val fileStorageHelper: FileStorageHelper,
    @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher
) {

    fun convertPdfToImages(
        pdfUri: Uri,
        pageIndices: List<Int>? = null,
        format: ImageOutputFormat,
        scale: RenderScale,
        outputFolderName: String,
        password: String? = null
    ): Flow<WorkResult<List<Uri>>> = flow {
        var tempPdfFile: File? = null
        var decryptedPdfFile: File? = null
        var pfd: ParcelFileDescriptor? = null
        var renderer: PdfRenderer? = null

        try {
            currentCoroutineContext().ensureActive()
            emit(WorkResult.Progress(percent = 5, message = "Loading PDF..."))

            tempPdfFile = fileStorageHelper.copyUriToTempFile(pdfUri, prefix = "render_in_")
            if (!tempPdfFile.exists() || !tempPdfFile.isFile || tempPdfFile.length() <= 0L) {
                emit(WorkResult.Error("The selected file is empty or corrupted."))
                return@flow
            }

            currentCoroutineContext().ensureActive()
            OfflinePdfApp.awaitPdfBoxInit()
            val fileToRender = if (isPdfEncrypted(tempPdfFile)) {
                if (password.isNullOrEmpty()) {
                    emit(WorkResult.Error(LOCKED_PDF_ERROR))
                    return@flow
                }
                val decrypted = decryptForRendering(tempPdfFile, password)
                if (decrypted == null) {
                    emit(WorkResult.Error(INCORRECT_PASSWORD_ERROR))
                    return@flow
                }
                decryptedPdfFile = decrypted
                decrypted
            } else {
                tempPdfFile
            }

            currentCoroutineContext().ensureActive()
            pfd = ParcelFileDescriptor.open(fileToRender, ParcelFileDescriptor.MODE_READ_ONLY)
            renderer = PdfRenderer(pfd)

            val totalPages = renderer.pageCount
            if (totalPages <= 0) {
                emit(WorkResult.Error("The selected PDF contains no pages."))
                return@flow
            }
            if (totalPages > PdfBoxEngine.MAX_PDF_PAGES) {
                emit(
                    WorkResult.Error(
                        "This PDF has $totalPages pages, exceeding the ${PdfBoxEngine.MAX_PDF_PAGES}-page safety limit."
                    )
                )
                return@flow
            }

            val targetIndices = if (pageIndices.isNullOrEmpty()) {
                (0 until totalPages).toList()
            } else {
                val invalidIndex = pageIndices.firstOrNull { it !in 0 until totalPages }
                if (invalidIndex != null) {
                    emit(
                        WorkResult.Error(
                            "Page ${invalidIndex + 1} is out of bounds for a $totalPages-page PDF."
                        )
                    )
                    return@flow
                }
                pageIndices
            }

            val resolvedSubFolder = outputFolderName.trim().ifBlank { DEFAULT_OUTPUT_FOLDER }
            val exportedUris = mutableListOf<Uri>()

            targetIndices.forEachIndexed { position, pageIndex ->
                currentCoroutineContext().ensureActive()

                val imageBytes = renderer.openPage(pageIndex).use { page ->
                    if (page.width <= 0 || page.height <= 0 ||
                        page.width > MAX_PAGE_DIMENSION_PT || page.height > MAX_PAGE_DIMENSION_PT
                    ) {
                        throw IllegalArgumentException("Page ${pageIndex + 1} has abnormal dimensions.")
                    }
                    val (targetWidth, targetHeight) = calculateRenderDimensions(
                        pageWidthPt = page.width,
                        pageHeightPt = page.height,
                        scaleMultiplier = scale.multiplier,
                        maxEdgePx = MAX_RENDER_EDGE_PX
                    )
                    var bitmap: Bitmap? = null
                    try {
                        bitmap = createBitmap(targetWidth, targetHeight)
                        Canvas(bitmap).drawColor(Color.WHITE)
                        page.render(
                            bitmap,
                            null,
                            null,
                            PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY
                        )
                        compressBitmap(bitmap, format)
                    } finally {
                        bitmap?.let { bmp ->
                            if (!bmp.isRecycled) bmp.recycle()
                        }
                    }
                }

                val fileName = "page_${pageIndex + 1}.${format.extension}"
                val savedUri = fileStorageHelper.saveImageToPictures(
                    sourceBytes = imageBytes,
                    subFolder = resolvedSubFolder,
                    fileName = fileName,
                    mimeType = format.mimeType
                )
                exportedUris += savedUri

                val percent = 10 + (((position + 1) * 85) / targetIndices.size)
                emit(
                    WorkResult.Progress(
                        percent = percent.coerceIn(10, 95),
                        message = "Exported page ${position + 1} of ${targetIndices.size}..."
                    )
                )
            }

            emit(WorkResult.Success(exportedUris))
        } catch (e: CancellationException) {
            throw e
        } catch (e: SecurityException) {
            emit(WorkResult.Error(LOCKED_PDF_ERROR, e))
        } catch (t: Throwable) {
            emit(WorkResult.Error(t.message ?: "Failed to render PDF pages to images.", t))
        } finally {
            runCatching { renderer?.close() }
            runCatching { pfd?.close() }
            decryptedPdfFile?.delete()
            tempPdfFile?.delete()
        }
    }.flowOn(ioDispatcher)

    /**
     * Renders a single lightweight page thumbnail from an already-copied local PDF [tempPdfFile].
     * Returns `null` if the file/page is invalid, encrypted, or cannot be rendered.
     */
    suspend fun renderPageThumbnail(
        tempPdfFile: File,
        pageIndex: Int,
        targetWidthPx: Int = DEFAULT_THUMBNAIL_WIDTH_PX
    ): Bitmap? = withContext(ioDispatcher) {
        if (!tempPdfFile.exists() || tempPdfFile.length() <= 0L) return@withContext null
        if (pageIndex < 0 || targetWidthPx <= 0) return@withContext null

        var pfd: ParcelFileDescriptor? = null
        var renderer: PdfRenderer? = null
        var bitmap: Bitmap? = null

        try {
            currentCoroutineContext().ensureActive()
            pfd = ParcelFileDescriptor.open(tempPdfFile, ParcelFileDescriptor.MODE_READ_ONLY)
            renderer = PdfRenderer(pfd)

            if (pageIndex >= renderer.pageCount) {
                return@withContext null
            }

            renderer.openPage(pageIndex).use { page ->
                val safePageW = page.width.coerceAtLeast(1)
                val safePageH = page.height.coerceAtLeast(1)
                val clampedWidth = targetWidthPx.coerceIn(1, MAX_RENDER_EDGE_PX)
                val targetHeight = ((safePageH.toFloat() / safePageW.toFloat()) * clampedWidth)
                    .roundToInt()
                    .coerceIn(1, MAX_RENDER_EDGE_PX)

                val createdBitmap = createBitmap(clampedWidth, targetHeight)
                bitmap = createdBitmap
                Canvas(createdBitmap).drawColor(Color.WHITE)
                page.render(createdBitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                val compactBitmap = renderOpaqueRgb565Copy(createdBitmap)
                bitmap = null
                compactBitmap
            }
        } catch (e: CancellationException) {
            bitmap?.let { if (!it.isRecycled) it.recycle() }
            throw e
        } catch (_: Throwable) {
            bitmap?.let { if (!it.isRecycled) it.recycle() }
            null
        } finally {
            runCatching { renderer?.close() }
            runCatching { pfd?.close() }
        }
    }

    private fun isPdfEncrypted(pdfFile: File): Boolean {
        var document: PDDocument? = null
        return try {
            document = PDDocument.load(pdfFile, MemoryUsageSetting.setupTempFileOnly())
            document.isEncrypted
        } catch (_: InvalidPasswordException) {
            true
        } finally {
            runCatching { document?.close() }
        }
    }

    private fun decryptForRendering(pdfFile: File, password: String): File? {
        var document: PDDocument? = null
        var outFile: File? = null
        return try {
            document = PDDocument.load(pdfFile, password, MemoryUsageSetting.setupTempFileOnly())
            document.isAllSecurityToBeRemoved = true
            val decrypted = File.createTempFile("render_dec_", ".pdf", pdfFile.parentFile)
            outFile = decrypted
            document.save(decrypted)
            decrypted
        } catch (_: Throwable) {
            outFile?.delete()
            null
        } finally {
            runCatching { document?.close() }
        }
    }

    private fun compressBitmap(bitmap: Bitmap, format: ImageOutputFormat): ByteArray {
        val (compressFormat, quality) = when (format) {
            ImageOutputFormat.JPG -> Bitmap.CompressFormat.JPEG to JPEG_EXPORT_QUALITY
            ImageOutputFormat.PNG -> Bitmap.CompressFormat.PNG to 100
        }
        return ByteArrayOutputStream().use { out ->
            check(bitmap.compress(compressFormat, quality, out)) {
                "Failed to compress rendered PDF page as ${format.extension}."
            }
            out.toByteArray()
        }
    }

    companion object {
        const val MAX_RENDER_EDGE_PX = 3000
        const val MAX_PAGE_DIMENSION_PT = 50_000
        const val JPEG_EXPORT_QUALITY = 92
        const val DEFAULT_THUMBNAIL_WIDTH_PX = 320
        private const val DEFAULT_OUTPUT_FOLDER = "PDF_Images"
        private const val LOCKED_PDF_ERROR =
            "This PDF is password-protected. Unlock it first."
        private const val INCORRECT_PASSWORD_ERROR =
            "Incorrect password. Please try again."

        /**
         * Converts an opaque white-filled ARGB bitmap produced by `PdfRenderer` (which requires
         * `ARGB_8888`) into a compact `RGB_565` bitmap (50% lower resident memory) and recycles
         * the temporary ARGB buffer immediately. Falls back to [argbBitmap] if conversion fails.
         */
        fun renderOpaqueRgb565Copy(argbBitmap: Bitmap): Bitmap {
            if (argbBitmap.isRecycled || argbBitmap.config == Bitmap.Config.RGB_565) {
                return argbBitmap
            }
            var rgb565: Bitmap? = null
            return try {
                val created = createBitmap(
                    width = argbBitmap.width.coerceAtLeast(1),
                    height = argbBitmap.height.coerceAtLeast(1),
                    config = Bitmap.Config.RGB_565
                )
                rgb565 = created
                Canvas(created).drawBitmap(argbBitmap, 0f, 0f, null)
                if (!argbBitmap.isRecycled) {
                    argbBitmap.recycle()
                }
                created
            } catch (_: Throwable) {
                rgb565?.let { if (!it.isRecycled) it.recycle() }
                argbBitmap
            }
        }

        /**
         * Calculates pixel render dimensions from PDF page points and [scaleMultiplier],
         * clamping the longest side to [maxEdgePx] while preserving aspect ratio.
         */
        fun calculateRenderDimensions(
            pageWidthPt: Int,
            pageHeightPt: Int,
            scaleMultiplier: Float,
            maxEdgePx: Int = MAX_RENDER_EDGE_PX
        ): Pair<Int, Int> {
            val safeW = pageWidthPt.coerceAtLeast(1)
            val safeH = pageHeightPt.coerceAtLeast(1)
            val safeScale = scaleMultiplier.coerceAtLeast(0.1f)
            val rawW = safeW * safeScale
            val rawH = safeH * safeScale
            val longestRaw = maxOf(rawW, rawH)
            val clampFactor = if (longestRaw > maxEdgePx) maxEdgePx.toFloat() / longestRaw else 1f
            val finalW = (rawW * clampFactor).roundToInt().coerceIn(1, maxEdgePx)
            val finalH = (rawH * clampFactor).roundToInt().coerceIn(1, maxEdgePx)
            return finalW to finalH
        }
    }
}
