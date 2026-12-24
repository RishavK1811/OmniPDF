package com.offlinepdf.app.data.engine

import android.net.Uri
import androidx.compose.runtime.Immutable
import com.offlinepdf.app.OfflinePdfApp
import com.offlinepdf.app.data.repository.FileStorageHelper
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.StringWriter
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

@Immutable
data class NormalizedRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
)

@Immutable
data class PdfSearchMatch(
    val pageIndex: Int,
    val matchIndexOnPage: Int,
    val rects: List<NormalizedRect>
)

data class PdfSearchResult(
    val matches: List<PdfSearchMatch>,
    val hasAnySearchableText: Boolean
)

/**
 * Offline PDF text search and per-page text extraction engine powered by PDFBox-Android.
 * Computes normalized bounding rectangles (`0f..1f`) from [TextPosition] display-adjusted
 * coordinates and supports cooperative per-page cancellation on [Dispatchers.Default].
 */
@Singleton
class PdfTextSearchEngine @Inject constructor(
    private val fileStorageHelper: FileStorageHelper
) {

    suspend fun searchDocument(
        sourcePdfFile: File?,
        sourceUri: Uri?,
        password: String?,
        query: String
    ): PdfSearchResult = withContext(Dispatchers.Default) {
        val trimmedQuery = query.trim()
        if (trimmedQuery.isEmpty()) {
            return@withContext PdfSearchResult(matches = emptyList(), hasAnySearchableText = true)
        }

        var tempCopy: File? = null
        var document: PDDocument? = null

        try {
            currentCoroutineContext().ensureActive()
            val (workingFile, shouldDelete) = resolveWorkingFile(sourcePdfFile, sourceUri)
            if (shouldDelete) {
                tempCopy = workingFile
            }
            if (workingFile == null || !workingFile.exists() || workingFile.length() <= 0L) {
                return@withContext PdfSearchResult(matches = emptyList(), hasAnySearchableText = false)
            }

            OfflinePdfApp.awaitPdfBoxInit()
            document = loadDocument(workingFile, password)
            val totalPages = document.numberOfPages
            if (totalPages <= 0) {
                return@withContext PdfSearchResult(matches = emptyList(), hasAnySearchableText = false)
            }

            val allMatches = mutableListOf<PdfSearchMatch>()
            var hasAnyText = false

            for (pageIndex in 0 until totalPages) {
                currentCoroutineContext().ensureActive()

                val stripper = PositionCollectingStripper().apply {
                    sortByPosition = true
                    startPage = pageIndex + 1
                    endPage = pageIndex + 1
                }
                stripper.writeText(document, StringWriter())

                val pageText = stripper.collectedText
                if (pageText.isNotBlank()) {
                    hasAnyText = true
                }

                val pageRects = findMatchesInPageText(
                    pageIndex = pageIndex,
                    pageText = pageText,
                    charPositions = stripper.charPositions,
                    query = trimmedQuery
                )
                allMatches.addAll(pageRects)
            }

            PdfSearchResult(matches = allMatches, hasAnySearchableText = hasAnyText)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            PdfSearchResult(matches = emptyList(), hasAnySearchableText = false)
        } finally {
            runCatching { document?.close() }
            tempCopy?.delete()
        }
    }

    suspend fun extractPageText(
        sourcePdfFile: File?,
        sourceUri: Uri?,
        password: String?,
        pageIndex: Int
    ): String = withContext(Dispatchers.Default) {
        if (pageIndex < 0) return@withContext ""

        var tempCopy: File? = null
        var document: PDDocument? = null

        try {
            currentCoroutineContext().ensureActive()
            val (workingFile, shouldDelete) = resolveWorkingFile(sourcePdfFile, sourceUri)
            if (shouldDelete) {
                tempCopy = workingFile
            }
            if (workingFile == null || !workingFile.exists() || workingFile.length() <= 0L) {
                return@withContext ""
            }

            OfflinePdfApp.awaitPdfBoxInit()
            document = loadDocument(workingFile, password)
            if (pageIndex >= document.numberOfPages) {
                return@withContext ""
            }

            currentCoroutineContext().ensureActive()
            val stripper = PDFTextStripper().apply {
                sortByPosition = true
                startPage = pageIndex + 1
                endPage = pageIndex + 1
            }
            stripper.getText(document).trim()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            ""
        } finally {
            runCatching { document?.close() }
            tempCopy?.delete()
        }
    }

    private fun resolveWorkingFile(sourcePdfFile: File?, sourceUri: Uri?): Pair<File?, Boolean> {
        if (sourcePdfFile != null && sourcePdfFile.exists() && sourcePdfFile.length() > 0L) {
            return sourcePdfFile to false
        }
        if (sourceUri != null) {
            val copied = fileStorageHelper.copyUriToTempFile(sourceUri, prefix = "search_")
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

    private class PositionCollectingStripper : PDFTextStripper() {
        private val textBuilder = StringBuilder()
        val charPositions = ArrayList<TextPosition?>()

        val collectedText: String
            get() = textBuilder.toString()

        override fun writeString(text: String, textPositions: List<TextPosition>) {
            if (text.isEmpty()) return
            for (i in text.indices) {
                textBuilder.append(text[i])
                val mappedPosition = if (textPositions.isEmpty()) {
                    null
                } else if (text.length == textPositions.size) {
                    textPositions[i]
                } else {
                    val idx = ((i * textPositions.size) / text.length).coerceIn(0, textPositions.lastIndex)
                    textPositions[idx]
                }
                charPositions.add(mappedPosition)
            }
        }

        override fun writeWordSeparator() {
            textBuilder.append(' ')
            charPositions.add(null)
        }

        override fun writeLineSeparator() {
            textBuilder.append(' ')
            charPositions.add(null)
        }
    }

    companion object {
        internal fun findMatchesInPageText(
            pageIndex: Int,
            pageText: String,
            charPositions: List<TextPosition?>,
            query: String
        ): List<PdfSearchMatch> {
            if (query.isBlank() || pageText.isEmpty()) return emptyList()

            val matches = mutableListOf<PdfSearchMatch>()
            var searchFrom = 0
            var matchCountOnPage = 0

            while (searchFrom < pageText.length) {
                val foundAt = pageText.indexOf(query, startIndex = searchFrom, ignoreCase = true)
                if (foundAt < 0) break

                val endIdx = (foundAt + query.length).coerceAtMost(charPositions.size)
                val charRects = mutableListOf<NormalizedRect>()
                for (i in foundAt until endIdx) {
                    val pos = charPositions[i] ?: continue
                    toNormalizedRect(pos)?.let { rect ->
                        charRects.add(rect)
                    }
                }

                val merged = mergeAdjacentRects(charRects)
                matches.add(
                    PdfSearchMatch(
                        pageIndex = pageIndex,
                        matchIndexOnPage = matchCountOnPage++,
                        rects = merged
                    )
                )
                searchFrom = foundAt + query.length.coerceAtLeast(1)
            }

            return matches
        }

        internal fun toNormalizedRect(pos: TextPosition): NormalizedRect? {
            val pageW = pos.pageWidth
            val pageH = pos.pageHeight
            if (pageW <= 0f || pageH <= 0f) return null

            val glyphW = pos.widthDirAdj
            val glyphH = pos.heightDir.coerceAtLeast(4f)
            if (glyphW <= 0f) return null

            val left = (pos.xDirAdj / pageW).coerceIn(0f, 1f)
            val right = ((pos.xDirAdj + glyphW) / pageW).coerceIn(0f, 1f)
            val top = ((pos.yDirAdj - glyphH * 1.1f) / pageH).coerceIn(0f, 1f)
            val bottom = ((pos.yDirAdj + glyphH * 0.25f) / pageH).coerceIn(0f, 1f)

            val normLeft = minOf(left, right)
            val normRight = maxOf(left, right)
            val normTop = minOf(top, bottom)
            val normBottom = maxOf(top, bottom)

            if (normRight <= normLeft || normBottom <= normTop) return null
            return NormalizedRect(
                left = normLeft,
                top = normTop,
                right = normRight,
                bottom = normBottom
            )
        }

        internal fun mergeAdjacentRects(rects: List<NormalizedRect>): List<NormalizedRect> {
            if (rects.isEmpty()) return emptyList()
            val merged = mutableListOf<NormalizedRect>()
            var current = rects[0]

            for (i in 1 until rects.size) {
                val next = rects[i]
                val currentHeight = (current.bottom - current.top).coerceAtLeast(0.005f)
                val nextHeight = (next.bottom - next.top).coerceAtLeast(0.005f)
                val sameLine = abs(current.top - next.top) <= maxOf(currentHeight, nextHeight) * 0.7f
                val horizontallyAdjacent = next.left >= current.left - 0.02f &&
                    next.left <= current.right + 0.045f

                if (sameLine && horizontallyAdjacent) {
                    current = NormalizedRect(
                        left = minOf(current.left, next.left),
                        top = minOf(current.top, next.top),
                        right = maxOf(current.right, next.right),
                        bottom = maxOf(current.bottom, next.bottom)
                    )
                } else {
                    merged.add(current)
                    current = next
                }
            }
            merged.add(current)
            return merged
        }
    }
}
