package com.offlinepdf.app.ui.viewer

import android.graphics.Color as AndroidColor
import androidx.core.graphics.toColorInt
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Redo
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.AutoFixNormal
import androidx.compose.material.icons.outlined.BorderColor
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Draw
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Title
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.offlinepdf.app.domain.model.AnnotationTool
import com.offlinepdf.app.domain.model.NormalizedPoint
import com.offlinepdf.app.domain.model.PdfAnnotation
import com.offlinepdf.app.ui.components.editorialTextFieldColors
import com.offlinepdf.app.ui.theme.PdfAllTheme
import com.offlinepdf.app.ui.theme.withTabularNumbers
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

private val PresetAnnotationColors = listOf(
    0xFF111113.toInt(), // Ink Black
    0xFFFF3B30.toInt(), // Red
    0xFF007AFF.toInt(), // Blue
    0xFF34C759.toInt(), // Green
    0xFFFFEB3B.toInt(), // Highlighter Yellow
    0xFFFF9500.toInt(), // Orange
    0xFFAF52DE.toInt(), // Purple
    0xFFFFFFFF.toInt()  // White
)

@Composable
internal fun PageAnnotationOverlay(
    pageIndex: Int,
    pageAnnotations: List<PdfAnnotation>,
    isAnnotationMode: Boolean,
    activeTool: AnnotationTool,
    activeColorArgb: Int,
    penStrokeWidthDp: Float,
    highlighterStrokeWidthDp: Float,
    onCommitStroke: (pageIndex: Int, points: List<NormalizedPoint>, strokeWidthNormalized: Float) -> Unit,
    onRequestAddText: (pageIndex: Int, xNormalized: Float, yNormalized: Float, pageWidthPx: Float) -> Unit,
    onEditText: (PdfAnnotation.TextAnnotation, pageWidthPx: Float) -> Unit,
    onMoveText: (id: String, xNormalized: Float, yNormalized: Float) -> Unit,
    onEraseIds: (Set<String>) -> Unit,
    modifier: Modifier = Modifier
) {
    if (!isAnnotationMode && pageAnnotations.isEmpty()) return

    val density = LocalDensity.current
    val palette = PdfAllTheme.colors
    var pageSize by remember { mutableStateOf(IntSize.Zero) }

    val activePoints = remember { mutableStateListOf<NormalizedPoint>() }
    var activeStrokeWidthNormalized by remember { mutableFloatStateOf(0.01f) }
    val pendingEraseIds = remember { mutableStateListOf<String>() }

    Box(
        modifier = modifier
            .fillMaxSize()
            .onSizeChanged { pageSize = it }
            .then(
                if (isAnnotationMode && activeTool == AnnotationTool.TEXT) {
                    Modifier.pointerInput(pageIndex, pageSize) {
                        detectTapGestures { tapOffset ->
                            if (pageSize.width > 0 && pageSize.height > 0) {
                                val nx = (tapOffset.x / pageSize.width).coerceIn(0f, 0.9f)
                                val ny = (tapOffset.y / pageSize.height).coerceIn(0f, 0.9f)
                                onRequestAddText(pageIndex, nx, ny, pageSize.width.toFloat())
                            }
                        }
                    }
                } else if (isAnnotationMode && activeTool != AnnotationTool.TEXT) {
                    Modifier.pointerInput(
                        pageIndex,
                        activeTool,
                        activeColorArgb,
                        penStrokeWidthDp,
                        highlighterStrokeWidthDp,
                        pageSize
                    ) {
                        awaitEachGesture {
                            val firstDown = awaitFirstDown(requireUnconsumed = false)
                            if (pageSize.width <= 0 || pageSize.height <= 0) return@awaitEachGesture

                            val isEraser = activeTool == AnnotationTool.ERASER
                            var abortedForMultiTouch = false

                            if (!isEraser) {
                                val strokePx = with(density) {
                                    (if (activeTool == AnnotationTool.HIGHLIGHTER) {
                                        highlighterStrokeWidthDp
                                    } else {
                                        penStrokeWidthDp
                                    }).dp.toPx()
                                }
                                activeStrokeWidthNormalized = (strokePx / pageSize.width.toFloat())
                                    .coerceIn(0.002f, 0.2f)
                                activePoints.clear()
                                activePoints.add(
                                    NormalizedPoint(
                                        x = (firstDown.position.x / pageSize.width).coerceIn(0f, 1f),
                                        y = (firstDown.position.y / pageSize.height).coerceIn(0f, 1f)
                                    )
                                )
                            } else {
                                pendingEraseIds.clear()
                                val nx = (firstDown.position.x / pageSize.width).coerceIn(0f, 1f)
                                val ny = (firstDown.position.y / pageSize.height).coerceIn(0f, 1f)
                                val aspect = pageSize.width.toFloat() / pageSize.height.toFloat()
                                hitTestAnnotations(nx, ny, pageAnnotations, aspect).forEach { id ->
                                    if (id !in pendingEraseIds) pendingEraseIds.add(id)
                                }
                            }

                            try {
                                do {
                                    val event = awaitPointerEvent()
                                    val pressedCount = event.changes.count { it.pressed }
                                    if (pressedCount >= 2) {
                                        abortedForMultiTouch = true
                                        activePoints.clear()
                                        pendingEraseIds.clear()
                                        break
                                    }

                                    for (change in event.changes) {
                                        if (change.pressed) {
                                            val pos = change.position
                                            val nx = (pos.x / pageSize.width).coerceIn(0f, 1f)
                                            val ny = (pos.y / pageSize.height).coerceIn(0f, 1f)
                                            if (!isEraser) {
                                                val prev = activePoints.lastOrNull()
                                                if (prev == null ||
                                                    hypot((nx - prev.x) * pageSize.width, (ny - prev.y) * pageSize.height) >= 2f
                                                ) {
                                                    activePoints.add(NormalizedPoint(nx, ny))
                                                }
                                            } else {
                                                val aspect = pageSize.width.toFloat() / pageSize.height.toFloat()
                                                hitTestAnnotations(nx, ny, pageAnnotations, aspect).forEach { id ->
                                                    if (id !in pendingEraseIds) pendingEraseIds.add(id)
                                                }
                                            }
                                            change.consume()
                                        }
                                    }
                                } while (event.changes.any { it.pressed })

                                if (!abortedForMultiTouch) {
                                    if (!isEraser && activePoints.isNotEmpty()) {
                                        onCommitStroke(
                                            pageIndex,
                                            activePoints.toList(),
                                            activeStrokeWidthNormalized
                                        )
                                    } else if (isEraser && pendingEraseIds.isNotEmpty()) {
                                        onEraseIds(pendingEraseIds.toSet())
                                    }
                                }
                            } finally {
                                activePoints.clear()
                                pendingEraseIds.clear()
                            }
                        }
                    }
                } else {
                    Modifier
                }
            )
    ) {
        val pendingEraseSet = pendingEraseIds.toSet()

        Canvas(modifier = Modifier.fillMaxSize()) {
            pageAnnotations
                .filterIsInstance<PdfAnnotation.StrokeAnnotation>()
                .filterNot { it.id in pendingEraseSet }
                .forEach { stroke ->
                    drawStrokeAnnotation(
                        points = stroke.points,
                        color = Color(stroke.colorArgb),
                        alpha = stroke.alpha,
                        strokeWidthNormalized = stroke.strokeWidthNormalized,
                        isHighlighter = stroke.isHighlighter
                    )
                }

            if (activePoints.isNotEmpty() && activeTool != AnnotationTool.ERASER && activeTool != AnnotationTool.TEXT) {
                val isHighlighter = activeTool == AnnotationTool.HIGHLIGHTER
                drawStrokeAnnotation(
                    points = activePoints,
                    color = Color(activeColorArgb),
                    alpha = if (isHighlighter) PdfAnnotation.HIGHLIGHTER_ALPHA else 1.0f,
                    strokeWidthNormalized = activeStrokeWidthNormalized,
                    isHighlighter = isHighlighter
                )
            }
        }

        if (pageSize.width > 0 && pageSize.height > 0) {
            pageAnnotations
                .filterIsInstance<PdfAnnotation.TextAnnotation>()
                .filterNot { it.id in pendingEraseSet }
                .forEach { textAnnotation ->
                    var dragOffsetPx by remember(textAnnotation.id, textAnnotation.xNormalized, textAnnotation.yNormalized) {
                        mutableStateOf(Offset.Zero)
                    }
                    val xPx = (textAnnotation.xNormalized * pageSize.width + dragOffsetPx.x)
                        .coerceIn(0f, (pageSize.width - 24f).coerceAtLeast(0f))
                    val yPx = (textAnnotation.yNormalized * pageSize.height + dragOffsetPx.y)
                        .coerceIn(0f, (pageSize.height - 24f).coerceAtLeast(0f))

                    val scaledFontSp = with(density) {
                        (textAnnotation.fontSizeNormalized * pageSize.width).coerceAtLeast(8f).toSp()
                    }

                    Box(
                        modifier = Modifier
                            .offset { IntOffset(xPx.roundToInt(), yPx.roundToInt()) }
                            .then(
                                if (isAnnotationMode) {
                                    Modifier
                                        .border(
                                            width = 0.75.dp,
                                            color = palette.pdfRed.copy(alpha = 0.6f),
                                            shape = RoundedCornerShape(4.dp)
                                        )
                                        .background(
                                            color = Color.White.copy(alpha = 0.55f),
                                            shape = RoundedCornerShape(4.dp)
                                        )
                                        .pointerInput(textAnnotation.id, activeTool, pageSize) {
                                            if (activeTool == AnnotationTool.ERASER) {
                                                detectTapGestures {
                                                    onEraseIds(setOf(textAnnotation.id))
                                                }
                                            } else if (activeTool == AnnotationTool.TEXT) {
                                                detectTapGestures {
                                                    onEditText(textAnnotation, pageSize.width.toFloat())
                                                }
                                            }
                                        }
                                        .pointerInput(textAnnotation.id, activeTool, pageSize) {
                                            if (activeTool == AnnotationTool.TEXT) {
                                                detectDragGestures(
                                                    onDrag = { change, dragAmount ->
                                                        change.consume()
                                                        dragOffsetPx += dragAmount
                                                    },
                                                    onDragEnd = {
                                                        val newNx = ((textAnnotation.xNormalized * pageSize.width + dragOffsetPx.x) / pageSize.width)
                                                            .coerceIn(0f, 0.92f)
                                                        val newNy = ((textAnnotation.yNormalized * pageSize.height + dragOffsetPx.y) / pageSize.height)
                                                            .coerceIn(0f, 0.92f)
                                                        dragOffsetPx = Offset.Zero
                                                        onMoveText(textAnnotation.id, newNx, newNy)
                                                    },
                                                    onDragCancel = {
                                                        dragOffsetPx = Offset.Zero
                                                    }
                                                )
                                            }
                                        }
                                        .padding(horizontal = 3.dp, vertical = 1.dp)
                                } else {
                                    Modifier
                                }
                            )
                    ) {
                        Text(
                            text = textAnnotation.text,
                            color = Color(textAnnotation.colorArgb),
                            fontSize = scaledFontSp,
                            lineHeight = scaledFontSp * 1.25f,
                            fontWeight = FontWeight.Normal
                        )
                    }
                }
        }
    }
}

