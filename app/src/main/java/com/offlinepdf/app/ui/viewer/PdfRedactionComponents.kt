package com.offlinepdf.app.ui.viewer

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Redo
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.offlinepdf.app.data.engine.NormalizedRect
import com.offlinepdf.app.domain.model.RedactionBox
import com.offlinepdf.app.ui.theme.PdfAllTheme
import com.offlinepdf.app.ui.theme.withTabularNumbers
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

@Composable
internal fun PageRedactionOverlay(
    pageIndex: Int,
    pageBoxes: List<RedactionBox>,
    isRedactMode: Boolean,
    onAddBox: (pageIndex: Int, rect: NormalizedRect) -> Unit,
    onRemoveBox: (id: String) -> Unit,
    modifier: Modifier = Modifier
) {
    if (!isRedactMode && pageBoxes.isEmpty()) return

    val palette = PdfAllTheme.colors
    var pageSize by remember { mutableStateOf(IntSize.Zero) }
    var dragStartNorm by remember { mutableStateOf<Offset?>(null) }
    var dragEndNorm by remember { mutableStateOf<Offset?>(null) }
    var selectedBoxId by remember(pageBoxes, isRedactMode) {
        mutableStateOf<String?>(null)
    }

    val density = LocalDensity.current
    val dashStroke = remember(density) {
        with(density) {
            Stroke(
                width = 1.5.dp.toPx(),
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 8f), 0f)
            )
        }
    }
    val selectedStroke = remember(density) { with(density) { Stroke(width = 2.dp.toPx()) } }

    Box(
        modifier = modifier
            .fillMaxSize()
            .onSizeChanged { pageSize = it }
            .then(
                if (isRedactMode) {
                    Modifier.pointerInput(pageIndex, pageBoxes, pageSize) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            if (pageSize.width <= 0 || pageSize.height <= 0) return@awaitEachGesture

                            val startPos = down.position
                            var currentPos = startPos
                            var isDragging = false
                            var abortedForMultiTouch = false
                            val touchSlop = viewConfiguration.touchSlop

                            try {
                                do {
                                    val event = awaitPointerEvent()
                                    val pressedCount = event.changes.count { it.pressed }
                                    if (pressedCount >= 2) {
                                        abortedForMultiTouch = true
                                        dragStartNorm = null
                                        dragEndNorm = null
                                        break
                                    }

                                    val activeChange = event.changes.firstOrNull { it.pressed }
                                    if (activeChange != null) {
                                        currentPos = activeChange.position
                                        if (!isDragging && (currentPos - startPos).getDistance() > touchSlop) {
                                            isDragging = true
                                            selectedBoxId = null
                                            dragStartNorm = Offset(
                                                x = (startPos.x / pageSize.width).coerceIn(0f, 1f),
                                                y = (startPos.y / pageSize.height).coerceIn(0f, 1f)
                                            )
                                        }
                                        if (isDragging) {
                                            dragEndNorm = Offset(
                                                x = (currentPos.x / pageSize.width).coerceIn(0f, 1f),
                                                y = (currentPos.y / pageSize.height).coerceIn(0f, 1f)
                                            )
                                            activeChange.consume()
                                        }
                                    }
                                } while (event.changes.any { it.pressed })

                                if (!abortedForMultiTouch) {
                                    if (isDragging) {
                                        val s = dragStartNorm
                                        val e = dragEndNorm
                                        if (s != null && e != null) {
                                            val rect = NormalizedRect(
                                                left = min(s.x, e.x),
                                                top = min(s.y, e.y),
                                                right = max(s.x, e.x),
                                                bottom = max(s.y, e.y)
                                            )
                                            if ((rect.right - rect.left) >= 0.012f &&
                                                (rect.bottom - rect.top) >= 0.008f
                                            ) {
                                                onAddBox(pageIndex, rect)
                                            }
                                        }
                                    } else {
                                        // Tap: select or toggle existing box
                                        val nx = (startPos.x / pageSize.width).coerceIn(0f, 1f)
                                        val ny = (startPos.y / pageSize.height).coerceIn(0f, 1f)
                                        val hit = pageBoxes.lastOrNull { box ->
                                            nx in box.rect.left..box.rect.right &&
                                                ny in box.rect.top..box.rect.bottom
                                        }
                                        selectedBoxId = if (hit != null && hit.id != selectedBoxId) {
                                            hit.id
                                        } else {
                                            null
                                        }
                                    }
                                }
                            } finally {
                                dragStartNorm = null
                                dragEndNorm = null
                            }
                        }
                    }
                } else {
                    Modifier
                }
            )
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            pageBoxes.forEach { box ->
                val left = box.rect.left * size.width
                val top = box.rect.top * size.height
                val w = (box.rect.right - box.rect.left) * size.width
                val h = (box.rect.bottom - box.rect.top) * size.height

                drawRect(
                    color = Color.Black,
                    topLeft = Offset(left, top),
                    size = Size(w, h)
                )
                if (isRedactMode) {
                    val isSelected = box.id == selectedBoxId
                    drawRect(
                        color = if (isSelected) Color(0xFFFF453A) else Color(0xFFFF9F0A),
                        topLeft = Offset(left, top),
                        size = Size(w, h),
                        style = if (isSelected) selectedStroke else dashStroke
                    )
                }
            }

            val s = dragStartNorm
            val e = dragEndNorm
            if (s != null && e != null) {
                val left = min(s.x, e.x) * size.width
                val top = min(s.y, e.y) * size.height
                val w = abs(e.x - s.x) * size.width
                val h = abs(e.y - s.y) * size.height
                drawRect(
                    color = Color.Black.copy(alpha = 0.88f),
                    topLeft = Offset(left, top),
                    size = Size(w, h)
                )
                drawRect(
                    color = Color(0xFFFF453A),
                    topLeft = Offset(left, top),
                    size = Size(w, h),
                    style = dashStroke
                )
            }
        }

        if (isRedactMode && pageSize.width > 0 && pageSize.height > 0) {
            val selectedBox = pageBoxes.firstOrNull { it.id == selectedBoxId }
            if (selectedBox != null) {
                val badgeX = (selectedBox.rect.left * pageSize.width)
                    .roundToInt()
                    .coerceIn(0, (pageSize.width - 140).coerceAtLeast(0))
                val badgeY = ((selectedBox.rect.top * pageSize.height) - 70)
                    .roundToInt()
                    .coerceAtLeast(4)

                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = palette.pdfRed,
                    modifier = Modifier
                        .offset { IntOffset(badgeX, badgeY) }
                        .clickable {
                            selectedBoxId = null
                            onRemoveBox(selectedBox.id)
                        }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Close,
                            contentDescription = "Remove redaction box",
                            tint = Color.White,
                            modifier = Modifier.size(13.dp)
                        )
                        Text(
                            text = "Remove",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun RedactionBottomBar(
    totalBoxes: Int,
    pageCountWithBoxes: Int,
    currentPageHasBoxes: Boolean,
    canUndo: Boolean,
    canRedo: Boolean,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onClearCurrentPage: () -> Unit,
    onExitRedactMode: () -> Unit,
    onApplyRedactionClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = PdfAllTheme.colors
    val statusText = if (totalBoxes == 0) {
        "Drag on page to redact • Pinch to zoom"
    } else {
        val boxWord = if (totalBoxes == 1) "box" else "boxes"
        val pageWord = if (pageCountWithBoxes == 1) "page" else "pages"
        "$totalBoxes $boxWord on $pageCountWithBoxes $pageWord"
    }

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
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = palette.elevatedSurface,
                    border = BorderStroke(0.5.dp, palette.hairline)
                ) {
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.labelMedium.withTabularNumbers(),
                        color = palette.textPrimary,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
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
                            contentDescription = "Undo redaction",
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
                            contentDescription = "Redo redaction",
                            tint = if (canRedo) palette.textPrimary else palette.textTertiary,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                    IconButton(
                        onClick = onClearCurrentPage,
                        enabled = currentPageHasBoxes,
                        modifier = Modifier.size(34.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.DeleteSweep,
                            contentDescription = "Clear redactions on page",
                            tint = if (currentPageHasBoxes) palette.pdfRed else palette.textTertiary,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                TextButton(onClick = onExitRedactMode) {
                    Text("Cancel", color = palette.textSecondary)
                }

                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = if (totalBoxes > 0) palette.pdfRed else palette.elevatedSurface,
                    modifier = Modifier.clickable(
                        enabled = totalBoxes > 0,
                        onClick = onApplyRedactionClick
                    )
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Security,
                            contentDescription = null,
                            tint = if (totalBoxes > 0) Color.White else palette.textTertiary,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = "Apply Redaction",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = if (totalBoxes > 0) Color.White else palette.textTertiary
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun ApplyRedactionConfirmDialog(
    totalBoxes: Int,
    pageCountWithBoxes: Int,
    onConfirm: (stripMetadata: Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    val palette = PdfAllTheme.colors
    var stripMetadata by remember { mutableStateOf(true) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = palette.surface,
        title = {
            Text(
                text = "Apply Permanent Redaction?",
                color = palette.textPrimary
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = "$totalBoxes redaction box(es) across $pageCountWithBoxes page(s) will be permanently flattened into images so hidden text cannot be copied or recovered. Your original PDF will not be overwritten.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.textSecondary
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { stripMetadata = !stripMetadata },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(
                        checked = stripMetadata,
                        onCheckedChange = { stripMetadata = it },
                        colors = CheckboxDefaults.colors(
                            checkedColor = palette.pdfRed,
                            uncheckedColor = palette.textSecondary
                        )
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Strip hidden PDF metadata (Author, Creator, Dates)",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textPrimary
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(stripMetadata) }) {
                Text(
                    text = "Redact & Save",
                    color = palette.pdfRed,
                    fontWeight = FontWeight.SemiBold
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = palette.textSecondary)
            }
        }
    )
}
