package com.offlinepdf.app.ui.tools.compress

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Compress
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.offlinepdf.app.data.engine.TargetCompressionResult
import com.offlinepdf.app.domain.model.CompressionLevel
import com.offlinepdf.app.ui.components.AmoledSteppedSlider
import com.offlinepdf.app.ui.components.EmptyPickerCard
import com.offlinepdf.app.ui.components.ExportSuccessDialog
import com.offlinepdf.app.ui.components.InlineErrorBanner
import com.offlinepdf.app.ui.components.InsetDivider
import com.offlinepdf.app.ui.components.InsetGroupedCard
import com.offlinepdf.app.ui.components.LocalAppLockManager
import com.offlinepdf.app.ui.components.PrimaryActionButton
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
import com.offlinepdf.app.ui.theme.PdfAllTheme
import com.offlinepdf.app.ui.theme.withTabularNumbers
import kotlin.math.roundToInt

private fun CompressionLevel.label(): String = when (this) {
    CompressionLevel.LOW -> "Low"
    CompressionLevel.MEDIUM -> "Medium"
    CompressionLevel.HIGH -> "High"
}

private fun CompressionLevel.summaryTitle(): String = when (this) {
    CompressionLevel.LOW -> "Low Compression • Max Fidelity"
    CompressionLevel.MEDIUM -> "Medium Compression • Recommended"
    CompressionLevel.HIGH -> "High Compression • Smallest Size"
}

private fun CompressionLevel.summaryDetails(): String = when (this) {
    CompressionLevel.LOW -> "Downscales images above 1800px • 82% JPEG quality"
    CompressionLevel.MEDIUM -> "Downscales images above 1280px • 65% JPEG quality"
    CompressionLevel.HIGH -> "Downscales images above 900px • 45% JPEG quality"
}

