package com.offlinepdf.app.data.engine

import android.net.Uri
import com.offlinepdf.app.OfflinePdfApp
import com.offlinepdf.app.data.repository.FileStorageHelper
import com.offlinepdf.app.data.repository.SessionPdfCache
import com.offlinepdf.app.domain.model.WorkResult
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDDocumentInformation
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

data class PdfMetadataReport(
    val fileName: String,
    val title: String? = null,
    val author: String? = null,
    val subject: String? = null,
    val keywords: String? = null,
    val creator: String? = null,
    val producer: String? = null,
    val creationDate: String? = null,
    val modificationDate: String? = null,
    val trapped: String? = null,
    val customFields: Map<String, String> = emptyMap(),
    val pdfVersion: String = "",
    val pageCount: Int = 0,
    val fileSizeBytes: Long = 0L,
    val isEncrypted: Boolean = false,
    val hasXmpMetadata: Boolean = false
) {
    val hasSensitiveMetadata: Boolean
        get() = hasXmpMetadata ||
            !title.isNullOrBlank() ||
            !author.isNullOrBlank() ||
            !subject.isNullOrBlank() ||
            !keywords.isNullOrBlank() ||
            !creator.isNullOrBlank() ||
            !producer.isNullOrBlank() ||
            !creationDate.isNullOrBlank() ||
            !modificationDate.isNullOrBlank() ||
            !trapped.isNullOrBlank() ||
            customFields.values.any { it.isNotBlank() }

    val nonEmptyStandardFields: List<Pair<String, String>>
        get() = buildList {
            title?.takeIf { it.isNotBlank() }?.let { add("Title" to it) }
            author?.takeIf { it.isNotBlank() }?.let { add("Author" to it) }
            subject?.takeIf { it.isNotBlank() }?.let { add("Subject" to it) }
            keywords?.takeIf { it.isNotBlank() }?.let { add("Keywords" to it) }
            creator?.takeIf { it.isNotBlank() }?.let { add("Creator" to it) }
            producer?.takeIf { it.isNotBlank() }?.let { add("Producer" to it) }
            creationDate?.takeIf { it.isNotBlank() }?.let { add("Creation Date" to it) }
            modificationDate?.takeIf { it.isNotBlank() }?.let { add("Modification Date" to it) }
            trapped?.takeIf { it.isNotBlank() }?.let { add("Trapped" to it) }
        }
}

sealed interface MetadataInspectResult {
    data class Success(val report: PdfMetadataReport) : MetadataInspectResult
    data class PasswordRequired(
        val fileName: String,
        val fileSizeBytes: Long,
        val errorMessage: String? = null
    ) : MetadataInspectResult

    data class Error(val message: String) : MetadataInspectResult
}

/**
 * Offline PDF metadata inspector and non-destructive scrubber powered by PDFBox-Android.
 * Wipes document Info keys, catalog XMP, and page-level XMP streams without flattening
 * vector text or page layout.
 */
