package com.offlinepdf.app.ui.viewer

import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Paint as AndroidPaint
import android.graphics.Path as AndroidPath
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.graphics.createBitmap
import com.offlinepdf.app.ui.components.PrimaryActionButton
import com.offlinepdf.app.ui.components.editorialTextFieldColors
import com.offlinepdf.app.ui.theme.PdfAllTheme
import com.offlinepdf.app.ui.theme.withTabularNumbers
import kotlin.math.roundToInt

private data class SignatureStroke(
    val points: List<Offset>,
    val colorArgb: Int,
    val strokeWidthPx: Float
)

private val SignatureInkSwatches = listOf(
    0xFF111113.toInt() to "Black",
    0xFF1D4ED8.toInt() to "Royal Blue",
    0xFF0F172A.toInt() to "Dark Navy"
)

private const val SIGNATURE_EXPORT_WIDTH_PX = 960

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SignaturePadSheet(
    isSaving: Boolean,
    errorMessage: String?,
    onSaveSignature: (label: String, bitmap: Bitmap) -> Unit,
    onDismiss: () -> Unit
) {
    val palette = PdfAllTheme.colors
    val density = LocalDensity.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var label by remember { mutableStateOf("") }
    var selectedColorArgb by remember { mutableIntStateOf(SignatureInkSwatches.first().first) }
    var strokeWidthDp by remember { mutableFloatStateOf(3.8f) }
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    var localError by remember(errorMessage) { mutableStateOf(errorMessage) }

    val completedStrokes = remember { mutableStateListOf<SignatureStroke>() }
    var activePoints by remember { mutableStateOf<List<Offset>>(emptyList()) }

    ModalBottomSheet(
        onDismissRequest = { if (!isSaving) onDismiss() },
        sheetState = sheetState,
        containerColor = palette.surface,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        dragHandle = {
            BottomSheetDefaults.DragHandle(color = palette.textTertiary.copy(alpha = 0.5f))
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Draw Signature",
                    style = MaterialTheme.typography.titleLarge,
                    color = palette.textPrimary
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = {
                            if (completedStrokes.isNotEmpty()) {
                                completedStrokes.removeAt(completedStrokes.lastIndex)
                                localError = null
                            }
                        },
                        enabled = completedStrokes.isNotEmpty() && !isSaving,
                        modifier = Modifier.size(36.dp)
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.Undo,
                            contentDescription = "Undo stroke",
                            tint = if (completedStrokes.isNotEmpty()) palette.textPrimary else palette.textTertiary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    IconButton(
                        onClick = {
                            completedStrokes.clear()
                            activePoints = emptyList()
                            localError = null
                        },
                        enabled = completedStrokes.isNotEmpty() && !isSaving,
                        modifier = Modifier.size(36.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.DeleteOutline,
                            contentDescription = "Clear signature pad",
                            tint = if (completedStrokes.isNotEmpty()) palette.pdfRed else palette.textTertiary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }

            OutlinedTextField(
                value = label,
                onValueChange = { label = it.take(48) },
                label = { Text("Label (optional)") },
                placeholder = { Text("e.g. Main Signature, Initials") },
                singleLine = true,
                enabled = !isSaving,
                shape = RoundedCornerShape(12.dp),
                colors = editorialTextFieldColors(),
                modifier = Modifier.fillMaxWidth()
            )

            // Crisp paper drawing pad
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(210.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color.White)
                    .border(1.dp, palette.hairline, RoundedCornerShape(14.dp))
                    .onSizeChanged { canvasSize = it }
                    .pointerInput(selectedColorArgb, strokeWidthDp, isSaving) {
                        if (isSaving) return@pointerInput
                        awaitEachGesture {
                            val down = awaitFirstDown()
                            val strokePx = with(density) { strokeWidthDp.dp.toPx() }
                            val collected = mutableListOf(down.position)
                            activePoints = collected.toList()
                            localError = null
                            down.consume()

                            do {
                                val event = awaitPointerEvent()
                                val primary = event.changes.firstOrNull { it.pressed }
                                if (primary != null) {
                                    val last = collected.last()
                                    if ((primary.position - last).getDistance() >= 1.5f) {
                                        collected.add(primary.position)
                                        activePoints = collected.toList()
                                    }
                                    primary.consume()
                                }
                            } while (event.changes.any { it.pressed })

                            if (collected.isNotEmpty()) {
                                completedStrokes.add(
                                    SignatureStroke(
                                        points = collected.toList(),
                                        colorArgb = selectedColorArgb,
                                        strokeWidthPx = strokePx
                                    )
                                )
                            }
                            activePoints = emptyList()
                        }
                    }
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    // Subtle signature baseline guide
                    val guideY = size.height * 0.74f
                    drawLine(
                        color = Color(0xFFD1D5DB),
                        start = Offset(24.dp.toPx(), guideY),
                        end = Offset(size.width - 24.dp.toPx(), guideY),
                        strokeWidth = 1.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f), 0f)
                    )

                    for (stroke in completedStrokes) {
                        drawSmoothStroke(stroke.points, Color(stroke.colorArgb), stroke.strokeWidthPx)
                    }
                    if (activePoints.isNotEmpty()) {
                        drawSmoothStroke(
                            points = activePoints,
                            color = Color(selectedColorArgb),
                            widthPx = strokeWidthDp.dp.toPx()
                        )
                    }
                }

                if (completedStrokes.isEmpty() && activePoints.isEmpty()) {
                    Text(
                        text = "Sign here with your finger",
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color(0xFF9CA3AF),
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(bottom = 16.dp)
                    )
                }
            }

            // Ink swatches + stroke width
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                SignatureInkSwatches.forEach { (swatchArgb, name) ->
                    val isSelected = selectedColorArgb == swatchArgb
                    Surface(
                        shape = CircleShape,
                        color = Color(swatchArgb),
                        border = BorderStroke(
                            width = if (isSelected) 2.dp else 0.75.dp,
                            color = if (isSelected) palette.pdfRed else palette.hairline
                        ),
                        modifier = Modifier
                            .size(30.dp)
                            .clickable(enabled = !isSaving) { selectedColorArgb = swatchArgb }
                    ) {
                        if (isSelected) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Outlined.Check,
                                    contentDescription = "$name ink selected",
                                    tint = Color.White,
                                    modifier = Modifier.size(15.dp)
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.width(6.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "Stroke",
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.textSecondary
                        )
                        Text(
                            text = "${strokeWidthDp.roundToInt()} pt",
                            style = MaterialTheme.typography.labelSmall.withTabularNumbers(),
                            fontWeight = FontWeight.SemiBold,
                            color = palette.textPrimary
                        )
                    }
                    Slider(
                        value = strokeWidthDp,
                        onValueChange = { strokeWidthDp = it },
                        valueRange = 2f..10f,
                        enabled = !isSaving,
                        colors = SliderDefaults.colors(
                            thumbColor = palette.primaryAction,
                            activeTrackColor = palette.primaryAction,
                            inactiveTrackColor = palette.hairline
                        ),
                        modifier = Modifier.height(26.dp)
                    )
                }
            }

            if (localError != null) {
                Text(
                    text = localError.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.pdfRed
                )
            }

            PrimaryActionButton(
                text = if (isSaving) "Saving..." else "Save to Vault",
                enabled = !isSaving && completedStrokes.isNotEmpty(),
                onClick = {
                    val bitmap = renderStrokesToTransparentBitmap(
                        strokes = completedStrokes.toList(),
                        canvasSize = canvasSize
                    )
                    if (bitmap == null) {
                        localError = "Draw your signature before saving."
                    } else {
                        onSaveSignature(label, bitmap)
                    }
                }
            )

            Box(
                modifier = Modifier.fillMaxWidth(),
                contentAlignment = Alignment.Center
            ) {
                TextButton(
                    onClick = onDismiss,
                    enabled = !isSaving
                ) {
                    Text("Cancel", color = palette.textSecondary)
                }
            }
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawSmoothStroke(
    points: List<Offset>,
    color: Color,
    widthPx: Float
) {
    if (points.isEmpty()) return
    if (points.size == 1) {
        drawCircle(color = color, radius = widthPx / 2f, center = points.first())
        return
    }
    val path = Path().apply {
        moveTo(points[0].x, points[0].y)
        for (i in 1 until points.size) {
            val prev = points[i - 1]
            val curr = points[i]
            val midX = (prev.x + curr.x) / 2f
            val midY = (prev.y + curr.y) / 2f
            quadraticTo(prev.x, prev.y, midX, midY)
        }
        val last = points.last()
        lineTo(last.x, last.y)
    }
    drawPath(
        path = path,
        color = color,
        style = Stroke(
            width = widthPx,
            cap = StrokeCap.Round,
            join = StrokeJoin.Round
        )
    )
}