@Composable
fun CompressPdfScreen(
    onBack: () -> Unit,
    onOpenPdf: (Uri) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: CompressPdfViewModel = hiltViewModel()
) {
    val palette = PdfAllTheme.colors
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val appLockManager = LocalAppLockManager.current

    val pickPdfLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            takePersistableReadPermission(context, uri)
            viewModel.selectPdf(uri)
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = palette.background,
        topBar = {
            ToolTopBar(
                title = "Compress PDF",
                onBack = onBack
            )
        },
        bottomBar = {
            if (uiState.selectedFile != null) {
                val targetValid = uiState.mode == CompressMode.PRESET ||
                    (uiState.targetKbError == null && uiState.targetKbInput.isNotBlank())
                val buttonLabel = if (uiState.mode == CompressMode.TARGET_SIZE) {
                    "Compress to Target"
                } else {
                    "Compress PDF"
                }
                SolidBottomActionBar(
                    buttonText = buttonLabel,
                    onClick = viewModel::compressPdf,
                    enabled = !uiState.isInspecting && uiState.progressPercent == null && targetValid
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
                    item(key = "error") {
                        InlineErrorBanner(
                            message = error,
                            onDismiss = viewModel::dismissError
                        )
                    }
                }

                val file = uiState.selectedFile
                if (file == null) {
                    item(key = "empty") {
                        EmptyPickerCard(
                            icon = Icons.Outlined.Compress,
                            title = "Select a PDF to Compress",
                            subtitle = "Shrink embedded images on device or target an exact KB/MB upload limit.",
                            buttonText = "Choose PDF",
                            onPickClick = {
                                appLockManager?.suppressNextLockOnce()
                                pickPdfLauncher.launch(arrayOf("application/pdf"))
                            }
                        )
                    }
                } else {
                    item(key = "selected_file") {
                        SelectedFileTile(
                            name = file.name,
                            details = "Original: ${formatFileSize(file.sizeBytes)} • ${file.pageCount} pages",
                            onRemove = viewModel::clearFile
                        )
                    }

                    item(key = "mode_selector") {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            SectionMicroHeader(text = "Compression Mode")
                            SegmentedPillSelector(
                                items = CompressMode.entries,
                                selectedItem = uiState.mode,
                                itemLabel = { it.label },
                                onItemSelected = viewModel::selectMode
                            )
                        }
                    }

                    if (uiState.mode == CompressMode.PRESET) {
                        item(key = "preset_selector") {
                            AmoledSteppedSlider(
                                icon = Icons.Outlined.Compress,
                                title = "Compression Level",
                                subtitle = uiState.selectedLevel.summaryDetails(),
                                value = CompressionLevel.entries.indexOf(uiState.selectedLevel).coerceAtLeast(0),
                                valueRange = 0..CompressionLevel.entries.lastIndex,
                                stepSize = 1,
                                contentPadding = PaddingValues(vertical = 8.dp),
                                valueLabel = { idx ->
                                    CompressionLevel.entries.getOrElse(idx) { uiState.selectedLevel }.label()
                                },
                                onValueChange = { idx ->
                                    CompressionLevel.entries.getOrNull(idx)?.let(viewModel::selectLevel)
                                }
                            )
                        }

                        item(key = "preset_details") {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                SectionMicroHeader(text = "Preset Details & Output")
                                InsetGroupedCard(contentPadding = PaddingValues(16.dp)) {
                                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text(
                                            text = uiState.selectedLevel.summaryTitle(),
                                            style = MaterialTheme.typography.bodyLarge.copy(
                                                fontWeight = FontWeight.SemiBold
                                            ),
                                            color = palette.textPrimary
                                        )
                                        Text(
                                            text = uiState.selectedLevel.summaryDetails(),
                                            style = MaterialTheme.typography.bodyMedium.withTabularNumbers(),
                                            color = palette.textSecondary
                                        )
                                    }

                                    InsetDivider(
                                        startPadding = 0.dp,
                                        modifier = Modifier.padding(vertical = 14.dp)
                                    )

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
                    } else {
                        item(key = "target_presets") {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                SectionMicroHeader(text = "Quick Target Size")
                                LazyRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    items(
                                        items = CompressPdfViewModel.TARGET_PRESETS,
                                        key = { it.kb },
                                        contentType = { "target_preset_chip" }
                                    ) { preset ->
                                        val selected = uiState.targetKbInput == preset.kb.toString()
                                        FilterChip(
                                            selected = selected,
                                            onClick = { viewModel.selectTargetPreset(preset) },
                                            label = {
                                                Text(
                                                    text = preset.label,
                                                    style = MaterialTheme.typography.labelLarge.withTabularNumbers()
                                                )
                                            },
                                            colors = FilterChipDefaults.filterChipColors(
                                                selectedContainerColor = palette.pdfRed.copy(alpha = 0.14f),
                                                selectedLabelColor = palette.pdfRed
                                            )
                                        )
                                    }
                                }
                            }
                        }

                        item(key = "target_options") {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                SectionMicroHeader(text = "Custom Target & Options")
                                InsetGroupedCard(contentPadding = PaddingValues(16.dp)) {
                                    OutlinedTextField(
                                        value = uiState.targetKbInput,
                                        onValueChange = viewModel::updateTargetKbInput,
                                        label = { Text("Custom Target (KB)") },
                                        placeholder = { Text("10 - 50,000") },
                                        supportingText = {
                                            Text(
                                                text = uiState.targetKbError ?: "Allowed range: 10 KB – 50,000 KB",
                                                color = if (uiState.targetKbError != null) {
                                                    palette.pdfRed
                                                } else {
                                                    palette.textSecondary
                                                }
                                            )
                                        },
                                        isError = uiState.targetKbError != null,
                                        singleLine = true,
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                        shape = RoundedCornerShape(12.dp),
                                        colors = editorialTextFieldColors(),
                                        modifier = Modifier.fillMaxWidth()
                                    )

                                    InsetDivider(
                                        startPadding = 0.dp,
                                        modifier = Modifier.padding(vertical = 12.dp)
                                    )

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = "Allow grayscale for tiny sizes",
                                                style = MaterialTheme.typography.bodyLarge.copy(
                                                    fontWeight = FontWeight.Medium
                                                ),
                                                color = palette.textPrimary
                                            )
                                            Text(
                                                text = "Used only if color compression cannot reach your target",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = palette.textSecondary
                                            )
                                        }
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Switch(
                                            checked = uiState.allowGrayscale,
                                            onCheckedChange = viewModel::toggleAllowGrayscale,
                                            colors = SwitchDefaults.colors(
                                                checkedThumbColor = palette.onPrimaryAction,
                                                checkedTrackColor = palette.primaryAction,
                                                uncheckedThumbColor = palette.textSecondary,
                                                uncheckedTrackColor = palette.elevatedSurface,
                                                uncheckedBorderColor = palette.hairline
                                            )
                                        )
                                    }
                                }
                            }
                        }

                        item(key = "target_note") {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = palette.elevatedSurface,
                                border = BorderStroke(0.5.dp, palette.hairline),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Info,
                                        contentDescription = null,
                                        tint = palette.textSecondary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Text(
                                        text = "Target-size mode flattens pages to optimized images (text won't stay selectable).",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = palette.textSecondary
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    uiState.progressPercent?.let { percent ->
        ProcessingProgressDialog(
            percent = percent,
            message = uiState.progressMessage,
            onCancel = viewModel::cancelWork
        )
    }

    uiState.successResult?.let { result ->
        ExportSuccessDialog(
            title = "PDF Compressed",
            summary = uiState.successSummary,
            outputUris = listOf(result.outputUri),
            onOpenPdf = { uri ->
                viewModel.dismissSuccess()
                onOpenPdf(uri)
            },
            onShare = {
                shareExportedUris(
                    context = context,
                    uris = listOf(result.outputUri),
                    appLockManager = appLockManager
                )
            },
            onDismiss = viewModel::dismissSuccess
        )
    }

    uiState.targetSuccessResult?.let { targetResult ->
        val outputUri = targetResult.outputUri.toUri()
        TargetCompressionResultDialog(
            result = targetResult,
            onOpenPdf = {
                viewModel.dismissSuccess()
                onOpenPdf(outputUri)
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
private fun TargetCompressionResultDialog(
    result: TargetCompressionResult,
    onOpenPdf: () -> Unit,
    onShare: () -> Unit,
    onDismiss: () -> Unit
) {
    val palette = PdfAllTheme.colors
    val badgeColor = if (result.targetMet) Color(0xFF15803D) else Color(0xFFB45309)
    val badgeLabel = when {
        result.alreadyUnderTarget -> "Already Under Target"
        result.targetMet -> "Target Met"
        else -> "Smallest Achieved"
    }
    val savedPercent = if (result.originalBytes > 0L && result.finalBytes < result.originalBytes) {
        (((result.originalBytes - result.finalBytes).toFloat() / result.originalBytes.toFloat()) * 100f)
            .roundToInt()
    } else {
        0
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = palette.surface,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = if (result.targetMet) {
                        Icons.Outlined.CheckCircle
                    } else {
                        Icons.Outlined.WarningAmber
                    },
                    contentDescription = null,
                    tint = badgeColor,
                    modifier = Modifier.size(22.dp)
                )
                Text(
                    text = if (result.alreadyUnderTarget) "No Compression Needed" else "PDF Compressed",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = palette.textPrimary
                )
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = badgeColor.copy(alpha = 0.14f)
                ) {
                    Text(
                        text = badgeLabel,
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = badgeColor,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                    )
                }

                Text(
                    text = "${formatFileSize(result.originalBytes)} → ${formatFileSize(result.finalBytes)} (Saved $savedPercent%)",
                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold)
                        .withTabularNumbers(),
                    color = palette.textPrimary
                )

                val detailText = when {
                    result.alreadyUnderTarget ->
                        "Your PDF is already under ${formatFileSize(result.targetBytes)}. Original quality was preserved."
                    result.targetMet -> {
                        val colorNote = if (result.usedGrayscale) " • Grayscale applied" else ""
                        "Met ${formatFileSize(result.targetBytes)} target in ${result.attemptCount} attempt(s)$colorNote."
                    }
                    else -> {
                        val colorNote = if (result.usedGrayscale) " (with grayscale)" else ""
                        "Smallest achievable size$colorNote exceeds ${formatFileSize(result.targetBytes)} after ${result.attemptCount} attempt(s)."
                    }
                }
                Text(
                    text = detailText,
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = onShare,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Text("Share")
                    }
                    PrimaryActionButton(
                        text = "Open PDF",
                        onClick = onOpenPdf,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Done", color = palette.textSecondary)
            }
        }
    )
}