private fun DrawScope.drawStrokeAnnotation(
    points: List<NormalizedPoint>,
    color: Color,
    alpha: Float,
    strokeWidthNormalized: Float,
    isHighlighter: Boolean
) {
    if (points.isEmpty()) return
    val strokeWidthPx = (strokeWidthNormalized * size.width).coerceAtLeast(1.5f)
    val tintedColor = color.copy(alpha = alpha.coerceIn(0.05f, 1f))

    if (points.size == 1) {
        val p = Offset(points[0].x * size.width, points[0].y * size.height)
        if (isHighlighter) {
            val halfStub = (strokeWidthPx * 0.25f).coerceAtLeast(2f)
            drawLine(
                color = tintedColor,
                start = Offset(p.x - halfStub, p.y),
                end = Offset(p.x + halfStub, p.y),
                strokeWidth = strokeWidthPx,
                cap = StrokeCap.Butt
            )
        } else {
            drawCircle(
                color = tintedColor,
                radius = strokeWidthPx / 2f,
                center = p
            )
        }
        return
    }

    val path = Path().apply {
        val p0 = points[0]
        moveTo(p0.x * size.width, p0.y * size.height)
        for (i in 1 until points.size - 1) {
            val currX = points[i].x * size.width
            val currY = points[i].y * size.height
            val nextX = points[i + 1].x * size.width
            val nextY = points[i + 1].y * size.height
            quadraticTo(
                currX,
                currY,
                (currX + nextX) / 2f,
                (currY + nextY) / 2f
            )
        }
        val last = points.last()
        lineTo(last.x * size.width, last.y * size.height)
    }

    drawPath(
        path = path,
        color = tintedColor,
        style = Stroke(
            width = strokeWidthPx,
            cap = if (isHighlighter) StrokeCap.Butt else StrokeCap.Round,
            join = StrokeJoin.Round
        )
    )
}

