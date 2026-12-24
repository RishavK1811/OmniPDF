package com.offlinepdf.app.ui.tools.watermark

import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.Typeface
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.BrandingWatermark
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Event
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.graphics.withTranslation
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.offlinepdf.app.data.engine.PdfOverlayEngine
import com.offlinepdf.app.domain.model.PageNumberPosition
import com.offlinepdf.app.domain.model.WatermarkConfig
import com.offlinepdf.app.domain.model.WatermarkPosition
import com.offlinepdf.app.ui.components.EmptyPickerCard
import com.offlinepdf.app.ui.components.ExportSuccessDialog
import com.offlinepdf.app.ui.components.InlineErrorBanner
import com.offlinepdf.app.ui.components.InsetDivider
import com.offlinepdf.app.ui.components.InsetGroupedCard
import com.offlinepdf.app.ui.components.LocalAppLockManager
import com.offlinepdf.app.ui.components.ProcessingProgressDialog
import com.offlinepdf.app.ui.components.SectionMicroHeader
import com.offlinepdf.app.ui.components.SegmentedPillSelector
import com.offlinepdf.app.ui.components.SelectedFileTile
import com.offlinepdf.app.ui.components.SolidBottomActionBar
import com.offlinepdf.app.ui.components.ToolTopBar
import com.offlinepdf.app.ui.components.editorialTextFieldColors
import com.offlinepdf.app.ui.components.formatFileSize
import com.offlinepdf.app.ui.components.shareExportedUris
import com.offlinepdf.app.ui.components.takePersistableReadPermission
import com.offlinepdf.app.ui.theme.MotionSpecs
import com.offlinepdf.app.ui.theme.PdfAllTheme
import com.offlinepdf.app.ui.theme.withTabularNumbers
import com.offlinepdf.app.ui.viewer.FullHsvColorPickerDialog
import kotlin.math.hypot
import kotlin.math.roundToInt

private val WatermarkSwatchColors = listOf(
    0xFF94A3B8.toInt(), // Slate
    0xFFD92D20.toInt(), // Red
    0xFF1D4ED8.toInt(), // Blue
    0xFF15803D.toInt(), // Green
    0xFF111113.toInt()  // Charcoal
)

private const val A4_REFERENCE_WIDTH_PT = 595f

