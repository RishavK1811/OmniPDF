package com.offlinepdf.app.data.engine

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.core.graphics.createBitmap
import com.offlinepdf.app.OfflinePdfApp
import com.offlinepdf.app.data.performance.DeviceRamTier
import com.offlinepdf.app.data.repository.FileStorageHelper
import com.offlinepdf.app.data.repository.SessionPdfCache
import com.offlinepdf.app.di.IoDispatcher
import com.offlinepdf.app.domain.model.ImageOutputFormat
import com.offlinepdf.app.domain.model.RenderScale
import com.offlinepdf.app.domain.model.WorkResult
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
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
    @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    private val sessionPdfCache: SessionPdfCache?
) {
    internal constructor(
        fileStorageHelper: FileStorageHelper,
        ioDispatcher: CoroutineDispatcher
    ) : this(fileStorageHelper, ioDispatcher, null)

    fun convertPdfToImages(
        pdfUri: Uri,
        pageIndices: List<Int>? = null,
        format: ImageOutputFormat,
        scale: RenderScale,
        outputFolderName: String,
        password: String? = null
    ): Flow<WorkResult<List<Uri>>> = flow {
        var inputLease: SessionPdfCache.Lease? = null
        var tempPdfFile: File? = null
        var decryptedPdfFile: File? = null
        var pfd: ParcelFileDescriptor? = null
        var renderer: PdfRenderer? = null

        try {
            currentCoroutineContext().ensureActive()
            emit(WorkResult.Progress(percent = 5, message = "Loading PDF..."))

            val stagedInputFile = if (sessionPdfCache != null) {
                sessionPdfCache.acquire(pdfUri, fallbackPrefix = "render_in_")
                    .also { inputLease = it }
                    .file
            } else {
                fileStorageHelper.copyUriToTempFile(pdfUri, prefix = "render_in_")
                    .also { tempPdfFile = it }
            }
            if (!stagedInputFile.exists() || !stagedInputFile.isFile || stagedInputFile.length() <= 0L) {
                emit(WorkResult.Error("The selected file is empty or corrupted."))
                return@flow
            }

            currentCoroutineContext().ensureActive()
            OfflinePdfApp.awaitPdfBoxInit()
            val fileToRender = if (isPdfEncrypted(stagedInputFile)) {
                if (password.isNullOrEmpty()) {
                    emit(WorkResult.Error(LOCKED_PDF_ERROR))
                    return@flow
                }
                val decrypted = decryptForRendering(stagedInputFile, password)
                if (decrypted == null) {
                    emit(WorkResult.Error(INCORRECT_PASSWORD_ERROR))
                    return@flow
                }
                decryptedPdfFile = decrypted
                decrypted
            } else {
                stagedInputFile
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
            val isLowRamDevice = OfflinePdfApp.memoryConfig.tier == DeviceRamTier.LOW_4GB
            val exportedUris = mutableListOf<Uri>()

            targetIndices.forEachIndexed { position, pageIndex ->
                currentCoroutineContext().ensureActive()

                val fileName = "page_${pageIndex + 1}.${format.extension}"
                val savedUri = renderer.openPage(pageIndex).use { page ->
                    if (page.width <= 0 || page.height <= 0 ||
                        page.width > MAX_PAGE_DIMENSION_PT || page.height > MAX_PAGE_DIMENSION_PT
                    ) {
                        throw IllegalArgumentException("Page ${pageIndex + 1} has abnormal dimensions.")
                    }
                    val (targetWidth, targetHeight) = PdfToJpgQualitySpec.computeSafeExportSize(
                        pageWidthPt = page.width,
                        pageHeightPt = page.height,
                        targetDpi = scale.targetDpi,
                        isLowRamDevice = isLowRamDevice
                    )
                    var bitmap: Bitmap? = null
                    try {
                        val exportBitmap = createBitmap(
                            width = targetWidth,
                            height = targetHeight,
                            config = Bitmap.Config.ARGB_8888
                        )
                        bitmap = exportBitmap
                        exportBitmap.eraseColor(Color.WHITE)
                        page.render(
                            exportBitmap,
                            null,
                            null,
                            PdfRenderer.Page.RENDER_MODE_FOR_PRINT
                        )
                        fileStorageHelper.saveImageToPictures(
                            subFolder = resolvedSubFolder,
                            fileName = fileName,
                            mimeType = format.mimeType
                        ) { outputStream ->
                            BufferedOutputStream(outputStream).use { bufferedOut ->
                                when (format) {
                                    ImageOutputFormat.JPG -> {
                                        check(exportBitmap.compress(Bitmap.CompressFormat.JPEG, scale.jpegQuality, bufferedOut)) {
                                            "Failed to compress rendered PDF page as ${format.extension}."
                                        }
                                    }

                                    ImageOutputFormat.PNG -> {
                                        check(exportBitmap.compress(Bitmap.CompressFormat.PNG, 100, bufferedOut)) {
                                            "Failed to compress rendered PDF page as ${format.extension}."
                                        }
                                    }

                                    ImageOutputFormat.TIFF -> {
                                        BaselineTiffEncoder.encodeBitmap(
                                            bitmap = exportBitmap,
                                            targetDpi = scale.targetDpi,
                                            tempDir = fileStorageHelper.ensureActiveSessionDir(),
                                            outputStream = bufferedOut
                                        )
                                    }
                                }
                                bufferedOut.flush()
                            }
                        }
                    } finally {
                        bitmap?.let { bmp ->
                            if (!bmp.isRecycled) bmp.recycle()
                        }
                    }
                }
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
            decryptedPdfFile?.let { file ->
                fileStorageHelper.unregisterActiveTempPath(file)
                file.delete()
            }
            runCatching { inputLease?.close() }
            tempPdfFile?.delete()
        }
    }.flowOn(ioDispatcher)

    /**
     * Renders a crisp viewport sub-region of [pageIndex] into an immutable `RGB_565` bitmap.
     *
     * Always renders into a temporary `ARGB_8888` scratch bitmap inside [renderMutex] +
     * [NonCancellable], converts to `RGB_565`, and recycles ONLY the never-exposed scratch
     * bitmap. Returns `null` if cancelled before entering the native render call, invalid, or
     * if rendering fails.
     */
    suspend fun renderPageRegion(
        pageIndex: Int,
        region: NormalizedPageRect,
        targetScale: Float,
        maxTileDimensionPx: Int,
        renderMutex: Mutex,
        rendererProvider: () -> PdfRenderer?,
        isStillValid: () -> Boolean = { true }
    ): Bitmap? = withContext(ioDispatcher) {
        if (pageIndex < 0 || maxTileDimensionPx <= 0 || targetScale < ZoomTileGeometry.MIN_ZOOM_TILE_SCALE) {
            return@withContext null
        }
        renderPageRegionLocked(
            pageIndex = pageIndex,
            region = region,
            maxTileDimensionPx = maxTileDimensionPx,
            renderMutex = renderMutex,
            rendererProvider = rendererProvider,
            isStillValid = isStillValid
        )
    }

    /**
     * Renders a single lightweight page thumbnail directly from [uri] via
     * `contentResolver.openFileDescriptor(uri, "r")` to avoid copying the full PDF to `cacheDir`.
     * Falls back to a short-lived temp file (deleted immediately in `finally`) only if the
     * provider cannot supply a seekable descriptor.
     */
    suspend fun renderPageThumbnailFromUri(
        context: android.content.Context,
        uri: Uri,
        pageIndex: Int,
        targetWidthPx: Int = DEFAULT_THUMBNAIL_WIDTH_PX
    ): Bitmap? = withContext(ioDispatcher) {
        if (pageIndex < 0 || targetWidthPx <= 0) return@withContext null

        val directPfd = runCatching {
            context.contentResolver.openFileDescriptor(uri, "r")
        }.getOrNull()

        if (directPfd != null) {
            val (rendered, isEncrypted) = renderThumbnailFromPfdWithStatus(directPfd, pageIndex, targetWidthPx)
            if (rendered != null || isEncrypted) return@withContext rendered
        }

        // Fallback only for non-seekable providers: copy to temp and delete immediately.
        var tempFile: File? = null
        return@withContext try {
            currentCoroutineContext().ensureActive()
            val copied = fileStorageHelper.copyUriToTempFile(uri, prefix = "thumb_fb_")
            tempFile = copied
            renderPageThumbnail(
                tempPdfFile = copied,
                pageIndex = pageIndex,
                targetWidthPx = targetWidthPx
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        } finally {
            withContext(NonCancellable) {
                tempFile?.delete()
            }
        }
    }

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

        val pfd = runCatching {
            ParcelFileDescriptor.open(tempPdfFile, ParcelFileDescriptor.MODE_READ_ONLY)
        }.getOrNull() ?: return@withContext null
        renderThumbnailFromPfdWithStatus(pfd, pageIndex, targetWidthPx).first
    }

    private suspend fun renderThumbnailFromPfdWithStatus(
        pfd: ParcelFileDescriptor,
        pageIndex: Int,
        targetWidthPx: Int
    ): Pair<Bitmap?, Boolean> {
        var renderer: PdfRenderer? = null
        var bitmap: Bitmap? = null
        return try {
            currentCoroutineContext().ensureActive()
            renderer = PdfRenderer(pfd)

            if (pageIndex >= renderer.pageCount) {
                return null to false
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
                compactBitmap to false
            }
        } catch (e: CancellationException) {
            bitmap?.let { if (!it.isRecycled) it.recycle() }
            throw e
        } catch (_: SecurityException) {
            bitmap?.let { if (!it.isRecycled) it.recycle() }
            null to true
        } catch (_: Throwable) {
            bitmap?.let { if (!it.isRecycled) it.recycle() }
            null to false
        } finally {
            runCatching { renderer?.close() }
            runCatching { pfd.close() }
        }
    }

    private fun isPdfEncrypted(pdfFile: File): Boolean {
        var document: PDDocument? = null
        return try {
            document = PDDocument.load(pdfFile, fileStorageHelper.newPdfBoxMemorySetting())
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
            document = PDDocument.load(pdfFile, password, fileStorageHelper.newPdfBoxMemorySetting())
            document.isAllSecurityToBeRemoved = true
            val sessionDir = fileStorageHelper.ensureActiveSessionDir()
            val decrypted = File.createTempFile("render_dec_", ".pdf", sessionDir)
            FileStorageHelper.assertCanonicalChild(sessionDir, decrypted)
            outFile = decrypted
            fileStorageHelper.registerActiveTempPath(decrypted)
            document.save(decrypted)
            decrypted
        } catch (_: Throwable) {
            outFile?.let { file ->
                fileStorageHelper.unregisterActiveTempPath(file)
                file.delete()
            }
            null
        } finally {
            runCatching { document?.close() }
        }
    }

    private fun compressBitmap(bitmap: Bitmap, format: ImageOutputFormat): ByteArray {
        val (compressFormat, quality) = when (format) {
            ImageOutputFormat.JPG -> Bitmap.CompressFormat.JPEG to JPEG_EXPORT_QUALITY
            ImageOutputFormat.PNG -> Bitmap.CompressFormat.PNG to 100
            ImageOutputFormat.TIFF -> error("TIFF export must stream via BaselineTiffEncoder.")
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
        const val JPEG_EXPORT_QUALITY = 95
        const val DEFAULT_THUMBNAIL_WIDTH_PX = 320
        private const val DEFAULT_OUTPUT_FOLDER = "PDF_Images"
        private const val LOCKED_PDF_ERROR =
            "This PDF is password-protected. Unlock it first."
        private const val INCORRECT_PASSWORD_ERROR =
            "Incorrect password. Please try again."

        /**
         * Shared mutex-serialized, non-cancellable `PdfRenderer` region renderer used by the
         * interactive viewer and engine callers. Always renders into a temporary `ARGB_8888`
         * scratch bitmap, converts to compact `RGB_565`, and recycles ONLY the never-exposed
         * temporary scratch bitmap.
         */
        suspend fun renderPageRegionLocked(
            pageIndex: Int,
            region: NormalizedPageRect,
            maxTileDimensionPx: Int,
            renderMutex: Mutex,
            rendererProvider: () -> PdfRenderer?,
            isStillValid: () -> Boolean = { true }
        ): Bitmap? {
            if (pageIndex < 0 || maxTileDimensionPx <= 0) return null
            val safeRegion = region.clamped()
            return renderMutex.withLock {
                currentCoroutineContext().ensureActive()
                if (!isStillValid()) return@withLock null
                withContext(NonCancellable) {
                    val renderer = rendererProvider() ?: return@withContext null
                    if (pageIndex >= renderer.pageCount) return@withContext null
                    var scratchArgb: Bitmap? = null
                    try {
                        renderer.openPage(pageIndex).use { page ->
                            val safePageW = page.width.coerceAtLeast(1)
                            val safePageH = page.height.coerceAtLeast(1)
                            val (tileWidth, tileHeight) = ZoomTileGeometry.computeTileBitmapDimensions(
                                pageWidthPt = safePageW,
                                pageHeightPt = safePageH,
                                region = safeRegion,
                                maxTileDimensionPx = maxTileDimensionPx
                            )
                            val matrix = ZoomTileGeometry.buildTileRenderMatrix(
                                pageWidthPt = safePageW,
                                pageHeightPt = safePageH,
                                region = safeRegion,
                                outputWidthPx = tileWidth,
                                outputHeightPx = tileHeight
                            )
                            val scratch = createBitmap(tileWidth, tileHeight, Bitmap.Config.ARGB_8888)
                            scratchArgb = scratch
                            Canvas(scratch).drawColor(Color.WHITE)
                            page.render(
                                scratch,
                                null,
                                matrix,
                                PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY
                            )
                            val compact = renderOpaqueRgb565Copy(scratch)
                            // renderOpaqueRgb565Copy recycles scratch on success and returns it
                            // untouched only on fallback; never recycle a bitmap we return.
                            scratchArgb = null
                            compact
                        }
                    } catch (_: Throwable) {
                        scratchArgb?.let { if (!it.isRecycled) it.recycle() }
                        null
                    }
                }
            }
        }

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
