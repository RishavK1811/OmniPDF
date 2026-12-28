package com.offlinepdf.app.data.engine

import android.net.Uri
import androidx.compose.runtime.Immutable
import com.offlinepdf.app.OfflinePdfApp
import com.offlinepdf.app.data.repository.FileStorageHelper
import com.tom_roush.fontbox.ttf.TTFParser
import com.tom_roush.fontbox.ttf.TrueTypeFont
import com.tom_roush.pdfbox.contentstream.PDContentStream
import com.tom_roush.pdfbox.contentstream.operator.Operator
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSFloat
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSNumber
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.cos.COSString
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdfparser.PDFStreamParser
import com.tom_roush.pdfbox.pdfwriter.ContentStreamWriter
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.common.PDStream
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.pdmodel.font.PDCIDFontType2
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import com.tom_roush.pdfbox.pdmodel.font.PDSimpleFont
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.font.PDType3CharProc
import com.tom_roush.pdfbox.pdmodel.font.PDType3Font
import com.tom_roush.pdfbox.pdmodel.font.encoding.WinAnsiEncoding
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDTransparencyGroup
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotation
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceStream
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import com.tom_roush.pdfbox.util.Matrix
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.Writer
import java.util.Collections
import java.util.IdentityHashMap
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Classification of whether a PDF page supports direct content-stream text editing.
 */
enum class PageEditabilityStatus {
    EDITABLE,
    SCANNED_NO_TEXT,
    ENCRYPTED_OR_UNSUPPORTED
}

/**
 * Bounding box in unrotated PDF user-space coordinates (bottom-left origin, `top >= bottom`).
 */
@Immutable
data class PdfRect(
    val left: Float,
    val bottom: Float,
    val right: Float,
    val top: Float
)

/**
 * A single directly editable logical text run mapped to one or more merged PDF content-stream
 * text operators (`Tj`, `TJ`, `'`, or `"`) within either the root page stream or a nested
 * `PDFormXObject` stream identified by [streamPath].
 */
@Immutable
data class EditableTextSpan(
    val id: String,
    val pageIndex: Int,
    val text: String,
    val pdfBounds: PdfRect,
    val normalizedBounds: NormalizedRect,
    val fontName: String,
    val fontSize: Float,
    val streamOperatorIndex: Int,
    val operatorName: String = "Tj",
    val fontResourceName: String? = null,
    val endStreamOperatorIndex: Int = streamOperatorIndex,
    val mergedOperatorIndices: List<Int> = listOf(streamOperatorIndex),
    val streamPath: List<String> = emptyList(),
    val horizontalScaling: Float = 100f
)

/**
 * Per-page editability inspection output containing extracted editable spans and diagnostics.
 */
@Immutable
data class PageEditabilityAnalysis(
    val pageIndex: Int,
    val status: PageEditabilityStatus,
    val spans: List<EditableTextSpan> = emptyList(),
    val hasImages: Boolean = false,
    val hasUnsupportedTextStreams: Boolean = false,
    val reason: String? = null
)

/**
 * Request to replace the text rendered by a specific [EditableTextSpan] in-place.
 */
data class DirectTextEditRequest(
    val pageIndex: Int,
    val targetSpanId: String,
    val newText: String
)

/**
 * Outcome of a direct PDF content-stream text replacement attempt.
 *
 * Neither [reason] nor [message] ever includes document text or replacement text.
 */
sealed interface DirectTextEditResult {
    data class Success(
        val outputFile: File? = null,
        val outputUri: Uri? = null,
        val pageIndex: Int,
        val targetSpanId: String
    ) : DirectTextEditResult

    data class ScannedOnly(
        val pageIndex: Int,
        val reason: String
    ) : DirectTextEditResult

    data class FontFallbackUsed(
        val outputFile: File? = null,
        val outputUri: Uri? = null,
        val pageIndex: Int,
        val targetSpanId: String,
        val fallbackFontName: String,
        val reason: String
    ) : DirectTextEditResult

    data class Error(
        val message: String,
        val status: PageEditabilityStatus? = null,
        val cause: Throwable? = null
    ) : DirectTextEditResult
}

/**
 * Offline engine for true direct PDF text editing via Apache PDFBox content-stream token
 * replacement (`Tj`, `TJ`, `'`, `"`), including:
 * - Logical span merging across fragmented `TJ` kerning arrays and tightly adjacent `Tj`/`TJ` runs.
 * - Smart horizontal line reflow (`Td`/`TD`/`Tm` shift with next-line compensation) and gentle
 *   `Tz` compression (`80%..100%`) to avoid overlaps and right-margin overflow.
 * - Recursive `PDFormXObject` (`Do`) support protected by strict depth, cycle, and token limits.
 * - Offline font fallback: Standard 14 Type 1 first, then subset-embedded read-only system
 *   TrueType fonts (`PDType0Font.load(..., true)`) for extended Unicode (e.g., `₹`, Devanagari).
 *
 * Privacy guarantee: never logs or embeds PDF contents or user text in errors or diagnostics.
 */
