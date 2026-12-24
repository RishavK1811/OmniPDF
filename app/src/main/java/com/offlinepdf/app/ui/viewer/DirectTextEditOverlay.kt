package com.offlinepdf.app.ui.viewer

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Redo
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.offlinepdf.app.data.engine.EditableTextSpan
import com.offlinepdf.app.data.engine.PageEditabilityStatus
import java.util.Locale
import kotlin.math.roundToInt

const val FONT_FALLBACK_SNACKBAR_MESSAGE =
    "Applied with standard fallback font for unsupported characters."

private val SUBSET_PREFIX_REGEX = Regex("^[A-Z]{6}\\+")

private data class ScaledSpanDrawBox(
    val spanId: String,
    val topLeft: Offset,
    val size: Size
)

/**
 * Tap-to-edit overlay filling the exact rendered PDF page box (inside the viewer's zoom/pan layer).
 *
 * Highlights editable vector text spans with translucent rounded rectangles and uses pixel-padded
 * hit testing so small lines of text remain easy to tap.
 */
@Composable
fun DirectTextEditOverlay(
    spans: List<EditableTextSpan>,
    selectedSpanId: String?,
    isBusy: Boolean,
    onSpanTap: (EditableTextSpan) -> Unit,
    modifier: Modifier = Modifier,
    pageIndex: Int? = null
) {
    val colorScheme = MaterialTheme.colorScheme
    val density = LocalDensity.current
    val touchPaddingPx = remember(density) { with(density) { 8.dp.toPx() } }
    val cornerRadius = remember(density) {
        with(density) { CornerRadius(3.dp.toPx(), 3.dp.toPx()) }
    }
    val normalFill = remember(colorScheme.primary) { colorScheme.primary.copy(alpha = 0.08f) }
    val normalStrokeColor = remember(colorScheme.primary) { colorScheme.primary.copy(alpha = 0.45f) }
    val normalStroke = remember(density) {
        with(density) {
            Stroke(
                width = 1.dp.toPx(),
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 6f), 0f)
            )
        }
    }
    val selectedFill = remember(colorScheme.primary) { colorScheme.primary.copy(alpha = 0.22f) }
    val selectedStrokeColor = colorScheme.primary
    val selectedStroke = remember(density) { with(density) { Stroke(width = 2.dp.toPx()) } }
    val currentOnSpanTap by rememberUpdatedState(onSpanTap)
    var pageSize by remember { mutableStateOf(IntSize.Zero) }
    val visibleSpans = remember(spans, pageIndex) {
        if (pageIndex == null) spans else spans.filter { it.pageIndex == pageIndex }
    }
    val scaledBoxes = remember(visibleSpans, pageSize) {
        if (pageSize.width <= 0 || pageSize.height <= 0 || visibleSpans.isEmpty()) {
            emptyList()
        } else {
            val pageW = pageSize.width.toFloat()
            val pageH = pageSize.height.toFloat()
            visibleSpans.map { span ->
                val box = DirectTextEditGeometry.normalizedToPagePixels(
                    rect = span.normalizedBounds,
                    pageWidthPx = pageW,
                    pageHeightPx = pageH,
                    spanId = span.id
                )
                ScaledSpanDrawBox(
                    spanId = span.id,
                    topLeft = Offset(box.leftPx, box.topPx),
                    size = Size(box.widthPx.coerceAtLeast(2f), box.heightPx.coerceAtLeast(2f))
                )
            }
        }
    }

    val overlayDescription = when {
        isBusy -> "Updating editable text overlay"
        visibleSpans.isEmpty() -> "Direct text edit overlay with no editable text regions on this page"
        visibleSpans.size == 1 -> "Direct text edit overlay with 1 editable text region. Tap to edit."
        else -> "Direct text edit overlay with ${visibleSpans.size} editable text regions. Tap to edit."
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .onSizeChanged { pageSize = it }
            .semantics { contentDescription = overlayDescription }
            .then(
                if (!isBusy) {
                    Modifier.pointerInput(visibleSpans, pageSize, touchPaddingPx) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            if (pageSize.width <= 0 || pageSize.height <= 0) return@awaitEachGesture

                            val downPosition = down.position
                            val pointerId = down.id
                            val touchSlop = viewConfiguration.touchSlop

                            while (true) {
                                val event = awaitPointerEvent()
                                if (event.changes.any { it.id != pointerId && it.pressed }) break

                                val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                                if (change.isConsumed) break
                                if ((change.position - downPosition).getDistance() > touchSlop) break

                                if (!change.pressed) {
                                    val hit = DirectTextEditGeometry.findHitSpanInPixels(
                                        spans = visibleSpans,
                                        tapX = downPosition.x,
                                        tapY = downPosition.y,
                                        pageWidthPx = pageSize.width.toFloat(),
                                        pageHeightPx = pageSize.height.toFloat(),
                                        touchPaddingPx = touchPaddingPx
                                    )
                                    if (hit != null) {
                                        change.consume()
                                        currentOnSpanTap(hit)
                                    }
                                    break
                                }
                            }
                        }
                    }
                } else {
                    Modifier
                }
            )
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            scaledBoxes.forEach { box ->
                val isSelected = box.spanId == selectedSpanId

                drawRoundRect(
                    color = if (isSelected) selectedFill else normalFill,
                    topLeft = box.topLeft,
                    size = box.size,
                    cornerRadius = cornerRadius
                )
                drawRoundRect(
                    color = if (isSelected) selectedStrokeColor else normalStrokeColor,
                    topLeft = box.topLeft,
                    size = box.size,
                    cornerRadius = cornerRadius,
                    style = if (isSelected) selectedStroke else normalStroke
                )
            }
        }

        if (isBusy) {
            Surface(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 12.dp)
                    .semantics { contentDescription = "Processing text edit" },
                shape = RoundedCornerShape(999.dp),
                color = colorScheme.surfaceContainerHigh.copy(alpha = 0.94f),
                border = BorderStroke(0.5.dp, colorScheme.outline)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(14.dp),
                        strokeWidth = 2.dp,
                        color = colorScheme.primary
                    )
                    Text(
                        text = "Updating…",
                        style = MaterialTheme.typography.labelMedium,
                        color = colorScheme.onSurface
                    )
                }
            }
        }
    }
}

