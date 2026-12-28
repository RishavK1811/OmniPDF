package com.offlinepdf.app.data.engine

import android.net.Uri
import com.offlinepdf.app.OfflinePdfApp
import com.offlinepdf.app.data.repository.FileStorageHelper
import com.offlinepdf.app.data.security.SignatureVaultManager
import com.offlinepdf.app.domain.model.PlacedSignature
import com.offlinepdf.app.domain.model.WorkResult
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Offline PDF signature embedding engine backed by PDFBox-Android.
 * Embeds transparent PNG signatures via [LosslessFactory.createFromImage] with exact
 * rotation-aware visual-frame coordinate mapping matching the on-screen preview.
 */
@Singleton
class PdfSignatureEngine @Inject constructor(
    private val fileStorageHelper: FileStorageHelper,
    private val signatureVaultManager: SignatureVaultManager
) {

    fun signPdf(
        sourcePdfFile: File?,
        sourceUri: Uri?,
        password: String? = null,
        placedSignatures: List<PlacedSignature>,
        outputFileName: String = defaultSignedFileName()
    ): Flow<WorkResult<Uri>> = flow {
        if (placedSignatures.isEmpty()) {
            emit(WorkResult.Error("Place at least one signature before saving."))
            return@flow
        }

        var tempInputFile: File? = null
        var tempOutputFile: File? = null
        var document: PDDocument? = null

        try {
            currentCoroutineContext().ensureActive()
            emit(WorkResult.Progress(percent = 5, message = "Loading PDF..."))

            tempInputFile = when {
                sourcePdfFile != null && sourcePdfFile.exists() && sourcePdfFile.length() > 0L -> {
                    fileStorageHelper.copyUriToTempFile(Uri.fromFile(sourcePdfFile), prefix = "sign_in_")
                }

                sourceUri != null -> {
                    fileStorageHelper.copyUriToTempFile(sourceUri, prefix = "sign_in_")
                }

                else -> {
                    emit(WorkResult.Error("No source PDF available to sign."))
                    return@flow
                }
            }

            if (!tempInputFile.exists() || !tempInputFile.isFile || tempInputFile.length() <= 0L) {
                emit(WorkResult.Error("The source PDF file is empty or unreadable."))
                return@flow
            }

            currentCoroutineContext().ensureActive()
            OfflinePdfApp.awaitPdfBoxInit()
            document = loadDocument(tempInputFile, password)
            val wasEncrypted = document.isEncrypted ||
                (!password.isNullOrEmpty() && sourcePdfFile?.name?.startsWith("view_dec_") == true)
            val originalPermission = if (document.isEncrypted) {
                PdfSecurityEngine.copyWritableAccessPermission(
                    runCatching { document.currentAccessPermission }.getOrNull()
                )
            } else {
                AccessPermission()
            }
            if (document.isEncrypted) {
                if (password.isNullOrEmpty()) {
                    emit(WorkResult.Error(LOCKED_PDF_ERROR))
                    return@flow
                }
            }

            val totalPages = document.numberOfPages
            if (totalPages <= 0) {
                emit(WorkResult.Error("The PDF contains no pages."))
                return@flow
            }
            if (totalPages > PdfBoxEngine.MAX_PDF_PAGES) {
                emit(WorkResult.Error("This PDF exceeds the ${PdfBoxEngine.MAX_PDF_PAGES}-page safety limit."))
                return@flow
            }

            val byPage = placedSignatures
                .filter { it.pageIndex in 0 until totalPages && isFiniteSignature(it) }
                .groupBy { it.pageIndex }

            if (byPage.isEmpty()) {
                emit(WorkResult.Error("Placed signatures are invalid or outside document page bounds."))
                return@flow
            }

            emit(WorkResult.Progress(percent = 15, message = "Preparing signatures..."))
            val uniqueSignatureIds = byPage.values.flatten().map { it.signatureId }.distinct()
            val imageCache = mutableMapOf<String, PDImageXObject>()
            for (sigId in uniqueSignatureIds) {
                currentCoroutineContext().ensureActive()
                val bitmap = signatureVaultManager.loadSignatureBitmap(sigId)
                    ?: throw IllegalStateException("A saved signature could not be loaded.")
                try {
                    imageCache[sigId] = LosslessFactory.createFromImage(document, bitmap)
                } finally {
                    if (!bitmap.isRecycled) {
                        bitmap.recycle()
                    }
                }
            }

            val sortedPages = byPage.keys.sorted()
            sortedPages.forEachIndexed { idx, pageIndex ->
                currentCoroutineContext().ensureActive()
                val page = document.getPage(pageIndex)
                val box = page.cropBox ?: page.mediaBox
                val rotation = PdfOverlayEngine.normalizeRotation(page.rotation)
                val (visualWidth, visualHeight) = PdfOverlayEngine.visualPageDimensions(
                    rawWidth = box.width,
                    rawHeight = box.height,
                    rotation = rotation
                )
                val pageSignatures = byPage[pageIndex].orEmpty()

                PDPageContentStream(
                    document,
                    page,
                    PDPageContentStream.AppendMode.APPEND,
                    true,
                    true
                ).use { contentStream ->
                    contentStream.saveGraphicsState()
                    contentStream.transform(
                        PdfOverlayEngine.buildVisualFrameMatrix(
                            pageLowerX = box.lowerLeftX,
                            pageLowerY = box.lowerLeftY,
                            rawWidth = box.width,
                            rawHeight = box.height,
                            rotation = rotation
                        )
                    )
                    for (placed in pageSignatures) {
                        val pdImage = imageCache[placed.signatureId] ?: continue
                        val rect = mapNormalizedToVisualPdfRect(
                            signature = placed,
                            visualWidth = visualWidth,
                            visualHeight = visualHeight
                        ) ?: continue
                        contentStream.drawImage(pdImage, rect.x, rect.y, rect.width, rect.height)
                    }
                    contentStream.restoreGraphicsState()
                }

                val percent = 20 + (((idx + 1) * 65) / sortedPages.size.coerceAtLeast(1))
                emit(
                    WorkResult.Progress(
                        percent = percent.coerceIn(20, 85),
                        message = "Embedding signatures (${idx + 1}/${sortedPages.size})..."
                    )
                )
            }

            currentCoroutineContext().ensureActive()
            if (wasEncrypted) {
                PdfSecurityEngine.protectDocumentAes256(
                    document = document,
                    userPassword = password.orEmpty(),
                    accessPermission = originalPermission
                )
            }

            emit(WorkResult.Progress(percent = 90, message = "Saving signed PDF..."))

            tempOutputFile = File.createTempFile("sign_out_", ".pdf", tempInputFile.parentFile)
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
            emit(WorkResult.Error(t.message ?: "Failed to embed signatures into PDF.", t))
        } finally {
            runCatching { document?.close() }
            tempOutputFile?.delete()
            tempInputFile?.delete()
        }
    }.flowOn(Dispatchers.Default)

    private fun loadDocument(file: File, password: String?): PDDocument {
        return if (!password.isNullOrEmpty()) {
            runCatching {
                PDDocument.load(file, password, fileStorageHelper.newPdfBoxMemorySetting())
            }.getOrElse {
                PDDocument.load(file, fileStorageHelper.newPdfBoxMemorySetting())
            }
        } else {
            PDDocument.load(file, fileStorageHelper.newPdfBoxMemorySetting())
        }
    }

    internal data class PdfVisualRect(
        val x: Float,
        val y: Float,
        val width: Float,
        val height: Float
    )

    internal data class PdfPoint(
        val x: Float,
        val y: Float
    )

    companion object {
        private const val LOCKED_PDF_ERROR =
            "This PDF is password-protected. Unlock it first."

        fun defaultSignedFileName(nowMs: Long = System.currentTimeMillis()): String {
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(nowMs))
            return "OmniPDF_Signed_$stamp.pdf"
        }

        internal fun isFiniteSignature(signature: PlacedSignature): Boolean {
            return signature.normalizedLeft.isFinite() &&
                signature.normalizedTop.isFinite() &&
                signature.normalizedWidth.isFinite() &&
                signature.normalizedHeight.isFinite()
        }

        /**
         * Maps a normalized `0f..1f` visual rect (origin top-left) onto visual PDF coordinates
         * (origin bottom-left, units in PDF points). Returns `null` if any coordinate or
         * dimension is non-finite or non-positive.
         */
        internal fun mapNormalizedToVisualPdfRect(
            signature: PlacedSignature,
            visualWidth: Float,
            visualHeight: Float
        ): PdfVisualRect? {
            if (!isFiniteSignature(signature) ||
                !visualWidth.isFinite() || !visualHeight.isFinite() ||
                visualWidth <= 0f || visualHeight <= 0f
            ) {
                return null
            }
            val left = signature.normalizedLeft.coerceIn(0f, 0.99f)
            val top = signature.normalizedTop.coerceIn(0f, 0.99f)
            val width = signature.normalizedWidth.coerceIn(0.01f, 1f - left)
            val height = signature.normalizedHeight.coerceIn(0.01f, 1f - top)
            return PdfVisualRect(
                x = left * visualWidth,
                y = visualHeight - ((top + height) * visualHeight),
                width = width * visualWidth,
                height = height * visualHeight
            )
        }

        /**
         * Pure helper transforming a visual PDF point `(vx, vy)` into raw PDF box coordinates
         * accounting for `page.rotation` (`0`/`90`/`180`/`270`).
         */
        internal fun mapVisualPointToRawPdfPoint(
            vx: Float,
            vy: Float,
            boxLowerX: Float,
            boxLowerY: Float,
            rawWidth: Float,
            rawHeight: Float,
            rotation: Int
        ): PdfPoint {
            return when (PdfOverlayEngine.normalizeRotation(rotation)) {
                90 -> PdfPoint(x = boxLowerX + rawWidth - vy, y = boxLowerY + vx)
                180 -> PdfPoint(x = boxLowerX + rawWidth - vx, y = boxLowerY + rawHeight - vy)
                270 -> PdfPoint(x = boxLowerX + vy, y = boxLowerY + rawHeight - vx)
                else -> PdfPoint(x = boxLowerX + vx, y = boxLowerY + vy)
            }
        }
    }
}