internal fun hitTestAnnotations(
    nx: Float,
    ny: Float,
    annotations: List<PdfAnnotation>,
    pageAspectRatio: Float
): List<String> {
    val safeAspect = pageAspectRatio.coerceAtLeast(0.1f)
    val hits = mutableListOf<String>()

    for (annotation in annotations) {
        when (annotation) {
            is PdfAnnotation.StrokeAnnotation -> {
                val threshold = max((annotation.strokeWidthNormalized / 2f) + 0.025f, 0.035f)
                val pts = annotation.points
                if (pts.size == 1) {
                    val dx = pts[0].x - nx
                    val dy = (pts[0].y - ny) / safeAspect
                    if (hypot(dx, dy) <= threshold) {
                        hits.add(annotation.id)
                    }
                } else {
                    for (i in 0 until pts.size - 1) {
                        val dist = pointToSegmentDistance(
                            px = nx,
                            py = ny / safeAspect,
                            ax = pts[i].x,
                            ay = pts[i].y / safeAspect,
                            bx = pts[i + 1].x,
                            by = pts[i + 1].y / safeAspect
                        )
                        if (dist <= threshold) {
                            hits.add(annotation.id)
                            break
                        }
                    }
                }
            }

            is PdfAnnotation.TextAnnotation -> {
                val lineCount = annotation.text.split('\n').size.coerceAtLeast(1)
                val maxLineChars = annotation.text.split('\n').maxOfOrNull { it.length } ?: 1
                val estWidth = (maxLineChars * annotation.fontSizeNormalized * 0.6f).coerceIn(0.10f, 0.8f)
                val estHeight = (lineCount * annotation.fontSizeNormalized * 1.3f * safeAspect).coerceIn(0.05f, 0.6f)
                val pad = 0.025f
                if (nx in (annotation.xNormalized - pad)..(annotation.xNormalized + estWidth + pad) &&
                    ny in (annotation.yNormalized - pad)..(annotation.yNormalized + estHeight + pad)
                ) {
                    hits.add(annotation.id)
                }
            }
        }
    }

    return hits
}

