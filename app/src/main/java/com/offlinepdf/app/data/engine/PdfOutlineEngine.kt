package com.offlinepdf.app.data.engine

import android.net.Uri
import com.offlinepdf.app.OfflinePdfApp
import com.offlinepdf.app.data.repository.FileStorageHelper
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Collections
import java.util.IdentityHashMap
import javax.inject.Inject
import javax.inject.Singleton

data class PdfOutlineNode(
    val title: String,
    val pageIndex: Int,
    val depth: Int
)

/**
 * Offline PDF embedded Table of Contents / Outline extractor backed by PDFBox-Android.
 * Enforces cycle detection, max depth, and max node limits against malformed/circular outlines.
 */
@Singleton
class PdfOutlineEngine @Inject constructor(
    private val fileStorageHelper: FileStorageHelper
) {

    suspend fun extractOutline(
        sourcePdfFile: File?,
        sourceUri: Uri?,
        password: String?
    ): List<PdfOutlineNode> = withContext(Dispatchers.Default) {
        var tempCopy: File? = null
        var document: PDDocument? = null

        try {
            currentCoroutineContext().ensureActive()
            val (workingFile, shouldDelete) = resolveWorkingFile(sourcePdfFile, sourceUri)
            if (shouldDelete) {
                tempCopy = workingFile
            }
            if (workingFile == null || !workingFile.exists() || workingFile.length() <= 0L) {
                return@withContext emptyList()
            }

            currentCoroutineContext().ensureActive()
            lastExtractUsedRust = false
            if (password.isNullOrEmpty() && NativePdfMetaBridge.isAvailable()) {
                val rustRes = try {
                    NativePdfMetaBridge.decodeOutlinesResponse(
                        NativePdfMetaBridge.nativeReadOutlines(
                            inputPath = workingFile.absolutePath,
                            maxDepth = MAX_OUTLINE_DEPTH,
                            maxNodes = MAX_OUTLINE_NODES,
                            maxVisited = MAX_VISITED_NODES
                        )
                    )
                } catch (_: UnsatisfiedLinkError) {
                    NativePdfMetaBridge.ReadOutlinesResponse.Fallback
                }
                if (rustRes is NativePdfMetaBridge.ReadOutlinesResponse.Ok) {
                    lastExtractUsedRust = true
                    return@withContext rustRes.nodes
                }
            }

            OfflinePdfApp.awaitPdfBoxInit()
            document = loadDocument(workingFile, password)
            extractOutlineFromDocument(document)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            emptyList()
        } finally {
            runCatching { document?.close() }
            tempCopy?.delete()
        }
    }

    internal suspend fun extractOutlineFromDocument(document: PDDocument): List<PdfOutlineNode> {
        val outline: PDDocumentOutline = document.documentCatalog?.documentOutline ?: return emptyList()
        val totalPages = document.numberOfPages
        if (totalPages <= 0) return emptyList()

        val firstItem = outline.firstChild ?: return emptyList()
        return traverseOutline(
            rootItem = firstItem,
            document = document,
            totalPages = totalPages,
            maxDepth = MAX_OUTLINE_DEPTH,
            maxNodes = MAX_OUTLINE_NODES
        )
    }

    private fun resolveWorkingFile(sourcePdfFile: File?, sourceUri: Uri?): Pair<File?, Boolean> {
        if (sourcePdfFile != null && sourcePdfFile.exists() && sourcePdfFile.length() > 0L) {
            return sourcePdfFile to false
        }
        if (sourceUri != null) {
            val copied = fileStorageHelper.copyUriToTempFile(sourceUri, prefix = "outline_")
            return copied to true
        }
        return null to false
    }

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

    private data class StackFrame(
        val item: PDOutlineItem,
        val depth: Int
    )

    companion object {
        const val MAX_OUTLINE_DEPTH = 6
        const val MAX_OUTLINE_NODES = 2000
        const val MAX_VISITED_NODES = 5_000

        @Volatile
        internal var lastExtractUsedRust: Boolean = false
            private set

        internal fun isRustBackendAvailable(): Boolean = NativePdfMetaBridge.isAvailable()

        /**
         * Pure-PDFBox reference outline extraction retained for parity tests and benchmarks.
         */
        internal suspend fun readOutlinesPdfBox(inputFile: File): List<PdfOutlineNode> {
            PDDocument.load(inputFile, MemoryUsageSetting.setupTempFileOnly()).use { doc ->
                val outline = doc.documentCatalog?.documentOutline ?: return emptyList()
                val totalPages = doc.numberOfPages
                if (totalPages <= 0) return emptyList()
                val firstItem = outline.firstChild ?: return emptyList()
                return traverseOutline(firstItem, doc, totalPages)
            }
        }

        internal suspend fun traverseOutline(
            rootItem: PDOutlineItem,
            document: PDDocument,
            totalPages: Int,
            maxDepth: Int = MAX_OUTLINE_DEPTH,
            maxNodes: Int = MAX_OUTLINE_NODES,
            maxVisitedNodes: Int = MAX_VISITED_NODES
        ): List<PdfOutlineNode> {
            val result = mutableListOf<PdfOutlineNode>()
            val visitedCosObjects: MutableSet<COSBase> =
                Collections.newSetFromMap(IdentityHashMap())
            val visitedItems: MutableSet<PDOutlineItem> =
                Collections.newSetFromMap(IdentityHashMap())

            // Pre-build O(1) COSDictionary -> pageIndex map once instead of O(pages) indexOf per item.
            val pageIndexByCosDict = IdentityHashMap<COSDictionary, Int>(totalPages)
            var currentPageIdx = 0
            for (page in document.pages) {
                pageIndexByCosDict[page.cosObject] = currentPageIdx++
            }

            val stack = ArrayDeque<StackFrame>()
            stack.addLast(StackFrame(rootItem, depth = 0))
            var visitedCount = 0

            while (stack.isNotEmpty() && result.size < maxNodes && visitedCount < maxVisitedNodes) {
                currentCoroutineContext().ensureActive()
                val (item, depth) = stack.removeLast()
                visitedCount++

                if (!visitedItems.add(item)) continue
                val cosObj = runCatching { item.cosObject }.getOrNull()
                if (cosObj != null && !visitedCosObjects.add(cosObj)) continue

                val title = runCatching { item.title?.trim().orEmpty() }.getOrDefault("")
                val pageIndex = runCatching {
                    val destPage = item.findDestinationPage(document)
                    if (destPage != null) pageIndexByCosDict[destPage.cosObject] ?: -1 else -1
                }.getOrDefault(-1)

                if (title.isNotBlank() && pageIndex in 0 until totalPages) {
                    result.add(
                        PdfOutlineNode(
                            title = title,
                            pageIndex = pageIndex,
                            depth = depth.coerceIn(0, maxDepth)
                        )
                    )
                }

                // Push nextSibling first so firstChild is popped next (pre-order DFS).
                val sibling = runCatching { item.nextSibling }.getOrNull()
                if (sibling != null && stack.size < maxVisitedNodes) {
                    stack.addLast(StackFrame(sibling, depth = depth))
                }
                if (depth < maxDepth && stack.size < maxVisitedNodes) {
                    val child = runCatching { item.firstChild }.getOrNull()
                    if (child != null) {
                        stack.addLast(StackFrame(child, depth = depth + 1))
                    }
                }
            }

            return result
        }
    }
}