/**
 * Informational Material 3 banner shown when the active page cannot be edited directly.
 * Renders nothing for [PageEditabilityStatus.EDITABLE].
 */
@Composable
fun DirectTextEditBanner(
    status: PageEditabilityStatus,
    modifier: Modifier = Modifier,
    reason: String? = null
) {
    if (status == PageEditabilityStatus.EDITABLE) return

    val colorScheme = MaterialTheme.colorScheme
    val isUnsupported = status == PageEditabilityStatus.ENCRYPTED_OR_UNSUPPORTED
    val icon = if (isUnsupported) Icons.Outlined.Lock else Icons.Outlined.WarningAmber
    val accentColor = if (isUnsupported) colorScheme.error else colorScheme.primary
    val title = if (isUnsupported) {
        "Editing unavailable on this page"
    } else {
        "No editable vector text"
    }
    val cleanedReason = reason?.trim()?.takeIf { it.isNotEmpty() }
    val description = when {
        cleanedReason != null && cleanedReason.contains("selectable vector text", ignoreCase = true) -> {
            cleanedReason
        }
        cleanedReason != null -> {
            "$cleanedReason Direct text editing requires selectable vector text."
        }
        isUnsupported -> {
            "This page is encrypted or uses unsupported content streams. Direct text editing requires unlocked, selectable vector text."
        }
        else -> {
            "This page appears to be scanned or image-only. Direct text editing requires selectable vector text."
        }
    }

    Surface(
        modifier = modifier
            .widthIn(max = 460.dp)
            .fillMaxWidth()
            .semantics { contentDescription = "$title. $description" },
        shape = RoundedCornerShape(16.dp),
        color = colorScheme.surfaceContainerHigh.copy(alpha = 0.96f),
        border = BorderStroke(0.75.dp, accentColor.copy(alpha = 0.45f))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = accentColor,
                modifier = Modifier
                    .padding(top = 1.dp)
                    .size(20.dp)
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = colorScheme.onSurface
                )
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

/**
 * Compact floating Material 3 toolbar displayed while direct PDF text editing mode is active.
 */
@Composable
fun DirectTextEditToolbar(
    canUndo: Boolean,
    canRedo: Boolean,
    isBusy: Boolean,
    isSaving: Boolean,
    hasUnsavedChanges: Boolean,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onSaveCopy: () -> Unit,
    onExit: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    val undoEnabled = canUndo && !isBusy && !isSaving
    val redoEnabled = canRedo && !isBusy && !isSaving
    val saveEnabled = !isBusy && !isSaving && hasUnsavedChanges

    Surface(
        modifier = modifier
            .widthIn(max = 460.dp)
            .fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = colorScheme.surface.copy(alpha = 0.96f),
        border = BorderStroke(0.5.dp, colorScheme.outline)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = onExit,
                enabled = !isSaving,
                modifier = Modifier.size(48.dp)
            ) {
                Icon(
                    imageVector = Icons.Outlined.Close,
                    contentDescription = "Exit text editing",
                    tint = if (!isSaving) colorScheme.onSurface else colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                    modifier = Modifier.size(20.dp)
                )
            }

            IconButton(
                onClick = onUndo,
                enabled = undoEnabled,
                modifier = Modifier.size(48.dp)
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.Undo,
                    contentDescription = "Undo text edit",
                    tint = if (undoEnabled) colorScheme.onSurface else colorScheme.onSurfaceVariant.copy(alpha = 0.38f),
                    modifier = Modifier.size(20.dp)
                )
            }

            IconButton(
                onClick = onRedo,
                enabled = redoEnabled,
                modifier = Modifier.size(48.dp)
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.Redo,
                    contentDescription = "Redo text edit",
                    tint = if (redoEnabled) colorScheme.onSurface else colorScheme.onSurfaceVariant.copy(alpha = 0.38f),
                    modifier = Modifier.size(20.dp)
                )
            }

            Spacer(modifier = Modifier.weight(1f))

            Button(
                onClick = onSaveCopy,
                enabled = saveEnabled,
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                modifier = Modifier
                    .semantics {
                        contentDescription = if (isSaving) {
                            "Saving edited PDF copy"
                        } else {
                            "Save edited PDF copy"
                        }
                    }
            ) {
                if (isSaving) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = colorScheme.onSurface.copy(alpha = 0.6f)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Saving…",
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                } else {
                    Icon(
                        imageVector = Icons.Outlined.Save,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Save Copy",
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

/**
 * Material 3 modal bottom sheet for editing the text of a single selected [EditableTextSpan].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TextEditBottomSheet(
    span: EditableTextSpan,
    isApplying: Boolean,
    errorMessage: String? = null,
    onApply: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var editedText by remember(span.id) { mutableStateOf(span.text) }
    val canApply = !isApplying && editedText != span.text
    val displayFontName = remember(span.fontName) { formatFontDisplayName(span.fontName) }
    val displayFontSize = remember(span.fontSize) { formatFontSizePt(span.fontSize) }

    ModalBottomSheet(
        onDismissRequest = { if (!isApplying) onDismiss() },
        sheetState = sheetState,
        containerColor = colorScheme.surface,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        dragHandle = {
            BottomSheetDefaults.DragHandle(color = colorScheme.onSurfaceVariant.copy(alpha = 0.5f))
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "Edit Text",
                style = MaterialTheme.typography.titleLarge,
                color = colorScheme.onSurface
            )

            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = colorScheme.surfaceVariant,
                border = BorderStroke(0.5.dp, colorScheme.outline)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = "ORIGINAL",
                        style = MaterialTheme.typography.labelSmall,
                        color = colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = span.text,
                        style = MaterialTheme.typography.bodyMedium,
                        color = colorScheme.onSurface
                    )
                }
            }

            Text(
                text = "$displayFontName · $displayFontSize · ${span.operatorName}",
                style = MaterialTheme.typography.bodySmall,
                color = colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            OutlinedTextField(
                value = editedText,
                onValueChange = { editedText = it },
                enabled = !isApplying,
                label = { Text("Replacement text") },
                isError = errorMessage != null,
                supportingText = when {
                    errorMessage != null -> {
                        {
                            Text(
                                text = errorMessage,
                                color = colorScheme.error
                            )
                        }
                    }
                    editedText.isEmpty() && span.text.isNotEmpty() -> {
                        {
                            Text(
                                text = "Applying empty text removes this text span.",
                                color = colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    else -> null
                },
                trailingIcon = if (editedText.isNotEmpty() && !isApplying) {
                    {
                        IconButton(onClick = { editedText = "" }) {
                            Icon(
                                imageVector = Icons.Outlined.Close,
                                contentDescription = "Clear text",
                                tint = colorScheme.onSurfaceVariant
                            )
                        }
                    }
                } else {
                    null
                },
                minLines = 1,
                maxLines = 4,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(
                    onDone = {
                        if (canApply) onApply(editedText)
                    }
                ),
                shape = RoundedCornerShape(12.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = colorScheme.primary,
                    unfocusedBorderColor = colorScheme.outline,
                    errorBorderColor = colorScheme.error,
                    focusedTextColor = colorScheme.onSurface,
                    unfocusedTextColor = colorScheme.onSurface,
                    cursorColor = colorScheme.primary,
                    focusedLabelColor = colorScheme.primary,
                    unfocusedLabelColor = colorScheme.onSurfaceVariant
                ),
                modifier = Modifier.fillMaxWidth()
            )

            Spacer(modifier = Modifier.height(4.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(
                    onClick = onDismiss,
                    enabled = !isApplying
                ) {
                    Text(
                        text = "Cancel",
                        color = colorScheme.onSurfaceVariant
                    )
                }

                Spacer(modifier = Modifier.width(8.dp))

                Button(
                    onClick = { onApply(editedText) },
                    enabled = canApply,
                    shape = RoundedCornerShape(12.dp)
                ) {
                    if (isApplying) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = colorScheme.onSurface.copy(alpha = 0.6f)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Applying…")
                    } else {
                        Text("Apply")
                    }
                }
            }
        }
    }
}

/**
 * Confirmation dialog shown when exiting direct text edit mode with unsaved changes.
 */
@Composable
fun DiscardDirectEditsDialog(
    onDiscard: () -> Unit,
    onKeepEditing: () -> Unit,
    onSaveCopy: (() -> Unit)? = null
) {
    val colorScheme = MaterialTheme.colorScheme

    AlertDialog(
        onDismissRequest = onKeepEditing,
        containerColor = colorScheme.surface,
        title = {
            Text(
                text = "Unsaved text edits",
                color = colorScheme.onSurface
            )
        },
        text = {
            Text(
                text = "You have unsaved text edits in this temporary working copy. Exiting now will discard them. Your original PDF will not be changed.",
                style = MaterialTheme.typography.bodyMedium,
                color = colorScheme.onSurfaceVariant
            )
        },
        confirmButton = {
            if (onSaveCopy != null) {
                Button(
                    onClick = onSaveCopy,
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text("Save Copy")
                }
            } else {
                TextButton(onClick = onDiscard) {
                    Text(
                        text = "Discard",
                        color = colorScheme.error,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        },
        dismissButton = {
            if (onSaveCopy != null) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(onClick = onKeepEditing) {
                        Text(
                            text = "Keep Editing",
                            color = colorScheme.onSurfaceVariant
                        )
                    }
                    TextButton(onClick = onDiscard) {
                        Text(
                            text = "Discard",
                            color = colorScheme.error,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            } else {
                TextButton(onClick = onKeepEditing) {
                    Text(
                        text = "Keep Editing",
                        color = colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    )
}

internal fun formatFontDisplayName(rawFontName: String): String {
    val trimmed = rawFontName.trim()
    if (trimmed.isEmpty()) return "Unknown font"
    val stripped = trimmed.replace(SUBSET_PREFIX_REGEX, "").trim()
    return stripped.ifEmpty { trimmed }
}

private fun formatFontSizePt(fontSize: Float): String {
    if (!fontSize.isFinite() || fontSize <= 0f) return "—"
    val tenths = (fontSize * 10f).roundToInt()
    return if (tenths % 10 == 0) {
        "${tenths / 10} pt"
    } else {
        String.format(Locale.US, "%.1f pt", tenths / 10f)
    }
}
