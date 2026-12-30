package com.offlinepdf.app.data.engine

import android.net.Uri
import com.offlinepdf.app.OfflinePdfApp
import com.offlinepdf.app.data.repository.FileStorageHelper
import com.offlinepdf.app.data.repository.SessionPdfCache
import com.offlinepdf.app.domain.model.WorkResult
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSObject
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDDocumentInformation
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.util.DateConverter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Calendar
import java.util.Date
import java.util.IdentityHashMap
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
            lastInspectUsedRust = false
            if (password.isNullOrEmpty() && NativePdfMetaBridge.isAvailable()) {
                val rustRes = try {
                    NativePdfMetaBridge.decodeMetadataResponse(
                        NativePdfMetaBridge.nativeReadMetadata(sourceFile.absolutePath)
                    )
                } catch (_: UnsatisfiedLinkError) {
                    NativePdfMetaBridge.ReadMetadataResponse.Fallback
                }
                if (rustRes is NativePdfMetaBridge.ReadMetadataResponse.Ok) {
                    lastInspectUsedRust = true
                    val d = rustRes.data
                    return@withContext MetadataInspectResult.Success(
                        PdfMetadataReport(
                            fileName = fileName,
                            title = d.title,
                            author = d.author,
                            subject = d.subject,
                            keywords = d.keywords,
                            creator = d.creator,
                            producer = d.producer,
                            creationDate = d.creationDateRaw?.let(::formatRawPdfDate),
                            modificationDate = d.modificationDateRaw?.let(::formatRawPdfDate),
                            trapped = d.trapped,
                            customFields = d.customFields,
                            pdfVersion = d.pdfVersion,
                            pageCount = d.pageCount,
                            fileSizeBytes = fileSizeBytes,
                            isEncrypted = false,
                            hasXmpMetadata = d.hasXmpMetadata
                        )
                    )
                }
            }

            OfflinePdfApp.awaitPdfBoxInit()
            return@withContext inspectMetadataPdfBox(sourceFile, fileName, fileSizeBytes, password)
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

    /**
     * Pure-PDFBox reference metadata inspection retained for fallback, parity tests, and benchmarks.
     */
    internal suspend fun inspectMetadataPdfBox(
        sourceFile: File,
        fileName: String,
        fileSizeBytes: Long,
        password: String? = null
    ): MetadataInspectResult {
        var document: PDDocument? = null
        return try {
            document = try {
                if (!password.isNullOrEmpty()) {
                    PDDocument.load(sourceFile, password, fileStorageHelper.newPdfBoxMemorySetting())
                } else {
                    PDDocument.load(sourceFile, fileStorageHelper.newPdfBoxMemorySetting())
                }
            } catch (_: InvalidPasswordException) {
                return MetadataInspectResult.PasswordRequired(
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
                return MetadataInspectResult.PasswordRequired(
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
        } finally {
            runCatching { document?.close() }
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
            lastScrubUsedRust = false
            if (password.isNullOrEmpty() && NativePdfMetaBridge.isAvailable()) {
                val outFile = File.createTempFile("meta_clean_", ".pdf", tempInputFile.parentFile)
                tempOutputFile = outFile
                emit(WorkResult.Progress(percent = 45, message = "Wiping Info & XMP metadata..."))
                val nativeStatus = runWithCancelFlag { cancelHandle ->
                    NativePdfMetaBridge.nativeScrubMetadata(
                        inputPath = tempInputFile.absolutePath,
                        outputPath = outFile.absolutePath,
                        cancelHandle = cancelHandle
                    )
                }
                when {
                    nativeStatus == null -> {
                        lastScrubUsedRust = true
                        currentCoroutineContext().ensureActive()
                        emit(WorkResult.Progress(percent = 75, message = "Saving clean PDF copy..."))
                        val savedUri = fileStorageHelper.savePdfToDownloads(outFile, outputFileName)
                        emit(WorkResult.Success(savedUri))
                        return@flow
                    }
                    nativeStatus == NativePdfMetaBridge.CANCELLED_STRING -> {
                        outFile.delete()
                        throw CancellationException("Metadata scrub cancelled.")
                    }
                    nativeStatus.startsWith(NativePdfMetaBridge.ERROR_PREFIX) -> {
                        outFile.delete()
                        val msg = nativeStatus.removePrefix(NativePdfMetaBridge.ERROR_PREFIX)
                        if (msg.contains("safety limit", ignoreCase = true)) {
                            emit(WorkResult.Error(msg))
                            return@flow
                        }
                        // Fall through to PDFBox for exact error parity on quirky/corrupt files.
                    }
                    else -> {
                        outFile.delete()
                        // FALLBACK or UnsatisfiedLinkError -> seamless PDFBox fallback.
                    }
                }
            }

            OfflinePdfApp.awaitPdfBoxInit()
            document = if (!password.isNullOrEmpty()) {
                PDDocument.load(tempInputFile, password, fileStorageHelper.newPdfBoxMemorySetting())
            } else {
                PDDocument.load(tempInputFile, fileStorageHelper.newPdfBoxMemorySetting())
            }

            val wasEncrypted = document.isEncrypted
            val originalPermission = if (wasEncrypted) {
                PdfSecurityEngine.copyWritableAccessPermission(
                    runCatching { document.currentAccessPermission }.getOrNull()
                )
            } else {
                null
            }
            if (wasEncrypted && password.isNullOrEmpty()) {
                emit(WorkResult.Error(LOCKED_PDF_ERROR))
                return@flow
            }
            if (document.numberOfPages > PdfBoxEngine.MAX_PDF_PAGES) {
                emit(
                    WorkResult.Error(
                        "This PDF exceeds the ${PdfBoxEngine.MAX_PDF_PAGES}-page safety limit."
                    )
                )
                return@flow
            }

            currentCoroutineContext().ensureActive()
            emit(WorkResult.Progress(percent = 45, message = "Wiping Info & XMP metadata..."))

            scrubDocumentMetadataInPlace(document)

            if (wasEncrypted) {
                PdfSecurityEngine.protectDocumentAes256(
                    document = document,
                    userPassword = password.orEmpty(),
                    accessPermission = originalPermission ?: AccessPermission()
                )
            }

            currentCoroutineContext().ensureActive()
            emit(WorkResult.Progress(percent = 75, message = "Saving clean PDF copy..."))

            if (tempOutputFile == null) {
                tempOutputFile = File.createTempFile("meta_clean_", ".pdf", tempInputFile.parentFile)
            }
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

    private suspend fun runWithCancelFlag(block: (Long) -> String?): String? {
        if (!NativePdfOpsBridge.isAvailable()) return NativePdfMetaBridge.FALLBACK_STRING
        val cancelHandle = try {
            NativePdfOpsBridge.nativeCreateCancelFlag()
        } catch (_: UnsatisfiedLinkError) {
            return NativePdfMetaBridge.FALLBACK_STRING
        }
        val completionHandle = if (cancelHandle > 0L) {
            currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
                if (cause is CancellationException) {
                    runCatching { NativePdfOpsBridge.nativeCancel(cancelHandle) }
                }
            }
        } else {
            null
        }
        return try {
            block(cancelHandle)
        } catch (_: UnsatisfiedLinkError) {
            NativePdfMetaBridge.FALLBACK_STRING
        } finally {
            completionHandle?.dispose()
            if (cancelHandle > 0L) {
                runCatching { NativePdfOpsBridge.nativeDestroyCancelFlag(cancelHandle) }
            }
        }
    }

    private fun formatRawPdfDate(raw: String): String? {
        return runCatching {
            DateConverter.toCalendar(raw)?.let(::formatPdfCalendar)
        }.getOrNull() ?: raw.takeIf { it.isNotBlank() }
    }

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

        @Volatile
        internal var lastInspectUsedRust: Boolean = false
            private set

        @Volatile
        internal var lastScrubUsedRust: Boolean = false
            private set

        internal fun isRustBackendAvailable(): Boolean = NativePdfMetaBridge.isAvailable()

        /**
         * Pure-PDFBox reference metadata scrubber for parity tests and benchmarks.
         */
        internal fun scrubMetadataPdfBox(inputFile: File, outputFile: File) {
            PDDocument.load(inputFile, MemoryUsageSetting.setupTempFileOnly()).use { doc ->
                scrubDocumentMetadataInPlace(doc)
                doc.save(outputFile)
            }
        }

        fun defaultCleanFileName(nowMs: Long = System.currentTimeMillis()): String {
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(nowMs))
            return "OmniPDF_CleanMetadata_$stamp.pdf"
        }

        /**
         * Deeply strips document Info (standard & custom keys), catalog `/Metadata` and
         * `/PieceInfo`, page `/Metadata` and `/PieceInfo`, embedded `/Metadata` streams on
         * page resources (XObjects, nested Form XObjects, Fonts, Patterns), and page
         * annotations (plus appearance streams), guarded against cyclic COS object graphs.
         */
        fun scrubDocumentMetadataInPlace(document: PDDocument) {
            document.documentInformation?.cosObject?.clear()
            document.documentInformation = PDDocumentInformation().apply {
                cosObject.clear()
            }

            val catalog = document.documentCatalog
            if (catalog != null) {
                catalog.metadata = null
                catalog.cosObject.removeItem(COSName.METADATA)
                catalog.cosObject.removeItem(COSName.PIECE_INFO)
            }

            val visited = IdentityHashMap<COSBase, Boolean>()
            val queue = ArrayDeque<COSDictionary>()

            val totalPages = document.numberOfPages
            for (pageIndex in 0 until totalPages) {
                val page = document.getPage(pageIndex)
                page.metadata = null
                page.cosObject.removeItem(COSName.METADATA)
                page.cosObject.removeItem(COSName.PIECE_INFO)

                val resourcesDict = page.cosObject.getDictionaryObject(COSName.RESOURCES) as? COSDictionary
                if (resourcesDict != null && visited.put(resourcesDict, true) == null) {
                    queue.addLast(resourcesDict)
                }

                val annotsArray = page.cosObject.getDictionaryObject(COSName.ANNOTS) as? COSArray
                if (annotsArray != null && visited.put(annotsArray, true) == null) {
                    for (i in 0 until annotsArray.size()) {
                        val annotDict = resolveCosDictionary(annotsArray.get(i)) ?: continue
                        if (visited.put(annotDict, true) == null) {
                            queue.addLast(annotDict)
                        }
                    }
                }
            }

            while (queue.isNotEmpty()) {
                val dict = queue.removeFirst()
                dict.removeItem(COSName.METADATA)
                dict.removeItem(COSName.PIECE_INFO)

                enqueueIfDict(dict.getDictionaryObject(COSName.RESOURCES), visited, queue)
                enqueueIfDict(dict.getDictionaryObject(COSName.FONT_DESC), visited, queue)

                enqueueDictValues(dict.getDictionaryObject(COSName.XOBJECT) as? COSDictionary, visited, queue)
                enqueueDictValues(dict.getDictionaryObject(COSName.FONT) as? COSDictionary, visited, queue)
                enqueueDictValues(dict.getDictionaryObject(COSName.PATTERN) as? COSDictionary, visited, queue)

                val apDict = dict.getDictionaryObject(COSName.AP) as? COSDictionary
                if (apDict != null && visited.put(apDict, true) == null) {
                    for (key in apDict.keySet().toList()) {
                        val entry = apDict.getDictionaryObject(key)
                        if (entry is COSDictionary && visited.put(entry, true) == null) {
                            queue.addLast(entry)
                        }
                    }
                }

                val descendantFonts = dict.getDictionaryObject(COSName.DESCENDANT_FONTS) as? COSArray
                if (descendantFonts != null && visited.put(descendantFonts, true) == null) {
                    for (i in 0 until descendantFonts.size()) {
                        val child = resolveCosDictionary(descendantFonts.get(i)) ?: continue
                        if (visited.put(child, true) == null) {
                            queue.addLast(child)
                        }
                    }
                }
            }
        }

        private fun resolveCosDictionary(base: COSBase?): COSDictionary? {
            val resolved = if (base is COSObject) base.getObject() else base
            return resolved as? COSDictionary
        }

        private fun enqueueIfDict(
            base: COSBase?,
            visited: IdentityHashMap<COSBase, Boolean>,
            queue: ArrayDeque<COSDictionary>
        ) {
            val dict = resolveCosDictionary(base) ?: return
            if (visited.put(dict, true) == null) {
                queue.addLast(dict)
            }
        }

        private fun enqueueDictValues(
            container: COSDictionary?,
            visited: IdentityHashMap<COSBase, Boolean>,
            queue: ArrayDeque<COSDictionary>
        ) {
            if (container == null || visited.put(container, true) != null) return
            container.removeItem(COSName.METADATA)
            container.removeItem(COSName.PIECE_INFO)
            for (key in container.keySet().toList()) {
                val value = container.getDictionaryObject(key)
                if (value is COSDictionary && visited.put(value, true) == null) {
                    queue.addLast(value)
                }
            }
        }

        internal fun formatPdfCalendar(calendar: Calendar): String {
            return SimpleDateFormat("dd MMM yyyy, HH:mm", Locale.US).format(calendar.time)
        }
    }
}