private fun renderStrokesToTransparentBitmap(
    strokes: List<SignatureStroke>,
    canvasSize: IntSize
): Bitmap? {
    if (strokes.isEmpty() || canvasSize.width <= 0 || canvasSize.height <= 0) return null
    val scale = SIGNATURE_EXPORT_WIDTH_PX.toFloat() / canvasSize.width.toFloat()
    val exportW = SIGNATURE_EXPORT_WIDTH_PX
    val exportH = (canvasSize.height * scale).roundToInt().coerceIn(64, 1200)
    val bitmap = createBitmap(exportW, exportH)
    val canvas = AndroidCanvas(bitmap)
    val paint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        style = AndroidPaint.Style.STROKE
        strokeCap = AndroidPaint.Cap.ROUND
        strokeJoin = AndroidPaint.Join.ROUND
    }
    val dotPaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        style = AndroidPaint.Style.FILL
    }

    for (stroke in strokes) {
        if (stroke.points.isEmpty()) continue
        if (stroke.points.size == 1) {
            val p = stroke.points.first()
            dotPaint.color = stroke.colorArgb
            canvas.drawCircle(p.x * scale, p.y * scale, (stroke.strokeWidthPx * scale) / 2f, dotPaint)
            continue
        }
        paint.color = stroke.colorArgb
        paint.strokeWidth = (stroke.strokeWidthPx * scale).coerceAtLeast(2f)
        val path = AndroidPath().apply {
            moveTo(stroke.points[0].x * scale, stroke.points[0].y * scale)
            for (i in 1 until stroke.points.size) {
                val prev = stroke.points[i - 1]
                val curr = stroke.points[i]
                val midX = ((prev.x + curr.x) / 2f) * scale
                val midY = ((prev.y + curr.y) / 2f) * scale
                quadTo(prev.x * scale, prev.y * scale, midX, midY)
            }
            val last = stroke.points.last()
            lineTo(last.x * scale, last.y * scale)
        }
        canvas.drawPath(path, paint)
    }
    return bitmap
}