private fun pointToSegmentDistance(
    px: Float,
    py: Float,
    ax: Float,
    ay: Float,
    bx: Float,
    by: Float
): Float {
    val abx = bx - ax
    val aby = by - ay
    val lenSq = abx * abx + aby * aby
    if (lenSq <= 1e-8f) return hypot(px - ax, py - ay)
    val t = (((px - ax) * abx + (py - ay) * aby) / lenSq).coerceIn(0f, 1f)
    val projX = ax + t * abx
    val projY = ay + t * aby
    return hypot(px - projX, py - projY)
}

@Composable
internal fun AnnotationBottomBar(
    activeTool: AnnotationTool,
    activeColorArgb: Int,
    penStrokeWidthDp: Float,
    highlighterStrokeWidthDp: Float,
    textFontSizeSp: Float,
    canUndo: Boolean,
    canRedo: Boolean,
    onSelectTool: (AnnotationTool) -> Unit,
    onSelectColor: (Int) -> Unit,
    onPenWidthChange: (Float) -> Unit,
    onHighlighterWidthChange: (Float) -> Unit,
    onTextSizeChange: (Float) -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = PdfAllTheme.colors
    var optionsExpanded by remember { mutableStateOf(true) }
    var showFullHsvPicker by remember { mutableStateOf(false) }

    Surface(
        modifier = modifier
            .widthIn(max = 460.dp)
            .fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = palette.surface.copy(alpha = 0.96f),
        border = BorderStroke(0.5.dp, palette.hairline)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            AnimatedVisibility(visible = optionsExpanded && activeTool != AnnotationTool.ERASER) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            PresetAnnotationColors.forEach { swatchArgb ->
                                val isSelected = (swatchArgb or (0xFF shl 24)) == (activeColorArgb or (0xFF shl 24))
                                Box(
                                    modifier = Modifier
                                        .size(24.dp)
                                        .clip(CircleShape)
                                        .background(Color(swatchArgb))
                                        .border(
                                            width = if (isSelected) 2.dp else 0.75.dp,
                                            color = if (isSelected) palette.pdfRed else palette.hairline,
                                            shape = CircleShape
                                        )
                                        .clickable { onSelectColor(swatchArgb) }
                                )
                            }
                        }

                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = palette.elevatedSurface,
                            border = BorderStroke(0.75.dp, palette.hairline),
                            modifier = Modifier.clickable { showFullHsvPicker = true }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(14.dp)
                                        .clip(CircleShape)
                                        .background(Color(activeColorArgb))
                                        .border(0.75.dp, palette.hairline, CircleShape)
                                )
                                Icon(
                                    imageVector = Icons.Outlined.Palette,
                                    contentDescription = "All colours picker",
                                    tint = palette.textPrimary,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        val (label, value, range) = when (activeTool) {
                            AnnotationTool.PEN -> Triple("Width", penStrokeWidthDp, 1f..20f)
                            AnnotationTool.HIGHLIGHTER -> Triple("Width", highlighterStrokeWidthDp, 10f..36f)
                            AnnotationTool.TEXT -> Triple("Size", textFontSizeSp, 10f..36f)
                            AnnotationTool.ERASER -> Triple("Size", 16f, 10f..36f)
                        }
                        val unit = if (activeTool == AnnotationTool.TEXT) "sp" else "dp"

                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelMedium,
                            color = palette.textSecondary
                        )

                        Slider(
                            value = value,
                            onValueChange = { next ->
                                when (activeTool) {
                                    AnnotationTool.PEN -> onPenWidthChange(next)
                                    AnnotationTool.HIGHLIGHTER -> onHighlighterWidthChange(next)
                                    AnnotationTool.TEXT -> onTextSizeChange(next)
                                    AnnotationTool.ERASER -> Unit
                                }
                            },
                            valueRange = range,
                            colors = SliderDefaults.colors(
                                thumbColor = palette.primaryAction,
                                activeTrackColor = palette.pdfRed,
                                inactiveTrackColor = palette.hairline
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .height(28.dp)
                        )

                        Text(
                            text = "${value.roundToInt()} $unit",
                            style = MaterialTheme.typography.labelMedium.withTabularNumbers(),
                            color = palette.textPrimary,
                            modifier = Modifier.widthIn(min = 38.dp)
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    AnnotationToolChip(
                        icon = Icons.Outlined.Draw,
                        label = "Pen",
                        selected = activeTool == AnnotationTool.PEN,
                        onClick = { onSelectTool(AnnotationTool.PEN) }
                    )
                    AnnotationToolChip(
                        icon = Icons.Outlined.BorderColor,
                        label = "Highlight",
                        selected = activeTool == AnnotationTool.HIGHLIGHTER,
                        onClick = { onSelectTool(AnnotationTool.HIGHLIGHTER) }
                    )
                    AnnotationToolChip(
                        icon = Icons.Outlined.Title,
                        label = "Text",
                        selected = activeTool == AnnotationTool.TEXT,
                        onClick = { onSelectTool(AnnotationTool.TEXT) }
                    )
                    AnnotationToolChip(
                        icon = Icons.Outlined.AutoFixNormal,
                        label = "Erase",
                        selected = activeTool == AnnotationTool.ERASER,
                        onClick = { onSelectTool(AnnotationTool.ERASER) }
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = onUndo,
                        enabled = canUndo,
                        modifier = Modifier.size(34.dp)
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.Undo,
                            contentDescription = "Undo",
                            tint = if (canUndo) palette.textPrimary else palette.textTertiary,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                    IconButton(
                        onClick = onRedo,
                        enabled = canRedo,
                        modifier = Modifier.size(34.dp)
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.Redo,
                            contentDescription = "Redo",
                            tint = if (canRedo) palette.textPrimary else palette.textTertiary,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                    if (activeTool != AnnotationTool.ERASER) {
                        IconButton(
                            onClick = { optionsExpanded = !optionsExpanded },
                            modifier = Modifier.size(32.dp)
                        ) {
                            Icon(
                                imageVector = if (optionsExpanded) {
                                    Icons.Outlined.KeyboardArrowDown
                                } else {
                                    Icons.Outlined.KeyboardArrowUp
                                },
                                contentDescription = "Toggle tool options",
                                tint = palette.textSecondary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
        }
    }

    if (showFullHsvPicker) {
        FullHsvColorPickerDialog(
            initialColorArgb = activeColorArgb,
            onColorConfirmed = { chosenArgb ->
                onSelectColor(chosenArgb)
                showFullHsvPicker = false
            },
            onDismiss = { showFullHsvPicker = false }
        )
    }
}

@Composable
private fun AnnotationToolChip(
    icon: ImageVector,
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    val palette = PdfAllTheme.colors
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (selected) palette.primaryAction else Color.Transparent,
        border = if (selected) null else BorderStroke(0.5.dp, palette.hairline),
        modifier = Modifier.clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = if (selected) palette.onPrimaryAction else palette.textPrimary,
                modifier = Modifier.size(16.dp)
            )
            if (selected) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.onPrimaryAction
                )
            }
        }
    }
}