@Singleton
class PdfMetadataEngine @Inject constructor(
    private val fileStorageHelper: FileStorageHelper,
    private val sessionPdfCache: SessionPdfCache?
) {
    internal constructor(fileStorageHelper: FileStorageHelper) : this(fileStorageHelper, null)

    suspend fun inspectMetadata(
        uri: Uri,
        password: String? = null
    ): MetadataInspectResult = withContext(Dispatchers.Default) {
        var lease: SessionPdfCache.Lease? = null
        var tempInputFile: File? = null
        var document: PDDocument? = null
        var fileName = "Document.pdf"
        var fileSizeBytes = 0L

        try {
            currentCoroutineContext().ensureActive()
            val fileMeta = fileStorageHelper.getFileMetadata(uri)
            fileName = fileMeta.displayName
            fileSizeBytes = fileMeta.sizeBytes

            val sourceFile = if (sessionPdfCache != null) {
                sessionPdfCache.acquire(uri, fallbackPrefix = "metainsp_").also { lease = it }.file
            } else {
                fileStorageHelper.copyUriToTempFile(uri, prefix = "metainsp_").also { tempInputFile = it }
            }
            if (!sourceFile.exists() || !sourceFile.isFile || sourceFile.length() <= 0L) {
                return@withContext MetadataInspectResult.Error("The selected file is empty or corrupted.")
            }
            if (fileSizeBytes <= 0L) {
                fileSizeBytes = sourceFile.length()
            }

            currentCoroutineContext().ensureActive()
            OfflinePdfApp.awaitPdfBoxInit()
            document = try {
                if (!password.isNullOrEmpty()) {
                    PDDocument.load(sourceFile, password, fileStorageHelper.newPdfBoxMemorySetting())
                } else {
                    PDDocument.load(sourceFile, fileStorageHelper.newPdfBoxMemorySetting())
                }
            } catch (_: InvalidPasswordException) {
                return@withContext MetadataInspectResult.PasswordRequired(
                    fileName = fileName,
                    fileSizeBytes = fileSizeBytes,
                    errorMessage = if (!password.isNullOrEmpty()) {
                        "Incorrect password. Please try again."
                    } else {
                        null
                    }
                )
            }

            val isEncrypted = document.isEncrypted
            if (isEncrypted && password.isNullOrEmpty()) {
                return@withContext MetadataInspectResult.PasswordRequired(
                    fileName = fileName,
                    fileSizeBytes = fileSizeBytes
                )
            }

            val info = document.documentInformation
            val customFields = linkedMapOf<String, String>()
            val keys = runCatching { info?.metadataKeys.orEmpty() }.getOrDefault(emptySet())
            for (key in keys.sorted()) {
                if (key in STANDARD_INFO_KEYS) continue
                val value = runCatching { info?.getCustomMetadataValue(key)?.trim() }.getOrNull()
                if (!value.isNullOrBlank()) {
                    customFields[key] = value
                }
            }

            val pageCount = document.numberOfPages
            val hasCatalogXmp = runCatching { document.documentCatalog?.metadata != null }.getOrDefault(false)
            val hasPageXmp = hasCatalogXmp || (0 until pageCount).any { idx ->
                currentCoroutineContext().ensureActive()
                runCatching { document.getPage(idx).metadata != null }.getOrDefault(false)
            }

            val report = PdfMetadataReport(
                fileName = fileName,
                title = info?.let { safeField { it.title } },
                author = info?.let { safeField { it.author } },
                subject = info?.let { safeField { it.subject } },
                keywords = info?.let { safeField { it.keywords } },
                creator = info?.let { safeField { it.creator } },
                producer = info?.let { safeField { it.producer } },
                creationDate = info?.let { safeCalendar { it.creationDate } },
                modificationDate = info?.let { safeCalendar { it.modificationDate } },
                trapped = info?.let { safeField { it.trapped } },
                customFields = customFields,
                pdfVersion = runCatching { document.version.toString() }.getOrDefault(""),
                pageCount = pageCount,
                fileSizeBytes = fileSizeBytes,
                isEncrypted = isEncrypted,
                hasXmpMetadata = hasPageXmp
            )
            MetadataInspectResult.Success(report)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            MetadataInspectResult.Error(t.message ?: "Failed to inspect PDF metadata.")
        } finally {
            runCatching { document?.close() }
            runCatching { lease?.close() }
            tempInputFile?.delete()
        }
    }

    fun scrubMetadata(
        uri: Uri,
        password: String? = null,
        outputFileName: String = defaultCleanFileName()
    ): Flow<WorkResult<Uri>> = flow {
        var tempInputFile: File? = null
        var tempOutputFile: File? = null
        var document: PDDocument? = null

        try {
            currentCoroutineContext().ensureActive()
            emit(WorkResult.Progress(percent = 10, message = "Loading PDF..."))

            tempInputFile = fileStorageHelper.copyUriToTempFile(uri, prefix = "metawipe_")
            if (!tempInputFile.exists() || !tempInputFile.isFile || tempInputFile.length() <= 0L) {
                emit(WorkResult.Error("The selected file is empty or corrupted."))
                return@flow
            }

            currentCoroutineContext().ensureActive()
            OfflinePdfApp.awaitPdfBoxInit()
            document = if (!password.isNullOrEmpty()) {
                PDDocument.load(tempInputFile, password, fileStorageHelper.newPdfBoxMemorySetting())
            } else {
                PDDocument.load(tempInputFile, fileStorageHelper.newPdfBoxMemorySetting())
            }

            if (document.isEncrypted) {
                if (password.isNullOrEmpty()) {
                    emit(WorkResult.Error(LOCKED_PDF_ERROR))
                    return@flow
                }
                document.isAllSecurityToBeRemoved = true
            }

            currentCoroutineContext().ensureActive()
            emit(WorkResult.Progress(percent = 45, message = "Wiping Info & XMP metadata..."))

            val emptyInfo = PDDocumentInformation().apply {
                title = null
                author = null
                subject = null
                keywords = null
                creator = null
                producer = null
                creationDate = null
                modificationDate = null
                trapped = null
                cosObject.clear()
            }
            document.documentInformation?.cosObject?.clear()
            document.documentInformation = emptyInfo
            document.documentCatalog?.metadata = null

            val totalPages = document.numberOfPages
            for (pageIndex in 0 until totalPages) {
                currentCoroutineContext().ensureActive()
                document.getPage(pageIndex).metadata = null
            }

            currentCoroutineContext().ensureActive()
            emit(WorkResult.Progress(percent = 75, message = "Saving clean PDF copy..."))

            tempOutputFile = File.createTempFile("meta_clean_", ".pdf", tempInputFile.parentFile)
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
            emit(WorkResult.Error(t.message ?: "Failed to wipe PDF metadata.", t))
        } finally {
            runCatching { document?.close() }
            tempOutputFile?.delete()
            tempInputFile?.delete()
        }
    }.flowOn(Dispatchers.Default)

    private inline fun safeField(getter: () -> String?): String? {
        return runCatching { getter()?.trim()?.takeIf { it.isNotBlank() } }.getOrNull()
    }

    private inline fun safeCalendar(getter: () -> Calendar?): String? {
        return runCatching {
            getter()?.let(::formatPdfCalendar)
        }.getOrNull()
    }

    companion object {
        private val STANDARD_INFO_KEYS = setOf(
            "Title",
            "Author",
            "Subject",
            "Keywords",
            "Creator",
            "Producer",
            "CreationDate",
            "ModDate",
            "Trapped"
        )

        private const val LOCKED_PDF_ERROR =
            "This PDF is password-protected. Enter the password first."

        fun defaultCleanFileName(nowMs: Long = System.currentTimeMillis()): String {
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(nowMs))
            return "OmniPDF_CleanMetadata_$stamp.pdf"
        }

        internal fun formatPdfCalendar(calendar: Calendar): String {
            return SimpleDateFormat("dd MMM yyyy, HH:mm", Locale.US).format(calendar.time)
        }
    }
}