@Composable
fun WatermarkScreen(
    onBack: () -> Unit,
    onOpenPdf: (Uri) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: WatermarkViewModel = hiltViewModel()
) {
    val palette = PdfAllTheme.colors
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val appLockManager = LocalAppLockManager.current
    var showColorPicker by remember { mutableStateOf(false) }

    LaunchedEffect(uiState.successOutputUri) {
        if (uiState.successOutputUri != null) {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        }
    }

    val kycPresets = remember { WatermarkViewModel.buildKycPresets() }

    val pickPdfLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            takePersistableReadPermission(context, uri)
            viewModel.selectPdf(uri)
        }
    }

    val switchColors = SwitchDefaults.colors(
        checkedThumbColor = palette.onPrimaryAction,
        checkedTrackColor = palette.primaryAction,
        uncheckedThumbColor = palette.textSecondary,
        uncheckedTrackColor = palette.elevatedSurface,
        uncheckedBorderColor = palette.hairline
    )

    val sliderColors = SliderDefaults.colors(
        thumbColor = palette.primaryAction,
        activeTrackColor = palette.primaryAction,
        inactiveTrackColor = palette.hairline
    )

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = palette.background,
        topBar = {
            ToolTopBar(
                title = "Watermark & Page #",
                onBack = onBack
            )
        },
        bottomBar = {
            if (uiState.selectedFile != null) {
                SolidBottomActionBar(
                    buttonText = "Apply Overlays",
                    onClick = viewModel::applyOverlays,
                    enabled = !uiState.isInspecting &&
                        uiState.progressPercent == null &&
                        (uiState.enableWatermark || uiState.enablePageNumbers)
                )
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            if (uiState.isInspecting) {
                LinearProgressIndicator(
                    color = palette.pdfRed,
                    trackColor = palette.elevatedSurface,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 18.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp)
            ) {
                uiState.errorMessage?.let { error ->
                    item(key = "error", contentType = "error_banner") {
                        InlineErrorBanner(
                            message = error,
                            onDismiss = viewModel::dismissError
                        )
                    }
                }

                val file = uiState.selectedFile
                if (file == null) {
                    item(key = "empty", contentType = "empty_picker") {
                        EmptyPickerCard(
                            icon = Icons.AutoMirrored.Outlined.BrandingWatermark,
                            title = "Select a PDF to Stamp",
                            subtitle = "Add KYC watermarks, tiled stamps, and automatic page numbers on device.",
                            buttonText = "Choose PDF",
                            onPickClick = {
                                appLockManager?.suppressNextLockOnce()
                                pickPdfLauncher.launch(arrayOf("application/pdf"))
                            }
                        )
                    }
                } else {
                    item(key = "file", contentType = "file_tile") {
                        SelectedFileTile(
                            name = file.name,
                            details = "${file.pageCount} pages • ${formatFileSize(file.sizeBytes)}",
                            onRemove = viewModel::clearFile
                        )
                    }

                    item(key = "preview_card", contentType = "preview") {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            SectionMicroHeader(text = "Live Preview (Page 1)")
                            WatermarkPreviewCard(
                                previewBitmap = uiState.previewBitmap,
                                isLoading = uiState.isLoadingPreview,
                                enableWatermark = uiState.enableWatermark,
                                watermarkText = uiState.watermarkText,
                                opacity = uiState.watermarkOpacity,
                                angleDegrees = uiState.watermarkAngleDegrees,
                                fontSizePt = uiState.watermarkFontSizePt,
                                colorArgb = uiState.watermarkColorArgb,
                                position = uiState.watermarkPosition,
                                enablePageNumbers = uiState.enablePageNumbers,
                                pageNumberPosition = uiState.pageNumberPosition,
                                includeTotalPages = uiState.includeTotalPages,
                                totalPages = file.pageCount
                            )
                        }
                    }

                    item(key = "watermark_card", contentType = "watermark_controls") {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            SectionMicroHeader(text = "Watermark")
                            InsetGroupedCard(contentPadding = PaddingValues(16.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "Text Watermark",
                                        style = MaterialTheme.typography.titleMedium,
                                        color = palette.textPrimary
                                    )
                                    Switch(
                                        checked = uiState.enableWatermark,
                                        onCheckedChange = viewModel::toggleWatermark,
                                        colors = switchColors
                                    )
                                }

                                AnimatedVisibility(
                                    visible = uiState.enableWatermark,
                                    enter = expandVertically(
                                        tween(MotionSpecs.StandardDuration, easing = MotionSpecs.EmphasizedDecelerate)
                                    ) + fadeIn(tween(180)),
                                    exit = shrinkVertically(
                                        tween(MotionSpecs.FastDuration, easing = MotionSpecs.CrispEasing)
                                    ) + fadeOut(tween(MotionSpecs.FastDuration))
                                ) {
                                    Column(
                                        modifier = Modifier.padding(top = 14.dp),
                                        verticalArrangement = Arrangement.spacedBy(14.dp)
                                    ) {
                                        // Quick KYC presets
                                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                            Text(
                                                text = "Quick KYC Presets",
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = palette.textSecondary
                                            )
                                            LazyRow(
                                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                                            ) {
                                                items(
                                                    items = kycPresets,
                                                    key = { it },
                                                    contentType = { "preset_chip" }
                                                ) { preset ->
                                                    val selected = uiState.watermarkText.trim()
                                                        .equals(preset, ignoreCase = true)
                                                    Surface(
                                                        shape = RoundedCornerShape(10.dp),
                                                        color = if (selected) {
                                                            palette.primaryAction
                                                        } else {
                                                            palette.elevatedSurface
                                                        },
                                                        border = BorderStroke(
                                                            0.5.dp,
                                                            if (selected) palette.primaryAction else palette.hairline
                                                        ),
                                                        modifier = Modifier.clickable {
                                                            viewModel.applyPreset(preset)
                                                        }
                                                    ) {
                                                        Text(
                                                            text = preset,
                                                            style = MaterialTheme.typography.labelMedium,
                                                            color = if (selected) {
                                                                palette.onPrimaryAction
                                                            } else {
                                                                palette.textPrimary
                                                            },
                                                            maxLines = 1,
                                                            overflow = TextOverflow.Ellipsis,
                                                            modifier = Modifier.padding(
                                                                horizontal = 10.dp,
                                                                vertical = 7.dp
                                                            )
                                                        )
                                                    }
                                                }
                                            }
                                        }

                                        // Text input + "+ Date" button
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            OutlinedTextField(
                                                value = uiState.watermarkText,
                                                onValueChange = viewModel::updateWatermarkText,
                                                label = { Text("Watermark text") },
                                                singleLine = true,
                                                shape = RoundedCornerShape(12.dp),
                                                colors = editorialTextFieldColors(),
                                                modifier = Modifier.weight(1f)
                                            )
                                            Surface(
                                                shape = RoundedCornerShape(12.dp),
                                                color = palette.elevatedSurface,
                                                border = BorderStroke(0.5.dp, palette.hairline),
                                                modifier = Modifier
                                                    .clickable(onClick = viewModel::appendDateToWatermarkText)
                                                    .padding(top = 6.dp)
                                            ) {
                                                Row(
                                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 14.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Outlined.Event,
                                                        contentDescription = "Append today's date",
                                                        tint = palette.textPrimary,
                                                        modifier = Modifier.size(16.dp)
                                                    )
                                                    Text(
                                                        text = "+ Date",
                                                        style = MaterialTheme.typography.labelMedium.copy(
                                                            fontWeight = FontWeight.SemiBold
                                                        ),
                                                        color = palette.textPrimary
                                                    )
                                                }
                                            }
                                        }

                                        // Placement selector
                                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                            Text(
                                                text = "Placement",
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = palette.textSecondary
                                            )
                                            SegmentedPillSelector(
                                                items = WatermarkPosition.entries,
                                                selectedItem = uiState.watermarkPosition,
                                                itemLabel = {
                                                    when (it) {
                                                        WatermarkPosition.DIAGONAL_CENTER -> "Single"
                                                        WatermarkPosition.TILED_GRID -> "Tiled"
                                                        WatermarkPosition.TOP_HEADER -> "Header"
                                                        WatermarkPosition.BOTTOM_FOOTER -> "Footer"
                                                    }
                                                },
                                                onItemSelected = viewModel::selectWatermarkPosition
                                            )
                                        }

                                        // Opacity slider
                                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween
                                            ) {
                                                Text(
                                                    text = "Opacity",
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    color = palette.textSecondary
                                                )
                                                Text(
                                                    text = "${(uiState.watermarkOpacity * 100f).roundToInt()}%",
                                                    style = MaterialTheme.typography.bodyMedium.withTabularNumbers().copy(
                                                        fontWeight = FontWeight.SemiBold
                                                    ),
                                                    color = palette.textPrimary
                                                )
                                            }
                                            Slider(
                                                value = uiState.watermarkOpacity,
                                                onValueChange = viewModel::updateWatermarkOpacity,
                                                valueRange = 0.10f..0.80f,
                                                colors = sliderColors
                                            )
                                        }

                                        // Angle slider (for diagonal / tiled modes)
                                        val supportsRotation =
                                            uiState.watermarkPosition == WatermarkPosition.DIAGONAL_CENTER ||
                                                uiState.watermarkPosition == WatermarkPosition.TILED_GRID
                                        AnimatedVisibility(visible = supportsRotation) {
                                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    horizontalArrangement = Arrangement.SpaceBetween
                                                ) {
                                                    Text(
                                                        text = "Angle",
                                                        style = MaterialTheme.typography.bodyMedium,
                                                        color = palette.textSecondary
                                                    )
                                                    Text(
                                                        text = "${uiState.watermarkAngleDegrees.roundToInt()}°",
                                                        style = MaterialTheme.typography.bodyMedium.withTabularNumbers().copy(
                                                            fontWeight = FontWeight.SemiBold
                                                        ),
                                                        color = palette.textPrimary
                                                    )
                                                }
                                                Slider(
                                                    value = uiState.watermarkAngleDegrees,
                                                    onValueChange = viewModel::updateWatermarkAngle,
                                                    valueRange = WatermarkConfig.MIN_ANGLE_DEGREES..WatermarkConfig.MAX_ANGLE_DEGREES,
                                                    colors = sliderColors
                                                )
                                            }
                                        }

                                        // Font size slider
                                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween
                                            ) {
                                                Text(
                                                    text = "Font Size",
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    color = palette.textSecondary
                                                )
                                                Text(
                                                    text = "${uiState.watermarkFontSizePt.roundToInt()} pt",
                                                    style = MaterialTheme.typography.bodyMedium.withTabularNumbers().copy(
                                                        fontWeight = FontWeight.SemiBold
                                                    ),
                                                    color = palette.textPrimary
                                                )
                                            }
                                            Slider(
                                                value = uiState.watermarkFontSizePt,
                                                onValueChange = viewModel::updateWatermarkFontSize,
                                                valueRange = 12f..96f,
                                                colors = sliderColors
                                            )
                                        }

                                        // Colour swatches + HSV picker
                                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                            Text(
                                                text = "Colour",
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = palette.textSecondary
                                            )
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                WatermarkSwatchColors.forEach { swatchArgb ->
                                                    val isSelected = (uiState.watermarkColorArgb and 0xFFFFFF) ==
                                                        (swatchArgb and 0xFFFFFF)
                                                    Box(
                                                        modifier = Modifier
                                                            .size(32.dp)
                                                            .clip(CircleShape)
                                                            .background(Color(swatchArgb))
                                                            .border(
                                                                width = if (isSelected) 2.dp else 0.75.dp,
                                                                color = if (isSelected) palette.textPrimary else palette.hairline,
                                                                shape = CircleShape
                                                            )
                                                            .clickable { viewModel.updateWatermarkColor(swatchArgb) },
                                                        contentAlignment = Alignment.Center
                                                    ) {
                                                        if (isSelected) {
                                                            Icon(
                                                                imageVector = Icons.Outlined.Check,
                                                                contentDescription = "Selected colour",
                                                                tint = if (swatchArgb == 0xFF111113.toInt() || swatchArgb == 0xFF1D4ED8.toInt() || swatchArgb == 0xFFD92D20.toInt() || swatchArgb == 0xFF15803D.toInt()) {
                                                                    Color.White
                                                                } else {
                                                                    Color.Black
                                                                },
                                                                modifier = Modifier.size(16.dp)
                                                            )
                                                        }
                                                    }
                                                }
                                                Spacer(modifier = Modifier.weight(1f))
                                                Surface(
                                                    shape = CircleShape,
                                                    color = palette.elevatedSurface,
                                                    border = BorderStroke(0.5.dp, palette.hairline),
                                                    modifier = Modifier
                                                        .size(32.dp)
                                                        .clickable { showColorPicker = true }
                                                ) {
                                                    Box(contentAlignment = Alignment.Center) {
                                                        Icon(
                                                            imageVector = Icons.Outlined.Palette,
                                                            contentDescription = "Custom colour",
                                                            tint = palette.textPrimary,
                                                            modifier = Modifier.size(17.dp)
                                                        )
                                                    }
                                                }
                                            }
                                        }

                                        // Optional page range field
                                        OutlinedTextField(
                                            value = uiState.watermarkPageRange,
                                            onValueChange = viewModel::updateWatermarkPageRange,
                                            label = { Text("Pages") },
                                            placeholder = { Text("All pages (e.g. 1-2, 4)") },
                                            singleLine = true,
                                            shape = RoundedCornerShape(12.dp),
                                            colors = editorialTextFieldColors(),
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                    }
                                }
                            }
                        }
                    }

                    item(key = "page_numbers_card", contentType = "page_number_controls") {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            SectionMicroHeader(text = "Page Numbers")
                            InsetGroupedCard(contentPadding = PaddingValues(16.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "Add Page Numbers",
                                        style = MaterialTheme.typography.titleMedium,
                                        color = palette.textPrimary
                                    )
                                    Switch(
                                        checked = uiState.enablePageNumbers,
                                        onCheckedChange = viewModel::togglePageNumbers,
                                        colors = switchColors
                                    )
                                }

                                AnimatedVisibility(
                                    visible = uiState.enablePageNumbers,
                                    enter = expandVertically(
                                        tween(MotionSpecs.StandardDuration, easing = MotionSpecs.EmphasizedDecelerate)
                                    ) + fadeIn(tween(180)),
                                    exit = shrinkVertically(
                                        tween(MotionSpecs.FastDuration, easing = MotionSpecs.CrispEasing)
                                    ) + fadeOut(tween(MotionSpecs.FastDuration))
                                ) {
                                    Column(
                                        modifier = Modifier.padding(top = 14.dp),
                                        verticalArrangement = Arrangement.spacedBy(14.dp)
                                    ) {
                                        SegmentedPillSelector(
                                            items = PageNumberPosition.entries,
                                            selectedItem = uiState.pageNumberPosition,
                                            itemLabel = {
                                                when (it) {
                                                    PageNumberPosition.BOTTOM_CENTER -> "Bottom Center"
                                                    PageNumberPosition.BOTTOM_RIGHT -> "Bottom Right"
                                                }
                                            },
                                            onItemSelected = viewModel::selectPageNumberPosition
                                        )

                                        InsetDivider(startPadding = 0.dp)

                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                text = "Include total pages (e.g. 1 / ${file.pageCount})",
                                                style = MaterialTheme.typography.bodyMedium.withTabularNumbers(),
                                                color = palette.textSecondary,
                                                modifier = Modifier.weight(1f)
                                            )
                                            Switch(
                                                checked = uiState.includeTotalPages,
                                                onCheckedChange = viewModel::toggleIncludeTotalPages,
                                                colors = switchColors
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    item(key = "output_name", contentType = "output_card") {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            SectionMicroHeader(text = "Output")
                            InsetGroupedCard(contentPadding = PaddingValues(16.dp)) {
                                OutlinedTextField(
                                    value = uiState.outputFileName,
                                    onValueChange = viewModel::updateOutputFileName,
                                    label = { Text("Output file name") },
                                    singleLine = true,
                                    shape = RoundedCornerShape(12.dp),
                                    colors = editorialTextFieldColors(),
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showColorPicker) {
        FullHsvColorPickerDialog(
            initialColorArgb = uiState.watermarkColorArgb,
            onColorConfirmed = { chosen ->
                viewModel.updateWatermarkColor(chosen)
                showColorPicker = false
            },
            onDismiss = { showColorPicker = false }
        )
    }

    uiState.progressPercent?.let { percent ->
        ProcessingProgressDialog(
            percent = percent,
            message = uiState.progressMessage,
            onCancel = viewModel::cancelWork
        )
    }

    uiState.successOutputUri?.let { outputUri ->
        ExportSuccessDialog(
            title = "Overlays Applied",
            summary = uiState.successSummary,
            outputUris = listOf(outputUri),
            onOpenPdf = { uri ->
                viewModel.dismissSuccess()
                onOpenPdf(uri)
            },
            onShare = {
                shareExportedUris(
                    context = context,
                    uris = listOf(outputUri),
                    appLockManager = appLockManager
                )
            },
            onDismiss = viewModel::dismissSuccess
        )
    }
}

@Composable
private fun WatermarkPreviewCard(
    previewBitmap: Bitmap?,
    isLoading: Boolean,
    enableWatermark: Boolean,
    watermarkText: String,
    opacity: Float,
    angleDegrees: Float,
    fontSizePt: Float,
    colorArgb: Int,
    position: WatermarkPosition,
    enablePageNumbers: Boolean,
    pageNumberPosition: PageNumberPosition,
    includeTotalPages: Boolean,
    totalPages: Int
) {
    val palette = PdfAllTheme.colors
    val aspectRatio = remember(previewBitmap) {
        if (previewBitmap != null && !previewBitmap.isRecycled && previewBitmap.height > 0) {
            (previewBitmap.width.toFloat() / previewBitmap.height.toFloat()).coerceIn(0.55f, 1.8f)
        } else {
            595f / 842f
        }
    }
    val sanitizedPreviewText = remember(watermarkText) {
        PdfOverlayEngine.sanitizeWatermarkText(watermarkText)
    }
    val textPaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
    }
    val pageNumPaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
            color = android.graphics.Color.rgb(30, 41, 59)
        }
    }

    InsetGroupedCard(contentPadding = PaddingValues(12.dp)) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(aspectRatio)
                .clip(RoundedCornerShape(10.dp))
                .background(Color.White)
                .border(0.5.dp, palette.hairline, RoundedCornerShape(10.dp))
                .clipToBounds(),
            contentAlignment = Alignment.Center
        ) {
            if (previewBitmap != null && !previewBitmap.isRecycled) {
                Image(
                    bitmap = previewBitmap.asImageBitmap(),
                    contentDescription = "Page 1 preview",
                    contentScale = ContentScale.FillBounds,
                    modifier = Modifier.fillMaxSize()
                )
            } else if (isLoading) {
                CircularProgressIndicator(
                    color = palette.pdfRed,
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(24.dp)
                )
            }

            Canvas(modifier = Modifier.fillMaxSize()) {
                val width = size.width
                val height = size.height
                if (width <= 0f || height <= 0f) return@Canvas

                val ptToPx = width / A4_REFERENCE_WIDTH_PT

                drawIntoCanvas { canvas ->
                    val native = canvas.nativeCanvas

                    if (enableWatermark && sanitizedPreviewText.isNotEmpty()) {
                        val baseTextSizePx = (fontSizePt * ptToPx).coerceAtLeast(4f)
                        textPaint.textSize = baseTextSizePx
                        textPaint.color = (colorArgb and 0x00FFFFFF) or
                            ((WatermarkConfig.clampOpacity(opacity) * 255f).roundToInt().coerceIn(0, 255) shl 24)

                        val measuredWidth = textPaint.measureText(sanitizedPreviewText)

                        when (position) {
                            WatermarkPosition.DIAGONAL_CENTER -> {
                                val maxDiag = hypot(width.toDouble(), height.toDouble()).toFloat() * 0.85f
                                if (measuredWidth > maxDiag && measuredWidth > 0f) {
                                    textPaint.textSize = (baseTextSizePx * (maxDiag / measuredWidth)).coerceAtLeast(4f)
                                }
                                val adjOffset = -(textPaint.descent() + textPaint.ascent()) / 2f
                                native.withTranslation(width / 2f, height / 2f) {
                                    // Negate angle so Canvas Y-down matches PDF Y-up counterclockwise rotation
                                    rotate(-WatermarkConfig.clampAngleDegrees(angleDegrees))
                                    drawText(sanitizedPreviewText, 0f, adjOffset, textPaint)
                                }
                            }

                            WatermarkPosition.TILED_GRID -> {
                                val maxTile = maxOf(width, height) * 0.72f
                                val effectiveSize = if (measuredWidth > maxTile && measuredWidth > 0f) {
                                    (baseTextSizePx * (maxTile / measuredWidth)).coerceAtLeast(4f)
                                } else {
                                    baseTextSizePx
                                }
                                textPaint.textSize = effectiveSize
                                val tileTextW = textPaint.measureText(sanitizedPreviewText)
                                val adjOffset = -(textPaint.descent() + textPaint.ascent()) / 2f
                                val stepX = (tileTextW + maxOf(effectiveSize * 2.2f, 64f * ptToPx))
                                    .coerceAtLeast(100f * ptToPx)
                                val stepY = maxOf(effectiveSize * 3.8f, 96f * ptToPx)
                                val angle = -WatermarkConfig.clampAngleDegrees(angleDegrees)

                                var rowIndex = 0
                                var y = stepY * 0.35f
                                while (y <= height + stepY * 0.5f) {
                                    val staggerX = if (rowIndex % 2 == 1) stepX * 0.5f else 0f
                                    var x = -stepX * 0.25f + staggerX
                                    while (x <= width + stepX) {
                                        native.withTranslation(x, y) {
                                            rotate(angle)
                                            drawText(sanitizedPreviewText, 0f, adjOffset, textPaint)
                                        }
                                        x += stepX
                                    }
                                    rowIndex++
                                    y += stepY
                                }
                            }

                            WatermarkPosition.TOP_HEADER -> {
                                val y = (24f * ptToPx) + baseTextSizePx
                                native.drawText(sanitizedPreviewText, width / 2f, y, textPaint)
                            }

                            WatermarkPosition.BOTTOM_FOOTER -> {
                                val bottomMargin = if (enablePageNumbers) 48f else 24f
                                val y = height - (bottomMargin * ptToPx)
                                native.drawText(sanitizedPreviewText, width / 2f, y, textPaint)
                            }
                        }
                    }

                    if (enablePageNumbers) {
                        val label = if (includeTotalPages) "1 / $totalPages" else "1"
                        pageNumPaint.textSize = (PdfOverlayEngine.PAGE_NUMBER_FONT_SIZE * ptToPx).coerceAtLeast(6f)
                        val y = height - (PdfOverlayEngine.PAGE_NUMBER_BOTTOM_Y * ptToPx)
                        if (pageNumberPosition == PageNumberPosition.BOTTOM_CENTER) {
                            pageNumPaint.textAlign = Paint.Align.CENTER
                            native.drawText(label, width / 2f, y, pageNumPaint)
                        } else {
                            pageNumPaint.textAlign = Paint.Align.RIGHT
                            val x = width - (PdfOverlayEngine.PAGE_NUMBER_RIGHT_MARGIN * ptToPx)
                            native.drawText(label, x, y, pageNumPaint)
                        }
                    }
                }
            }
        }
    }
}
