package com.offlinepdf.app.data.engine

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.core.graphics.createBitmap
import androidx.core.graphics.scale
import com.offlinepdf.app.OfflinePdfApp
import com.offlinepdf.app.data.performance.DeviceRamTier
import com.offlinepdf.app.data.repository.FileStorageHelper
import com.offlinepdf.app.di.IoDispatcher
import com.offlinepdf.app.domain.model.CompressionLevel
import com.offlinepdf.app.domain.model.CompressionResult
import com.offlinepdf.app.domain.model.WorkResult
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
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
import java.text.SimpleDateFormat
import java.util.Collections
import java.util.Date
import java.util.IdentityHashMap
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.ceil
import kotlin.math.ln
import kotlin.math.roundToInt

data class TargetCompressionRequest(
    val targetBytes: Long,
    val allowGrayscale: Boolean = false
)

data class TargetCompressionResult(
    val outputUri: String,
    val fileName: String,
    val originalBytes: Long,
    val finalBytes: Long,
    val targetBytes: Long,
    val targetMet: Boolean,
    val usedGrayscale: Boolean,
    val alreadyUnderTarget: Boolean,
    val attemptCount: Int
)

data class TargetCompressionProgress(
    val currentAttempt: Int,
    val maxAttempts: Int,
    val bestBytesSoFar: Long,
    val statusText: String
)

data class CompressionStep(
    val maxDimensionPx: Int,
    val jpegQuality: Float
)

/**
 * Offline PDF compression engine that downscales and JPEG-re-encodes embedded raster images
 * page-by-page while skipping masks/stencils and keeping PdfBox memory temp-file-backed.
 */
