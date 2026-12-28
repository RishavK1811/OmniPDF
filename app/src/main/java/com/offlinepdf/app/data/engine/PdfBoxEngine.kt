package com.offlinepdf.app.data.engine

import android.net.Uri
import com.offlinepdf.app.OfflinePdfApp
import com.offlinepdf.app.data.repository.FileStorageHelper
import com.offlinepdf.app.di.IoDispatcher
import com.offlinepdf.app.domain.model.PageConfig
import com.offlinepdf.app.domain.model.PdfDocumentInfo
import com.offlinepdf.app.domain.model.SplitMode
import com.offlinepdf.app.domain.model.WorkResult
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.multipdf.PDFMergerUtility
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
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

/**
 * Offline PDF engine powered by PdfBox-Android using temp-file-backed memory management.
 */
@Singleton
class PdfBoxEngine @Inject constructor(
    private val fileStorageHelper: FileStorageHelper,
    @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher
) {

    /**
     * Inspects a PDF URI for display metadata, page count, and encryption status.
     */
    suspend fun inspectPdf(uri: Uri): Result<PdfDocumentInfo> = withContext(ioDispatcher) {
        var tempFile: File? = null
        var document: PDDocument? = null
        try {
            currentCoroutineContext().ensureActive()
            tempFile = fileStorageHelper.copyUriToTempFile(uri, prefix = "inspect_")
            if (!tempFile.exists() || !tempFile.isFile || tempFile.length() <= 0L) {
                return@withContext Result.failure(
                    IllegalArgumentException("The selected file is empty or corrupted.")
                )
            }

            val metadata = fileStorageHelper.getFileMetadata(uri)
            val sizeBytes = if (metadata.sizeBytes > 0L) metadata.sizeBytes else tempFile.length()

            currentCoroutineContext().ensureActive()
            OfflinePdfApp.awaitPdfBoxInit()
            return@withContext try {
                document = PDDocument.load(tempFile, fileStorageHelper.newPdfBoxMemorySetting())
                Result.success(
                    PdfDocumentInfo(
                        uri = uri,
                        name = metadata.displayName,
                        sizeBytes = sizeBytes,
                        pageCount = document.numberOfPages,
                        isEncrypted = document.isEncrypted
                    )
                )
            } catch (_: InvalidPasswordException) {
                Result.success(
                    PdfDocumentInfo(
                        uri = uri,
                        name = metadata.displayName,
                        sizeBytes = sizeBytes,
                        pageCount = 0,
                        isEncrypted = true
                    )
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Result.failure(t)
        } finally {
            runCatching { document?.close() }
            tempFile?.delete()
        }
    }

    /**
     * Parses 1-based page range expressions (e.g., `"1-3, 5, 7-9"`) into 0-based [IntRange]s.
     */
    fun parsePageRanges(expression: String, totalPages: Int): Result<List<IntRange>> {
        return Companion.parsePageRanges(expression, totalPages)
    }

    /**
     * Merges 2 or more PDF URIs sequentially into a single output file in `Downloads/OmniPDF/`.
     */
    fun mergePdfs(inputUris: List<Uri>, outputFileName: String): Flow<WorkResult<Uri>> = flow {
        if (inputUris.size < 2) {
            emit(WorkResult.Error("Select at least 2 PDF files to merge."))
            return@flow
        }
        if (inputUris.size > MAX_MERGE_FILES) {
            emit(WorkResult.Error("You can merge at most $MAX_MERGE_FILES PDF files at once."))
            return@flow
        }

        val tempInputFiles = mutableListOf<File>()
        var tempOutputFile: File? = null
        var isolatedScratch: FileStorageHelper.IsolatedPdfBoxScratch? = null
        var validationScratch: FileStorageHelper.IsolatedPdfBoxScratch? = null

        try {
            val merger = PDFMergerUtility()
            var totalStagedBytes = 0L
            var totalPages = 0

            val pageCheckScratch = fileStorageHelper.openIsolatedPdfBoxScratch().also { validationScratch = it }

            inputUris.forEachIndexed { index, uri ->
                currentCoroutineContext().ensureActive()
                val progress = 5 + (((index + 1) * 55) / inputUris.size)
                emit(
                    WorkResult.Progress(
                        percent = progress.coerceIn(5, 60),
                        message = "Preparing file ${index + 1} of ${inputUris.size}..."
                    )
                )

                val remainingBytes = MAX_MERGE_TOTAL_BYTES - totalStagedBytes
                if (remainingBytes <= 0L) {
                    emit(WorkResult.Error(MERGE_SIZE_LIMIT_ERROR))
                    return@flow
                }
                val tempInput = fileStorageHelper.copyUriToTempFile(uri, prefix = "merge_in_")
                tempInputFiles += tempInput
                val fileLength = tempInput.length()
                if (!tempInput.exists() || !tempInput.isFile || fileLength <= 0L) {
                    emit(WorkResult.Error("The selected file is empty or corrupted."))
                    return@flow
                }
                val parentDir = tempInput.parentFile
                if (parentDir != null && parentDir.usableSpace in 1L until (fileLength + MIN_FREE_SPACE_BUFFER_BYTES)) {
                    emit(WorkResult.Error("Not enough free storage space to merge these PDFs."))
                    return@flow
                }
                if (totalStagedBytes + fileLength > MAX_MERGE_TOTAL_BYTES) {
                    emit(WorkResult.Error(MERGE_SIZE_LIMIT_ERROR))
                    return@flow
                }
                totalStagedBytes += fileLength

                OfflinePdfApp.awaitPdfBoxInit()
                val pageCount = PDDocument.load(tempInput, pageCheckScratch.memoryUsageSetting).use { doc ->
                    if (doc.isEncrypted) -1 else doc.numberOfPages
                }
                if (pageCount < 0) {
                    emit(WorkResult.Error(LOCKED_MERGE_ERROR))
                    return@flow
                }
                totalPages += pageCount
                if (totalPages > MAX_PDF_PAGES) {
                    emit(
                        WorkResult.Error(
                            "Combined PDF exceeds the $MAX_PDF_PAGES-page safety limit ($totalPages pages)."
                        )
                    )
                    return@flow
                }
                merger.addSource(tempInput)
            }

            withContext(NonCancellable + Dispatchers.IO) {
                validationScratch?.close()
                validationScratch = null
            }

            currentCoroutineContext().ensureActive()
            emit(WorkResult.Progress(percent = 70, message = "Merging ${inputUris.size} PDFs..."))

            val workTempDir = tempInputFiles.first().parentFile
            tempOutputFile = File.createTempFile("merge_out_", ".pdf", workTempDir)
            merger.destinationFileName = tempOutputFile.absolutePath
            val scratch = fileStorageHelper.openIsolatedPdfBoxScratch().also { isolatedScratch = it }
            merger.mergeDocuments(scratch.memoryUsageSetting)

            currentCoroutineContext().ensureActive()
            emit(WorkResult.Progress(percent = 90, message = "Saving merged PDF..."))

            val savedUri = fileStorageHelper.savePdfToDownloads(tempOutputFile, outputFileName)
            emit(WorkResult.Success(savedUri))
        } catch (e: CancellationException) {
            throw e
        } catch (e: InvalidPasswordException) {
            emit(WorkResult.Error(LOCKED_MERGE_ERROR, e))
        } catch (t: Throwable) {
            if (t.hasCause<InvalidPasswordException>()) {
                emit(WorkResult.Error(LOCKED_MERGE_ERROR, t))
            } else {
                emit(WorkResult.Error(t.message ?: "Failed to merge PDFs.", t))
            }
        } finally {
            withContext(NonCancellable + Dispatchers.IO) {
                validationScratch?.close()
                isolatedScratch?.close()
            }
            tempInputFiles.forEach { it.delete() }
            tempOutputFile?.delete()
        }
    }.flowOn(ioDispatcher)

    /**
     * Splits an input PDF according to [mode] and exports all resulting PDFs to `Downloads/OmniPDF/`.
     */
    fun splitPdf(
        inputUri: Uri,
        mode: SplitMode,
        baseOutputName: String
    ): Flow<WorkResult<List<Uri>>> = flow {
        if (mode is SplitMode.EveryNPages && mode.chunkSize < 1) {
            emit(WorkResult.Error("Pages per part must be at least 1."))
            return@flow
        }

        val cleanBaseName = baseOutputName
            .trim()
            .removeSuffix(".pdf")
            .removeSuffix(".PDF")
            .ifBlank { "split" }

        var tempInputFile: File? = null
        var sourceDoc: PDDocument? = null
        var activeChunkDoc: PDDocument? = null
        var activeChunkFile: File? = null

        try {
            currentCoroutineContext().ensureActive()
            emit(WorkResult.Progress(percent = 5, message = "Loading PDF..."))

            tempInputFile = fileStorageHelper.copyUriToTempFile(inputUri, prefix = "split_in_")
            if (!tempInputFile.exists() || !tempInputFile.isFile || tempInputFile.length() <= 0L) {
                emit(WorkResult.Error("The selected file is empty or corrupted."))
                return@flow
            }

            sourceDoc = PDDocument.load(tempInputFile, fileStorageHelper.newPdfBoxMemorySetting())
            val totalPages = sourceDoc.numberOfPages
            if (totalPages <= 0) {
                emit(WorkResult.Error("The selected PDF contains no pages."))
                return@flow
            }
            if (totalPages > MAX_PDF_PAGES) {
                emit(WorkResult.Error("This PDF exceeds the $MAX_PDF_PAGES-page safety limit."))
                return@flow
            }

            val chunksResult = buildSplitChunks(mode, totalPages, cleanBaseName)
            val chunks = chunksResult.getOrElse { error ->
                emit(WorkResult.Error(error.message ?: "Invalid split configuration.", error))
                return@flow
            }

            val savedUris = mutableListOf<Uri>()
            val workTempDir = tempInputFile.parentFile

            chunks.forEachIndexed { index, chunk ->
                currentCoroutineContext().ensureActive()
                var chunkScratch: FileStorageHelper.IsolatedPdfBoxScratch? = null
                try {
                    val scratch = fileStorageHelper.openIsolatedPdfBoxScratch().also { chunkScratch = it }
                    val targetDoc = PDDocument(scratch.memoryUsageSetting)
                    activeChunkDoc = targetDoc
                    val chunkFile = File.createTempFile("split_out_", ".pdf", workTempDir)
                    activeChunkFile = chunkFile

                    chunk.pageIndices.forEach { pageIdx ->
                        currentCoroutineContext().ensureActive()
                        targetDoc.importPage(sourceDoc.getPage(pageIdx))
                    }

                    targetDoc.save(chunkFile)
                    targetDoc.close()
                    activeChunkDoc = null

                    val savedUri = fileStorageHelper.savePdfToDownloads(chunkFile, chunk.fileName)
                    savedUris += savedUri

                    val percent = 15 + (((index + 1) * 80) / chunks.size)
                    emit(
                        WorkResult.Progress(
                            percent = percent.coerceIn(15, 95),
                            message = "Saved ${index + 1} of ${chunks.size} PDFs..."
                        )
                    )
                } finally {
                    runCatching { activeChunkDoc?.close() }
                    activeChunkDoc = null
                    withContext(NonCancellable + Dispatchers.IO) {
                        chunkScratch?.close()
                    }
                    activeChunkFile?.delete()
                    activeChunkFile = null
                }
            }

            emit(WorkResult.Success(savedUris))
        } catch (e: CancellationException) {
            throw e
        } catch (e: InvalidPasswordException) {
            emit(WorkResult.Error(LOCKED_SINGLE_ERROR, e))
        } catch (t: Throwable) {
            emit(WorkResult.Error(t.message ?: "Failed to split PDF.", t))
        } finally {
            runCatching { activeChunkDoc?.close() }
            runCatching { sourceDoc?.close() }
            activeChunkFile?.delete()
            tempInputFile?.delete()
        }
    }.flowOn(ioDispatcher)

    /**
     * Reorders, filters deleted pages, and applies cumulative rotation in a single pass.
     */
    fun organizePages(
        inputUri: Uri,
        pageConfigs: List<PageConfig>,
        outputFileName: String
    ): Flow<WorkResult<Uri>> = flow {
        val activePages = pageConfigs.filterNot { it.isDeleted }
        if (activePages.isEmpty()) {
            emit(WorkResult.Error("At least one page must remain in the output PDF."))
            return@flow
        }

        var tempInputFile: File? = null
        var tempOutputFile: File? = null
        var sourceDoc: PDDocument? = null
        var targetDoc: PDDocument? = null
        var targetScratch: FileStorageHelper.IsolatedPdfBoxScratch? = null

        try {
            currentCoroutineContext().ensureActive()
            emit(WorkResult.Progress(percent = 5, message = "Loading PDF..."))

            tempInputFile = fileStorageHelper.copyUriToTempFile(inputUri, prefix = "org_in_")
            if (!tempInputFile.exists() || !tempInputFile.isFile || tempInputFile.length() <= 0L) {
                emit(WorkResult.Error("The selected file is empty or corrupted."))
                return@flow
            }

            sourceDoc = PDDocument.load(tempInputFile, fileStorageHelper.newPdfBoxMemorySetting())
            val totalPages = sourceDoc.numberOfPages
            if (totalPages > MAX_PDF_PAGES) {
                emit(WorkResult.Error("This PDF exceeds the $MAX_PDF_PAGES-page safety limit."))
                return@flow
            }
            val invalidPage = activePages.firstOrNull { it.originalPageIndex !in 0 until totalPages }
            if (invalidPage != null) {
                emit(
                    WorkResult.Error(
                        "Page ${invalidPage.originalPageIndex + 1} is out of bounds for a $totalPages-page PDF."
                    )
                )
                return@flow
            }

            val scratch = fileStorageHelper.openIsolatedPdfBoxScratch().also { targetScratch = it }
            targetDoc = PDDocument(scratch.memoryUsageSetting)
            activePages.forEachIndexed { index, config ->
                currentCoroutineContext().ensureActive()
                val sourcePage = sourceDoc.getPage(config.originalPageIndex)
                val importedPage = targetDoc.importPage(sourcePage)
                val cumulativeRotation = ((sourcePage.rotation + config.rotationDegrees) % 360 + 360) % 360
                importedPage.rotation = cumulativeRotation

                val percent = 15 + (((index + 1) * 70) / activePages.size)
                emit(
                    WorkResult.Progress(
                        percent = percent.coerceIn(15, 85),
                        message = "Processing page ${index + 1} of ${activePages.size}..."
                    )
                )
            }

            currentCoroutineContext().ensureActive()
            emit(WorkResult.Progress(percent = 90, message = "Saving organized PDF..."))

            tempOutputFile = File.createTempFile("org_out_", ".pdf", tempInputFile.parentFile)
            targetDoc.save(tempOutputFile)
            targetDoc.close()
            targetDoc = null
            sourceDoc.close()
            sourceDoc = null

            val savedUri = fileStorageHelper.savePdfToDownloads(tempOutputFile, outputFileName)
            emit(WorkResult.Success(savedUri))
        } catch (e: CancellationException) {
            throw e
        } catch (e: InvalidPasswordException) {
            emit(WorkResult.Error(LOCKED_SINGLE_ERROR, e))
        } catch (t: Throwable) {
            emit(WorkResult.Error(t.message ?: "Failed to organize PDF pages.", t))
        } finally {
            runCatching { targetDoc?.close() }
            runCatching { sourceDoc?.close() }
            withContext(NonCancellable + Dispatchers.IO) {
                targetScratch?.close()
            }
            tempOutputFile?.delete()
            tempInputFile?.delete()
        }
    }.flowOn(ioDispatcher)

    private fun buildSplitChunks(
        mode: SplitMode,
        totalPages: Int,
        baseName: String
    ): Result<List<SplitChunk>> {
        return when (mode) {
            is SplitMode.ByPageRange -> {
                parsePageRanges(mode.rangeExpression, totalPages).map { ranges ->
                    ranges.map { range ->
                        val fileName = if (range.first == range.last) {
                            "${baseName}_page_${range.first + 1}.pdf"
                        } else {
                            "${baseName}_pages_${range.first + 1}-${range.last + 1}.pdf"
                        }
                        SplitChunk(fileName = fileName, pageIndices = range.toList())
                    }
                }
            }

            SplitMode.ExtractAllPages -> {
                Result.success(
                    (0 until totalPages).map { index ->
                        SplitChunk(
                            fileName = "${baseName}_page_${index + 1}.pdf",
                            pageIndices = listOf(index)
                        )
                    }
                )
            }

            is SplitMode.EveryNPages -> {
                Result.success(
                    (0 until totalPages).chunked(mode.chunkSize).mapIndexed { chunkIndex, indices ->
                        SplitChunk(
                            fileName = "${baseName}_part_${chunkIndex + 1}.pdf",
                            pageIndices = indices
                        )
                    }
                )
            }
        }
    }

    private inline fun <reified T : Throwable> Throwable.hasCause(): Boolean {
        var current: Throwable? = this
        while (current != null) {
            if (current is T) return true
            current = current.cause
        }
        return false
    }

    private data class SplitChunk(
        val fileName: String,
        val pageIndices: List<Int>
    )

    companion object {
        const val MAX_PDF_PAGES = 1_000
        const val MAX_MERGE_FILES = 50
        const val MAX_MERGE_TOTAL_BYTES = 300L * 1024L * 1024L
        private const val MIN_FREE_SPACE_BUFFER_BYTES = 16L * 1024L * 1024L
        private const val MERGE_SIZE_LIMIT_ERROR =
            "Combined PDF size exceeds the 300 MB safety limit."
        private const val LOCKED_MERGE_ERROR =
            "One of the selected PDFs is password-protected. Unlock it first."
        private const val LOCKED_SINGLE_ERROR =
            "This PDF is password-protected. Unlock it first."

        /**
         * Pure Kotlin parser converting 1-based range strings (`"1-3, 5, 7-9"`) into 0-based [IntRange]s.
         */
        fun parsePageRanges(expression: String, totalPages: Int): Result<List<IntRange>> {
            if (totalPages < 1) {
                return Result.failure(IllegalArgumentException("PDF must contain at least 1 page."))
            }
            val trimmed = expression.trim()
            if (trimmed.isEmpty()) {
                return Result.failure(
                    IllegalArgumentException("Enter at least one page or range (e.g., 1-3, 5).")
                )
            }

            val ranges = mutableListOf<IntRange>()
            val tokens = trimmed.split(',')
            for (rawToken in tokens) {
                val token = rawToken.trim()
                if (token.isEmpty()) {
                    return Result.failure(
                        IllegalArgumentException("Page range expression contains an empty segment.")
                    )
                }

                if ('-' in token) {
                    val parts = token.split('-')
                    if (parts.size != 2) {
                        return Result.failure(
                            IllegalArgumentException("Invalid range '$token'. Use 'start-end' format.")
                        )
                    }
                    val start = parts[0].trim().toIntOrNull()
                    val end = parts[1].trim().toIntOrNull()
                    if (start == null || end == null) {
                        return Result.failure(
                            IllegalArgumentException("Invalid page number in range '$token'.")
                        )
                    }
                    if (start < 1 || end < 1) {
                        return Result.failure(
                            IllegalArgumentException("Page numbers must be at least 1 (found '$token').")
                        )
                    }
                    if (start > end) {
                        return Result.failure(
                            IllegalArgumentException(
                                "Invalid range '$token': start page ($start) cannot exceed end page ($end)."
                            )
                        )
                    }
                    if (end > totalPages) {
                        return Result.failure(
                            IllegalArgumentException(
                                "Page $end exceeds the document's $totalPages pages."
                            )
                        )
                    }
                    ranges += (start - 1)..(end - 1)
                } else {
                    val page = token.toIntOrNull()
                        ?: return Result.failure(
                            IllegalArgumentException("Invalid page number '$token'.")
                        )
                    if (page < 1) {
                        return Result.failure(
                            IllegalArgumentException("Page numbers must be at least 1 (found $page).")
                        )
                    }
                    if (page > totalPages) {
                        return Result.failure(
                            IllegalArgumentException(
                                "Page $page exceeds the document's $totalPages pages."
                            )
                        )
                    }
                    ranges += (page - 1)..(page - 1)
                }
            }
            return Result.success(ranges)
        }
    }
}
