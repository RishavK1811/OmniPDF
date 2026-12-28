package com.offlinepdf.app.data.engine

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.core.graphics.createBitmap
import com.offlinepdf.app.OfflinePdfApp
import com.offlinepdf.app.data.repository.FileStorageHelper
import com.offlinepdf.app.domain.model.WorkResult
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.rendering.ImageType
import com.tom_roush.pdfbox.rendering.PDFRenderer
import kotlinx.coroutines.CancellationException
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
import java.util.Date
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt

/**
 * Irreversible offline PDF redaction engine.
 * Pages without redactions are imported intact; pages with redactions are rasterized,
 * permanently painted over with opaque black boxes, and embedded as flattened image pages
 * with zero underlying text streams, annotations, or form fields.
 */
@Singleton
class PdfRedactionEngine @Inject constructor(
    private val fileStorageHelper: FileStorageHelper
) {

    fun redactPdf(
        sourcePdfFile: File?,
        sourceUri: Uri?,
        password: String?,
        redactionsByPage: Map<Int, List<NormalizedRect>>,
        stripMetadata: Boolean = true,
        outputFileName: String = defaultRedactedFileName()
    ): Flow<WorkResult<Uri>> = flow {
        val activeRedactions = redactionsByPage
            .mapValues { (_, rects) -> rects.filter { it.right > it.left && it.bottom > it.top } }
            .filterValues { it.isNotEmpty() }

        if (activeRedactions.isEmpty()) {
            emit(WorkResult.Error("Draw at least one redaction box before applying."))
            return@flow
        }

        var tempInputFile: File? = null
        var decryptedTempFile: File? = null
        var tempOutputFile: File? = null
        var sourceDoc: PDDocument? = null
        var sourceScratch: FileStorageHelper.IsolatedPdfBoxScratch? = null
        var outDoc: PDDocument? = null
        var outScratch: FileStorageHelper.IsolatedPdfBoxScratch? = null
        var pfd: ParcelFileDescriptor? = null
        var androidRenderer: PdfRenderer? = null
        var pdfBoxRenderer: PDFRenderer? = null

        try {
            currentCoroutineContext().ensureActive()
            emit(WorkResult.Progress(percent = 5, message = "Loading PDF..."))

            tempInputFile = when {
                sourcePdfFile != null && sourcePdfFile.exists() && sourcePdfFile.length() > 0L -> {
                    fileStorageHelper.copyUriToTempFile(Uri.fromFile(sourcePdfFile), prefix = "redact_in_")
                }

                sourceUri != null -> {
                    fileStorageHelper.copyUriToTempFile(sourceUri, prefix = "redact_in_")
                }

                else -> {
                    emit(WorkResult.Error("No source PDF available to redact."))
                    return@flow
                }
            }

            if (!tempInputFile.exists() || !tempInputFile.isFile || tempInputFile.length() <= 0L) {
                emit(WorkResult.Error("The source PDF file is empty or unreadable."))
                return@flow
            }

            OfflinePdfApp.awaitPdfBoxInit()
            val srcScratch = fileStorageHelper.openIsolatedPdfBoxScratch().also { sourceScratch = it }
            sourceDoc = loadDocument(tempInputFile, password, srcScratch.memoryUsageSetting)
            val totalPages = sourceDoc.numberOfPages
            if (totalPages <= 0) {
                emit(WorkResult.Error("The PDF contains no pages."))
                return@flow
            }
            if (totalPages > PdfBoxEngine.MAX_PDF_PAGES) {
                emit(WorkResult.Error("This PDF exceeds the ${PdfBoxEngine.MAX_PDF_PAGES}-page safety limit."))
                return@flow
            }

            val wasEncrypted = sourceDoc.isEncrypted ||
                (!password.isNullOrEmpty() && sourcePdfFile?.name?.startsWith("view_dec_") == true)
            val originalPermission = if (sourceDoc.isEncrypted) {
                PdfSecurityEngine.copyWritableAccessPermission(
                    runCatching { sourceDoc.currentAccessPermission }.getOrNull()
                )
            } else {
                AccessPermission()
            }

            // Prepare an unencrypted file in cacheDir/work_temp for Android PdfRenderer if needed.
            val fileForAndroidRenderer = if (sourceDoc.isEncrypted) {
                val decrypted = File.createTempFile("redact_dec_", ".pdf", tempInputFile.parentFile)
                decryptedTempFile = decrypted
                sourceDoc.isAllSecurityToBeRemoved = true
                sourceDoc.save(decrypted)
                sourceDoc.close()
                sourceDoc = PDDocument.load(decrypted, srcScratch.memoryUsageSetting)
                decrypted
            } else {
                tempInputFile
            }

            runCatching {
                pfd = ParcelFileDescriptor.open(fileForAndroidRenderer, ParcelFileDescriptor.MODE_READ_ONLY)
                androidRenderer = PdfRenderer(pfd!!)
            }.onFailure {
                runCatching { androidRenderer?.close() }
                runCatching { pfd?.close() }
                androidRenderer = null
                pfd = null
            }

            val scratch = fileStorageHelper.openIsolatedPdfBoxScratch().also { outScratch = it }
            outDoc = PDDocument(scratch.memoryUsageSetting)

            val blackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.BLACK
                style = Paint.Style.FILL
            }

            for (pageIndex in 0 until totalPages) {
                currentCoroutineContext().ensureActive()
                val pageRedactions = activeRedactions[pageIndex]

                if (pageRedactions.isNullOrEmpty()) {
                    outDoc.importPage(sourceDoc.getPage(pageIndex))
                } else {
                    val sourcePage = sourceDoc.getPage(pageIndex)
                    val box = sourcePage.cropBox ?: sourcePage.mediaBox
                    val rotation = PdfAnnotationEngine.normalizeRotation(sourcePage.rotation)
                    val visualWidthPt = PdfAnnotationEngine.visualPageWidth(box.width, box.height, rotation)
                        .coerceAtLeast(1f)
                    val visualHeightPt = PdfAnnotationEngine.visualPageHeight(box.width, box.height, rotation)
                        .coerceAtLeast(1f)

                    val (targetWidthPx, targetHeightPx, effectiveDpi) = computeFlattenDimensions(
                        visualWidthPt = visualWidthPt,
                        visualHeightPt = visualHeightPt
                    )

                    var bitmap: Bitmap? = null
                    try {
                        bitmap = renderPageBitmap(
                            androidRenderer = androidRenderer,
                            pdfBoxRendererProvider = {
                                pdfBoxRenderer ?: PDFRenderer(sourceDoc).apply {
                                    isSubsamplingAllowed = true
                                }.also { pdfBoxRenderer = it }
                            },
                            pageIndex = pageIndex,
                            targetWidthPx = targetWidthPx,
                            targetHeightPx = targetHeightPx,
                            effectiveDpi = effectiveDpi
                        )

                        val canvas = Canvas(bitmap)
                        for (rect in pageRedactions) {
                            val left = (rect.left * bitmap.width - SAFETY_MARGIN_PX)
                                .coerceIn(0f, bitmap.width.toFloat())
                            val top = (rect.top * bitmap.height - SAFETY_MARGIN_PX)
                                .coerceIn(0f, bitmap.height.toFloat())
                            val right = (rect.right * bitmap.width + SAFETY_MARGIN_PX)
                                .coerceIn(0f, bitmap.width.toFloat())
                            val bottom = (rect.bottom * bitmap.height + SAFETY_MARGIN_PX)
                                .coerceIn(0f, bitmap.height.toFloat())
                            if (right > left && bottom > top) {
                                canvas.drawRect(left, top, right, bottom, blackPaint)
                            }
                        }

                        val newPage = PDPage(PDRectangle(visualWidthPt, visualHeightPt))
                        outDoc.addPage(newPage)

                        val pdImage = JPEGFactory.createFromImage(outDoc, bitmap, JPEG_FLATTEN_QUALITY)
                        PDPageContentStream(outDoc, newPage).use { cs ->
                            cs.drawImage(pdImage, 0f, 0f, visualWidthPt, visualHeightPt)
                        }
                    } finally {
                        bitmap?.let { bmp ->
                            if (!bmp.isRecycled) bmp.recycle()
                        }
                    }
                }

                val percent = 10 + (((pageIndex + 1) * 75) / totalPages)
                emit(
                    WorkResult.Progress(
                        percent = percent.coerceIn(10, 85),
                        message = "Redacting page ${pageIndex + 1} of $totalPages..."
                    )
                )
            }

            currentCoroutineContext().ensureActive()
            if (stripMetadata) {
                PdfMetadataEngine.scrubDocumentMetadataInPlace(outDoc)
            } else {
                outDoc.documentInformation = sourceDoc.documentInformation
            }

            if (wasEncrypted) {
                PdfSecurityEngine.protectDocumentAes256(
                    document = outDoc,
                    userPassword = password.orEmpty(),
                    accessPermission = originalPermission
                )
            }

            emit(WorkResult.Progress(percent = 90, message = "Saving redacted PDF..."))
            tempOutputFile = File.createTempFile("redact_out_", ".pdf", tempInputFile.parentFile)
            outDoc.save(tempOutputFile)
            outDoc.close()
            outDoc = null

            val savedUri = fileStorageHelper.savePdfToDownloads(tempOutputFile, outputFileName)
            emit(WorkResult.Success(savedUri))
        } catch (e: CancellationException) {
            throw e
        } catch (e: InvalidPasswordException) {
            emit(WorkResult.Error(LOCKED_PDF_ERROR, e))
        } catch (t: Throwable) {
            emit(WorkResult.Error(t.message ?: "Failed to redact PDF.", t))
        } finally {
            runCatching { androidRenderer?.close() }
            runCatching { pfd?.close() }
            runCatching { outDoc?.close() }
            runCatching { sourceDoc?.close() }
            withContext(NonCancellable + Dispatchers.IO) {
                outScratch?.close()
                sourceScratch?.close()
            }
            tempOutputFile?.delete()
            decryptedTempFile?.delete()
            tempInputFile?.delete()
        }
    }.flowOn(Dispatchers.Default)

    private fun renderPageBitmap(
        androidRenderer: PdfRenderer?,
        pdfBoxRendererProvider: () -> PDFRenderer,
        pageIndex: Int,
        targetWidthPx: Int,
        targetHeightPx: Int,
        effectiveDpi: Float
    ): Bitmap {
        if (androidRenderer != null) {
            val androidBitmap = runCatching {
                androidRenderer.openPage(pageIndex).use { page ->
                    val bmp = createBitmap(targetWidthPx, targetHeightPx)
                    Canvas(bmp).drawColor(Color.WHITE)
                    page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    bmp
                }
            }.getOrNull()
            if (androidBitmap != null) {
                return androidBitmap
            }
        }

        val rendered = pdfBoxRendererProvider().renderImageWithDPI(
            pageIndex,
            effectiveDpi,
            ImageType.RGB
        )
        val flattened = createBitmap(
            rendered.width.coerceAtLeast(1),
            rendered.height.coerceAtLeast(1)
        )
        val canvas = Canvas(flattened)
        canvas.drawColor(Color.WHITE)
        canvas.drawBitmap(rendered, 0f, 0f, null)
        if (!rendered.isRecycled) {
            rendered.recycle()
        }
        return flattened
    }

    private fun loadDocument(
        file: File,
        password: String?,
        memoryUsageSetting: MemoryUsageSetting
    ): PDDocument {
        return if (!password.isNullOrEmpty()) {
            runCatching {
                PDDocument.load(file, password, memoryUsageSetting)
            }.getOrElse {
                PDDocument.load(file, memoryUsageSetting)
            }
        } else {
            PDDocument.load(file, memoryUsageSetting)
        }
    }

    internal data class FlattenDimensions(
        val widthPx: Int,
        val heightPx: Int,
        val effectiveDpi: Float
    )

    companion object {
        private const val TARGET_DPI = 210f
        private const val MAX_FLATTEN_EDGE_PX = 2400
        private const val JPEG_FLATTEN_QUALITY = 0.92f
        private const val SAFETY_MARGIN_PX = 2f
        private const val LOCKED_PDF_ERROR =
            "This PDF is password-protected. Unlock it first."

        fun defaultRedactedFileName(nowMs: Long = System.currentTimeMillis()): String {
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(nowMs))
            return "OmniPDF_Redacted_$stamp.pdf"
        }

        internal fun computeFlattenDimensions(
            visualWidthPt: Float,
            visualHeightPt: Float
        ): FlattenDimensions {
            val scaleAtTargetDpi = TARGET_DPI / 72f
            val rawW = visualWidthPt * scaleAtTargetDpi
            val rawH = visualHeightPt * scaleAtTargetDpi
            val maxRaw = maxOf(rawW, rawH).coerceAtLeast(1f)
            val clampFactor = if (maxRaw > MAX_FLATTEN_EDGE_PX) {
                MAX_FLATTEN_EDGE_PX.toFloat() / maxRaw
            } else {
                1f
            }
            val finalW = (rawW * clampFactor).roundToInt().coerceIn(1, MAX_FLATTEN_EDGE_PX)
            val finalH = (rawH * clampFactor).roundToInt().coerceIn(1, MAX_FLATTEN_EDGE_PX)
            val effectiveDpi = (TARGET_DPI * clampFactor).coerceAtLeast(72f)
            return FlattenDimensions(finalW, finalH, effectiveDpi)
        }
    }
}
