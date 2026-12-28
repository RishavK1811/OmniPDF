package com.offlinepdf.app.ui.components

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextFieldColors
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.offlinepdf.app.data.security.AppLockManager
import com.offlinepdf.app.ui.theme.MotionSpecs
import com.offlinepdf.app.ui.theme.PdfAllTheme
import com.offlinepdf.app.ui.theme.withTabularNumbers

val LocalAppLockManager = staticCompositionLocalOf<AppLockManager?> { null }

/**
 * Flat inset grouped container with 0.5.dp hairline border matching both dark and light editorial themes.
 */
@Composable
fun InsetGroupedCard(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 16.dp,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    content: @Composable ColumnScope.() -> Unit
) {
    val palette = PdfAllTheme.colors
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(cornerRadius),
        color = palette.surface,
        border = BorderStroke(0.5.dp, palette.hairline)
    ) {
        Column(
            modifier = Modifier.padding(contentPadding),
            content = content
        )
    }
}

@Composable
fun InsetDivider(
    modifier: Modifier = Modifier,
    startPadding: Dp = 16.dp
) {
    HorizontalDivider(
        modifier = modifier.padding(start = startPadding),
        thickness = 0.5.dp,
        color = PdfAllTheme.colors.hairline
    )
}

@Composable
fun SectionMicroHeader(
    text: String,
    modifier: Modifier = Modifier
) {
    Text(
        text = text.uppercase(),
        style = MaterialTheme.typography.labelSmall,
        color = PdfAllTheme.colors.textSecondary,
        modifier = modifier.padding(horizontal = 4.dp)
    )
}

/**
 * Clean vertical mini PDF page badge with crisp PDF red label and subtle fold crease.
 */
@Composable
fun PdfMiniDocumentBadge(
    modifier: Modifier = Modifier,
    size: Dp = 40.dp
) {
    val palette = PdfAllTheme.colors
    val shape = RoundedCornerShape(8.dp)
    Box(
        modifier = modifier
            .size(width = size * 0.84f, height = size)
            .clip(shape)
            .background(palette.elevatedSurface)
            .border(0.5.dp, palette.hairline, shape),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Box(
                modifier = Modifier
                    .padding(horizontal = 5.dp)
                    .fillMaxWidth()
                    .height(2.dp)
                    .background(palette.textTertiary.copy(alpha = 0.45f), RoundedCornerShape(1.dp))
            )
            Spacer(modifier = Modifier.height(3.dp))
            Box(
                modifier = Modifier
                    .padding(horizontal = 5.dp)
                    .fillMaxWidth(0.75f)
                    .height(2.dp)
                    .background(palette.textTertiary.copy(alpha = 0.3f), RoundedCornerShape(1.dp))
            )
            Spacer(modifier = Modifier.height(5.dp))
            Text(
                text = "PDF",
                fontSize = 8.sp,
                lineHeight = 9.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.4.sp,
                color = palette.pdfRed
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ToolTopBar(
    title: String,
    onBack: () -> Unit,
    actions: @Composable RowScope.() -> Unit = {}
) {
    val palette = PdfAllTheme.colors
    Column {
        TopAppBar(
            title = {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = palette.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            },
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                        contentDescription = "Back",
                        tint = palette.textPrimary
                    )
                }
            },
            actions = actions,
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = palette.background,
                scrolledContainerColor = palette.background,
                navigationIconContentColor = palette.textPrimary,
                titleContentColor = palette.textPrimary,
                actionIconContentColor = palette.textPrimary
            )
        )
        HorizontalDivider(
            thickness = 0.5.dp,
            color = palette.hairline
        )
    }
}

@Composable
fun EmptyPickerCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    buttonText: String,
    onPickClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = PdfAllTheme.colors
    InsetGroupedCard(
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = 24.dp, vertical = 28.dp)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(palette.elevatedSurface)
                    .border(0.5.dp, palette.hairline, RoundedCornerShape(14.dp)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = palette.textPrimary,
                    modifier = Modifier.size(26.dp)
                )
            }
            Spacer(modifier = Modifier.height(16.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = palette.textPrimary,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = palette.textSecondary,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(22.dp))
            PrimaryActionButton(
                text = buttonText,
                onClick = onPickClick
            )
        }
    }
}