@Singleton
class PdfCompressionEngine internal constructor(
    private val fileStorageHelper: FileStorageHelper,
    private val ioDispatcher: CoroutineDispatcher,
    private val defaultDispatcher: CoroutineDispatcher,
    private val pageRendererOverride: ((File, Int, Int, Boolean) -> Bitmap)? = null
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

    fun compressPdf(
        pdfUri: Uri,
        level: CompressionLevel,
        outputFileName: String
    ): Flow<WorkResult<CompressionResult>> = flow {
        var tempInputFile: File? = null
        var tempOutputFile: File? = null
        var document: PDDocument? = null
        var isolatedScratch: FileStorageHelper.IsolatedPdfBoxScratch? = null

        try {
            currentCoroutineContext().ensureActive()
            emit(WorkResult.Progress(percent = 5, message = "Loading PDF..."))

            tempInputFile = fileStorageHelper.copyUriToTempFile(pdfUri, prefix = "compress_in_")
            val originalBytes = tempInputFile.length()
            if (!tempInputFile.exists() || !tempInputFile.isFile || originalBytes <= 0L) {
                emit(WorkResult.Error("The selected file is empty or corrupted."))
                return@flow
            }

            val scratch = fileStorageHelper.openIsolatedPdfBoxScratch().also { isolatedScratch = it }
            document = PDDocument.load(tempInputFile, scratch.memoryUsageSetting)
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

            val processedStreams = IdentityHashMap<COSStream, PDImageXObject>()
            val visitedResources = Collections.newSetFromMap(IdentityHashMap<COSDictionary, Boolean>())

            document.pages.forEachIndexed { pageIndex, page ->
                currentCoroutineContext().ensureActive()
                compressResources(
                    document = document,
                    resources = page.resources,
                    level = level,
                    processedStreams = processedStreams,
                    visitedResources = visitedResources
                )

                val percent = 10 + (((pageIndex + 1) * 75) / totalPages)
                emit(
                    WorkResult.Progress(
                        percent = percent.coerceIn(10, 85),
                        message = "Compressing page ${pageIndex + 1} of $totalPages..."
                    )
                )
            }

            currentCoroutineContext().ensureActive()
            emit(WorkResult.Progress(percent = 90, message = "Saving compressed PDF..."))

            tempOutputFile = File.createTempFile("compress_out_", ".pdf", tempInputFile.parentFile)
            document.save(tempOutputFile)
            document.close()
            document = null

            val compressedBytes = tempOutputFile.length()
            val savedUri = fileStorageHelper.savePdfToDownloads(tempOutputFile, outputFileName)

            emit(
                WorkResult.Success(
                    CompressionResult(
                        outputUri = savedUri,
                        originalBytes = originalBytes,
                        compressedBytes = compressedBytes
                    )
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: InvalidPasswordException) {
            emit(WorkResult.Error(LOCKED_PDF_ERROR, e))
        } catch (t: Throwable) {
            emit(WorkResult.Error(t.message ?: "Failed to compress PDF.", t))
        } finally {
            runCatching { document?.close() }
            withContext(NonCancellable + ioDispatcher) {
                isolatedScratch?.close()
            }
            tempOutputFile?.delete()
            tempInputFile?.delete()
        }
    }.flowOn(ioDispatcher)

    /**
     * Compresses a PDF toward [request.targetBytes] using binary search over a monotonic
     * quality ladder inside `cacheDir/work_temp`, writing only the single best result to MediaStore.
     */
    suspend fun compressToTargetSize(
        pdfUri: Uri,
        request: TargetCompressionRequest,
        onProgress: (TargetCompressionProgress) -> Unit = {}
    ): Result<TargetCompressionResult> = withContext(defaultDispatcher) {
        if (request.targetBytes < MIN_TARGET_BYTES) {
            return@withContext Result.failure(
                IllegalArgumentException("Target size must be at least ${MIN_TARGET_KB} KB.")
            )
        }
        if (request.targetBytes > MAX_TARGET_BYTES) {
            return@withContext Result.failure(
                IllegalArgumentException("Target size cannot exceed ${MAX_TARGET_KB} KB.")
            )
        }

        var tempInputFile: File? = null
        var bestUnderTargetFile: File? = null
        var bestUnderTargetGrayscale = false
        var smallestFile: File? = null
        var smallestBytes = Long.MAX_VALUE
        var smallestGrayscale = false
        var attemptCount = 0

        try {
            currentCoroutineContext().ensureActive()
            OfflinePdfApp.awaitPdfBoxInit()

            tempInputFile = withContext(ioDispatcher) {
                fileStorageHelper.copyUriToTempFile(pdfUri, prefix = "target_in_")
            }
            val originalBytes = tempInputFile.length()
            if (!tempInputFile.exists() || !tempInputFile.isFile || originalBytes <= 0L) {
                return@withContext Result.failure(
                    IllegalArgumentException("The selected file is empty or corrupted.")
                )
            }

            val pageSizesPt = readPdfPageSizesAndValidate(tempInputFile)
            val originalName = withContext(ioDispatcher) {
                fileStorageHelper.getFileMetadata(pdfUri).displayName
            }

            if (originalBytes <= request.targetBytes) {
                return@withContext Result.success(
                    TargetCompressionResult(
                        outputUri = pdfUri.toString(),
                        fileName = originalName,
                        originalBytes = originalBytes,
                        finalBytes = originalBytes,
                        targetBytes = request.targetBytes,
                        targetMet = true,
                        usedGrayscale = false,
                        alreadyUnderTarget = true,
                        attemptCount = 0
                    )
                )
            }

            val maxAttempts = maxBinarySearchAttempts(COLOR_COMPRESSION_LADDER.size) +
                if (request.allowGrayscale) maxBinarySearchAttempts(GRAYSCALE_COMPRESSION_LADDER.size) else 0
            val workDir = requireNotNull(tempInputFile.parentFile) {
                "Temporary working directory unavailable."
            }

            suspend fun runBinarySearchPass(
                ladder: List<CompressionStep>,
                grayscale: Boolean,
                label: String
            ): Boolean {
                var low = 0
                var high = ladder.lastIndex
                var foundUnderTarget = false

                while (low <= high) {
                    currentCoroutineContext().ensureActive()
                    val mid = (low + high) ushr 1
                    val step = ladder[mid]
                    attemptCount += 1

                    val bestSoFar = if (smallestBytes == Long.MAX_VALUE) originalBytes else smallestBytes
                    onProgress(
                        TargetCompressionProgress(
                            currentAttempt = attemptCount,
                            maxAttempts = maxAttempts.coerceAtLeast(attemptCount),
                            bestBytesSoFar = bestSoFar,
                            statusText = "$label attempt $attemptCount of $maxAttempts (${step.maxDimensionPx}px, ${(step.jpegQuality * 100).roundToInt()}%)..."
                        )
                    )

                    val trialFile = File.createTempFile("target_trial_", ".pdf", workDir)
                    var keepTrialFile = false
                    try {
                        renderPdfAtStep(
                            sourcePdfFile = tempInputFile,
                            outputPdfFile = trialFile,
                            pageSizesPt = pageSizesPt,
                            step = step,
                            grayscale = grayscale
                        )
                        val trialBytes = trialFile.length()

                        if (trialBytes in 1L until smallestBytes) {
                            smallestFile?.let { old ->
                                if (old !== bestUnderTargetFile) old.delete()
                            }
                            smallestFile = trialFile
                            smallestBytes = trialBytes
                            smallestGrayscale = grayscale
                            keepTrialFile = true
                        }

                        if (trialBytes in 1L..request.targetBytes) {
                            foundUnderTarget = true
                            bestUnderTargetFile?.let { old ->
                                if (old !== smallestFile) old.delete()
                            }
                            bestUnderTargetFile = trialFile
                            bestUnderTargetGrayscale = grayscale
                            keepTrialFile = true
                            // Try higher quality (smaller index) to stay as crisp as possible.
                            high = mid - 1
                        } else {
                            // Too large; move toward lower quality (larger index).
                            low = mid + 1
                        }
                    } finally {
                        if (!keepTrialFile) {
                            trialFile.delete()
                        }
                    }
                }
                return foundUnderTarget
            }

            val colorMet = runBinarySearchPass(
                ladder = COLOR_COMPRESSION_LADDER,
                grayscale = false,
                label = "Color"
            )

            if (!colorMet && request.allowGrayscale) {
                runBinarySearchPass(
                    ladder = GRAYSCALE_COMPRESSION_LADDER,
                    grayscale = true,
                    label = "Grayscale"
                )
            }

            val chosenFile = bestUnderTargetFile ?: smallestFile
                ?: return@withContext Result.failure(
                    IllegalStateException("Unable to generate a compressed PDF.")
                )
            val finalBytes = chosenFile.length()
            val targetMet = bestUnderTargetFile != null && finalBytes <= request.targetBytes
            val usedGrayscale = if (bestUnderTargetFile != null) {
                bestUnderTargetGrayscale
            } else {
                smallestGrayscale
            }

            currentCoroutineContext().ensureActive()
            val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val outputName = "OmniPDF_Compressed_${formatTargetLabel(request.targetBytes)}_$timestamp.pdf"

            onProgress(
                TargetCompressionProgress(
                    currentAttempt = attemptCount,
                    maxAttempts = maxAttempts.coerceAtLeast(attemptCount),
                    bestBytesSoFar = finalBytes,
                    statusText = "Saving compressed PDF..."
                )
            )

            val savedUri = withContext(ioDispatcher) {
                fileStorageHelper.savePdfToDownloads(chosenFile, outputName)
            }

            Result.success(
                TargetCompressionResult(
                    outputUri = savedUri.toString(),
                    fileName = outputName,
                    originalBytes = originalBytes,
                    finalBytes = finalBytes,
                    targetBytes = request.targetBytes,
                    targetMet = targetMet,
                    usedGrayscale = usedGrayscale,
                    alreadyUnderTarget = false,
                    attemptCount = attemptCount
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: InvalidPasswordException) {
            Result.failure(IllegalArgumentException(LOCKED_PDF_ERROR, e))
        } catch (t: Throwable) {
            Result.failure(t)
        } finally {
            bestUnderTargetFile?.delete()
            if (smallestFile !== bestUnderTargetFile) {
                smallestFile?.delete()
            }
            tempInputFile?.delete()
        }
    }

    private suspend fun readPdfPageSizesAndValidate(pdfFile: File): List<Pair<Float, Float>> {
        var document: PDDocument? = null
        var isolatedScratch: FileStorageHelper.IsolatedPdfBoxScratch? = null
        try {
            val scratch = fileStorageHelper.openIsolatedPdfBoxScratch().also { isolatedScratch = it }
            document = PDDocument.load(pdfFile, scratch.memoryUsageSetting)
            if (document.isEncrypted) {
                throw IllegalArgumentException(LOCKED_PDF_ERROR)
            }
            val totalPages = document.numberOfPages
            if (totalPages <= 0) {
                throw IllegalArgumentException("The selected PDF contains no pages.")
            }
            if (totalPages > PdfBoxEngine.MAX_PDF_PAGES) {
                throw IllegalArgumentException(
                    "This PDF exceeds the ${PdfBoxEngine.MAX_PDF_PAGES}-page safety limit."
                )
            }
            return (0 until totalPages).map { idx ->
                val page = document.getPage(idx)
                val box = page.cropBox ?: page.mediaBox ?: PDRectangle.A4
                val rot = ((page.rotation % 360) + 360) % 360
                if (rot == 90 || rot == 270) {
                    box.height.coerceAtLeast(1f) to box.width.coerceAtLeast(1f)
                } else {
                    box.width.coerceAtLeast(1f) to box.height.coerceAtLeast(1f)
                }
            }
        } finally {
            runCatching { document?.close() }
            withContext(NonCancellable + ioDispatcher) {
                isolatedScratch?.close()
            }
        }
    }

    private suspend fun renderPdfAtStep(
        sourcePdfFile: File,
        outputPdfFile: File,
        pageSizesPt: List<Pair<Float, Float>>,
        step: CompressionStep,
        grayscale: Boolean
    ) {
        var outDoc: PDDocument? = null
        var isolatedScratch: FileStorageHelper.IsolatedPdfBoxScratch? = null
        var pfd: ParcelFileDescriptor? = null
        var renderer: PdfRenderer? = null
        try {
            val scratch = fileStorageHelper.openIsolatedPdfBoxScratch().also { isolatedScratch = it }
            outDoc = PDDocument(scratch.memoryUsageSetting)
            if (pageRendererOverride == null) {
                pfd = ParcelFileDescriptor.open(sourcePdfFile, ParcelFileDescriptor.MODE_READ_ONLY)
                renderer = PdfRenderer(pfd)
            }

            pageSizesPt.forEachIndexed { pageIndex, (pageW, pageH) ->
                currentCoroutineContext().ensureActive()
                var pageBitmap: Bitmap? = null
                try {
                    pageBitmap = if (pageRendererOverride != null) {
                        pageRendererOverride.invoke(
                            sourcePdfFile,
                            pageIndex,
                            step.maxDimensionPx,
                            grayscale
                        )
                    } else {
                        renderPageWithPdfRenderer(
                            renderer = renderer!!,
                            pageIndex = pageIndex,
                            maxDimensionPx = step.maxDimensionPx,
                            grayscale = grayscale
                        )
                    }
                    if (pageBitmap.hasAlpha()) {
                        runCatching { pageBitmap.setHasAlpha(false) }
                    }
                    val imageXObject = JPEGFactory.createFromImage(
                        outDoc,
                        pageBitmap,
                        step.jpegQuality.coerceIn(0.10f, 1.0f)
                    )
                    val page = PDPage(PDRectangle(pageW, pageH))
                    outDoc.addPage(page)
                    PDPageContentStream(outDoc, page).use { cs ->
                        cs.drawImage(imageXObject, 0f, 0f, pageW, pageH)
                    }
                } finally {
                    pageBitmap?.let { bmp ->
                        if (!bmp.isRecycled) bmp.recycle()
                    }
                }
            }
            outDoc.save(outputPdfFile)
        } finally {
            runCatching { outDoc?.close() }
            runCatching { renderer?.close() }
            runCatching { pfd?.close() }
            withContext(NonCancellable + Dispatchers.IO) {
                isolatedScratch?.close()
            }
        }
    }

    private fun renderPageWithPdfRenderer(
        renderer: PdfRenderer,
        pageIndex: Int,
        maxDimensionPx: Int,
        grayscale: Boolean
    ): Bitmap {
        return renderer.openPage(pageIndex).use { page ->
            val safeW = page.width.coerceAtLeast(1)
            val safeH = page.height.coerceAtLeast(1)
            val (targetW, targetH) = NativePdfRenderEngine.calculateRenderDimensions(
                pageWidthPt = safeW,
                pageHeightPt = safeH,
                scaleMultiplier = maxDimensionPx.toFloat() / maxOf(safeW, safeH).toFloat(),
                maxEdgePx = maxDimensionPx
            )
            val colorBitmap = createBitmap(targetW, targetH)
            Canvas(colorBitmap).drawColor(Color.WHITE)
            page.render(colorBitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)

            if (!grayscale) {
                colorBitmap
            } else {
                try {
                    val grayBitmap = createBitmap(targetW, targetH)
                    val canvas = Canvas(grayBitmap)
                    canvas.drawColor(Color.WHITE)
                    val matrix = ColorMatrix().apply { setSaturation(0f) }
                    val paint = Paint().apply {
                        colorFilter = ColorMatrixColorFilter(matrix)
                    }
                    canvas.drawBitmap(colorBitmap, 0f, 0f, paint)
                    grayBitmap
                } finally {
                    if (!colorBitmap.isRecycled) colorBitmap.recycle()
                }
            }
        }
    }

    private suspend fun compressResources(
        document: PDDocument,
        resources: PDResources?,
        level: CompressionLevel,
        processedStreams: IdentityHashMap<COSStream, PDImageXObject>,
        visitedResources: MutableSet<COSDictionary>
    ) {
        if (resources == null) return
        if (!visitedResources.add(resources.cosObject)) return

        val xObjectNames = resources.xObjectNames?.toList().orEmpty()
        for (name in xObjectNames) {
            currentCoroutineContext().ensureActive()
            try {
                val xObject = resources.getXObject(name) ?: continue
                if (xObject is PDFormXObject) {
                    compressResources(
                        document = document,
                        resources = xObject.resources,
                        level = level,
                        processedStreams = processedStreams,
                        visitedResources = visitedResources
                    )
                    continue
                }
                if (xObject !is PDImageXObject) continue

                if (shouldSkipImageXObject(xObject)) continue

                val sourceStream = xObject.cosObject
                val cachedCompressed = processedStreams[sourceStream]
                if (cachedCompressed != null) {
                    resources.put(name, cachedCompressed)
                    continue
                }

                reencodeImageXObject(
                    document = document,
                    resources = resources,
                    name = name,
                    imageXObject = xObject,
                    level = level,
                    processedStreams = processedStreams
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                // Skip unusual or unsupported image streams without failing the document.
            }
        }
    }

    internal fun shouldSkipImageXObject(
        imageXObject: PDImageXObject,
        maxEmbeddedPixels: Long = resolveMaxEmbeddedImagePixels()
    ): Boolean {
        val w = imageXObject.width
        val h = imageXObject.height
        if (w <= 0 || h <= 0) return true
        if (w > ImageToPdfEngine.MAX_RAW_IMAGE_DIMENSION || h > ImageToPdfEngine.MAX_RAW_IMAGE_DIMENSION) {
            return true
        }
        if (w.toLong() * h.toLong() > maxEmbeddedPixels) return true
        if (isCmykImage(imageXObject)) return true
        return imageXObject.isStencil ||
            imageXObject.bitsPerComponent == 1 ||
            imageXObject.softMask != null ||
            imageXObject.mask != null ||
            imageXObject.colorKeyMask != null
    }

    private fun isCmykImage(imageXObject: PDImageXObject): Boolean {
        val rawCs = imageXObject.cosObject.getDictionaryObject(COSName.COLORSPACE)
        if (rawCs == COSName.DEVICECMYK) return true
        if (rawCs is COSArray && rawCs.size() > 0 && rawCs.getObject(0) == COSName.DEVICECMYK) {
            return true
        }
        val csName = runCatching { imageXObject.colorSpace?.name }.getOrNull()
        return csName.equals(COSName.DEVICECMYK.name, ignoreCase = true)
    }

    private fun resolveMaxEmbeddedImagePixels(): Long {
        return if (OfflinePdfApp.memoryConfig.tier == DeviceRamTier.LOW_4GB) {
            MAX_EMBEDDED_IMAGE_PIXELS_LOW_RAM
        } else {
            MAX_EMBEDDED_IMAGE_PIXELS_STANDARD
        }
    }

    private fun reencodeImageXObject(
        document: PDDocument,
        resources: PDResources,
        name: com.tom_roush.pdfbox.cos.COSName,
        imageXObject: PDImageXObject,
        level: CompressionLevel,
        processedStreams: IdentityHashMap<COSStream, PDImageXObject>
    ) {
        var extractedBitmap: Bitmap? = null
        var scaledBitmap: Bitmap? = null
        var whiteBackedBitmap: Bitmap? = null
        try {
            extractedBitmap = imageXObject.image ?: return
            if (extractedBitmap.isRecycled) return
            if (extractedBitmap.config == Bitmap.Config.ALPHA_8) return

            val rgbBitmap = ensureSupportedRgbBitmap(extractedBitmap)
            if (rgbBitmap !== extractedBitmap) {
                extractedBitmap.recycle()
                extractedBitmap = rgbBitmap
            }

            val scaledDims = calculateScaledDimensions(
                width = extractedBitmap.width,
                height = extractedBitmap.height,
                maxDimension = level.maxImageDimension
            )
            scaledBitmap = if (scaledDims != null) {
                extractedBitmap.scale(scaledDims.first, scaledDims.second)
            } else {
                extractedBitmap
            }

            val bitmapToEncode = if (scaledBitmap.hasAlpha()) {
                compositeOntoWhite(scaledBitmap).also { whiteBackedBitmap = it }
            } else {
                scaledBitmap
            }

            val compressedXObject = JPEGFactory.createFromImage(
                document,
                bitmapToEncode,
                level.jpegQuality.coerceIn(10, 100) / 100f
            )
            processedStreams[imageXObject.cosObject] = compressedXObject
            resources.put(name, compressedXObject)
        } finally {
            whiteBackedBitmap?.let { bmp ->
                if (bmp !== scaledBitmap && bmp !== extractedBitmap && !bmp.isRecycled) bmp.recycle()
            }
            scaledBitmap?.let { bmp ->
                if (bmp !== extractedBitmap && !bmp.isRecycled) bmp.recycle()
            }
            extractedBitmap?.let { bmp ->
                if (!bmp.isRecycled) bmp.recycle()
            }
        }
    }

    private fun ensureSupportedRgbBitmap(bitmap: Bitmap): Bitmap {
        val config = bitmap.config
        if (config == Bitmap.Config.ARGB_8888 || config == Bitmap.Config.RGB_565) {
            return bitmap
        }
        val argb = createBitmap(bitmap.width, bitmap.height)
        val canvas = Canvas(argb)
        canvas.drawColor(Color.WHITE)
        canvas.drawBitmap(bitmap, 0f, 0f, null)
        return argb
    }

    companion object {
        const val MIN_TARGET_KB = 10L
        const val MAX_TARGET_KB = 50_000L
        const val MIN_TARGET_BYTES = MIN_TARGET_KB * 1024L
        const val MAX_TARGET_BYTES = MAX_TARGET_KB * 1024L
        const val AUTO_GRAYSCALE_THRESHOLD_BYTES = 250L * 1024L
        const val MAX_EMBEDDED_IMAGE_PIXELS_STANDARD = 40_000_000L
        const val MAX_EMBEDDED_IMAGE_PIXELS_LOW_RAM = 20_000_000L

        internal fun compositeOntoWhite(source: Bitmap): Bitmap {
            val w = source.width.coerceAtLeast(1)
            val h = source.height.coerceAtLeast(1)
            val opaque = createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(opaque)
            canvas.drawColor(Color.WHITE)
            canvas.drawBitmap(source, 0f, 0f, null)
            opaque.setHasAlpha(false)
            return opaque
        }

        val COLOR_COMPRESSION_LADDER: List<CompressionStep> = listOf(
            CompressionStep(maxDimensionPx = 2000, jpegQuality = 0.85f),
            CompressionStep(maxDimensionPx = 1800, jpegQuality = 0.80f),
            CompressionStep(maxDimensionPx = 1650, jpegQuality = 0.74f),
            CompressionStep(maxDimensionPx = 1500, jpegQuality = 0.68f),
            CompressionStep(maxDimensionPx = 1350, jpegQuality = 0.62f),
            CompressionStep(maxDimensionPx = 1200, jpegQuality = 0.56f),
            CompressionStep(maxDimensionPx = 1100, jpegQuality = 0.50f),
            CompressionStep(maxDimensionPx = 1000, jpegQuality = 0.45f),
            CompressionStep(maxDimensionPx = 900, jpegQuality = 0.40f),
            CompressionStep(maxDimensionPx = 800, jpegQuality = 0.35f),
            CompressionStep(maxDimensionPx = 720, jpegQuality = 0.31f),
            CompressionStep(maxDimensionPx = 650, jpegQuality = 0.28f),
            CompressionStep(maxDimensionPx = 600, jpegQuality = 0.25f)
        )

        val GRAYSCALE_COMPRESSION_LADDER: List<CompressionStep> = listOf(
            CompressionStep(maxDimensionPx = 1400, jpegQuality = 0.60f),
            CompressionStep(maxDimensionPx = 1200, jpegQuality = 0.50f),
            CompressionStep(maxDimensionPx = 1000, jpegQuality = 0.42f),
            CompressionStep(maxDimensionPx = 850, jpegQuality = 0.34f),
            CompressionStep(maxDimensionPx = 700, jpegQuality = 0.28f),
            CompressionStep(maxDimensionPx = 580, jpegQuality = 0.22f)
        )

        private const val LOCKED_PDF_ERROR =
            "This PDF is password-protected. Unlock it first."

        fun maxBinarySearchAttempts(ladderSize: Int): Int {
            if (ladderSize <= 0) return 0
            return ceil(ln((ladderSize + 1).toDouble()) / ln(2.0)).toInt().coerceAtLeast(1)
        }

        fun formatTargetLabel(targetBytes: Long): String {
            val oneMb = 1024L * 1024L
            return if (targetBytes >= oneMb && targetBytes % oneMb == 0L) {
                "${targetBytes / oneMb}MB"
            } else {
                "${(targetBytes / 1024L).coerceAtLeast(1L)}KB"
            }
        }

        /**
         * Returns scaled `(width, height)` preserving aspect ratio if either side exceeds
         * [maxDimension], or `null` if no scaling is needed.
         */
        fun calculateScaledDimensions(
            width: Int,
            height: Int,
            maxDimension: Int
        ): Pair<Int, Int>? {
            if (width <= 0 || height <= 0 || maxDimension <= 0) return null
            val longestSide = maxOf(width, height)
            if (longestSide <= maxDimension) return null
            val scale = maxDimension.toFloat() / longestSide.toFloat()
            val targetW = (width * scale).roundToInt().coerceIn(1, maxDimension)
            val targetH = (height * scale).roundToInt().coerceIn(1, maxDimension)
            return targetW to targetH
        }
    }
}
