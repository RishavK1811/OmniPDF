package com.offlinepdf.app.ui.viewer

import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Redo
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.OpenInFull
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.offlinepdf.app.domain.model.PlacedSignature
import com.offlinepdf.app.domain.model.SavedSignature
import com.offlinepdf.app.ui.theme.PdfAllTheme
import com.offlinepdf.app.ui.theme.withTabularNumbers
import kotlin.math.roundToInt

private const val MIN_SIGNATURE_NORMALIZED_WIDTH = 0.10f

@Composable
internal fun PageSignatureOverlay(
    pageSignatures: List<PlacedSignature>,
    signatureBitmaps: Map<String, Bitmap>,
    savedSignatures: List<SavedSignature>,
    isSignMode: Boolean,
    selectedSignatureId: String?,
    onSelectSignature: (String?) -> Unit,
    onUpdateSignature: (id: String, left: Float, top: Float, width: Float, height: Float) -> Unit,
    onRemoveSignature: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    if (!isSignMode && pageSignatures.isEmpty()) return

    val palette = PdfAllTheme.colors
    val density = LocalDensity.current
    var pageSize by remember { mutableStateOf(IntSize.Zero) }
    val handleSizePx = with(density) { 26.dp.toPx() }

    Box(
        modifier = modifier
            .fillMaxSize()
            .onSizeChanged { pageSize = it }
    ) {
        if (pageSize.width <= 0 || pageSize.height <= 0) return@Box
        val pageW = pageSize.width.toFloat()
        val pageH = pageSize.height.toFloat()
        val pageAspectRatio = (pageW / pageH).coerceAtLeast(0.1f)

        pageSignatures.forEach { sig ->
            val bitmap = signatureBitmaps[sig.signatureId]
            val meta = savedSignatures.firstOrNull { it.id == sig.signatureId }
            val sigAspectRatio = when {
                bitmap != null && !bitmap.isRecycled && bitmap.height > 0 ->
                    (bitmap.width.toFloat() / bitmap.height.toFloat()).coerceIn(0.1f, 10f)
                meta != null -> meta.aspectRatio.coerceIn(0.1f, 10f)
                else -> 2.5f
            }
            val isSelected = isSignMode && sig.id == selectedSignatureId

            var liveLeft by remember(sig.id, sig.normalizedLeft) { mutableFloatStateOf(sig.normalizedLeft) }
            var liveTop by remember(sig.id, sig.normalizedTop) { mutableFloatStateOf(sig.normalizedTop) }
            var liveWidth by remember(sig.id, sig.normalizedWidth) { mutableFloatStateOf(sig.normalizedWidth) }
            var liveHeight by remember(sig.id, sig.normalizedHeight) { mutableFloatStateOf(sig.normalizedHeight) }

            val boxWidthDp = with(density) { (liveWidth * pageW).toDp() }
            val boxHeightDp = with(density) { (liveHeight * pageH).toDp() }
            val offsetX = (liveLeft * pageW).roundToInt()
            val offsetY = (liveTop * pageH).roundToInt()

            Box(
                modifier = Modifier
                    .offset { IntOffset(offsetX, offsetY) }
                    .size(width = boxWidthDp, height = boxHeightDp)
                    .then(
                        if (isSignMode) {
                            Modifier
                                .border(
                                    width = if (isSelected) 1.75.dp else 1.dp,
                                    color = if (isSelected) palette.pdfRed else palette.pdfRed.copy(alpha = 0.45f),
                                    shape = RoundedCornerShape(6.dp)
                                )
                                .pointerInput(sig.id, pageSize) {
                                    awaitEachGesture {
                                        val down = awaitFirstDown(requireUnconsumed = true)
                                        onSelectSignature(sig.id)
                                        val startX = down.position.x
                                        val startY = down.position.y
                                        val originLeft = liveLeft
                                        val originTop = liveTop
                                        var moved = false
                                        var abortedForMultiTouch = false
                                        val touchSlop = viewConfiguration.touchSlop

                                        down.consume()
                                        var curLeft = originLeft
                                        var curTop = originTop

                                        do {
                                            val event = awaitPointerEvent()
                                            val pressedCount = event.changes.count { it.pressed }
                                            if (pressedCount >= 2) {
                                                abortedForMultiTouch = true
                                                break
                                            }
                                            val active = event.changes.firstOrNull { it.pressed } ?: continue
                                            val dx = active.position.x - startX
                                            val dy = active.position.y - startY
                                            if (!moved && (kotlin.math.hypot(dx, dy) > touchSlop)) {
                                                moved = true
                                            }
                                            if (moved) {
                                                curLeft = (originLeft + dx / pageW)
                                                    .coerceIn(0f, (1f - liveWidth).coerceAtLeast(0f))
                                                curTop = (originTop + dy / pageH)
                                                    .coerceIn(0f, (1f - liveHeight).coerceAtLeast(0f))
                                                liveLeft = curLeft
                                                liveTop = curTop
                                                active.consume()
                                            }
                                        } while (event.changes.any { it.pressed })

                                        if (!abortedForMultiTouch && moved) {
                                            onUpdateSignature(sig.id, curLeft, curTop, liveWidth, liveHeight)
                                        } else if (abortedForMultiTouch) {
                                            liveLeft = sig.normalizedLeft
                                            liveTop = sig.normalizedTop
                                        }
                                    }
                                }
                        } else {
                            Modifier
                        }
                    )
            ) {
                if (bitmap != null && !bitmap.isRecycled) {
                    Image(
                        bitmap = bitmap.asImageBitmap(),
                        contentDescription = meta?.label ?: "Placed signature",
                        contentScale = ContentScale.FillBounds,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }

            // Corner handles placed in parent page Box so they remain easy to tap at small sizes
            if (isSelected) {
                val deleteX = (liveLeft * pageW + liveWidth * pageW - handleSizePx * 0.55f)
                    .roundToInt()
                    .coerceIn(0, (pageSize.width - handleSizePx).roundToInt().coerceAtLeast(0))
                val deleteY = (liveTop * pageH - handleSizePx * 0.45f)
                    .roundToInt()
                    .coerceIn(0, (pageSize.height - handleSizePx).roundToInt().coerceAtLeast(0))

                Surface(
                    shape = CircleShape,
                    color = palette.pdfRed,
                    modifier = Modifier
                        .offset { IntOffset(deleteX, deleteY) }
                        .size(26.dp)
                        .clickable { onRemoveSignature(sig.id) }
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Outlined.Close,
                            contentDescription = "Remove signature",
                            tint = Color.White,
                            modifier = Modifier.size(14.dp)
                        )
                    }
                }

                val resizeX = (liveLeft * pageW + liveWidth * pageW - handleSizePx * 0.55f)
                    .roundToInt()
                    .coerceIn(0, (pageSize.width - handleSizePx).roundToInt().coerceAtLeast(0))
                val resizeY = (liveTop * pageH + liveHeight * pageH - handleSizePx * 0.55f)
                    .roundToInt()
                    .coerceIn(0, (pageSize.height - handleSizePx).roundToInt().coerceAtLeast(0))

                Surface(
                    shape = CircleShape,
                    color = palette.primaryAction,
                    border = BorderStroke(1.dp, palette.surface),
                    modifier = Modifier
                        .offset { IntOffset(resizeX, resizeY) }
                        .size(26.dp)
                        .pointerInput(sig.id, pageSize, sigAspectRatio) {
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = true)
                                down.consume()
                                val originW = liveWidth
                                var curW = originW
                                var curH = liveHeight
                                var aborted = false
                                val heightPerUnitWidth = pageAspectRatio / sigAspectRatio
                                val maxWidthByRight = (1f - liveLeft).coerceAtLeast(MIN_SIGNATURE_NORMALIZED_WIDTH)
                                val maxWidthByBottom = ((1f - liveTop) / heightPerUnitWidth)
                                    .coerceAtLeast(MIN_SIGNATURE_NORMALIZED_WIDTH)
                                val maxAllowedW = minOf(maxWidthByRight, maxWidthByBottom)
                                    .coerceAtLeast(MIN_SIGNATURE_NORMALIZED_WIDTH)

                                var totalDx = 0f
                                do {
                                    val event = awaitPointerEvent()
                                    if (event.changes.count { it.pressed } >= 2) {
                                        aborted = true
                                        break
                                    }
                                    val active = event.changes.firstOrNull { it.pressed } ?: continue
                                    val delta = active.position - active.previousPosition
                                    totalDx += delta.x
                                    curW = (originW + totalDx / pageW)
                                        .coerceIn(MIN_SIGNATURE_NORMALIZED_WIDTH, maxAllowedW)
                                    curH = (curW * heightPerUnitWidth)
                                        .coerceIn(0.02f, (1f - liveTop).coerceAtLeast(0.02f))
                                    liveWidth = curW
                                    liveHeight = curH
                                    active.consume()
                                } while (event.changes.any { it.pressed })

                                if (!aborted) {
                                    onUpdateSignature(sig.id, liveLeft, liveTop, curW, curH)
                                } else {
                                    liveWidth = sig.normalizedWidth
                                    liveHeight = sig.normalizedHeight
                                }
                            }
                        }
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Outlined.OpenInFull,
                            contentDescription = "Resize signature",
                            tint = palette.onPrimaryAction,
                            modifier = Modifier.size(13.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun SignatureBottomBar(
    savedSignatures: List<SavedSignature>,
    signatureBitmaps: Map<String, Bitmap>,
    placedCount: Int,
    canUndo: Boolean,
    canRedo: Boolean,
    isSaving: Boolean,
    onAddNewSignature: () -> Unit,
    onPlaceSignature: (SavedSignature) -> Unit,
    onDeleteSavedSignature: (SavedSignature) -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onExitSignMode: () -> Unit,
    onSaveSignedPdf: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = PdfAllTheme.colors
    var pendingDelete by remember { mutableStateOf<SavedSignature?>(null) }

    val statusText = when {
        savedSignatures.isEmpty() -> "Tap + New to create a signature"
        placedCount == 0 -> "Tap a signature to place • Pinch to zoom"
        placedCount == 1 -> "1 signature placed"
        else -> "$placedCount signatures placed"
    }

    Surface(
        modifier = modifier
            .widthIn(max = 480.dp)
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
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = onUndo,
                        enabled = canUndo && !isSaving,
                        modifier = Modifier.size(34.dp)
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.Undo,
                            contentDescription = "Undo signature",
                            tint = if (canUndo) palette.textPrimary else palette.textTertiary,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                    IconButton(
                        onClick = onRedo,
                        enabled = canRedo && !isSaving,
                        modifier = Modifier.size(34.dp)
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.Redo,
                            contentDescription = "Redo signature",
                            tint = if (canRedo) palette.textPrimary else palette.textTertiary,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                }
            }

            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(horizontal = 2.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                item(key = "new_signature", contentType = "new_sig_btn") {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = palette.elevatedSurface,
                        border = BorderStroke(0.75.dp, palette.hairline),
                        modifier = Modifier
                            .width(102.dp)
                            .height(64.dp)
                            .clickable(enabled = !isSaving, onClick = onAddNewSignature)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 6.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Add,
                                contentDescription = "New Signature",
                                tint = palette.pdfRed,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = "New Signature",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = palette.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                items(
                    items = savedSignatures,
                    key = { it.id },
                    contentType = { "saved_sig" }
                ) { signature ->
                    val thumb = signatureBitmaps[signature.id]
                    Box(
                        modifier = Modifier
                            .width(114.dp)
                            .height(64.dp)
                    ) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = Color.White,
                            border = BorderStroke(0.75.dp, palette.hairline),
                            modifier = Modifier
                                .fillMaxSize()
                                .clickable(enabled = !isSaving) { onPlaceSignature(signature) }
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(horizontal = 6.dp, vertical = 4.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.SpaceBetween
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .weight(1f),
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (thumb != null && !thumb.isRecycled) {
                                        Image(
                                            bitmap = thumb.asImageBitmap(),
                                            contentDescription = signature.label,
                                            contentScale = ContentScale.Fit,
                                            modifier = Modifier.fillMaxSize()
                                        )
                                    }
                                }
                                Text(
                                    text = signature.label,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color(0xFF374151),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        Box(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(3.dp)
                                .size(18.dp)
                                .clip(CircleShape)
                                .background(palette.surface.copy(alpha = 0.9f))
                                .border(0.5.dp, palette.hairline, CircleShape)
                                .clickable(enabled = !isSaving) { pendingDelete = signature },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Close,
                                contentDescription = "Delete saved signature",
                                tint = palette.textSecondary,
                                modifier = Modifier.size(11.dp)
                            )
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                TextButton(
                    onClick = onExitSignMode,
                    enabled = !isSaving
                ) {
                    Text("Cancel", color = palette.textSecondary)
                }

                val canSave = placedCount > 0 && !isSaving
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = if (canSave) palette.pdfRed else palette.elevatedSurface,
                    modifier = Modifier.clickable(
                        enabled = canSave,
                        onClick = onSaveSignedPdf
                    )
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Save,
                            contentDescription = null,
                            tint = if (canSave) Color.White else palette.textTertiary,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = "Save Signed PDF",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = if (canSave) Color.White else palette.textTertiary
                        )
                    }
                }
            }
        }
    }

    pendingDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            containerColor = palette.surface,
            title = { Text("Delete Signature?", color = palette.textPrimary) },
            text = {
                Text(
                    text = "Remove \"${target.label}\" from your on-device Signature Vault?",
                    color = palette.textSecondary
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingDelete = null
                        onDeleteSavedSignature(target)
                    }
                ) {
                    Text("Delete", color = palette.pdfRed, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) {
                    Text("Cancel", color = palette.textSecondary)
                }
            }
        )
    }
}