@Singleton
class PdfDirectTextEditEngine private constructor(
    private val fileStorageHelper: FileStorageHelper?,
    private val defaultDispatcher: CoroutineDispatcher,
    private val fallbackFontFiles: List<File>?
) {
    @Inject
    constructor(fileStorageHelper: FileStorageHelper) : this(
        fileStorageHelper = fileStorageHelper,
        defaultDispatcher = Dispatchers.Default,
        fallbackFontFiles = null
    )

    internal constructor(
        defaultDispatcher: CoroutineDispatcher = Dispatchers.Default,
        fallbackFontFiles: List<File>? = null
    ) : this(
        fileStorageHelper = null,
        defaultDispatcher = defaultDispatcher,
        fallbackFontFiles = fallbackFontFiles
    )

    /**
     * Analyzes a single page for direct text editability and extracts its [EditableTextSpan] list.
     */
    suspend fun analyzePage(
        sourcePdfFile: File?,
        sourceUri: Uri? = null,
        password: String? = null,
        pageIndex: Int
    ): PageEditabilityAnalysis = withContext(defaultDispatcher) {
        if (pageIndex < 0) {
            return@withContext PageEditabilityAnalysis(
                pageIndex = pageIndex,
                status = PageEditabilityStatus.ENCRYPTED_OR_UNSUPPORTED,
                reason = "Invalid page index."
            )
        }

        var tempCopy: File? = null
        var document: PDDocument? = null
        var fallbackScratchCleanup: (() -> Unit)? = null
        try {
            currentCoroutineContext().ensureActive()
            val (workingFile, shouldDelete) = resolveWorkingFile(
                sourcePdfFile = sourcePdfFile,
                sourceUri = sourceUri,
                prefix = "edit_scan_"
            )
            if (shouldDelete) {
                tempCopy = workingFile
            }
            if (workingFile == null || !workingFile.exists() || !workingFile.isFile || workingFile.length() <= 0L) {
                return@withContext PageEditabilityAnalysis(
                    pageIndex = pageIndex,
                    status = PageEditabilityStatus.ENCRYPTED_OR_UNSUPPORTED,
                    reason = "The source PDF file is empty or unreadable."
                )
            }

            OfflinePdfApp.awaitPdfBoxInit()
            document = loadDocument(workingFile, password) { cleanup -> fallbackScratchCleanup = cleanup }
            if (document.isEncrypted && !isUnlockedForModification(document, password)) {
                return@withContext PageEditabilityAnalysis(
                    pageIndex = pageIndex,
                    status = PageEditabilityStatus.ENCRYPTED_OR_UNSUPPORTED,
                    reason = LOCKED_PDF_ERROR
                )
            }
            if (pageIndex >= document.numberOfPages) {
                return@withContext PageEditabilityAnalysis(
                    pageIndex = pageIndex,
                    status = PageEditabilityStatus.ENCRYPTED_OR_UNSUPPORTED,
                    reason = "Page index is out of bounds."
                )
            }

            analyzePageInternal(document, document.getPage(pageIndex), pageIndex).analysis
        } catch (e: CancellationException) {
            throw e
        } catch (_: InvalidPasswordException) {
            PageEditabilityAnalysis(
                pageIndex = pageIndex,
                status = PageEditabilityStatus.ENCRYPTED_OR_UNSUPPORTED,
                reason = LOCKED_PDF_ERROR
            )
        } catch (_: Throwable) {
            PageEditabilityAnalysis(
                pageIndex = pageIndex,
                status = PageEditabilityStatus.ENCRYPTED_OR_UNSUPPORTED,
                reason = "Unable to inspect this PDF page."
            )
        } finally {
            runCatching { document?.close() }
            withContext(NonCancellable + defaultDispatcher) {
                fallbackScratchCleanup?.invoke()
            }
            tempCopy?.delete()
        }
    }

    /**
     * Analyzes all pages in the document sequentially with cooperative cancellation.
     */
    suspend fun analyzeDocument(
        sourcePdfFile: File?,
        sourceUri: Uri? = null,
        password: String? = null
    ): List<PageEditabilityAnalysis> = withContext(defaultDispatcher) {
        var tempCopy: File? = null
        var document: PDDocument? = null
        var fallbackScratchCleanup: (() -> Unit)? = null
        try {
            currentCoroutineContext().ensureActive()
            val (workingFile, shouldDelete) = resolveWorkingFile(
                sourcePdfFile = sourcePdfFile,
                sourceUri = sourceUri,
                prefix = "edit_scan_"
            )
            if (shouldDelete) {
                tempCopy = workingFile
            }
            if (workingFile == null || !workingFile.exists() || !workingFile.isFile || workingFile.length() <= 0L) {
                return@withContext emptyList()
            }

            OfflinePdfApp.awaitPdfBoxInit()
            document = loadDocument(workingFile, password) { cleanup -> fallbackScratchCleanup = cleanup }
            if (document.isEncrypted && !isUnlockedForModification(document, password)) {
                return@withContext listOf(
                    PageEditabilityAnalysis(
                        pageIndex = 0,
                        status = PageEditabilityStatus.ENCRYPTED_OR_UNSUPPORTED,
                        reason = LOCKED_PDF_ERROR
                    )
                )
            }

            val totalPages = document.numberOfPages
            val results = ArrayList<PageEditabilityAnalysis>(totalPages)
            for (pageIndex in 0 until totalPages) {
                currentCoroutineContext().ensureActive()
                results.add(analyzePageInternal(document, document.getPage(pageIndex), pageIndex).analysis)
            }
            results
        } catch (e: CancellationException) {
            throw e
        } catch (_: InvalidPasswordException) {
            listOf(
                PageEditabilityAnalysis(
                    pageIndex = 0,
                    status = PageEditabilityStatus.ENCRYPTED_OR_UNSUPPORTED,
                    reason = LOCKED_PDF_ERROR
                )
            )
        } catch (_: Throwable) {
            emptyList()
        } finally {
            runCatching { document?.close() }
            withContext(NonCancellable + defaultDispatcher) {
                fallbackScratchCleanup?.invoke()
            }
            tempCopy?.delete()
        }
    }

    /**
     * Directly replaces the target logical span in [sourcePdfFile] and writes the updated PDF to
     * [outputFile]. Safe even when [sourcePdfFile] and [outputFile] point to the same path
     * (writes via a sibling temp file first).
     */
    suspend fun applyEdit(
        sourcePdfFile: File,
        outputFile: File,
        request: DirectTextEditRequest,
        password: String? = null,
        preserveEncryption: Boolean = true
    ): DirectTextEditResult = withContext(defaultDispatcher) {
        if (!sourcePdfFile.exists() || !sourcePdfFile.isFile || sourcePdfFile.length() <= 0L) {
            return@withContext DirectTextEditResult.Error("The source PDF file is empty or unreadable.")
        }

        val parsedTtfsToClose = mutableListOf<TrueTypeFont>()
        val fontsToSubsetNow = LinkedHashSet<PDFont>()
        var tempOutputFile: File? = null
        var document: PDDocument? = null
        var fallbackScratchCleanup: (() -> Unit)? = null
        try {
            currentCoroutineContext().ensureActive()
            OfflinePdfApp.awaitPdfBoxInit()
            document = loadDocument(sourcePdfFile, password) { cleanup -> fallbackScratchCleanup = cleanup }
            val wasEncrypted = document.isEncrypted
            val originalPermission = if (wasEncrypted) {
                PdfSecurityEngine.copyWritableAccessPermission(
                    runCatching { document.currentAccessPermission }.getOrNull()
                )
            } else {
                null
            }

            val editOutcome = applyEditInDocument(document, request, password, parsedTtfsToClose, fontsToSubsetNow)
            if (editOutcome is EditOutcome.Failure) {
                return@withContext editOutcome.result
            }

            currentCoroutineContext().ensureActive()
            subsetPendingFonts(fontsToSubsetNow)
            if (wasEncrypted && preserveEncryption) {
                PdfSecurityEngine.protectDocumentAes256(
                    document = document,
                    userPassword = password.orEmpty(),
                    accessPermission = originalPermission ?: AccessPermission()
                )
            }
            val targetParent = outputFile.absoluteFile.parentFile
                ?: return@withContext DirectTextEditResult.Error("Invalid output destination.")
            if (!targetParent.exists() && !targetParent.mkdirs()) {
                return@withContext DirectTextEditResult.Error("Unable to create output directory.")
            }

            tempOutputFile = File.createTempFile("direct_edit_out_", ".pdf", targetParent)
            FileStorageHelper.assertCanonicalChild(targetParent, tempOutputFile)
            document.save(tempOutputFile)
            document.close()
            document = null

            copyTempToDestination(tempOutputFile, outputFile)

            when (editOutcome) {
                is EditOutcome.Replaced -> DirectTextEditResult.Success(
                    outputFile = outputFile,
                    pageIndex = request.pageIndex,
                    targetSpanId = request.targetSpanId
                )

                is EditOutcome.ReplacedWithFallback -> DirectTextEditResult.FontFallbackUsed(
                    outputFile = outputFile,
                    pageIndex = request.pageIndex,
                    targetSpanId = request.targetSpanId,
                    fallbackFontName = editOutcome.fallbackFontName,
                    reason = editOutcome.reason
                )

                is EditOutcome.Failure -> editOutcome.result
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: InvalidPasswordException) {
            DirectTextEditResult.Error(
                message = LOCKED_PDF_ERROR,
                status = PageEditabilityStatus.ENCRYPTED_OR_UNSUPPORTED,
                cause = e
            )
        } catch (t: Throwable) {
            DirectTextEditResult.Error(
                message = "Failed to apply direct text edit.",
                cause = t
            )
        } finally {
            runCatching { document?.close() }
            withContext(NonCancellable + defaultDispatcher) {
                fallbackScratchCleanup?.invoke()
            }
            parsedTtfsToClose.forEach { ttf -> runCatching { ttf.close() } }
            tempOutputFile?.delete()
        }
    }

    /**
     * SAF-friendly direct edit overload that stages inputs in `cacheDir/work_temp`, exports the
     * edited copy to `Downloads/OmniPDF/`, and deletes all temporary files before returning.
     */
    suspend fun applyEdit(
        sourcePdfFile: File?,
        sourceUri: Uri?,
        password: String?,
        request: DirectTextEditRequest,
        outputFileName: String,
        preserveEncryption: Boolean = true
    ): DirectTextEditResult = withContext(defaultDispatcher) {
        val storageHelper = fileStorageHelper
            ?: return@withContext DirectTextEditResult.Error("Storage helper is unavailable.")

        val parsedTtfsToClose = mutableListOf<TrueTypeFont>()
        val fontsToSubsetNow = LinkedHashSet<PDFont>()
        var tempInputFile: File? = null
        var tempOutputFile: File? = null
        var document: PDDocument? = null
        var fallbackScratchCleanup: (() -> Unit)? = null
        try {
            currentCoroutineContext().ensureActive()
            tempInputFile = when {
                sourcePdfFile != null && sourcePdfFile.exists() && sourcePdfFile.length() > 0L -> {
                    storageHelper.copyUriToTempFile(Uri.fromFile(sourcePdfFile), prefix = "direct_edit_in_")
                }

                sourceUri != null -> {
                    storageHelper.copyUriToTempFile(sourceUri, prefix = "direct_edit_in_")
                }

                else -> {
                    return@withContext DirectTextEditResult.Error("No source PDF available to edit.")
                }
            }

            if (!tempInputFile.exists() || !tempInputFile.isFile || tempInputFile.length() <= 0L) {
                return@withContext DirectTextEditResult.Error("The source PDF file is empty or unreadable.")
            }

            OfflinePdfApp.awaitPdfBoxInit()
            document = loadDocument(tempInputFile, password) { cleanup -> fallbackScratchCleanup = cleanup }
            val wasEncrypted = document.isEncrypted
            val originalPermission = if (wasEncrypted) {
                PdfSecurityEngine.copyWritableAccessPermission(
                    runCatching { document.currentAccessPermission }.getOrNull()
                )
            } else {
                null
            }

            val editOutcome = applyEditInDocument(document, request, password, parsedTtfsToClose, fontsToSubsetNow)
            if (editOutcome is EditOutcome.Failure) {
                return@withContext editOutcome.result
            }

            currentCoroutineContext().ensureActive()
            subsetPendingFonts(fontsToSubsetNow)
            if (wasEncrypted && preserveEncryption) {
                PdfSecurityEngine.protectDocumentAes256(
                    document = document,
                    userPassword = password.orEmpty(),
                    accessPermission = originalPermission ?: AccessPermission()
                )
            }
            val workTempDir = tempInputFile.parentFile
                ?: return@withContext DirectTextEditResult.Error("Temporary storage directory is unavailable.")
            tempOutputFile = File.createTempFile("direct_edit_out_", ".pdf", workTempDir)
            FileStorageHelper.assertCanonicalChild(workTempDir, tempOutputFile)
            document.save(tempOutputFile)
            document.close()
            document = null

            val savedUri = storageHelper.savePdfToDownloads(tempOutputFile, outputFileName)

            when (editOutcome) {
                is EditOutcome.Replaced -> DirectTextEditResult.Success(
                    outputUri = savedUri,
                    pageIndex = request.pageIndex,
                    targetSpanId = request.targetSpanId
                )

                is EditOutcome.ReplacedWithFallback -> DirectTextEditResult.FontFallbackUsed(
                    outputUri = savedUri,
                    pageIndex = request.pageIndex,
                    targetSpanId = request.targetSpanId,
                    fallbackFontName = editOutcome.fallbackFontName,
                    reason = editOutcome.reason
                )

                is EditOutcome.Failure -> editOutcome.result
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: InvalidPasswordException) {
            DirectTextEditResult.Error(
                message = LOCKED_PDF_ERROR,
                status = PageEditabilityStatus.ENCRYPTED_OR_UNSUPPORTED,
                cause = e
            )
        } catch (t: Throwable) {
            DirectTextEditResult.Error(
                message = "Failed to apply direct text edit.",
                cause = t
            )
        } finally {
            runCatching { document?.close() }
            withContext(NonCancellable + defaultDispatcher) {
                fallbackScratchCleanup?.invoke()
            }
            parsedTtfsToClose.forEach { ttf -> runCatching { ttf.close() } }
            tempOutputFile?.delete()
            tempInputFile?.delete()
        }
    }

    private fun applyEditInDocument(
        document: PDDocument,
        request: DirectTextEditRequest,
        password: String?,
        parsedTtfsToClose: MutableList<TrueTypeFont>,
        fontsToSubsetNow: MutableSet<PDFont>
    ): EditOutcome {
        if (document.isEncrypted) {
            if (!isUnlockedForModification(document, password)) {
                return EditOutcome.Failure(
                    DirectTextEditResult.Error(
                        message = LOCKED_PDF_ERROR,
                        status = PageEditabilityStatus.ENCRYPTED_OR_UNSUPPORTED
                    )
                )
            }
            document.isAllSecurityToBeRemoved = true
        }

        if (request.pageIndex !in 0 until document.numberOfPages) {
            return EditOutcome.Failure(
                DirectTextEditResult.Error(
                    message = "Target page index is out of bounds.",
                    status = PageEditabilityStatus.ENCRYPTED_OR_UNSUPPORTED
                )
            )
        }

        val page = document.getPage(request.pageIndex)
        val internalAnalysis = analyzePageInternal(document, page, request.pageIndex)
        val analysis = internalAnalysis.analysis
        when (analysis.status) {
            PageEditabilityStatus.SCANNED_NO_TEXT -> {
                return EditOutcome.Failure(
                    DirectTextEditResult.ScannedOnly(
                        pageIndex = request.pageIndex,
                        reason = analysis.reason ?: SCANNED_PAGE_REASON
                    )
                )
            }

            PageEditabilityStatus.ENCRYPTED_OR_UNSUPPORTED -> {
                return EditOutcome.Failure(
                    DirectTextEditResult.Error(
                        message = analysis.reason ?: UNSUPPORTED_PAGE_REASON,
                        status = PageEditabilityStatus.ENCRYPTED_OR_UNSUPPORTED
                    )
                )
            }

            PageEditabilityStatus.EDITABLE -> Unit
        }

        val targetInfo = internalAnalysis.spanDetailsById[request.targetSpanId]
            ?: return EditOutcome.Failure(
                DirectTextEditResult.Error("Target text span was not found on the selected page.")
            )
        val targetSpan = targetInfo.span

        val targetContext = resolveTargetStream(page, targetSpan.streamPath)
            ?: return EditOutcome.Failure(
                DirectTextEditResult.Error(
                    message = NESTED_TEXT_REASON,
                    status = PageEditabilityStatus.ENCRYPTED_OR_UNSUPPORTED
                )
            )

        if (targetContext is TargetStreamContext.FormStream &&
            isFormXObjectShared(document, targetContext.form.cosObject)
        ) {
            return EditOutcome.Failure(
                DirectTextEditResult.Error(
                    message = SHARED_FORM_XOBJECT_REASON,
                    status = PageEditabilityStatus.ENCRYPTED_OR_UNSUPPORTED
                )
            )
        }

        val tokens = parseTokensBounded(targetContext.contentStream, MAX_STREAM_TOKENS)
            ?: return EditOutcome.Failure(
                DirectTextEditResult.Error(
                    message = STREAM_LIMIT_REASON,
                    status = PageEditabilityStatus.ENCRYPTED_OR_UNSUPPORTED
                )
            )

        val mergedIndices = targetSpan.mergedOperatorIndices.toSet().ifEmpty {
            setOf(targetSpan.streamOperatorIndex)
        }
        val primaryOpIndex = targetSpan.streamOperatorIndex
        val lastMergedOpIndex = targetSpan.endStreamOperatorIndex

        // First lightweight pass: locate target font state, text scaling, and spacing right at primaryOpIndex
        val targetState = scanTextStateAtOperator(tokens, primaryOpIndex)
        val activeFontState = targetState.fontState
        val activeFont = resolveFont(targetContext.resources, activeFontState?.resourceName)

        val encodingDecision = encodeReplacementText(
            document = document,
            targetContext = targetContext,
            activeFont = activeFont,
            fallbackHintFontName = activeFont?.name ?: targetSpan.fontName,
            newText = request.newText,
            parsedTtfsToClose = parsedTtfsToClose
        )
        if (encodingDecision is EncodingDecision.Unsupported) {
            return EditOutcome.Failure(
                DirectTextEditResult.Error(
                    message = encodingDecision.reason,
                    status = PageEditabilityStatus.ENCRYPTED_OR_UNSUPPORTED
                )
            )
        }

        val chosenFont: PDFont? = when (encodingDecision) {
            is EncodingDecision.Original -> activeFont
            is EncodingDecision.Fallback -> encodingDecision.fallbackFont
            is EncodingDecision.Unsupported -> null
        }
        if (chosenFont != null && request.newText.isNotEmpty() && runCatching { chosenFont.willBeSubset() }.getOrDefault(false)) {
            addCodePointsToSubset(chosenFont, request.newText)
            fontsToSubsetNow.add(chosenFont)
        }
        val chosenRawSize = when (encodingDecision) {
            is EncodingDecision.Original -> activeFontState?.rawFontSize ?: targetSpan.fontSize
            is EncodingDecision.Fallback -> computeFallbackRawFontSize(
                activeFont = activeFont,
                activeFontState = activeFontState,
                spanFontSize = targetSpan.fontSize
            )

            is EncodingDecision.Unsupported -> targetSpan.fontSize
        }

        val reflowPlan = computeReflowPlan(
            targetInfo = targetInfo,
            allSpanDetails = internalAnalysis.spanDetailsById.values,
            boundsBox = targetContext.boundsBox,
            newText = request.newText,
            chosenFont = chosenFont,
            chosenRawFontSize = chosenRawSize,
            activeState = targetState
        )

        val updatedTokens = ArrayList<Any>(tokens.size + 16)
        val operands = ArrayList<Any>()
        var operatorIndex = 0
        var replacedPrimary = false
        var fallbackUsedName: String? = null
        var fallbackReason: String? = null

        var shiftAppliedForNextSpan = false
        var pendingRelativeShiftInTextSpace = 0f

        for (token in tokens) {
            if (token is Operator) {
                val opName = token.name

                // Track relative line compensation so shifting a right-hand column does not shift the line below.
                if (shiftAppliedForNextSpan && pendingRelativeShiftInTextSpace != 0f) {
                    if (opName == OP_END_TEXT || opName == OP_SET_TEXT_MATRIX) {
                        pendingRelativeShiftInTextSpace = 0f
                    }
                }

                when {
                    operatorIndex == primaryOpIndex -> {
                        if (opName !in TEXT_SHOW_OPERATORS || opName != targetSpan.operatorName) {
                            return EditOutcome.Failure(
                                DirectTextEditResult.Error(
                                    message = "Content stream operator mismatch while applying edit.",
                                    status = PageEditabilityStatus.ENCRYPTED_OR_UNSUPPORTED
                                )
                            )
                        }

                        val replacementOperands = buildReplacedOperands(
                            operatorName = opName,
                            originalOperands = operands,
                            encodedBytes = encodingDecision.encodedBytes,
                            forceHex = encodingDecision.forceHex
                        ) ?: return EditOutcome.Failure(
                            DirectTextEditResult.Error(
                                message = "Target text operator has an unsupported operand structure.",
                                status = PageEditabilityStatus.ENCRYPTED_OR_UNSUPPORTED
                            )
                        )

                        val applyTzCompression =
                            abs(reflowPlan.targetTzPct - targetState.horizontalScaling) > 0.25f

                        if (encodingDecision is EncodingDecision.Fallback) {
                            updatedTokens.add(encodingDecision.fallbackResourceName)
                            updatedTokens.add(COSFloat(chosenRawSize))
                            updatedTokens.add(Operator.getOperator(OP_SET_FONT))
                            fallbackUsedName = encodingDecision.fallbackFontName
                            fallbackReason = encodingDecision.reason
                        }

                        if (applyTzCompression) {
                            updatedTokens.add(COSFloat(reflowPlan.targetTzPct))
                            updatedTokens.add(Operator.getOperator(OP_SET_HORIZONTAL_SCALING))
                        }

                        updatedTokens.addAll(replacementOperands)
                        updatedTokens.add(token)

                        if (applyTzCompression) {
                            updatedTokens.add(COSFloat(targetState.horizontalScaling))
                            updatedTokens.add(Operator.getOperator(OP_SET_HORIZONTAL_SCALING))
                        }

                        if (encodingDecision is EncodingDecision.Fallback && activeFontState != null) {
                            updatedTokens.add(COSName.getPDFName(activeFontState.resourceName))
                            updatedTokens.add(COSFloat(activeFontState.rawFontSize))
                            updatedTokens.add(Operator.getOperator(OP_SET_FONT))
                        }

                        replacedPrimary = true
                    }

                    operatorIndex in mergedIndices -> {
                        // Subsequent merged Tj/TJ operators are emptied while keeping surrounding Td/Tm intact
                        // so downstream column/line coordinates remain anchored.
                        val emptyOperands = buildReplacedOperands(
                            operatorName = opName,
                            originalOperands = operands,
                            encodedBytes = ByteArray(0),
                            forceHex = encodingDecision.forceHex
                        )
                        if (emptyOperands != null) {
                            updatedTokens.addAll(emptyOperands)
                            updatedTokens.add(token)
                        } else {
                            updatedTokens.addAll(operands)
                            updatedTokens.add(token)
                        }
                    }

                    reflowPlan.shiftRightUserSpace > 0f &&
                        !shiftAppliedForNextSpan &&
                        reflowPlan.nextSpanOperatorIndex != null &&
                        operatorIndex > lastMergedOpIndex &&
                        operatorIndex < reflowPlan.nextSpanOperatorIndex &&
                        opName in REFLOW_POSITION_OPERATORS -> {
                        val shiftedOperands = applyHorizontalShiftToOperands(
                            opName = opName,
                            operands = operands,
                            shiftUserSpace = reflowPlan.shiftRightUserSpace,
                            textScaleX = targetInfo.textScaleX,
                            ctmScaleX = targetInfo.ctmScaleX
                        )
                        if (shiftedOperands != null) {
                            updatedTokens.addAll(shiftedOperands.first)
                            updatedTokens.add(token)
                            shiftAppliedForNextSpan = true
                            pendingRelativeShiftInTextSpace = shiftedOperands.second
                        } else {
                            updatedTokens.addAll(operands)
                            updatedTokens.add(token)
                        }
                    }

                    shiftAppliedForNextSpan &&
                        pendingRelativeShiftInTextSpace != 0f &&
                        (opName == OP_MOVE_TEXT || opName == OP_MOVE_TEXT_SET_LEADING) -> {
                        val ty = (operands.getOrNull(1) as? COSNumber)?.floatValue() ?: 0f
                        if (abs(ty) > targetSpan.fontSize * 0.35f && operands.size == 2 && operands[0] is COSNumber) {
                            val tx = (operands[0] as COSNumber).floatValue()
                            updatedTokens.add(COSFloat(tx - pendingRelativeShiftInTextSpace))
                            updatedTokens.add(operands[1])
                            updatedTokens.add(token)
                            pendingRelativeShiftInTextSpace = 0f
                        } else {
                            updatedTokens.addAll(operands)
                            updatedTokens.add(token)
                        }
                    }

                    else -> {
                        updatedTokens.addAll(operands)
                        updatedTokens.add(token)
                    }
                }

                operands.clear()
                operatorIndex++
            } else {
                operands.add(token)
            }
        }

        if (operands.isNotEmpty()) {
            updatedTokens.addAll(operands)
        }

        if (!replacedPrimary) {
            return EditOutcome.Failure(
                DirectTextEditResult.Error("Target content-stream operator was not found.")
            )
        }

        targetContext.writeTokens(document, updatedTokens)

        return if (fallbackUsedName != null) {
            EditOutcome.ReplacedWithFallback(
                fallbackFontName = fallbackUsedName,
                reason = fallbackReason ?: DEFAULT_FALLBACK_REASON
            )
        } else {
            EditOutcome.Replaced
        }
    }

    private fun analyzePageInternal(
        document: PDDocument,
        page: PDPage,
        pageIndex: Int
    ): InternalPageAnalysis {
        if (!page.hasContents()) {
            return InternalPageAnalysis(
                analysis = PageEditabilityAnalysis(
                    pageIndex = pageIndex,
                    status = PageEditabilityStatus.SCANNED_NO_TEXT,
                    spans = emptyList(),
                    hasImages = false,
                    reason = SCANNED_PAGE_REASON
                ),
                spanDetailsById = emptyMap()
            )
        }

        val stripper = SpanExtractingStripper(pageIndex = pageIndex).apply {
            startPage = pageIndex + 1
            endPage = pageIndex + 1
        }
        try {
            stripper.writeText(document, NoOpWriter)
        } catch (_: StreamLimitExceededException) {
            return InternalPageAnalysis(
                analysis = PageEditabilityAnalysis(
                    pageIndex = pageIndex,
                    status = PageEditabilityStatus.ENCRYPTED_OR_UNSUPPORTED,
                    spans = emptyList(),
                    hasImages = stripper.hasImages,
                    hasUnsupportedTextStreams = true,
                    reason = STREAM_LIMIT_REASON
                ),
                spanDetailsById = emptyMap()
            )
        }

        val mergedDetails = mergeAdjacentRuns(pageIndex, stripper.collectedRuns)
        val detailsById = LinkedHashMap<String, ExtractedSpanDetail>(mergedDetails.size)
        val spans = ArrayList<EditableTextSpan>(mergedDetails.size)
        for (detail in mergedDetails) {
            detailsById[detail.span.id] = detail
            spans.add(detail.span)
        }

        val hasUnsupported = stripper.hasUnsupportedNestedText || stripper.hitSecurityGuard
        val analysis = when {
            spans.isNotEmpty() -> PageEditabilityAnalysis(
                pageIndex = pageIndex,
                status = PageEditabilityStatus.EDITABLE,
                spans = spans,
                hasImages = stripper.hasImages,
                hasUnsupportedTextStreams = hasUnsupported
            )

            stripper.hitSecurityGuard -> PageEditabilityAnalysis(
                pageIndex = pageIndex,
                status = PageEditabilityStatus.ENCRYPTED_OR_UNSUPPORTED,
                spans = emptyList(),
                hasImages = stripper.hasImages,
                hasUnsupportedTextStreams = true,
                reason = RECURSION_GUARD_REASON
            )

            stripper.hasUnsupportedNestedText -> PageEditabilityAnalysis(
                pageIndex = pageIndex,
                status = PageEditabilityStatus.ENCRYPTED_OR_UNSUPPORTED,
                spans = emptyList(),
                hasImages = stripper.hasImages,
                hasUnsupportedTextStreams = true,
                reason = NESTED_TEXT_REASON
            )

            else -> PageEditabilityAnalysis(
                pageIndex = pageIndex,
                status = PageEditabilityStatus.SCANNED_NO_TEXT,
                spans = emptyList(),
                hasImages = stripper.hasImages,
                reason = SCANNED_PAGE_REASON
            )
        }
        return InternalPageAnalysis(analysis = analysis, spanDetailsById = detailsById)
    }

    private fun encodeReplacementText(
        document: PDDocument,
        targetContext: TargetStreamContext,
        activeFont: PDFont?,
        fallbackHintFontName: String,
        newText: String,
        parsedTtfsToClose: MutableList<TrueTypeFont>
    ): EncodingDecision {
        if (newText.isEmpty()) {
            return EncodingDecision.Original(
                encodedBytes = ByteArray(0),
                forceHex = activeFont is PDType0Font
            )
        }

        val originalAttempt = if (activeFont != null) {
            tryEncodeWithFont(activeFont, newText)
        } else {
            null
        }
        if (originalAttempt != null) {
            return EncodingDecision.Original(
                encodedBytes = originalAttempt,
                forceHex = activeFont is PDType0Font
            )
        }

        val fallbackReason = when {
            activeFont == null -> "Original font resource was unavailable; switched to fallback font."
            activeFont.isDamaged -> "Original font is damaged; switched to fallback font."
            isSubsetFont(activeFont) -> "Original font is subsetted or lacks glyphs; switched to fallback font."
            else -> "Original font cannot encode replacement characters; switched to fallback font."
        }

        // 1. Standard 14 Type 1 font (zero bloat, covers WinAnsi Latin-1, €, —, smart quotes).
        val standardFallback = selectFallbackType1Font(fallbackHintFontName)
        val standardBytes = tryEncodeWithStandardFont(standardFallback, newText)
        if (standardBytes != null) {
            val resourceName = registerStandardFallbackFont(targetContext, standardFallback)
            return EncodingDecision.Fallback(
                encodedBytes = standardBytes,
                fallbackFont = standardFallback,
                fallbackFontName = standardFallback.name,
                fallbackResourceName = resourceName,
                forceHex = false,
                reason = fallbackReason
            )
        }

        // 2. Reuse any already-registered subset-embedded Unicode fallback font in target resources.
        val reusableType0 = findReusableUnicodeFallbackFont(targetContext.resources, newText)
        if (reusableType0 != null) {
            return EncodingDecision.Fallback(
                encodedBytes = reusableType0.third,
                fallbackFont = reusableType0.second,
                fallbackFontName = reusableType0.second.name,
                fallbackResourceName = reusableType0.first,
                forceHex = true,
                reason = "Switched to subset-embedded Unicode fallback font for extended characters."
            )
        }

        // 3. Offline read-only system TrueType fallback (subset embedded via PDType0Font.load).
        val type0Decision = tryLoadSystemUnicodeFallbackFont(
            document = document,
            targetContext = targetContext,
            fallbackHintFontName = fallbackHintFontName,
            newText = newText,
            parsedTtfsToClose = parsedTtfsToClose
        )
        if (type0Decision != null) {
            return type0Decision
        }

        return EncodingDecision.Unsupported(
            reason = "Replacement text contains characters unsupported by available offline fonts."
        )
    }

    private fun tryLoadSystemUnicodeFallbackFont(
        document: PDDocument,
        targetContext: TargetStreamContext,
        fallbackHintFontName: String,
        newText: String,
        parsedTtfsToClose: MutableList<TrueTypeFont>
    ): EncodingDecision.Fallback? {
        val candidates = resolveSystemFontCandidates(
            newText = newText,
            fallbackHintFontName = fallbackHintFontName,
            injectedCandidates = fallbackFontFiles
        )
        for (fontFile in candidates) {
            if (!isSafeReadableFontFile(fontFile)) continue

            // Pre-check glyph coverage with FontBox before registering with PDDocument so
            // non-matching fonts never enter document.fontsToSubset.
            val parsedTtf = runCatching { TTFParser().parse(fontFile) }.getOrNull() ?: continue
            if (!ttfCoversAllCodePoints(parsedTtf, newText)) {
                runCatching { parsedTtf.close() }
                continue
            }

            val loadedFont = runCatching {
                PDType0Font.load(document, parsedTtf, true)
            }.getOrElse {
                runCatching { parsedTtf.close() }
                null
            } ?: continue
            parsedTtfsToClose.add(parsedTtf)

            addCodePointsToSubset(loadedFont, newText)
            val encodedBytes = runCatching { loadedFont.encode(newText) }.getOrNull()
            if (encodedBytes == null || encodedBytes.isEmpty()) {
                continue
            }

            val resourceName = registerCustomFallbackFont(targetContext, loadedFont)
            return EncodingDecision.Fallback(
                encodedBytes = encodedBytes,
                fallbackFont = loadedFont,
                fallbackFontName = loadedFont.name,
                fallbackResourceName = resourceName,
                forceHex = true,
                reason = "Switched to subset-embedded Unicode fallback font for extended characters."
            )
        }
        return null
    }

    private fun findReusableUnicodeFallbackFont(
        resources: PDResources?,
        newText: String
    ): Triple<COSName, PDType0Font, ByteArray>? {
        if (resources == null) return null
        for (existingName in resources.fontNames) {
            if (!existingName.name.startsWith(FALLBACK_FONT_PREFIX)) continue
            val existingFont = runCatching { resources.getFont(existingName) }.getOrNull() as? PDType0Font
                ?: continue
            val encoded = tryEncodeType0Candidate(existingFont, newText) ?: continue
            return Triple(existingName, existingFont, encoded)
        }
        return null
    }

    private fun registerStandardFallbackFont(
        targetContext: TargetStreamContext,
        fallbackFont: PDType1Font
    ): COSName {
        val resources = targetContext.getOrCreateResources()
        val targetBaseFont = fallbackFont.name

        for (existingName in resources.fontNames) {
            if (!existingName.name.startsWith(FALLBACK_FONT_PREFIX)) continue
            val existingFont = runCatching { resources.getFont(existingName) }.getOrNull()
            if (existingFont is PDType1Font &&
                existingFont.name == targetBaseFont &&
                existingFont.encoding is WinAnsiEncoding
            ) {
                return existingName
            }
        }

        return registerCustomFallbackFont(targetContext, fallbackFont)
    }

    private fun registerCustomFallbackFont(
        targetContext: TargetStreamContext,
        fallbackFont: PDFont
    ): COSName {
        val resources = targetContext.getOrCreateResources()
        var suffix = 1
        val existingNames = resources.fontNames.mapTo(HashSet()) { it.name }
        while ("$FALLBACK_FONT_PREFIX$suffix" in existingNames) {
            suffix++
        }
        val resourceName = COSName.getPDFName("$FALLBACK_FONT_PREFIX$suffix")
        resources.put(resourceName, fallbackFont)
        return resourceName
    }

    private fun resolveTargetStream(page: PDPage, streamPath: List<String>): TargetStreamContext? {
        if (streamPath.isEmpty()) {
            return TargetStreamContext.PageStream(page)
        }
        if (streamPath.size > MAX_XOBJECT_DEPTH) return null

        var currentResources = page.resources ?: return null
        val visitedStreams = Collections.newSetFromMap(IdentityHashMap<COSStream, Boolean>())
        var targetForm: PDFormXObject? = null

        for (resourceName in streamPath) {
            val xObject = runCatching {
                currentResources.getXObject(COSName.getPDFName(resourceName))
            }.getOrNull() as? PDFormXObject ?: return null

            if (!visitedStreams.add(xObject.cosObject)) {
                return null
            }
            targetForm = xObject
            currentResources = xObject.resources ?: PDResources()
        }

        return targetForm?.let { TargetStreamContext.FormStream(it, page) }
    }

    private fun parseTokensBounded(contentStream: PDContentStream, maxTokens: Int): List<Any>? {
        val parser = PDFStreamParser(contentStream)
        val tokens = ArrayList<Any>()
        var count = 0
        while (true) {
            val next = parser.parseNextToken() ?: break
            count++
            if (count > maxTokens) {
                return null
            }
            tokens.add(next)
        }
        return tokens
    }

    private fun scanTextStateAtOperator(tokens: List<Any>, targetOperatorIndex: Int): TextStreamState {
        val operands = ArrayList<Any>()
        val stack = ArrayDeque<TextStreamState>()
        var state = TextStreamState()
        var opIndex = 0

        for (token in tokens) {
            if (token is Operator) {
                if (opIndex == targetOperatorIndex) {
                    return state
                }
                when (token.name) {
                    OP_SAVE_STATE -> stack.addLast(state.copy())
                    OP_RESTORE_STATE -> {
                        if (stack.isNotEmpty()) {
                            state = stack.removeLast()
                        }
                    }

                    OP_SET_FONT -> {
                        val name = (operands.getOrNull(0) as? COSName)?.name
                        val size = (operands.getOrNull(1) as? COSNumber)?.floatValue()
                        if (name != null && size != null && size.isFinite()) {
                            state = state.copy(fontState = FontResourceState(name, size))
                        }
                    }

                    OP_SET_HORIZONTAL_SCALING -> {
                        val tz = (operands.getOrNull(0) as? COSNumber)?.floatValue()
                        if (tz != null && tz.isFinite() && tz > 0f) {
                            state = state.copy(horizontalScaling = tz)
                        }
                    }

                    OP_SET_CHAR_SPACING -> {
                        val tc = (operands.getOrNull(0) as? COSNumber)?.floatValue()
                        if (tc != null && tc.isFinite()) {
                            state = state.copy(charSpacing = tc)
                        }
                    }

                    OP_SET_WORD_SPACING -> {
                        val tw = (operands.getOrNull(0) as? COSNumber)?.floatValue()
                        if (tw != null && tw.isFinite()) {
                            state = state.copy(wordSpacing = tw)
                        }
                    }
                }
                operands.clear()
                opIndex++
            } else {
                operands.add(token)
            }
        }
        return state
    }

    private fun computeReflowPlan(
        targetInfo: ExtractedSpanDetail,
        allSpanDetails: Collection<ExtractedSpanDetail>,
        boundsBox: PDRectangle,
        newText: String,
        chosenFont: PDFont?,
        chosenRawFontSize: Float,
        activeState: TextStreamState
    ): ReflowPlan {
        val targetSpan = targetInfo.span
        if (newText.isEmpty() || !targetInfo.isHorizontalLtr) {
            return ReflowPlan(
                shiftRightUserSpace = 0f,
                targetTzPct = activeState.horizontalScaling,
                nextSpanOperatorIndex = null
            )
        }

        val oldWidth = (targetSpan.pdfBounds.right - targetSpan.pdfBounds.left).coerceAtLeast(0f)
        val newWidth = measureTextWidthUserSpace(
            font = chosenFont,
            text = newText,
            rawFontSize = chosenRawFontSize,
            horizontalScalingPct = activeState.horizontalScaling,
            charSpacing = activeState.charSpacing,
            wordSpacing = activeState.wordSpacing,
            textScaleX = targetInfo.textScaleX,
            ctmScaleX = targetInfo.ctmScaleX,
            fallbackEffectiveFontSize = targetSpan.fontSize
        )
        val deltaX = newWidth - oldWidth
        if (deltaX <= 0.5f || newWidth <= 0f) {
            return ReflowPlan(
                shiftRightUserSpace = 0f,
                targetTzPct = activeState.horizontalScaling,
                nextSpanOperatorIndex = null
            )
        }

        val sameLineRightSpans = allSpanDetails
            .filter { other ->
                other.span.id != targetSpan.id &&
                    other.span.streamPath == targetSpan.streamPath &&
                    other.isHorizontalLtr &&
                    abs(other.baselineY - targetInfo.baselineY) <= targetSpan.fontSize * 0.35f &&
                    other.span.pdfBounds.left >= targetSpan.pdfBounds.right - targetSpan.fontSize * 0.25f
            }
            .sortedBy { it.span.pdfBounds.left }

        val maxExistingRight = sameLineRightSpans.maxOfOrNull { it.span.pdfBounds.right }
            ?: targetSpan.pdfBounds.right
        val safeHardRight = (boundsBox.upperRightX - MIN_EDGE_MARGIN_PT).coerceAtLeast(targetSpan.pdfBounds.left + 1f)
        val preferredRight = (boundsBox.upperRightX - DEFAULT_RIGHT_MARGIN_PT).coerceAtLeast(targetSpan.pdfBounds.left + 1f)
        val rightMarginLimit = minOf(safeHardRight, maxOf(preferredRight, maxExistingRight))

        val nextSpan = sameLineRightSpans.firstOrNull()
        val desiredNewRight = targetSpan.pdfBounds.left + newWidth

        if (nextSpan != null && desiredNewRight + MIN_SPAN_GAP_PT > nextSpan.span.pdfBounds.left) {
            val requiredShift = (desiredNewRight + MIN_SPAN_GAP_PT) - nextSpan.span.pdfBounds.left
            val rightmostEnd = sameLineRightSpans.maxOf { it.span.pdfBounds.right }
            val availableRoom = (rightMarginLimit - rightmostEnd).coerceAtLeast(0f)

            val shift = minOf(requiredShift, availableRoom)
            var targetTz = activeState.horizontalScaling

            if (shift < requiredShift) {
                val allowedWidth = ((nextSpan.span.pdfBounds.left + shift - MIN_SPAN_GAP_PT) - targetSpan.pdfBounds.left)
                    .coerceAtLeast(1f)
                val upperTz = minOf(100f, activeState.horizontalScaling.coerceAtLeast(MIN_HORIZONTAL_SCALING_PCT))
                targetTz = (activeState.horizontalScaling * (allowedWidth / newWidth))
                    .coerceIn(MIN_HORIZONTAL_SCALING_PCT, upperTz)
            }

            return ReflowPlan(
                shiftRightUserSpace = shift,
                targetTzPct = targetTz,
                nextSpanOperatorIndex = nextSpan.span.streamOperatorIndex
            )
        }

        if (desiredNewRight > rightMarginLimit) {
            val allowedWidth = (rightMarginLimit - targetSpan.pdfBounds.left).coerceAtLeast(1f)
            val upperTz = minOf(100f, activeState.horizontalScaling.coerceAtLeast(MIN_HORIZONTAL_SCALING_PCT))
            val compressedTz = (activeState.horizontalScaling * (allowedWidth / newWidth))
                .coerceIn(MIN_HORIZONTAL_SCALING_PCT, upperTz)
            return ReflowPlan(
                shiftRightUserSpace = 0f,
                targetTzPct = compressedTz,
                nextSpanOperatorIndex = null
            )
        }

        return ReflowPlan(
            shiftRightUserSpace = 0f,
            targetTzPct = activeState.horizontalScaling,
            nextSpanOperatorIndex = null
        )
    }

    private fun applyHorizontalShiftToOperands(
        opName: String,
        operands: List<Any>,
        shiftUserSpace: Float,
        textScaleX: Float,
        ctmScaleX: Float
    ): Pair<List<Any>, Float>? {
        val safeCtmScale = ctmScaleX.takeIf { it.isFinite() && abs(it) > 1e-4f } ?: 1f
        val safeTextScale = textScaleX.takeIf { it.isFinite() && abs(it) > 1e-4f } ?: 1f

        return when (opName) {
            OP_MOVE_TEXT, OP_MOVE_TEXT_SET_LEADING -> {
                if (operands.size != 2 || operands[0] !is COSNumber || operands[1] !is COSNumber) return null
                val tx = (operands[0] as COSNumber).floatValue()
                val shiftInTextSpace = shiftUserSpace / (safeTextScale * safeCtmScale)
                listOf(COSFloat(tx + shiftInTextSpace), operands[1]) to shiftInTextSpace
            }

            OP_SET_TEXT_MATRIX -> {
                if (operands.size != 6 || operands[4] !is COSNumber) return null
                val e = (operands[4] as COSNumber).floatValue()
                val shiftInCtmSpace = shiftUserSpace / safeCtmScale
                val updated = ArrayList(operands)
                updated[4] = COSFloat(e + shiftInCtmSpace)
                updated to 0f
            }

            else -> null
        }
    }

    private fun buildReplacedOperands(
        operatorName: String,
        originalOperands: List<Any>,
        encodedBytes: ByteArray,
        forceHex: Boolean
    ): List<Any>? {
        val newCosString = COSString(encodedBytes).apply {
            if (forceHex) {
                setForceHexForm(true)
            }
        }

        return when (operatorName) {
            OP_SHOW_TEXT, OP_NEXT_LINE_SHOW_TEXT -> {
                if (originalOperands.size != 1 || originalOperands[0] !is COSString) return null
                listOf(newCosString)
            }

            OP_SET_SPACING_SHOW_TEXT -> {
                if (originalOperands.size != 3 || originalOperands[2] !is COSString) return null
                listOf(originalOperands[0], originalOperands[1], newCosString)
            }

            OP_SHOW_TEXT_ADJUSTED -> {
                if (originalOperands.size != 1 || originalOperands[0] !is COSArray) return null
                val replacementArray = COSArray().apply { add(newCosString) }
                listOf(replacementArray)
            }

            else -> null
        }
    }

    private fun resolveFont(resources: PDResources?, resourceName: String?): PDFont? {
        if (resources == null || resourceName.isNullOrBlank()) return null
        return runCatching {
            resources.getFont(COSName.getPDFName(resourceName))
        }.getOrNull()
    }

    internal suspend fun inspectEncryption(
        sourcePdfFile: File,
        password: String?
    ): Pair<Boolean, AccessPermission?> = withContext(defaultDispatcher) {
        var document: PDDocument? = null
        var fallbackScratchCleanup: (() -> Unit)? = null
        try {
            OfflinePdfApp.awaitPdfBoxInit()
            document = loadDocument(sourcePdfFile, password) { cleanup -> fallbackScratchCleanup = cleanup }
            if (document.isEncrypted) {
                true to PdfSecurityEngine.copyWritableAccessPermission(
                    runCatching { document.currentAccessPermission }.getOrNull()
                )
            } else {
                false to null
            }
        } catch (_: Throwable) {
            (!password.isNullOrEmpty()) to null
        } finally {
            runCatching { document?.close() }
            withContext(NonCancellable + defaultDispatcher) {
                fallbackScratchCleanup?.invoke()
            }
        }
    }

    internal suspend fun createEncryptedExportCopy(
        sourcePdfFile: File,
        userPassword: String,
        accessPermission: AccessPermission?
    ): File = withContext(defaultDispatcher) {
        var document: PDDocument? = null
        var tempExportFile: File? = null
        var fallbackScratchCleanup: (() -> Unit)? = null
        try {
            currentCoroutineContext().ensureActive()
            OfflinePdfApp.awaitPdfBoxInit()
            document = loadDocument(sourcePdfFile, userPassword) { cleanup -> fallbackScratchCleanup = cleanup }
            PdfSecurityEngine.protectDocumentAes256(
                document = document,
                userPassword = userPassword,
                accessPermission = accessPermission ?: AccessPermission()
            )
            val targetParent = sourcePdfFile.absoluteFile.parentFile
                ?: throw IOException("Unable to create export directory.")
            tempExportFile = File.createTempFile("direct_edit_export_", ".pdf", targetParent)
            FileStorageHelper.assertCanonicalChild(targetParent, tempExportFile)
            document.save(tempExportFile)
            document.close()
            document = null
            val ready = tempExportFile
            tempExportFile = null
            ready
        } finally {
            runCatching { document?.close() }
            withContext(NonCancellable + defaultDispatcher) {
                fallbackScratchCleanup?.invoke()
            }
            tempExportFile?.delete()
        }
    }

    private fun isUnlockedForModification(document: PDDocument, password: String?): Boolean {
        val accessPermission = document.currentAccessPermission
        if (password.isNullOrEmpty() && document.isEncrypted) {
            return accessPermission?.canModify() == true
        }
        return accessPermission?.canModify() ?: true
    }

    private fun resolveWorkingFile(
        sourcePdfFile: File?,
        sourceUri: Uri?,
        prefix: String
    ): Pair<File?, Boolean> {
        if (sourcePdfFile != null && sourcePdfFile.exists() && sourcePdfFile.length() > 0L) {
            return sourcePdfFile to false
        }
        if (sourceUri != null && fileStorageHelper != null) {
            val copied = fileStorageHelper.copyUriToTempFile(sourceUri, prefix = prefix)
            return copied to true
        }
        return null to false
    }

    private fun loadDocument(
        file: File,
        password: String?,
        onFallbackScratch: (cleanup: () -> Unit) -> Unit = {}
    ): PDDocument {
        val memorySetting: MemoryUsageSetting
        var localCleanup: (() -> Unit)? = null
        val injectedSetting = fileStorageHelper?.newPdfBoxMemorySetting()
        if (injectedSetting != null) {
            memorySetting = injectedSetting
        } else {
            val baseDir = file.absoluteFile.parentFile?.takeIf { it.exists() && it.isDirectory }
                ?: File(System.getProperty("java.io.tmpdir") ?: ".")
            val scratchRoot = File(baseDir, "pdfbox_scratch")
            val scratchRootExisted = scratchRoot.exists()
            val opDir = FileStorageHelper.createIsolatedPdfBoxScratchDirUnder(scratchRoot)
            val cleanup: () -> Unit = {
                FileStorageHelper.deleteIsolatedPdfBoxScratchDir(scratchRoot, opDir)
                if (!scratchRootExisted && scratchRoot.listFiles().isNullOrEmpty()) {
                    runCatching { scratchRoot.delete() }
                }
            }
            localCleanup = cleanup
            onFallbackScratch(cleanup)
            memorySetting = MemoryUsageSetting.setupTempFileOnly().setTempDir(opDir)
        }
        return try {
            if (!password.isNullOrEmpty()) {
                try {
                    PDDocument.load(file, password, memorySetting)
                } catch (_: InvalidPasswordException) {
                    PDDocument.load(file, memorySetting)
                }
            } else {
                PDDocument.load(file, memorySetting)
            }
        } catch (t: Throwable) {
            localCleanup?.invoke()
            onFallbackScratch {}
            throw t
        }
    }

    private fun isFormXObjectShared(document: PDDocument, targetStream: COSStream): Boolean {
        var resourceBindings = 0
        var doInvocations = 0
        val visitedForms = Collections.newSetFromMap(IdentityHashMap<COSStream, Boolean>())

        fun scanContainer(contentStream: PDContentStream, resources: PDResources?) {
            if (resources == null) return
            val matchingNames = mutableSetOf<String>()
            val xObjectNames = runCatching { resources.xObjectNames }.getOrNull() ?: return
            for (name in xObjectNames) {
                val xObj = runCatching { resources.getXObject(name) }.getOrNull() as? PDFormXObject
                    ?: continue
                val childStream = xObj.cosObject
                if (childStream === targetStream) {
                    resourceBindings++
                    matchingNames.add(name.name)
                    if (resourceBindings > 1) return
                }
            }

            if (matchingNames.isNotEmpty()) {
                val tokens = runCatching { parseTokensBounded(contentStream, MAX_STREAM_TOKENS) }
                    .getOrNull()
                if (tokens != null) {
                    var lastOperandName: String? = null
                    for (token in tokens) {
                        when (token) {
                            is COSName -> lastOperandName = token.name
                            is Operator -> {
                                if (token.name == OP_INVOKE_XOBJECT && lastOperandName in matchingNames) {
                                    doInvocations++
                                    if (doInvocations > 1) return
                                }
                                lastOperandName = null
                            }

                            else -> lastOperandName = null
                        }
                    }
                }
            }

            for (name in xObjectNames) {
                val xObj = runCatching { resources.getXObject(name) }.getOrNull() as? PDFormXObject
                    ?: continue
                val childStream = xObj.cosObject
                if (childStream === targetStream) continue
                if (visitedForms.add(childStream)) {
                    scanContainer(xObj, xObj.resources)
                    if (resourceBindings > 1 || doInvocations > 1) return
                }
            }
        }

        for (page in document.pages) {
            scanContainer(page, page.resources)
            if (resourceBindings > 1 || doInvocations > 1) {
                return true
            }
        }
        return false
    }

    private fun copyTempToDestination(sourceTemp: File, destination: File) {
        if (sourceTemp.canonicalPath == destination.canonicalPath) return
        if (sourceTemp.renameTo(destination)) return

        val parentDir = destination.absoluteFile.parentFile
            ?: throw IOException("Invalid destination directory.")
        if (!parentDir.exists() && !parentDir.mkdirs()) {
            throw IOException("Unable to create destination directory.")
        }

        // Stage a copy inside destination's directory first if cross-device rename failed.
        val stagedInTargetDir = if (sourceTemp.absoluteFile.parentFile?.canonicalPath == parentDir.canonicalPath) {
            sourceTemp
        } else {
            val staged = File.createTempFile("direct_edit_stage_", ".pdf", parentDir)
            FileStorageHelper.assertCanonicalChild(parentDir, staged)
            try {
                sourceTemp.inputStream().buffered().use { input ->
                    staged.outputStream().buffered().use { output ->
                        input.copyTo(output, DEFAULT_BUFFER_SIZE)
                        output.flush()
                    }
                }
                if (staged.length() != sourceTemp.length() || staged.length() <= 0L) {
                    throw IOException("Staged PDF replacement was incomplete.")
                }
                staged
            } catch (t: Throwable) {
                runCatching { staged.delete() }
                throw t
            }
        }

        val backup = if (destination.exists()) {
            File(parentDir, "direct_edit_bak_${UUID.randomUUID()}.pdf").also { bak ->
                FileStorageHelper.assertCanonicalChild(parentDir, bak)
                if (!destination.renameTo(bak)) {
                    if (stagedInTargetDir !== sourceTemp) {
                        runCatching { stagedInTargetDir.delete() }
                    }
                    throw IOException("Unable to safely replace destination file.")
                }
            }
        } else {
            null
        }

        if (stagedInTargetDir.renameTo(destination)) {
            if (backup != null) {
                runCatching { backup.delete() }
            }
            if (stagedInTargetDir !== sourceTemp) {
                runCatching { sourceTemp.delete() }
            }
            return
        }

        // Restore original backup cleanly before propagating failure.
        if (backup != null) {
            runCatching { backup.renameTo(destination) }
        }
        if (stagedInTargetDir !== sourceTemp) {
            runCatching { stagedInTargetDir.delete() }
        }
        throw IOException("Unable to atomically replace destination file.")
    }

    /**
     * Subclasses [PDFTextStripper] to reuse PDFBox's text matrix, CTM, font, and display-adjusted
     * coordinates while indexing top-level page operators AND Form XObject streams under strict
     * depth, cycle, and operator-count guards.
     */
    private class SpanExtractingStripper(
        private val pageIndex: Int
    ) : PDFTextStripper() {
        val collectedRuns = mutableListOf<RawTextRun>()
        var hasImages: Boolean = false
            private set
        var hasUnsupportedNestedText: Boolean = false
            private set
        var hitSecurityGuard: Boolean = false
            private set

        private val frameStack = ArrayDeque<StreamFrame>().apply {
            addLast(StreamFrame(streamPath = emptyList()))
        }
        private val activeFormStreams: MutableSet<COSStream> =
            Collections.newSetFromMap(IdentityHashMap())
        private var unsupportedNestedDepth: Int = 0
        private var operatorDispatchDepth: Int = 0
        private var totalOperatorCount: Int = 0
        private var totalFormVisits: Int = 0
        private var activePositions: MutableList<TextPosition>? = null
        private var pendingFormResourceName: String? = null
        private var nextTextObjectId: Int = 1

        private fun currentFrame(): StreamFrame = frameStack.last()

        override fun processChildStream(contentStream: PDContentStream, page: PDPage) {
            unsupportedNestedDepth++
            try {
                super.processChildStream(contentStream, page)
            } finally {
                unsupportedNestedDepth--
            }
        }

        override fun showForm(form: PDFormXObject) {
            withEditableFormFrame(form) {
                super.showForm(form)
            }
        }

        override fun showTransparencyGroup(form: PDTransparencyGroup) {
            withEditableFormFrame(form) {
                super.showTransparencyGroup(form)
            }
        }

        private fun withEditableFormFrame(form: PDFormXObject, invoke: () -> Unit) {
            val formCosStream = form.cosObject
            val parent = currentFrame()
            val resourceName = pendingFormResourceName

            if (resourceName.isNullOrBlank()) {
                // Invoked outside a named Do operator; treat safely as non-editable nested content.
                unsupportedNestedDepth++
                try {
                    invoke()
                } finally {
                    unsupportedNestedDepth--
                }
                return
            }

            val totalFormVisitsLimit = MAX_XOBJECT_VISITS
            if (formCosStream in activeFormStreams ||
                parent.streamPath.size >= MAX_XOBJECT_DEPTH ||
                totalFormVisits >= totalFormVisitsLimit
            ) {
                hitSecurityGuard = true
                return
            }

            totalFormVisits++
            activeFormStreams.add(formCosStream)
            val prevDispatchDepth = operatorDispatchDepth
            operatorDispatchDepth = 0
            val childFrame = StreamFrame(
                streamPath = parent.streamPath + resourceName,
                currentFontState = parent.currentFontState,
                horizontalScaling = parent.horizontalScaling,
                charSpacing = parent.charSpacing,
                wordSpacing = parent.wordSpacing,
                colorSignature = parent.colorSignature,
                textObjectId = 0,
                hadInterveningNonMoveOp = true
            )
            frameStack.addLast(childFrame)
            try {
                invoke()
            } finally {
                frameStack.removeLast()
                activeFormStreams.remove(formCosStream)
                operatorDispatchDepth = prevDispatchDepth
            }
        }

        override fun processSoftMask(group: PDTransparencyGroup) {
            unsupportedNestedDepth++
            try {
                super.processSoftMask(group)
            } finally {
                unsupportedNestedDepth--
            }
        }

        override fun processType3Stream(charProc: PDType3CharProc, textRenderingMatrix: Matrix) {
            unsupportedNestedDepth++
            try {
                super.processType3Stream(charProc, textRenderingMatrix)
            } finally {
                unsupportedNestedDepth--
            }
        }

        override fun processAnnotation(annotation: PDAnnotation, appearance: PDAppearanceStream) {
            unsupportedNestedDepth++
            try {
                super.processAnnotation(annotation, appearance)
            } finally {
                unsupportedNestedDepth--
            }
        }

        override fun processTextPosition(text: TextPosition) {
            val positions = activePositions
            if (positions != null && unsupportedNestedDepth == 0) {
                positions.add(text)
            } else if (unsupportedNestedDepth > 0 && !text.unicode.isNullOrBlank()) {
                hasUnsupportedNestedText = true
            }
            super.processTextPosition(text)
        }

        override fun processOperator(operator: Operator, operands: List<COSBase>?) {
            val isDirectStreamOperator = unsupportedNestedDepth == 0 && operatorDispatchDepth == 0
            operatorDispatchDepth++
            try {
                val opName = operator.name

                if (opName == OP_INLINE_IMAGE) {
                    hasImages = true
                } else if (opName == OP_INVOKE_XOBJECT) {
                    val xObjectName = operands?.getOrNull(0) as? COSName
                    if (xObjectName != null &&
                        runCatching { resources?.isImageXObject(xObjectName) == true }.getOrDefault(false)
                    ) {
                        hasImages = true
                    }
                }

                if (isDirectStreamOperator) {
                    totalOperatorCount++
                    if (totalOperatorCount > MAX_STREAM_TOKENS) {
                        hitSecurityGuard = true
                        throw StreamLimitExceededException()
                    }

                    val frame = currentFrame()
                    val opIndex = frame.operatorIndex++

                    updateFrameState(frame, opName, operands)

                    if (opName == OP_INVOKE_XOBJECT) {
                        val xObjName = (operands?.getOrNull(0) as? COSName)?.name
                        val previousPending = pendingFormResourceName
                        pendingFormResourceName = xObjName
                        frame.hadInterveningNonMoveOp = true
                        try {
                            super.processOperator(operator, operands)
                        } finally {
                            pendingFormResourceName = previousPending
                        }
                        return
                    }

                    if (opName in TEXT_SHOW_OPERATORS) {
                        val positions = ArrayList<TextPosition>()
                        activePositions = positions
                        val fontStateSnapshot = frame.currentFontState
                        val horizontalScalingSnapshot = frame.horizontalScaling
                        val colorSnapshot = frame.colorSignature
                        val textObjectSnapshot = frame.textObjectId
                        val interveningSnapshot = frame.hadInterveningNonMoveOp
                        val tmSnapshot = textMatrix?.clone()
                        val ctmSnapshot = graphicsState?.currentTransformationMatrix?.clone()
                        try {
                            super.processOperator(operator, operands)
                        } finally {
                            activePositions = null
                        }
                        frame.hadInterveningNonMoveOp = false
                        if (positions.isNotEmpty()) {
                            buildRawTextRun(
                                operatorIndex = opIndex,
                                operatorName = opName,
                                positions = positions,
                                streamPath = frame.streamPath,
                                fontState = fontStateSnapshot,
                                horizontalScaling = horizontalScalingSnapshot,
                                colorSignature = colorSnapshot,
                                textObjectId = textObjectSnapshot,
                                hadInterveningNonMoveOp = interveningSnapshot,
                                textMatrix = tmSnapshot,
                                ctm = ctmSnapshot
                            )?.let(collectedRuns::add)
                        }
                        return
                    }

                    if (opName !in MERGE_ALLOWED_INTERVENING_OPS) {
                        frame.hadInterveningNonMoveOp = true
                    }
                }

                super.processOperator(operator, operands)
            } finally {
                operatorDispatchDepth--
            }
        }

        private fun updateFrameState(frame: StreamFrame, opName: String, operands: List<COSBase>?) {
            when (opName) {
                OP_SAVE_STATE -> {
                    frame.graphicsStateStack.addLast(
                        SavedGraphicsState(
                            fontState = frame.currentFontState,
                            horizontalScaling = frame.horizontalScaling,
                            charSpacing = frame.charSpacing,
                            wordSpacing = frame.wordSpacing,
                            colorSignature = frame.colorSignature
                        )
                    )
                }

                OP_RESTORE_STATE -> {
                    if (frame.graphicsStateStack.isNotEmpty()) {
                        val restored = frame.graphicsStateStack.removeLast()
                        frame.currentFontState = restored.fontState
                        frame.horizontalScaling = restored.horizontalScaling
                        frame.charSpacing = restored.charSpacing
                        frame.wordSpacing = restored.wordSpacing
                        frame.colorSignature = restored.colorSignature
                    }
                }

                OP_BEGIN_TEXT -> {
                    frame.textObjectId = nextTextObjectId++
                    frame.hadInterveningNonMoveOp = true
                }

                OP_END_TEXT -> {
                    frame.textObjectId = 0
                    frame.hadInterveningNonMoveOp = true
                }

                OP_SET_FONT -> {
                    val fontName = (operands?.getOrNull(0) as? COSName)?.name
                    val fontSize = (operands?.getOrNull(1) as? COSNumber)?.floatValue()
                    if (fontName != null && fontSize != null && fontSize.isFinite()) {
                        frame.currentFontState = FontResourceState(
                            resourceName = fontName,
                            rawFontSize = fontSize
                        )
                    }
                }

                OP_SET_HORIZONTAL_SCALING -> {
                    val tz = (operands?.getOrNull(0) as? COSNumber)?.floatValue()
                    if (tz != null && tz.isFinite() && tz > 0f) {
                        frame.horizontalScaling = tz
                    }
                }

                OP_SET_CHAR_SPACING -> {
                    val tc = (operands?.getOrNull(0) as? COSNumber)?.floatValue()
                    if (tc != null && tc.isFinite()) {
                        frame.charSpacing = tc
                    }
                }

                OP_SET_WORD_SPACING -> {
                    val tw = (operands?.getOrNull(0) as? COSNumber)?.floatValue()
                    if (tw != null && tw.isFinite()) {
                        frame.wordSpacing = tw
                    }
                }

                in COLOR_STATE_OPERATORS -> {
                    val nums = operands?.joinToString(",") { token ->
                        when (token) {
                            is COSNumber -> "%.3f".format(token.floatValue())
                            is COSName -> token.name
                            else -> token.javaClass.simpleName
                        }
                    }.orEmpty()
                    frame.colorSignature = "$opName:$nums"
                }
            }
        }
    }

    private class StreamLimitExceededException : RuntimeException()

    private class StreamFrame(
        val streamPath: List<String>,
        var operatorIndex: Int = 0,
        var currentFontState: FontResourceState? = null,
        var horizontalScaling: Float = 100f,
        var charSpacing: Float = 0f,
        var wordSpacing: Float = 0f,
        var colorSignature: String = "default",
        var textObjectId: Int = 0,
        var hadInterveningNonMoveOp: Boolean = true,
        val graphicsStateStack: ArrayDeque<SavedGraphicsState> = ArrayDeque()
    )

    private data class SavedGraphicsState(
        val fontState: FontResourceState?,
        val horizontalScaling: Float,
        val charSpacing: Float,
        val wordSpacing: Float,
        val colorSignature: String
    )

    private data class FontResourceState(
        val resourceName: String,
        val rawFontSize: Float
    )

    private data class TextStreamState(
        val fontState: FontResourceState? = null,
        val horizontalScaling: Float = 100f,
        val charSpacing: Float = 0f,
        val wordSpacing: Float = 0f
    )

    private data class RawTextRun(
        val operatorIndex: Int,
        val operatorName: String,
        val positions: List<TextPosition>,
        val streamPath: List<String>,
        val fontName: String,
        val fontResourceName: String?,
        val fontSize: Float,
        val horizontalScaling: Float,
        val colorSignature: String,
        val textObjectId: Int,
        val hadInterveningNonMoveOp: Boolean,
        val dirX: Float,
        val dirY: Float,
        val baselineY: Float,
        val textScaleX: Float,
        val ctmScaleX: Float
    )

    private data class ExtractedSpanDetail(
        val span: EditableTextSpan,
        val baselineY: Float,
        val isHorizontalLtr: Boolean,
        val textScaleX: Float,
        val ctmScaleX: Float
    )

    private data class InternalPageAnalysis(
        val analysis: PageEditabilityAnalysis,
        val spanDetailsById: Map<String, ExtractedSpanDetail>
    )

    private data class ReflowPlan(
        val shiftRightUserSpace: Float,
        val targetTzPct: Float,
        val nextSpanOperatorIndex: Int?
    )

    private sealed interface TargetStreamContext {
        val contentStream: PDContentStream
        val resources: PDResources?
        val boundsBox: PDRectangle
        fun getOrCreateResources(): PDResources
        fun writeTokens(document: PDDocument, tokens: List<Any>)

        class PageStream(private val page: PDPage) : TargetStreamContext {
            override val contentStream: PDContentStream get() = page
            override val resources: PDResources? get() = page.resources
            override val boundsBox: PDRectangle get() = page.cropBox ?: page.mediaBox

            override fun getOrCreateResources(): PDResources {
                return page.resources ?: PDResources().also { page.resources = it }
            }

            override fun writeTokens(document: PDDocument, tokens: List<Any>) {
                val newStream = PDStream(document)
                newStream.createOutputStream(COSName.FLATE_DECODE).use { out ->
                    ContentStreamWriter(out).writeTokens(tokens)
                }
                page.setContents(newStream)
            }
        }

        class FormStream(
            val form: PDFormXObject,
            private val page: PDPage
        ) : TargetStreamContext {
            override val contentStream: PDContentStream get() = form
            override val resources: PDResources? get() = form.resources
            override val boundsBox: PDRectangle
                get() {
                    val bbox = form.bBox
                    return if (bbox != null && bbox.width > 1f && bbox.height > 1f) {
                        bbox
                    } else {
                        page.cropBox ?: page.mediaBox
                    }
                }

            override fun getOrCreateResources(): PDResources {
                return form.resources ?: PDResources().also { form.resources = it }
            }

            override fun writeTokens(document: PDDocument, tokens: List<Any>) {
                form.cosObject.createOutputStream(COSName.FLATE_DECODE).use { out ->
                    ContentStreamWriter(out).writeTokens(tokens)
                }
            }
        }
    }

    private sealed interface EncodingDecision {
        val encodedBytes: ByteArray
        val forceHex: Boolean

        data class Original(
            override val encodedBytes: ByteArray,
            override val forceHex: Boolean
        ) : EncodingDecision

        data class Fallback(
            override val encodedBytes: ByteArray,
            val fallbackFont: PDFont,
            val fallbackFontName: String,
            val fallbackResourceName: COSName,
            override val forceHex: Boolean,
            val reason: String
        ) : EncodingDecision

        data class Unsupported(val reason: String) : EncodingDecision {
            override val encodedBytes: ByteArray = ByteArray(0)
            override val forceHex: Boolean = false
        }
    }

    private sealed interface EditOutcome {
        data object Replaced : EditOutcome
        data class ReplacedWithFallback(
            val fallbackFontName: String,
            val reason: String
        ) : EditOutcome

        data class Failure(val result: DirectTextEditResult) : EditOutcome
    }

    private object NoOpWriter : Writer() {
        override fun write(cbuf: CharArray, off: Int, len: Int) = Unit
        override fun flush() = Unit
        override fun close() = Unit
    }

    companion object {
        const val MAX_XOBJECT_DEPTH = 5
        const val MAX_STREAM_TOKENS = 100_000
        const val MAX_XOBJECT_VISITS = 256
        const val MIN_HORIZONTAL_SCALING_PCT = 80f

        private const val MIN_SPAN_GAP_PT = 4f
        private const val DEFAULT_RIGHT_MARGIN_PT = 18f
        private const val MIN_EDGE_MARGIN_PT = 4f

        private const val OP_SAVE_STATE = "q"
        private const val OP_RESTORE_STATE = "Q"
        private const val OP_BEGIN_TEXT = "BT"
        private const val OP_END_TEXT = "ET"
        private const val OP_SET_FONT = "Tf"
        private const val OP_SET_HORIZONTAL_SCALING = "Tz"
        private const val OP_SET_CHAR_SPACING = "Tc"
        private const val OP_SET_WORD_SPACING = "Tw"
        private const val OP_MOVE_TEXT = "Td"
        private const val OP_MOVE_TEXT_SET_LEADING = "TD"
        private const val OP_SET_TEXT_MATRIX = "Tm"
        private const val OP_SHOW_TEXT = "Tj"
        private const val OP_SHOW_TEXT_ADJUSTED = "TJ"
        private const val OP_NEXT_LINE_SHOW_TEXT = "'"
        private const val OP_SET_SPACING_SHOW_TEXT = "\""
        private const val OP_INLINE_IMAGE = "BI"
        private const val OP_INVOKE_XOBJECT = "Do"

        private val TEXT_SHOW_OPERATORS = setOf(
            OP_SHOW_TEXT,
            OP_SHOW_TEXT_ADJUSTED,
            OP_NEXT_LINE_SHOW_TEXT,
            OP_SET_SPACING_SHOW_TEXT
        )
        private val MERGEABLE_TEXT_OPERATORS = setOf(OP_SHOW_TEXT, OP_SHOW_TEXT_ADJUSTED)
        private val MERGE_ALLOWED_INTERVENING_OPS = setOf(
            OP_MOVE_TEXT,
            OP_MOVE_TEXT_SET_LEADING,
            OP_SET_TEXT_MATRIX,
            OP_SET_CHAR_SPACING,
            OP_SET_WORD_SPACING
        )
        private val REFLOW_POSITION_OPERATORS = setOf(
            OP_MOVE_TEXT,
            OP_MOVE_TEXT_SET_LEADING,
            OP_SET_TEXT_MATRIX
        )
        private val COLOR_STATE_OPERATORS = setOf(
            "g", "G", "rg", "RG", "k", "K", "sc", "SC", "scn", "SCN", "cs", "CS"
        )

        private const val FALLBACK_FONT_PREFIX = "OmniFB_"
        private const val DEFAULT_FALLBACK_FONT_SIZE = 12f
        private const val LOCKED_PDF_ERROR =
            "This PDF is password-protected or restricts modification."
        private const val SCANNED_PAGE_REASON =
            "This page contains no editable vector text."
        private const val NESTED_TEXT_REASON =
            "This page's text is inside unsupported nested streams or annotations."
        private const val SHARED_FORM_XOBJECT_REASON =
            "This text is inside a shared template/header and cannot be edited in place."
        private const val RECURSION_GUARD_REASON =
            "This page contains deeply nested or cyclic Form XObjects."
        private const val STREAM_LIMIT_REASON =
            "This page exceeds the safe content-stream complexity limit."
        private const val UNSUPPORTED_PAGE_REASON =
            "This page cannot be edited directly."
        private const val DEFAULT_FALLBACK_REASON =
            "Switched to a fallback font for this edited text run."

        private val SUBSET_PREFIX_REGEX = Regex("^[A-Z]{6}\\+.*")

        private val ANDROID_DEVANAGARI_FONT_PATHS = listOf(
            "/system/fonts/NotoSansDevanagari-Regular.ttf",
            "/system/fonts/NotoSansDevanagariUI-Regular.ttf",
            "/system/fonts/NotoSerifDevanagari-Regular.ttf"
        )
        private val ANDROID_LATIN_BOLD_FONT_PATHS = listOf(
            "/system/fonts/Roboto-Bold.ttf",
            "/system/fonts/NotoSans-Bold.ttf"
        )
        private val ANDROID_LATIN_ITALIC_FONT_PATHS = listOf(
            "/system/fonts/Roboto-Italic.ttf",
            "/system/fonts/NotoSans-Italic.ttf"
        )
        private val ANDROID_LATIN_REGULAR_FONT_PATHS = listOf(
            "/system/fonts/Roboto-Regular.ttf",
            "/system/fonts/NotoSans-Regular.ttf",
            "/system/fonts/NotoSansSymbols-Regular.ttf",
            "/system/fonts/NotoSansSymbols2-Regular.ttf",
            "/system/fonts/DroidSans.ttf"
        )

        internal fun buildSpanId(
            pageIndex: Int,
            streamOperatorIndex: Int,
            streamPath: List<String> = emptyList()
        ): String {
            return if (streamPath.isEmpty()) {
                "p${pageIndex}_op${streamOperatorIndex}"
            } else {
                "p${pageIndex}_xobj_${streamPath.joinToString(".")}_op${streamOperatorIndex}"
            }
        }

        internal fun isSubsetFontName(fontName: String?): Boolean {
            return !fontName.isNullOrBlank() && SUBSET_PREFIX_REGEX.matches(fontName)
        }

        internal fun isSubsetFont(font: PDFont): Boolean {
            return isSubsetFontName(font.name) ||
                isSubsetFontName(font.fontDescriptor?.fontName)
        }

        internal fun containsDevanagari(text: String): Boolean {
            var i = 0
            while (i < text.length) {
                val cp = text.codePointAt(i)
                if (cp in 0x0900..0x097F) return true
                i += Character.charCount(cp)
            }
            return false
        }

        internal fun resolveSystemFontCandidates(
            newText: String,
            fallbackHintFontName: String?,
            injectedCandidates: List<File>? = null
        ): List<File> {
            val prefersDevanagari = containsDevanagari(newText)
            val normalizedHint = fallbackHintFontName.orEmpty().lowercase()
            val isBold = "bold" in normalizedHint || "black" in normalizedHint || "heavy" in normalizedHint
            val isItalic = "italic" in normalizedHint || "oblique" in normalizedHint

            if (injectedCandidates != null) {
                if (!prefersDevanagari) return injectedCandidates
                val (devanagariFirst, rest) = injectedCandidates.partition {
                    it.name.contains("devanagari", ignoreCase = true)
                }
                return devanagariFirst + rest
            }

            val orderedPaths = buildList {
                if (prefersDevanagari) {
                    addAll(ANDROID_DEVANAGARI_FONT_PATHS)
                }
                if (isBold) addAll(ANDROID_LATIN_BOLD_FONT_PATHS)
                if (isItalic) addAll(ANDROID_LATIN_ITALIC_FONT_PATHS)
                addAll(ANDROID_LATIN_REGULAR_FONT_PATHS)
                if (!prefersDevanagari) {
                    addAll(ANDROID_DEVANAGARI_FONT_PATHS)
                }
            }
            return orderedPaths.distinct().map(::File)
        }

        private fun isSafeReadableFontFile(file: File): Boolean {
            val path = file.path
            if (path.contains("..")) return false
            val lower = file.name.lowercase()
            if (!lower.endsWith(".ttf") && !lower.endsWith(".otf")) return false
            return runCatching { file.exists() && file.isFile && file.canRead() }.getOrDefault(false)
        }

        private fun subsetPendingFonts(fonts: Set<PDFont>) {
            for (font in fonts) {
                if (runCatching { font.willBeSubset() }.getOrDefault(false)) {
                    runCatching { font.subset() }
                }
            }
        }

        private fun addCodePointsToSubset(font: PDFont, text: String) {
            if (!runCatching { font.willBeSubset() }.getOrDefault(false)) return
            var index = 0
            while (index < text.length) {
                val cp = text.codePointAt(index)
                runCatching { font.addToSubset(cp) }
                index += Character.charCount(cp)
            }
        }

        private fun ttfCoversAllCodePoints(ttf: TrueTypeFont, text: String): Boolean {
            val cmap = runCatching { ttf.unicodeCmapLookup }.getOrNull() ?: return false
            var index = 0
            while (index < text.length) {
                val cp = text.codePointAt(index)
                index += Character.charCount(cp)
                if (cmap.getGlyphId(cp) == 0) {
                    return false
                }
            }
            return true
        }

        internal fun selectFallbackType1Font(originalFontName: String?): PDType1Font {
            val normalized = originalFontName.orEmpty().lowercase()
            val isBold = "bold" in normalized || "black" in normalized || "heavy" in normalized || "semibold" in normalized
            val isItalic = "italic" in normalized || "oblique" in normalized || "slant" in normalized

            return when {
                "courier" in normalized || "mono" in normalized || "consolas" in normalized -> when {
                    isBold && isItalic -> PDType1Font.COURIER_BOLD_OBLIQUE
                    isBold -> PDType1Font.COURIER_BOLD
                    isItalic -> PDType1Font.COURIER_OBLIQUE
                    else -> PDType1Font.COURIER
                }

                "times" in normalized || "serif" in normalized || "georgia" in normalized || "garamond" in normalized -> when {
                    isBold && isItalic -> PDType1Font.TIMES_BOLD_ITALIC
                    isBold -> PDType1Font.TIMES_BOLD
                    isItalic -> PDType1Font.TIMES_ITALIC
                    else -> PDType1Font.TIMES_ROMAN
                }

                else -> when {
                    isBold && isItalic -> PDType1Font.HELVETICA_BOLD_OBLIQUE
                    isBold -> PDType1Font.HELVETICA_BOLD
                    isItalic -> PDType1Font.HELVETICA_OBLIQUE
                    else -> PDType1Font.HELVETICA
                }
            }
        }

        /**
         * Verifies that [font] can encode every Unicode code point in [text] into valid bytes
         * backed by an actual glyph outline (catching subsetted fonts whose encoding table still
         * lists unused glyphs) and round-trips via `toUnicode` when applicable.
         */
        internal fun tryEncodeWithFont(font: PDFont, text: String): ByteArray? {
            if (text.isEmpty()) return ByteArray(0)
            if (font.isDamaged) return null

            val isSubset = isSubsetFont(font)
            val checkToUnicode = isSubset || font.isEmbedded || font is PDType0Font
            val out = ByteArrayOutputStream(text.length * 2)

            var index = 0
            while (index < text.length) {
                val codePoint = text.codePointAt(index)
                val chStr = String(Character.toChars(codePoint))
                index += Character.charCount(codePoint)

                val encoded = try {
                    font.encode(chStr)
                } catch (_: Throwable) {
                    return null
                }
                if (encoded.isEmpty()) return null

                val code = try {
                    font.readCode(ByteArrayInputStream(encoded))
                } catch (_: Throwable) {
                    return null
                }

                when (font) {
                    is PDType0Font -> {
                        val hasGlyph = runCatching { font.hasGlyph(code) }.getOrDefault(false)
                        if (!hasGlyph) return null
                        if (isSubset || font.descendantFont is PDCIDFontType2) {
                            val gid = runCatching { font.codeToGID(code) }.getOrDefault(0)
                            if (gid == 0) return null
                        }
                    }

                    is PDSimpleFont -> {
                        val glyphName = runCatching { font.encoding?.getName(code) }.getOrNull()
                        if (glyphName.isNullOrEmpty() || glyphName == ".notdef") return null
                        if (isSubset || font.isEmbedded) {
                            val hasGlyph = runCatching { font.hasGlyph(glyphName) }.getOrDefault(false)
                            if (!hasGlyph) return null
                        }
                    }

                    else -> {
                        if (isSubset) return null
                    }
                }

                if (checkToUnicode) {
                    val decoded = runCatching { font.toUnicode(code) }.getOrNull()
                    if (decoded == null || decoded != chStr) return null
                }

                out.write(encoded)
            }

            return out.toByteArray()
        }

        private fun tryEncodeType0Candidate(font: PDType0Font, text: String): ByteArray? {
            if (text.isEmpty() || font.isDamaged) return null
            val out = ByteArrayOutputStream(text.length * 2)
            var index = 0
            while (index < text.length) {
                val cp = text.codePointAt(index)
                val chStr = String(Character.toChars(cp))
                index += Character.charCount(cp)
                val encoded = runCatching { font.encode(chStr) }.getOrNull() ?: return null
                if (encoded.isEmpty()) return null
                val code = runCatching { font.readCode(ByteArrayInputStream(encoded)) }.getOrNull() ?: return null
                val hasGlyph = runCatching { font.hasGlyph(code) }.getOrDefault(false)
                if (!hasGlyph) return null
                if (font.descendantFont is PDCIDFontType2 &&
                    runCatching { font.codeToGID(code) }.getOrDefault(0) == 0
                ) {
                    return null
                }
                out.write(encoded)
            }
            return out.toByteArray()
        }

        internal fun tryEncodeWithStandardFont(font: PDType1Font, text: String): ByteArray? {
            if (text.isEmpty()) return ByteArray(0)
            return try {
                font.encode(text)
            } catch (_: Throwable) {
                null
            }
        }

        internal fun measureTextWidthUserSpace(
            font: PDFont?,
            text: String,
            rawFontSize: Float,
            horizontalScalingPct: Float,
            charSpacing: Float,
            wordSpacing: Float,
            textScaleX: Float,
            ctmScaleX: Float,
            fallbackEffectiveFontSize: Float
        ): Float {
            if (text.isEmpty()) return 0f
            val hScale = (horizontalScalingPct.takeIf { it.isFinite() && it > 0f } ?: 100f) / 100f
            val effectiveScaleX = (abs(textScaleX * ctmScaleX)).takeIf { it.isFinite() && it > 1e-4f } ?: 1f

            val baseGlyphWidthTextSpace = if (font != null) {
                val rawWidthUnits = runCatching { font.getStringWidth(text) }.getOrNull()
                if (rawWidthUnits != null && rawWidthUnits.isFinite() && rawWidthUnits >= 0f) {
                    val fontSizeUnits = rawFontSize.takeIf { it.isFinite() && it > 0f } ?: fallbackEffectiveFontSize
                    (rawWidthUnits / 1000f) * fontSizeUnits
                } else {
                    fallbackEffectiveFontSize * 0.55f * text.length
                }
            } else {
                fallbackEffectiveFontSize * 0.55f * text.length
            }

            val spaceCount = text.count { it == ' ' }
            val spacingTextSpace = (charSpacing * text.length) + (wordSpacing * spaceCount)
            return ((baseGlyphWidthTextSpace + spacingTextSpace) * hScale * effectiveScaleX).coerceAtLeast(0f)
        }

        private fun computeFallbackRawFontSize(
            activeFont: PDFont?,
            activeFontState: FontResourceState?,
            spanFontSize: Float
        ): Float {
            if (activeFontState != null && activeFontState.rawFontSize.isFinite() && activeFontState.rawFontSize != 0f) {
                val matrixScaleY = if (activeFont is PDType3Font) {
                    runCatching { activeFont.fontMatrix.scaleY }.getOrNull()
                } else {
                    null
                }
                return if (matrixScaleY != null &&
                    matrixScaleY.isFinite() &&
                    matrixScaleY > 0f &&
                    abs(matrixScaleY - 0.001f) > 1e-6f
                ) {
                    activeFontState.rawFontSize * (matrixScaleY / 0.001f)
                } else {
                    activeFontState.rawFontSize
                }
            }
            return spanFontSize.takeIf { it.isFinite() && it > 0f } ?: DEFAULT_FALLBACK_FONT_SIZE
        }

        private fun buildRawTextRun(
            operatorIndex: Int,
            operatorName: String,
            positions: List<TextPosition>,
            streamPath: List<String>,
            fontState: FontResourceState?,
            horizontalScaling: Float,
            colorSignature: String,
            textObjectId: Int,
            hadInterveningNonMoveOp: Boolean,
            textMatrix: Matrix?,
            ctm: Matrix?
        ): RawTextRun? {
            if (positions.isEmpty()) return null
            val firstPos = positions.first()
            val effectiveFontSize = firstPos.fontSizeInPt
                .takeIf { it.isFinite() && it > 0f }
                ?: firstPos.fontSize.takeIf { it.isFinite() && it > 0f }
                ?: firstPos.heightDir.takeIf { it.isFinite() && it > 0f }
                ?: DEFAULT_FALLBACK_FONT_SIZE
            val fontName = runCatching { firstPos.font?.name }.getOrNull()
                ?.takeIf { it.isNotBlank() }
                ?: fontState?.resourceName
                ?: "Unknown"

            val tm = textMatrix ?: firstPos.textMatrix
            val combined = if (ctm != null) Matrix.concatenate(ctm, tm) else tm
            val dirMag = hypot(combined.scaleX.toDouble(), combined.shearY.toDouble()).toFloat()
            val dirX = if (dirMag > 1e-4f) combined.scaleX / dirMag else 1f
            val dirY = if (dirMag > 1e-4f) combined.shearY / dirMag else 0f

            val textScaleX = hypot(tm.scaleX.toDouble(), tm.shearY.toDouble()).toFloat()
                .takeIf { it.isFinite() && it > 1e-4f } ?: 1f
            val ctmScaleX = if (ctm != null) {
                hypot(ctm.scaleX.toDouble(), ctm.shearY.toDouble()).toFloat()
                    .takeIf { it.isFinite() && it > 1e-4f } ?: 1f
            } else {
                1f
            }

            return RawTextRun(
                operatorIndex = operatorIndex,
                operatorName = operatorName,
                positions = positions,
                streamPath = streamPath,
                fontName = fontName,
                fontResourceName = fontState?.resourceName,
                fontSize = effectiveFontSize,
                horizontalScaling = horizontalScaling,
                colorSignature = colorSignature,
                textObjectId = textObjectId,
                hadInterveningNonMoveOp = hadInterveningNonMoveOp,
                dirX = dirX,
                dirY = dirY,
                baselineY = combined.translateY,
                textScaleX = textScaleX,
                ctmScaleX = ctmScaleX
            )
        }

        private fun mergeAdjacentRuns(
            pageIndex: Int,
            rawRuns: List<RawTextRun>
        ): List<ExtractedSpanDetail> {
            if (rawRuns.isEmpty()) return emptyList()

            val groups = ArrayList<MutableList<RawTextRun>>()
            var currentGroup = mutableListOf(rawRuns[0])
            groups.add(currentGroup)

            for (i in 1 until rawRuns.size) {
                val prev = currentGroup.last()
                val curr = rawRuns[i]
                if (canMergeRuns(prev, curr)) {
                    currentGroup.add(curr)
                } else {
                    currentGroup = mutableListOf(curr)
                    groups.add(currentGroup)
                }
            }

            val results = ArrayList<ExtractedSpanDetail>(groups.size)
            val seenIds = HashSet<String>()
            for (group in groups) {
                val detail = buildMergedSpanDetail(pageIndex, group) ?: continue
                if (seenIds.add(detail.span.id)) {
                    results.add(detail)
                }
            }
            return results
        }

        private fun canMergeRuns(prev: RawTextRun, curr: RawTextRun): Boolean {
            if (prev.streamPath != curr.streamPath) return false
            if (prev.textObjectId == 0 || prev.textObjectId != curr.textObjectId) return false
            if (curr.hadInterveningNonMoveOp) return false
            if (prev.operatorName !in MERGEABLE_TEXT_OPERATORS || curr.operatorName !in MERGEABLE_TEXT_OPERATORS) {
                return false
            }
            if (prev.fontResourceName == null || prev.fontResourceName != curr.fontResourceName) return false
            if (prev.fontName != curr.fontName) return false
            if (abs(prev.fontSize - curr.fontSize) > 0.5f) return false
            if (abs(prev.horizontalScaling - curr.horizontalScaling) > 0.5f) return false
            if (prev.colorSignature != curr.colorSignature) return false
            if (abs(prev.dirX - curr.dirX) > 0.05f || abs(prev.dirY - curr.dirY) > 0.05f) return false

            val prevLast = prev.positions.lastOrNull() ?: return false
            val currFirst = curr.positions.firstOrNull() ?: return false
            val maxFontSize = maxOf(prev.fontSize, curr.fontSize, 2f)

            val sameBaseline = abs(currFirst.yDirAdj - prevLast.yDirAdj) <= maxFontSize * 0.35f
            if (!sameBaseline) return false

            val prevEndX = prevLast.xDirAdj + prevLast.widthDirAdj
            val gap = currFirst.xDirAdj - prevEndX
            val spaceWidth = prevLast.widthOfSpace.takeIf { it > 0f } ?: (maxFontSize * 0.28f)
            val spaceThreshold = spaceWidth * 0.85f

            return gap >= -maxFontSize * 0.35f && gap < spaceThreshold
        }

        private fun buildMergedSpanDetail(
            pageIndex: Int,
            group: List<RawTextRun>
        ): ExtractedSpanDetail? {
            val allPositions = ArrayList<TextPosition>()
            for (run in group) {
                allPositions.addAll(run.positions)
            }
            val extractedText = buildSpanText(allPositions)
            if (extractedText.isBlank()) return null

            val firstRun = group.first()
            val lastRun = group.last()
            val effectiveFontSize = firstRun.fontSize
            val pdfBounds = computePdfBounds(allPositions, effectiveFontSize)
            val normalizedBounds = computeNormalizedBounds(allPositions, effectiveFontSize) ?: return null
            val mergedIndices = group.map { it.operatorIndex }
            val isHorizontalLtr = abs(firstRun.dirY) < 0.05f && firstRun.dirX > 0.95f

            val span = EditableTextSpan(
                id = buildSpanId(pageIndex, firstRun.operatorIndex, firstRun.streamPath),
                pageIndex = pageIndex,
                text = extractedText,
                pdfBounds = pdfBounds,
                normalizedBounds = normalizedBounds,
                fontName = firstRun.fontName,
                fontSize = effectiveFontSize,
                streamOperatorIndex = firstRun.operatorIndex,
                operatorName = firstRun.operatorName,
                fontResourceName = firstRun.fontResourceName,
                endStreamOperatorIndex = lastRun.operatorIndex,
                mergedOperatorIndices = mergedIndices,
                streamPath = firstRun.streamPath,
                horizontalScaling = firstRun.horizontalScaling
            )
            return ExtractedSpanDetail(
                span = span,
                baselineY = firstRun.baselineY,
                isHorizontalLtr = isHorizontalLtr,
                textScaleX = firstRun.textScaleX,
                ctmScaleX = firstRun.ctmScaleX
            )
        }

        private fun buildSpanText(positions: List<TextPosition>): String {
            val builder = StringBuilder(positions.size)
            var previous: TextPosition? = null
            for (pos in positions) {
                val unicode = pos.unicode ?: continue
                if (previous != null && shouldInsertImplicitSpace(previous, pos)) {
                    if (builder.isNotEmpty() && !builder.last().isWhitespace() && !unicode.startsWith(' ')) {
                        builder.append(' ')
                    }
                }
                builder.append(unicode)
                previous = pos
            }
            return builder.toString()
        }

        private fun shouldInsertImplicitSpace(prev: TextPosition, current: TextPosition): Boolean {
            val prevEnd = prev.xDirAdj + prev.widthDirAdj
            val gap = current.xDirAdj - prevEnd
            val sameLine = abs(current.yDirAdj - prev.yDirAdj) <= maxOf(prev.heightDir, current.heightDir, 2f) * 0.6f
            if (!sameLine) return false
            val spaceWidth = prev.widthOfSpace.takeIf { it > 0f }
                ?: (prev.fontSizeInPt.coerceAtLeast(1f) * 0.28f)
            return gap > spaceWidth * 0.45f
        }

        private fun computePdfBounds(positions: List<TextPosition>, fallbackFontSize: Float): PdfRect {
            var minX = Float.POSITIVE_INFINITY
            var minY = Float.POSITIVE_INFINITY
            var maxX = Float.NEGATIVE_INFINITY
            var maxY = Float.NEGATIVE_INFINITY

            for (pos in positions) {
                val matrix = pos.textMatrix
                val x0 = matrix.translateX
                val y0 = matrix.translateY

                val dirMag = hypot(matrix.scaleX.toDouble(), matrix.shearY.toDouble()).toFloat()
                val dirX = if (dirMag > 1e-4f) matrix.scaleX / dirMag else 1f
                val dirY = if (dirMag > 1e-4f) matrix.shearY / dirMag else 0f
                val perpX = -dirY
                val perpY = dirX

                val advance = pos.width.takeIf { it.isFinite() && it > 0f }
                    ?: pos.widthDirAdj.coerceAtLeast(0f)
                val fontSize = pos.fontSizeInPt.takeIf { it.isFinite() && it > 0f } ?: fallbackFontSize
                val ascent = pos.heightDir.coerceAtLeast(fontSize * 0.72f)
                val descent = fontSize * 0.22f

                val cornersX = floatArrayOf(
                    x0 - perpX * descent,
                    x0 + perpX * ascent,
                    x0 + dirX * advance - perpX * descent,
                    x0 + dirX * advance + perpX * ascent
                )
                val cornersY = floatArrayOf(
                    y0 - perpY * descent,
                    y0 + perpY * ascent,
                    y0 + dirY * advance - perpY * descent,
                    y0 + dirY * advance + perpY * ascent
                )
                for (i in 0 until 4) {
                    if (cornersX[i] < minX) minX = cornersX[i]
                    if (cornersX[i] > maxX) maxX = cornersX[i]
                    if (cornersY[i] < minY) minY = cornersY[i]
                    if (cornersY[i] > maxY) maxY = cornersY[i]
                }
            }

            if (!minX.isFinite() || !minY.isFinite() || !maxX.isFinite() || !maxY.isFinite()) {
                return PdfRect(0f, 0f, 0f, 0f)
            }
            return PdfRect(left = minX, bottom = minY, right = maxX, top = maxY)
        }

        private fun computeNormalizedBounds(
            positions: List<TextPosition>,
            fallbackFontSize: Float
        ): NormalizedRect? {
            var minLeft = Float.POSITIVE_INFINITY
            var minTop = Float.POSITIVE_INFINITY
            var maxRight = Float.NEGATIVE_INFINITY
            var maxBottom = Float.NEGATIVE_INFINITY

            for (pos in positions) {
                val pageW = pos.pageWidth
                val pageH = pos.pageHeight
                if (pageW <= 0f || pageH <= 0f) continue

                val glyphW = pos.widthDirAdj.coerceAtLeast(0f)
                val glyphH = pos.heightDir.coerceAtLeast(fallbackFontSize * 0.65f).coerceAtLeast(4f)
                val left = (pos.xDirAdj / pageW).coerceIn(0f, 1f)
                val right = ((pos.xDirAdj + glyphW) / pageW).coerceIn(0f, 1f)
                val top = ((pos.yDirAdj - glyphH * 1.1f) / pageH).coerceIn(0f, 1f)
                val bottom = ((pos.yDirAdj + glyphH * 0.25f) / pageH).coerceIn(0f, 1f)

                val l = minOf(left, right)
                val r = maxOf(left, right)
                val t = minOf(top, bottom)
                val b = maxOf(top, bottom)

                if (l < minLeft) minLeft = l
                if (r > maxRight) maxRight = r
                if (t < minTop) minTop = t
                if (b > maxBottom) maxBottom = b
            }

            if (!minLeft.isFinite() || maxRight <= minLeft || maxBottom <= minTop) {
                return null
            }
            return NormalizedRect(
                left = minLeft,
                top = minTop,
                right = maxRight,
                bottom = maxBottom
            )
        }
    }
}
