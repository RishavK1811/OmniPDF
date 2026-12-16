package com.offlinepdf.app.data.engine

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import com.offlinepdf.app.data.repository.FileStorageHelper
import com.offlinepdf.app.di.IoDispatcher
import com.offlinepdf.app.domain.model.CompressionLevel
import com.offlinepdf.app.domain.model.CompressionResult
import com.offlinepdf.app.domain.model.WorkResult
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import java.io.File
import java.util.Collections
import java.util.IdentityHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt

/**
 * Offline PDF compression engine that downscales and JPEG-re-encodes embedded raster images
 * page-by-page while skipping masks/stencils and keeping PdfBox memory temp-file-backed.
 */
@Singleton
class PdfCompressionEngine @Inject constructor(
    private val fileStorageHelper: FileStorageHelper,
    @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher
) {

    fun compressPdf(
        pdfUri: Uri,
        level: CompressionLevel,
        outputFileName: String
    ): Flow<WorkResult<CompressionResult>> = flow {
        var tempInputFile: File? = null
        var tempOutputFile: File? = null
        var document: PDDocument? = null

        try {
            currentCoroutineContext().ensureActive()
            emit(WorkResult.Progress(percent = 5, message = "Loading PDF..."))

            tempInputFile = fileStorageHelper.copyUriToTempFile(pdfUri, prefix = "compress_in_")
            val originalBytes = tempInputFile.length()
            if (!tempInputFile.exists() || !tempInputFile.isFile || originalBytes <= 0L) {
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
            tempOutputFile?.delete()
            tempInputFile?.delete()
        }
    }.flowOn(ioDispatcher)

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

    private fun shouldSkipImageXObject(imageXObject: PDImageXObject): Boolean {
        return imageXObject.isStencil ||
            imageXObject.bitsPerComponent == 1 ||
            imageXObject.softMask != null ||
            imageXObject.mask != null ||
            imageXObject.colorKeyMask != null ||
            imageXObject.width > ImageToPdfEngine.MAX_RAW_IMAGE_DIMENSION ||
            imageXObject.height > ImageToPdfEngine.MAX_RAW_IMAGE_DIMENSION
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
                Bitmap.createScaledBitmap(extractedBitmap, scaledDims.first, scaledDims.second, true)
            } else {
                extractedBitmap
            }

            if (scaledBitmap.hasAlpha()) {
                runCatching { scaledBitmap.setHasAlpha(false) }
            }

            val compressedXObject = JPEGFactory.createFromImage(
                document,
                scaledBitmap,
                level.jpegQuality.coerceIn(10, 100) / 100f
            )
            processedStreams[imageXObject.cosObject] = compressedXObject
            resources.put(name, compressedXObject)
        } finally {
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
        val argb = Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(argb)
        canvas.drawColor(Color.WHITE)
        canvas.drawBitmap(bitmap, 0f, 0f, null)
        return argb
    }

    companion object {
        private const val LOCKED_PDF_ERROR =
            "This PDF is password-protected. Unlock it first."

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