@Composable
fun SelectedFileTile(
    name: String,
    details: String,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
    showPdfBadge: Boolean = true,
    trailingActions: @Composable RowScope.() -> Unit = {}
) {
    val palette = PdfAllTheme.colors
    InsetGroupedCard(modifier = modifier) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (showPdfBadge) {
                PdfMiniDocumentBadge(size = 38.dp)
            } else {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(palette.elevatedSurface)
                        .border(0.5.dp, palette.hairline, RoundedCornerShape(10.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Description,
                        contentDescription = null,
                        tint = palette.textPrimary,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
            Spacer(modifier = Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = name,
                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                    color = palette.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = details,
                    style = MaterialTheme.typography.bodyMedium.withTabularNumbers(),
                    color = palette.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            trailingActions()
            IconButton(onClick = onRemove) {
                Icon(
                    imageVector = Icons.Outlined.Close,
                    contentDescription = "Remove",
                    tint = palette.textSecondary,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@Composable
fun PrimaryActionButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    val palette = PdfAllTheme.colors
    val shape = RoundedCornerShape(14.dp)
    val containerColor by animateColorAsState(
        targetValue = if (enabled) palette.primaryAction else palette.elevatedSurface,
        animationSpec = tween(MotionSpecs.FastDuration, easing = MotionSpecs.CrispEasing),
        label = "primary_btn_bg"
    )
    val contentColor by animateColorAsState(
        targetValue = if (enabled) palette.onPrimaryAction else palette.textTertiary,
        animationSpec = tween(MotionSpecs.FastDuration, easing = MotionSpecs.CrispEasing),
        label = "primary_btn_fg"
    )

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(52.dp)
            .clip(shape)
            .background(containerColor, shape)
            .then(
                if (!enabled) {
                    Modifier.border(0.5.dp, palette.hairline, shape)
                } else {
                    Modifier
                }
            )
            .bounceClick(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.titleMedium.copy(fontSize = 15.sp),
            color = contentColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/**
 * Clean solid bottom dock separated by a crisp 0.5.dp hairline border.
 */
@Composable
fun SolidBottomActionBar(
    buttonText: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    helperText: String? = null
) {
    val palette = PdfAllTheme.colors
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = palette.background
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            HorizontalDivider(thickness = 0.5.dp, color = palette.hairline)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (!helperText.isNullOrBlank()) {
                    Text(
                        text = helperText,
                        style = MaterialTheme.typography.bodyMedium.withTabularNumbers(),
                        color = palette.textSecondary,
                        modifier = Modifier.fillMaxWidth(),
                        textAlign = TextAlign.Center
                    )
                }
                PrimaryActionButton(
                    text = buttonText,
                    onClick = onClick,
                    enabled = enabled
                )
            }
        }
    }
}

/**
 * Clean editorial segmented pill selector with a smooth critically damped sliding thumb.
 */
@Composable
fun <T> SegmentedPillSelector(
    items: List<T>,
    selectedItem: T,
    itemLabel: (T) -> String,
    onItemSelected: (T) -> Unit,
    modifier: Modifier = Modifier,
    activeThumbColor: Color = PdfAllTheme.colors.surface,
    activeTextColor: Color = PdfAllTheme.colors.textPrimary,
    activeBorderColor: Color = PdfAllTheme.colors.hairline
) {
    if (items.isEmpty()) return
    val palette = PdfAllTheme.colors
    val selectedIndex = items.indexOf(selectedItem).coerceAtLeast(0)
    val trackShape = RoundedCornerShape(12.dp)
    val thumbShape = RoundedCornerShape(9.dp)

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .clip(trackShape)
            .background(palette.elevatedSurface)
            .border(0.5.dp, palette.hairline, trackShape)
            .padding(3.dp)
    ) {
        val segmentWidth = maxWidth / items.size
        val thumbOffset by animateDpAsState(
            targetValue = segmentWidth * selectedIndex,
            animationSpec = tween(
                durationMillis = MotionSpecs.FastDuration + 20,
                easing = MotionSpecs.EmphasizedDecelerate
            ),
            label = "segment_thumb_offset"
        )

        Box(
            modifier = Modifier
                .offset { IntOffset(thumbOffset.roundToPx(), 0) }
                .width(segmentWidth)
                .height(36.dp)
                .clip(thumbShape)
                .background(activeThumbColor)
                .border(0.5.dp, activeBorderColor, thumbShape)
        )

        Row(modifier = Modifier.fillMaxWidth()) {
            items.forEach { item ->
                val selected = item == selectedItem
                val textColor by animateColorAsState(
                    targetValue = if (selected) activeTextColor else palette.textSecondary,
                    animationSpec = tween(MotionSpecs.FastDuration, easing = MotionSpecs.CrispEasing),
                    label = "segment_text_color"
                )
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(36.dp)
                        .clip(thumbShape)
                        .clickable { onItemSelected(item) },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = itemLabel(item),
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                        ),
                        color = textColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
fun ProcessingProgressDialog(
    percent: Int,
    message: String,
    onCancel: () -> Unit
) {
    val palette = PdfAllTheme.colors
    val clampedPercent = percent.coerceIn(0, 100)
    val animatedProgress by animateFloatAsState(
        targetValue = clampedPercent / 100f,
        animationSpec = tween(durationMillis = 180, easing = MotionSpecs.EmphasizedDecelerate),
        label = "ring_progress"
    )

    Dialog(
        onDismissRequest = {},
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false)
    ) {
        InsetGroupedCard(
            cornerRadius = 20.dp,
            contentPadding = PaddingValues(24.dp)
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(
                    modifier = Modifier.size(84.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Canvas(modifier = Modifier.size(84.dp)) {
                        val strokeWidth = 5.dp.toPx()
                        drawArc(
                            color = palette.hairline,
                            startAngle = 0f,
                            sweepAngle = 360f,
                            useCenter = false,
                            style = Stroke(width = strokeWidth)
                        )
                        val sweep = (animatedProgress.coerceIn(0f, 1f) * 360f).coerceAtLeast(16f)
                        drawArc(
                            color = palette.pdfRed,
                            startAngle = -90f,
                            sweepAngle = sweep,
                            useCenter = false,
                            style = Stroke(width = strokeWidth, cap = StrokeCap.Round)
                        )
                    }
                    Text(
                        text = "$clampedPercent%",
                        style = MaterialTheme.typography.titleMedium.withTabularNumbers(),
                        color = palette.textPrimary
                    )
                }

                Spacer(modifier = Modifier.height(18.dp))
                Text(
                    text = message.ifBlank { "Processing…" },
                    style = MaterialTheme.typography.bodyLarge,
                    color = palette.textPrimary,
                    textAlign = TextAlign.Center
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Working on device",
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.textSecondary,
                    textAlign = TextAlign.Center
                )
                Spacer(modifier = Modifier.height(14.dp))
                TextButton(onClick = onCancel) {
                    Text(
                        text = "Cancel",
                        style = MaterialTheme.typography.labelLarge,
                        color = palette.pdfRed
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExportSuccessDialog(
    title: String,
    summary: String,
    outputUris: List<Uri>,
    isImageOutput: Boolean = false,
    onOpenPdf: ((Uri) -> Unit)? = null,
    onShare: () -> Unit,
    onDismiss: () -> Unit
) {
    val palette = PdfAllTheme.colors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val appLockManager = LocalAppLockManager.current
    val checkProgress = remember { Animatable(0f) }

    LaunchedEffect(Unit) {
        checkProgress.animateTo(
            targetValue = 1f,
            animationSpec = tween(durationMillis = 220, easing = MotionSpecs.EmphasizedDecelerate)
        )
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        containerColor = palette.surface,
        dragHandle = {
            BottomSheetDefaults.DragHandle(color = palette.textTertiary.copy(alpha = 0.5f))
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                AnimatedSuccessBadge(progress = checkProgress.value)
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleLarge,
                        color = palette.textPrimary
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = summary,
                        style = MaterialTheme.typography.bodyMedium.withTabularNumbers(),
                        color = palette.textSecondary
                    )
                }
            }

            if (!isImageOutput && onOpenPdf != null && outputUris.isNotEmpty()) {
                PrimaryActionButton(
                    text = "Open PDF",
                    onClick = {
                        val uri = outputUris.first()
                        onDismiss()
                        onOpenPdf(uri)
                    }
                )
            }

            val secondaryShape = RoundedCornerShape(14.dp)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp)
                    .clip(secondaryShape)
                    .background(palette.elevatedSurface, secondaryShape)
                    .border(0.5.dp, palette.hairline, secondaryShape)
                    .bounceClick(enabled = outputUris.isNotEmpty()) {
                        appLockManager?.suppressNextLockOnce()
                        onShare()
                    },
                contentAlignment = Alignment.Center
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Share,
                        contentDescription = null,
                        tint = palette.textPrimary,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "Share",
                        style = MaterialTheme.typography.titleMedium.copy(fontSize = 15.sp),
                        color = palette.textPrimary
                    )
                }
            }

            Box(
                modifier = Modifier.fillMaxWidth(),
                contentAlignment = Alignment.Center
            ) {
                TextButton(onClick = onDismiss) {
                    Text(
                        text = "Done",
                        style = MaterialTheme.typography.labelLarge,
                        color = palette.textSecondary
                    )
                }
            }
        }
    }
}

@Composable
private fun AnimatedSuccessBadge(progress: Float) {
    val palette = PdfAllTheme.colors
    val shape = RoundedCornerShape(12.dp)
    Box(
        modifier = Modifier
            .size(44.dp)
            .clip(shape)
            .background(palette.elevatedSurface, shape)
            .border(0.5.dp, palette.hairline, shape),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.size(22.dp)) {
            val fullPath = Path().apply {
                moveTo(size.width * 0.20f, size.height * 0.54f)
                lineTo(size.width * 0.42f, size.height * 0.74f)
                lineTo(size.width * 0.80f, size.height * 0.30f)
            }
            val drawnPath = Path()
            PathMeasure().apply {
                setPath(fullPath, false)
                getSegment(0f, length * progress.coerceIn(0f, 1f), drawnPath, true)
            }
            drawPath(
                path = drawnPath,
                color = palette.textPrimary,
                style = Stroke(
                    width = 2.4.dp.toPx(),
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round
                )
            )
        }
    }
}

@Composable
fun InlineErrorBanner(
    message: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = PdfAllTheme.colors
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = palette.pdfRed.copy(alpha = 0.10f),
        border = BorderStroke(0.5.dp, palette.pdfRed.copy(alpha = 0.35f))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Outlined.ErrorOutline,
                contentDescription = null,
                tint = palette.pdfRed,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(10.dp))
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = palette.textPrimary,
                modifier = Modifier.weight(1f)
            )
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.size(32.dp)
            ) {
                Icon(
                    imageVector = Icons.Outlined.Close,
                    contentDescription = "Dismiss",
                    tint = palette.textSecondary,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}

@Composable
fun editorialTextFieldColors(): TextFieldColors {
    val palette = PdfAllTheme.colors
    return OutlinedTextFieldDefaults.colors(
        focusedBorderColor = palette.primaryAction,
        unfocusedBorderColor = palette.hairline,
        focusedLabelColor = palette.primaryAction,
        unfocusedLabelColor = palette.textSecondary,
        focusedTextColor = palette.textPrimary,
        unfocusedTextColor = palette.textPrimary,
        focusedPlaceholderColor = palette.textTertiary,
        unfocusedPlaceholderColor = palette.textTertiary,
        cursorColor = palette.primaryAction,
        focusedContainerColor = palette.surface,
        unfocusedContainerColor = palette.surface
    )
}

fun shareExportedUris(
    context: Context,
    uris: List<Uri>,
    isImageOutput: Boolean = false,
    appLockManager: AppLockManager? = null
): Boolean {
    if (uris.isEmpty()) return false
    appLockManager?.suppressNextLockOnce()
    val mimeType = if (isImageOutput) "image/*" else "application/pdf"
    val intent = if (uris.size == 1) {
        Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uris.first())
            clipData = ClipData.newRawUri("shared_file", uris.first())
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    } else {
        val clip = ClipData.newRawUri("shared_files", uris.first()).apply {
            uris.drop(1).forEach { addItem(ClipData.Item(it)) }
        }
        Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = mimeType
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
            clipData = clip
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
    val title = if (isImageOutput) "Share Images" else "Share PDF"
    return runCatching {
        context.startActivity(Intent.createChooser(intent, title))
        true
    }.getOrElse {
        appLockManager?.clearSuppression()
        false
    }
}

fun takePersistableReadPermission(context: Context, uri: Uri) {
    runCatching {
        context.contentResolver.takePersistableUriPermission(
            uri,
            Intent.FLAG_GRANT_READ_URI_PERMISSION
        )
    }
}