@Composable
internal fun FullHsvColorPickerDialog(
    initialColorArgb: Int,
    onColorConfirmed: (Int) -> Unit,
    onDismiss: () -> Unit
) {
    val palette = PdfAllTheme.colors
    val initialHsv = remember(initialColorArgb) {
        FloatArray(3).also { AndroidColor.colorToHSV(initialColorArgb, it) }
    }
    var hue by remember(initialColorArgb) { mutableFloatStateOf(initialHsv[0]) }
    var saturation by remember(initialColorArgb) { mutableFloatStateOf(initialHsv[1]) }
    var value by remember(initialColorArgb) { mutableFloatStateOf(initialHsv[2]) }
    val currentColor = Color.hsv(hue.coerceIn(0f, 360f), saturation.coerceIn(0f, 1f), value.coerceIn(0f, 1f))
    val currentArgb = currentColor.toArgb()
    var hexInput by remember(initialColorArgb) {
        mutableStateOf(String.format("#%06X", initialColorArgb and 0xFFFFFF))
    }

    fun syncHexFromHsv() {
        val argb = Color.hsv(hue.coerceIn(0f, 360f), saturation.coerceIn(0f, 1f), value.coerceIn(0f, 1f)).toArgb()
        hexInput = String.format("#%06X", argb and 0xFFFFFF)
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = palette.surface,
            border = BorderStroke(0.5.dp, palette.hairline),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Choose Any Colour",
                        style = MaterialTheme.typography.titleMedium,
                        color = palette.textPrimary
                    )
                    IconButton(onClick = onDismiss, modifier = Modifier.size(28.dp)) {
                        Icon(
                            imageVector = Icons.Outlined.Close,
                            contentDescription = "Close",
                            tint = palette.textSecondary
                        )
                    }
                }

                // 2D Saturation / Value square
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(190.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .border(0.75.dp, palette.hairline, RoundedCornerShape(12.dp))
                        .pointerInput(Unit) {
                            awaitEachGesture {
                                val down = awaitFirstDown()
                                fun updateFromPos(pos: Offset) {
                                    if (size.width > 0 && size.height > 0) {
                                        saturation = (pos.x / size.width).coerceIn(0f, 1f)
                                        value = (1f - (pos.y / size.height)).coerceIn(0f, 1f)
                                        syncHexFromHsv()
                                    }
                                }
                                updateFromPos(down.position)
                                do {
                                    val event = awaitPointerEvent()
                                    event.changes.firstOrNull { it.pressed }?.let { ch ->
                                        updateFromPos(ch.position)
                                        ch.consume()
                                    }
                                } while (event.changes.any { it.pressed })
                            }
                        }
                ) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val hueColor = Color.hsv(hue.coerceIn(0f, 360f), 1f, 1f)
                        drawRect(
                            brush = Brush.horizontalGradient(
                                colors = listOf(Color.White, hueColor)
                            )
                        )
                        drawRect(
                            brush = Brush.verticalGradient(
                                colors = listOf(Color.Transparent, Color.Black)
                            )
                        )
                        val cx = saturation.coerceIn(0f, 1f) * size.width
                        val cy = (1f - value.coerceIn(0f, 1f)) * size.height
                        drawCircle(
                            color = Color.White,
                            radius = 9.dp.toPx(),
                            center = Offset(cx, cy),
                            style = Stroke(width = 2.5.dp.toPx())
                        )
                        drawCircle(
                            color = Color.Black,
                            radius = 10.5.dp.toPx(),
                            center = Offset(cx, cy),
                            style = Stroke(width = 1.dp.toPx())
                        )
                    }
                }

                // Hue spectrum bar
                val rainbowColors = remember {
                    listOf(
                        Color(0xFFFF0000),
                        Color(0xFFFFFF00),
                        Color(0xFF00FF00),
                        Color(0xFF00FFFF),
                        Color(0xFF0000FF),
                        Color(0xFFFF00FF),
                        Color(0xFFFF0000)
                    )
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(26.dp)
                        .clip(RoundedCornerShape(13.dp))
                        .border(0.75.dp, palette.hairline, RoundedCornerShape(13.dp))
                        .pointerInput(Unit) {
                            awaitEachGesture {
                                val down = awaitFirstDown()
                                fun updateHue(pos: Offset) {
                                    if (size.width > 0) {
                                        hue = ((pos.x / size.width).coerceIn(0f, 1f)) * 360f
                                        syncHexFromHsv()
                                    }
                                }
                                updateHue(down.position)
                                do {
                                    val event = awaitPointerEvent()
                                    event.changes.firstOrNull { it.pressed }?.let { ch ->
                                        updateHue(ch.position)
                                        ch.consume()
                                    }
                                } while (event.changes.any { it.pressed })
                            }
                        }
                ) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        drawRect(brush = Brush.horizontalGradient(rainbowColors))
                        val tx = ((hue.coerceIn(0f, 360f)) / 360f) * size.width
                        val ty = size.height / 2f
                        drawCircle(
                            color = Color.White,
                            radius = 10.dp.toPx(),
                            center = Offset(tx, ty),
                            style = Stroke(width = 2.5.dp.toPx())
                        )
                        drawCircle(
                            color = Color.Black,
                            radius = 11.5.dp.toPx(),
                            center = Offset(tx, ty),
                            style = Stroke(width = 1.dp.toPx())
                        )
                    }
                }

                // Live Preview + Editable Hex code
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(currentColor)
                            .border(1.dp, palette.hairline, RoundedCornerShape(10.dp))
                    )
                    OutlinedTextField(
                        value = hexInput,
                        onValueChange = { raw ->
                            hexInput = raw.take(7).uppercase()
                            val clean = hexInput.removePrefix("#")
                            if (clean.length == 6) {
                                runCatching {
                                    val parsed = "#$clean".toColorInt()
                                    val parsedHsv = FloatArray(3)
                                    AndroidColor.colorToHSV(parsed, parsedHsv)
                                    hue = parsedHsv[0]
                                    saturation = parsedHsv[1]
                                    value = parsedHsv[2]
                                }
                            }
                        },
                        singleLine = true,
                        label = { Text("Hex") },
                        colors = editorialTextFieldColors(),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.weight(1f)
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(onClick = onDismiss) {
                        Text("Cancel", color = palette.textSecondary)
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = palette.primaryAction,
                        modifier = Modifier.clickable { onColorConfirmed(currentArgb) }
                    ) {
                        Text(
                            text = "Select Colour",
                            style = MaterialTheme.typography.labelLarge,
                            color = palette.onPrimaryAction,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun AnnotationTextDialog(
    initialText: String,
    initialFontSizeSp: Float,
    initialColorArgb: Int,
    isEditingExisting: Boolean,
    onConfirm: (text: String, fontSizeSp: Float, colorArgb: Int) -> Unit,
    onDelete: (() -> Unit)? = null,
    onDismiss: () -> Unit
) {
    val palette = PdfAllTheme.colors
    var text by remember(initialText) { mutableStateOf(initialText) }
    var fontSizeSp by remember(initialFontSizeSp) { mutableFloatStateOf(initialFontSizeSp.coerceIn(10f, 36f)) }
    var colorArgb by remember(initialColorArgb) { mutableIntStateOf(initialColorArgb) }
    var showHsvPicker by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = palette.surface,
        title = {
            Text(
                text = if (isEditingExisting) "Edit Text Annotation" else "Add Text Annotation",
                color = palette.textPrimary
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = { Text("Text") },
                    placeholder = { Text("Type note or label…") },
                    minLines = 2,
                    maxLines = 5,
                    colors = editorialTextFieldColors(),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "Size",
                        style = MaterialTheme.typography.labelMedium,
                        color = palette.textSecondary
                    )
                    Slider(
                        value = fontSizeSp,
                        onValueChange = { fontSizeSp = it },
                        valueRange = 10f..36f,
                        colors = SliderDefaults.colors(
                            thumbColor = palette.primaryAction,
                            activeTrackColor = palette.pdfRed,
                            inactiveTrackColor = palette.hairline
                        ),
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = "${fontSizeSp.roundToInt()} sp",
                        style = MaterialTheme.typography.labelMedium.withTabularNumbers(),
                        color = palette.textPrimary
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        PresetAnnotationColors.forEach { swatch ->
                            val selected = (swatch or (0xFF shl 24)) == (colorArgb or (0xFF shl 24))
                            Box(
                                modifier = Modifier
                                    .size(24.dp)
                                    .clip(CircleShape)
                                    .background(Color(swatch))
                                    .border(
                                        width = if (selected) 2.dp else 0.75.dp,
                                        color = if (selected) palette.pdfRed else palette.hairline,
                                        shape = CircleShape
                                    )
                                    .clickable { colorArgb = swatch }
                            )
                        }
                    }

                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = palette.elevatedSurface,
                        border = BorderStroke(0.75.dp, palette.hairline),
                        modifier = Modifier.clickable { showHsvPicker = true }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(14.dp)
                                    .clip(CircleShape)
                                    .background(Color(colorArgb))
                                    .border(0.75.dp, palette.hairline, CircleShape)
                            )
                            Icon(
                                imageVector = Icons.Outlined.Palette,
                                contentDescription = "All colours",
                                tint = palette.textPrimary,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(text, fontSizeSp, colorArgb) },
                enabled = text.isNotBlank()
            ) {
                Text(
                    text = if (isEditingExisting) "Apply" else "Add",
                    color = if (text.isNotBlank()) palette.pdfRed else palette.textTertiary,
                    fontWeight = FontWeight.SemiBold
                )
            }
        },
        dismissButton = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (isEditingExisting && onDelete != null) {
                    IconButton(onClick = onDelete) {
                        Icon(
                            imageVector = Icons.Outlined.DeleteOutline,
                            contentDescription = "Delete text",
                            tint = palette.pdfRed
                        )
                    }
                }
                TextButton(onClick = onDismiss) {
                    Text("Cancel", color = palette.textSecondary)
                }
            }
        }
    )

    if (showHsvPicker) {
        FullHsvColorPickerDialog(
            initialColorArgb = colorArgb,
            onColorConfirmed = { chosen ->
                colorArgb = chosen
                showHsvPicker = false
            },
            onDismiss = { showHsvPicker = false }
        )
    }
}
