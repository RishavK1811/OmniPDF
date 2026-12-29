package com.offlinepdf.app.data.engine.docx

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.AbsoluteSizeSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.text.style.UnderlineSpan
import com.offlinepdf.app.data.repository.FileStorageHelper
import com.offlinepdf.app.di.IoDispatcher
import com.offlinepdf.app.domain.model.WorkResult
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import uniffi.omnipdf_core.DocxCancelFlag
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 100% offline `.docx` -> vector PDF converter powered purely by built-in Android APIs
 * (`ZipInputStream`, `XmlPullParser`, `PdfDocument`, `StaticLayout`, `Canvas`).
 *
 * Produces searchable/selectable vector text with full native Unicode support (English,
 * Hindi/Devanagari, `₹`, symbols) and zero extra font/dependency bloat.
 */
@Singleton
class DocxToPdfEngine @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val fileStorageHelper: FileStorageHelper,
    @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher
) {
    private val parser = DocxParser()

    fun convertDocxToPdf(
        sourceUri: Uri,
        desiredOutputName: String? = null
    ): Flow<WorkResult<Uri>> = flow {
        var tempInputFile: File? = null
        var tempMediaDir: File? = null
        var tempOutputFile: File? = null
        var pdfDocument: PdfDocument? = null
        var cancelFlag: DocxCancelFlag? = null
        var cancelRegistration: kotlinx.coroutines.DisposableHandle? = null

        try {
            currentCoroutineContext().ensureActive()
            emit(WorkResult.Progress(percent = 5, message = "Reading Word document…"))

            val metadata = fileStorageHelper.getFileMetadata(sourceUri)
            val displayName = metadata.displayName
            val outputName = resolveOutputPdfName(desiredOutputName, displayName)

            val workTempDir = File(context.cacheDir, WORK_TEMP_DIR_NAME).apply {
                if (!exists() && !mkdirs()) {
                    throw IOException("Unable to create temporary workspace directory.")
                }
            }
            val stagedDocx = File.createTempFile("docx_in_", ".docx", workTempDir).also { tempInputFile = it }
            FileStorageHelper.assertCanonicalChild(workTempDir, stagedDocx)
            val mediaDir = File(workTempDir, "docx_media_${UUID.randomUUID()}").also { tempMediaDir = it }
            FileStorageHelper.assertCanonicalChild(workTempDir, mediaDir)

            val parseContext = currentCoroutineContext()
            context.contentResolver.openInputStream(sourceUri)?.use { stream ->
                var written = 0L
                val buffer = ByteArray(16 * 1024)
                FileOutputStream(stagedDocx).use { fos ->
                    while (true) {
                        parseContext.ensureActive()
                        val read = stream.read(buffer)
                        if (read <= 0) break
                        written += read
                        if (written > DocxSecurityLimits.MAX_TOTAL_UNCOMPRESSED_BYTES) {
                            throw DocxParseException(
                                "This document is too large to convert safely on this device."
                            )
                        }
                        fos.write(buffer, 0, read)
                    }
                    fos.flush()
                }
            } ?: throw DocxParseException("Unable to open the selected Word document.")

            val flag = try {
                DocxCancelFlag().also { cancelFlag = it }
            } catch (_: UnsatisfiedLinkError) {
                null
            }
            if (flag != null) {
                cancelRegistration = parseContext[Job]?.invokeOnCompletion { cause ->
                    if (cause != null) {
                        flag.cancel()
                    }
                }
            }

            val parsedResult = try {
                parser.parseFileWithMediaFiles(
                    docxFile = stagedDocx,
                    mediaOutDir = mediaDir,
                    cancelFlag = flag
                ) { parseContext.ensureActive() }
            } finally {
                cancelRegistration?.dispose()
                cancelRegistration = null
            }

            currentCoroutineContext().ensureActive()
            emit(WorkResult.Progress(percent = 25, message = "Laying out pages…"))

            val doc = PdfDocument()
            pdfDocument = doc

            renderDocumentToPdf(
                document = doc,
                docx = parsedResult.document,
                extractedMediaFiles = parsedResult.extractedMediaFiles,
                onProgress = { pct, msg ->
                    emit(WorkResult.Progress(percent = pct, message = msg))
                }
            )

            currentCoroutineContext().ensureActive()
            emit(WorkResult.Progress(percent = 88, message = "Saving PDF…"))

            val outFile = File.createTempFile("docx_out_", ".pdf", workTempDir)
            tempOutputFile = outFile
            FileStorageHelper.assertCanonicalChild(workTempDir, outFile)

            FileOutputStream(outFile).use { fos ->
                doc.writeTo(fos)
                fos.flush()
            }
            if (!outFile.exists() || outFile.length() <= 0L) {
                throw IOException("Generated PDF file is empty.")
            }

            currentCoroutineContext().ensureActive()
            val savedUri = fileStorageHelper.savePdfToDownloads(outFile, outputName)
            emit(WorkResult.Success(savedUri))
        } catch (e: CancellationException) {
            throw e
        } catch (e: DocxParseException) {
            emit(WorkResult.Error(e.userMessage, e))
        } catch (t: Throwable) {
            emit(
                WorkResult.Error(
                    t.message?.takeIf { it.isNotBlank() }
                        ?: "Failed to convert Word document to PDF.",
                    t
                )
            )
        } finally {
            cancelRegistration?.dispose()
            try {
                cancelFlag?.close()
            } catch (_: Throwable) {
            }
            runCatching { pdfDocument?.close() }
            tempOutputFile?.delete()
            tempInputFile?.delete()
            tempMediaDir?.deleteRecursively()
        }
    }.flowOn(ioDispatcher)

    private suspend fun renderDocumentToPdf(
        document: PdfDocument,
        docx: DocxDocument,
        extractedMediaFiles: Map<String, File>,
        onProgress: suspend (Int, String) -> Unit
    ) {
        val totalBlocks = docx.blocks.size.coerceAtLeast(1)
        var pageNumber = 1
        var page: PdfDocument.Page? = null
        var canvas: Canvas? = null
        var cursorY = MARGIN_PT
        var pageHasContent = false

        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = TABLE_BORDER_COLOR
            strokeWidth = 0.6f
            style = Paint.Style.STROKE
        }
        val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)

        fun startNewPage() {
            if (pageNumber > MAX_GENERATED_PAGES) {
                throw DocxParseException(
                    "This document exceeds the $MAX_GENERATED_PAGES-page conversion safety limit."
                )
            }
            page?.let { document.finishPage(it) }
            val pageInfo = PdfDocument.PageInfo.Builder(
                PAGE_WIDTH_PT,
                PAGE_HEIGHT_PT,
                pageNumber++
            ).create()
            val newPage = document.startPage(pageInfo)
            newPage.canvas.drawColor(Color.WHITE)
            page = newPage
            canvas = newPage.canvas
            cursorY = MARGIN_PT
            pageHasContent = false
        }

        fun ensurePageStarted(): Canvas {
            if (canvas == null) {
                startNewPage()
            }
            return canvas!!
        }

        startNewPage()

        if (docx.blocks.isEmpty()) {
            // Valid empty document -> emit a clean single blank A4 page.
            page?.let { document.finishPage(it) }
            return
        }

        for ((index, block) in docx.blocks.withIndex()) {
            currentCoroutineContext().ensureActive()

            when (block) {
                is DocxBlock.PageBreak -> {
                    if (pageHasContent) {
                        startNewPage()
                    }
                }

                is DocxBlock.Paragraph -> {
                    val baseSizePt = resolveParagraphBaseSizePt(block)
                    val spaceBefore = (block.spacingBeforePt ?: resolveDefaultSpaceBeforePt(block))
                        .takeIf { it.isFinite() }
                        ?.coerceIn(0f, DocxParser.MAX_SPACING_PT)
                        ?: 0f
                    val spaceAfter = (block.spacingAfterPt ?: resolveDefaultSpaceAfterPt(block))
                        .takeIf { it.isFinite() }
                        ?.coerceIn(0f, DocxParser.MAX_SPACING_PT)
                        ?: 0f

                    if (pageHasContent && cursorY + spaceBefore <= PAGE_BOTTOM_PT) {
                        cursorY += spaceBefore
                    }

                    val indentPt = if (block.listInfo != null) {
                        LIST_BASE_INDENT_PT + (block.listInfo.level * LIST_STEP_INDENT_PT)
                    } else {
                        0f
                    }
                    val layoutWidthPx = (PRINTABLE_WIDTH_PT - indentPt)
                        .roundToInt()
                        .coerceAtLeast(32)

                    val spannable = buildSpannable(block, baseSizePt)
                    val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = if (block.isSubtitle) SUBTITLE_TEXT_COLOR else BODY_TEXT_COLOR
                        textSize = baseSizePt
                        typeface = when {
                            block.isTitle || block.headingLevel != null -> Typeface.DEFAULT_BOLD
                            else -> Typeface.DEFAULT
                        }
                    }

                    val layout = buildStaticLayout(
                        text = spannable,
                        paint = textPaint,
                        widthPx = layoutWidthPx,
                        alignment = block.alignment
                    )

                    val lineCount = layout.lineCount
                    if (lineCount == 0) {
                        cursorY += baseSizePt * 1.25f
                    } else {
                        val markerText = block.listInfo?.let { info ->
                            if (info.isOrdered) "${info.ordinal}." else "•"
                        }
                        var lineIndex = 0
                        var drewFirstLine = false

                        while (lineIndex < lineCount) {
                            currentCoroutineContext().ensureActive()
                            val activeCanvas = ensurePageStarted()
                            val availableHeight = PAGE_BOTTOM_PT - cursorY
                            val sliceTopPx = layout.getLineTop(lineIndex)

                            var endLineIndex = lineIndex
                            while (endLineIndex < lineCount) {
                                val nextLineBottomPx = layout.getLineBottom(endLineIndex)
                                val sliceHeight = (nextLineBottomPx - sliceTopPx).toFloat()
                                if (sliceHeight <= availableHeight) {
                                    endLineIndex++
                                } else {
                                    break
                                }
                            }

                            if (endLineIndex == lineIndex) {
                                if (pageHasContent) {
                                    startNewPage()
                                    continue
                                } else {
                                    // Single line taller than page -> render at least 1 line to guarantee progress.
                                    endLineIndex = lineIndex + 1
                                }
                            }

                            val sliceBottomPx = layout.getLineBottom(endLineIndex - 1)
                            val sliceHeight = (sliceBottomPx - sliceTopPx).toFloat()

                            // Draw bullet/ordinal marker aligned to the first line.
                            if (!drewFirstLine && markerText != null) {
                                val markerPaint = Paint(textPaint).apply {
                                    typeface = Typeface.DEFAULT
                                }
                                val baseline = cursorY + layout.getLineBaseline(lineIndex) - sliceTopPx
                                val markerX = MARGIN_PT + (indentPt - LIST_MARKER_GAP_PT).coerceAtLeast(0f)
                                activeCanvas.drawText(markerText, markerX, baseline, markerPaint)
                                drewFirstLine = true
                            }

                            activeCanvas.save()
                            activeCanvas.translate(MARGIN_PT + indentPt, cursorY - sliceTopPx)
                            activeCanvas.clipRect(
                                0f,
                                sliceTopPx.toFloat(),
                                layoutWidthPx.toFloat(),
                                sliceBottomPx.toFloat()
                            )
                            layout.draw(activeCanvas)
                            activeCanvas.restore()

                            cursorY += sliceHeight
                            pageHasContent = true
                            lineIndex = endLineIndex

                            if (lineIndex < lineCount) {
                                startNewPage()
                            }
                        }
                    }

                    cursorY += spaceAfter
                }

                is DocxBlock.Table -> {
                    if (block.rows.isEmpty()) continue
                    if (pageHasContent) {
                        cursorY += 6f
                    }
                    val totalCols = block.rows.maxOf { row ->
                        row.cells.sumOf { it.gridSpan.coerceAtLeast(1) }
                    }.coerceAtLeast(1)
                    val colUnitWidth = PRINTABLE_WIDTH_PT / totalCols.toFloat()

                    for (row in block.rows) {
                        currentCoroutineContext().ensureActive()
                        if (row.cells.isEmpty()) continue

                        // Pre-measure every cell in this row so borders align and row fits cleanly.
                        val cellLayouts = ArrayList<Pair<Float, List<StaticLayout>>>(row.cells.size)
                        var maxRowHeight = 0f

                        for (cell in row.cells) {
                            val cellWidthPt = colUnitWidth * cell.gridSpan.coerceAtLeast(1)
                            val innerWidthPx = (cellWidthPt - TABLE_CELL_PADDING_PT * 2f)
                                .roundToInt()
                                .coerceAtLeast(24)

                            val paraLayouts = mutableListOf<StaticLayout>()
                            var cellContentHeight = 0f
                            for (p in cell.paragraphs) {
                                val sizePt = resolveParagraphBaseSizePt(p).coerceAtMost(11f)
                                val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                                    color = BODY_TEXT_COLOR
                                    textSize = sizePt
                                    typeface = if (p.headingLevel != null) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                                }
                                val layout = buildStaticLayout(
                                    text = buildSpannable(p, sizePt),
                                    paint = paint,
                                    widthPx = innerWidthPx,
                                    alignment = p.alignment
                                )
                                paraLayouts += layout
                                cellContentHeight += layout.height.toFloat() + TABLE_PARA_GAP_PT
                            }
                            if (paraLayouts.isNotEmpty()) {
                                cellContentHeight -= TABLE_PARA_GAP_PT
                            }
                            val totalCellHeight = (cellContentHeight + TABLE_CELL_PADDING_PT * 2f)
                                .coerceAtLeast(MIN_TABLE_ROW_HEIGHT_PT)
                            maxRowHeight = max(maxRowHeight, totalCellHeight)
                            cellLayouts += (cellWidthPt to paraLayouts)
                        }

                        if (pageHasContent && cursorY + maxRowHeight > PAGE_BOTTOM_PT) {
                            startNewPage()
                        }

                        val activeCanvas = ensurePageStarted()
                        var cellX = MARGIN_PT
                        for ((cellWidthPt, paraLayouts) in cellLayouts) {
                            val rect = RectF(cellX, cursorY, cellX + cellWidthPt, cursorY + maxRowHeight)
                            activeCanvas.drawRect(rect, borderPaint)

                            var textY = cursorY + TABLE_CELL_PADDING_PT
                            for (layout in paraLayouts) {
                                val maxDrawBottom = cursorY + maxRowHeight - TABLE_CELL_PADDING_PT
                                if (textY >= maxDrawBottom) break
                                activeCanvas.save()
                                activeCanvas.translate(cellX + TABLE_CELL_PADDING_PT, textY)
                                activeCanvas.clipRect(
                                    0f,
                                    0f,
                                    (cellWidthPt - TABLE_CELL_PADDING_PT * 2f).coerceAtLeast(1f),
                                    (maxDrawBottom - textY).coerceAtLeast(1f)
                                )
                                layout.draw(activeCanvas)
                                activeCanvas.restore()
                                textY += layout.height.toFloat() + TABLE_PARA_GAP_PT
                            }
                            cellX += cellWidthPt
                        }

                        cursorY += maxRowHeight
                        pageHasContent = true
                    }
                    cursorY += 8f
                }

                is DocxBlock.Image -> {
                    val bitmap = extractedMediaFiles[block.mediaPath]
                        ?.takeIf { it.isFile && it.length() in 1L..DocxSecurityLimits.MAX_SINGLE_MEDIA_BYTES }
                        ?.let { file -> decodeSampledBitmapFromFile(file) }
                        ?: docx.mediaBytes[block.mediaPath]?.let { rawBytes -> decodeSampledBitmap(rawBytes) }
                        ?: continue
                    try {
                        val bmpW = bitmap.width.coerceAtLeast(1).toFloat()
                        val bmpH = bitmap.height.coerceAtLeast(1).toFloat()
                        val aspect = bmpH / bmpW

                        val requestedWidth = block.widthPt?.takeIf { it.isFinite() && it > 1f }
                        val requestedHeight = block.heightPt?.takeIf { it.isFinite() && it > 1f }
                        var drawWidth = requestedWidth ?: PRINTABLE_WIDTH_PT
                        drawWidth = min(drawWidth, PRINTABLE_WIDTH_PT)
                        var drawHeight = if (requestedHeight != null && requestedWidth != null) {
                            drawWidth * (requestedHeight / requestedWidth)
                        } else {
                            drawWidth * aspect
                        }

                        if (!drawWidth.isFinite() || !drawHeight.isFinite() || drawWidth <= 0f || drawHeight <= 0f) {
                            continue
                        }

                        if (drawHeight > PRINTABLE_HEIGHT_PT) {
                            val scale = PRINTABLE_HEIGHT_PT / drawHeight
                            drawHeight = PRINTABLE_HEIGHT_PT
                            drawWidth *= scale
                        }

                        if (!drawWidth.isFinite() || !drawHeight.isFinite() || drawWidth <= 0f || drawHeight <= 0f) {
                            continue
                        }

                        if (pageHasContent && cursorY + drawHeight > PAGE_BOTTOM_PT) {
                            startNewPage()
                        }

                        val activeCanvas = ensurePageStarted()
                        val drawLeft = MARGIN_PT + ((PRINTABLE_WIDTH_PT - drawWidth) / 2f).coerceAtLeast(0f)
                        val dest = RectF(drawLeft, cursorY, drawLeft + drawWidth, cursorY + drawHeight)
                        activeCanvas.drawBitmap(bitmap, null, dest, bitmapPaint)

                        cursorY += drawHeight + 8f
                        pageHasContent = true
                    } finally {
                        if (!bitmap.isRecycled) {
                            bitmap.recycle()
                        }
                    }
                }
            }

            if (index % 8 == 0 || index == totalBlocks - 1) {
                val pct = 25 + (((index + 1) * 60) / totalBlocks)
                onProgress(pct.coerceIn(25, 85), "Rendering page ${pageNumber - 1}…")
            }
        }

        page?.let { document.finishPage(it) }
    }

    private fun buildSpannable(
        paragraph: DocxBlock.Paragraph,
        baseSizePt: Float
    ): SpannableStringBuilder {
        val ssb = SpannableStringBuilder()
        for (run in paragraph.runs) {
            if (run.text.isEmpty()) continue
            val remaining = DocxParser.MAX_PARAGRAPH_CHARS - ssb.length
            if (remaining <= 0) break
            val safeText = if (run.text.length > remaining) run.text.substring(0, remaining) else run.text
            val start = ssb.length
            ssb.append(safeText)
            val end = ssb.length

            val typefaceStyle = when {
                run.bold && run.italic -> Typeface.BOLD_ITALIC
                run.bold -> Typeface.BOLD
                run.italic -> Typeface.ITALIC
                else -> null
            }
            if (typefaceStyle != null) {
                ssb.setSpan(StyleSpan(typefaceStyle), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            if (run.underline) {
                ssb.setSpan(UnderlineSpan(), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            if (run.strikethrough) {
                ssb.setSpan(StrikethroughSpan(), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            val sizePt = run.fontSizeSp
            if (sizePt != null && sizePt in 5f..72f && kotlin.math.abs(sizePt - baseSizePt) > 0.25f) {
                ssb.setSpan(
                    AbsoluteSizeSpan(sizePt.roundToInt(), false),
                    start,
                    end,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
            }
            run.colorArgb?.let { color ->
                ssb.setSpan(ForegroundColorSpan(color), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        return ssb
    }

    private fun buildStaticLayout(
        text: CharSequence,
        paint: TextPaint,
        widthPx: Int,
        alignment: DocxAlignment
    ): StaticLayout {
        val layoutAlignment = when (alignment) {
            DocxAlignment.CENTER -> Layout.Alignment.ALIGN_CENTER
            DocxAlignment.RIGHT -> Layout.Alignment.ALIGN_OPPOSITE
            DocxAlignment.LEFT, DocxAlignment.JUSTIFY -> Layout.Alignment.ALIGN_NORMAL
        }
        return StaticLayout.Builder
            .obtain(text, 0, text.length, paint, widthPx.coerceAtLeast(16))
            .setAlignment(layoutAlignment)
            .setLineSpacing(1.5f, 1.18f)
            .setIncludePad(false)
            .apply {
                if (alignment == DocxAlignment.JUSTIFY) {
                    setJustificationMode(android.text.Layout.JUSTIFICATION_MODE_INTER_WORD)
                }
            }
            .build()
    }

    internal fun decodeSampledBitmap(bytes: ByteArray): Bitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val rawW = bounds.outWidth
        val rawH = bounds.outHeight
        if (rawW <= 0 || rawH <= 0) return@runCatching null
        if (rawW > MAX_IMAGE_RAW_DIMENSION_PX ||
            rawH > MAX_IMAGE_RAW_DIMENSION_PX ||
            rawW.toLong() * rawH.toLong() > MAX_IMAGE_RAW_PIXELS
        ) {
            return@runCatching null
        }

        val maxEdge = DocxSecurityLimits.MAX_IMAGE_DECODE_WIDTH_PX
        val inSampleSize = computeInSampleSize(rawW, rawH, maxEdge)

        val isLikelyOpaque = bounds.outMimeType.equals("image/jpeg", ignoreCase = true) ||
            bounds.outMimeType.equals("image/bmp", ignoreCase = true)
        val options = BitmapFactory.Options().apply {
            this.inSampleSize = inSampleSize
            inPreferredConfig = if (isLikelyOpaque) Bitmap.Config.RGB_565 else Bitmap.Config.ARGB_8888
        }
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return@runCatching null
        val decodedMax = maxOf(decoded.width, decoded.height)
        if (decodedMax > maxEdge) {
            val scale = maxEdge.toFloat() / decodedMax.toFloat()
            val targetW = (decoded.width * scale).roundToInt().coerceIn(1, maxEdge)
            val targetH = (decoded.height * scale).roundToInt().coerceIn(1, maxEdge)
            val scaled = Bitmap.createScaledBitmap(decoded, targetW, targetH, true)
            if (scaled !== decoded) {
                decoded.recycle()
            }
            scaled
        } else {
            decoded
        }
    }.getOrNull()

    private fun decodeSampledBitmapFromFile(file: File): Bitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        val rawW = bounds.outWidth
        val rawH = bounds.outHeight
        if (rawW <= 0 || rawH <= 0) return@runCatching null
        if (rawW > MAX_IMAGE_RAW_DIMENSION_PX ||
            rawH > MAX_IMAGE_RAW_DIMENSION_PX ||
            rawW.toLong() * rawH.toLong() > MAX_IMAGE_RAW_PIXELS
        ) {
            return@runCatching null
        }

        val maxEdge = DocxSecurityLimits.MAX_IMAGE_DECODE_WIDTH_PX
        val inSampleSize = computeInSampleSize(rawW, rawH, maxEdge)

        val isLikelyOpaque = bounds.outMimeType.equals("image/jpeg", ignoreCase = true) ||
            bounds.outMimeType.equals("image/bmp", ignoreCase = true)
        val options = BitmapFactory.Options().apply {
            this.inSampleSize = inSampleSize
            inPreferredConfig = if (isLikelyOpaque) Bitmap.Config.RGB_565 else Bitmap.Config.ARGB_8888
        }
        val decoded = BitmapFactory.decodeFile(file.absolutePath, options) ?: return@runCatching null
        val decodedMax = maxOf(decoded.width, decoded.height)
        if (decodedMax > maxEdge) {
            val scale = maxEdge.toFloat() / decodedMax.toFloat()
            val targetW = (decoded.width * scale).roundToInt().coerceIn(1, maxEdge)
            val targetH = (decoded.height * scale).roundToInt().coerceIn(1, maxEdge)
            val scaled = Bitmap.createScaledBitmap(decoded, targetW, targetH, true)
            if (scaled !== decoded) {
                decoded.recycle()
            }
            scaled
        } else {
            decoded
        }
    }.getOrNull()

    private fun resolveParagraphBaseSizePt(paragraph: DocxBlock.Paragraph): Float = when {
        paragraph.isTitle -> 22f
        paragraph.isSubtitle -> 13.5f
        paragraph.headingLevel == 1 -> 18f
        paragraph.headingLevel == 2 -> 15.5f
        paragraph.headingLevel == 3 -> 13.5f
        paragraph.headingLevel == 4 -> 12f
        paragraph.headingLevel != null -> 11.5f
        else -> 11f
    }

    private fun resolveDefaultSpaceBeforePt(paragraph: DocxBlock.Paragraph): Float = when {
        paragraph.isTitle -> 4f
        paragraph.headingLevel == 1 -> 14f
        paragraph.headingLevel == 2 -> 11f
        paragraph.headingLevel != null -> 8f
        else -> 0f
    }

    private fun resolveDefaultSpaceAfterPt(paragraph: DocxBlock.Paragraph): Float = when {
        paragraph.isTitle -> 8f
        paragraph.isSubtitle -> 10f
        paragraph.headingLevel != null -> 5f
        paragraph.listInfo != null -> 3f
        else -> 6f
    }

    private fun resolveOutputPdfName(desiredName: String?, sourceDisplayName: String): String {
        val raw = desiredName?.takeIf { it.isNotBlank() } ?: sourceDisplayName
        val stripped = raw
            .removeSuffix(".docx")
            .removeSuffix(".DOCX")
            .removeSuffix(".doc")
            .removeSuffix(".DOC")
            .ifBlank { "Converted_Document" }
        return FileStorageHelper.sanitizeSafeFileName("$stripped.pdf", "Converted_Document.pdf")
    }

    companion object {
        private const val WORK_TEMP_DIR_NAME = "work_temp"
        const val PAGE_WIDTH_PT = 595
        const val PAGE_HEIGHT_PT = 842
        const val MARGIN_PT = 48f
        const val PRINTABLE_WIDTH_PT = PAGE_WIDTH_PT - MARGIN_PT * 2f
        const val PRINTABLE_HEIGHT_PT = PAGE_HEIGHT_PT - MARGIN_PT * 2f
        const val PAGE_BOTTOM_PT = PAGE_HEIGHT_PT - MARGIN_PT
        const val MAX_GENERATED_PAGES = 500
        const val MAX_IMAGE_RAW_DIMENSION_PX = 16_384
        const val MAX_IMAGE_RAW_PIXELS = 40_000_000L

        internal fun computeInSampleSize(
            rawWidth: Int,
            rawHeight: Int,
            maxEdge: Int = DocxSecurityLimits.MAX_IMAGE_DECODE_WIDTH_PX
        ): Int {
            var inSampleSize = 1
            val longestRaw = maxOf(rawWidth, rawHeight)
            while (longestRaw / (inSampleSize * 2) >= maxEdge) {
                inSampleSize *= 2
            }
            return inSampleSize
        }

        private const val LIST_BASE_INDENT_PT = 18f
        private const val LIST_STEP_INDENT_PT = 14f
        private const val LIST_MARKER_GAP_PT = 12f

        private const val TABLE_CELL_PADDING_PT = 6f
        private const val TABLE_PARA_GAP_PT = 3f
        private const val MIN_TABLE_ROW_HEIGHT_PT = 22f

        private val BODY_TEXT_COLOR = Color.rgb(15, 23, 42)
        private val SUBTITLE_TEXT_COLOR = Color.rgb(71, 85, 105)
        private val TABLE_BORDER_COLOR = Color.rgb(203, 213, 225)
    }
}
