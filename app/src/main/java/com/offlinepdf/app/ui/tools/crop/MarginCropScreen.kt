package com.offlinepdf.app.ui.tools.crop

import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Crop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.offlinepdf.app.data.engine.CropPaddingPreset
import com.offlinepdf.app.data.engine.MarginCropMode
import com.offlinepdf.app.data.engine.NormalizedCropBox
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
import com.offlinepdf.app.ui.theme.PdfAllTheme
import com.offlinepdf.app.ui.theme.withTabularNumbers

private val CropFrameGreen = Color(0xFF16A34A)

@Composable
fun MarginCropScreen(
    onBack: () -> Unit,
    onOpenPdf: (Uri) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: MarginCropViewModel = hiltViewModel()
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
                title = "Auto-Crop Margins",
                onBack = onBack
            )
        },
        bottomBar = {
            if (uiState.selectedUri != null && !uiState.requiresPassword && uiState.pageCount > 0) {
                SolidBottomActionBar(
                    buttonText = "Crop & Save PDF",
                    onClick = viewModel::cropAndSave,
                    enabled = !uiState.isLoadingPreview && uiState.progressPercent == null
                )
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            if (uiState.isLoadingPreview) {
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

                if (uiState.selectedUri == null || (uiState.pageCount == 0 && !uiState.isLoadingPreview && !uiState.requiresPassword)) {
                    item(key = "empty") {
                        EmptyPickerCard(
                            icon = Icons.Outlined.Crop,
                            title = "Select a PDF to Auto-Crop",
                            subtitle = "Trim blank borders non-destructively using PDF cropBox — vector text, links, and bookmarks stay sharp.",
                            buttonText = "Choose PDF",
                            onPickClick = {
                                appLockManager?.suppressNextLockOnce()
                                pickPdfLauncher.launch(arrayOf("application/pdf"))
                            }
                        )
                    }
                } else if (uiState.pageCount > 0) {
                    item(key = "selected_file") {
                        SelectedFileTile(
                            name = uiState.fileName,
                            details = "${formatFileSize(uiState.fileSizeBytes)} • ${uiState.pageCount} pages",
                            onRemove = viewModel::clearFile
                        )
                    }

                    item(key = "preview") {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            SectionMicroHeader(text = "Live Page 1 Preview")
                            MarginCropPreviewCard(
                                bitmap = uiState.previewBitmap,
                                isLoading = uiState.isLoadingPreview,
                                detectedCrop = uiState.detectedCrop,
                                trimmedPercent = uiState.trimmedPercent
                            )
                        }
                    }

                    item(key = "crop_mode") {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            SectionMicroHeader(text = "Crop Mode")
                            SegmentedPillSelector(
                                items = MarginCropMode.entries,
                                selectedItem = uiState.mode,
                                itemLabel = { it.label },
                                onItemSelected = viewModel::selectMode
                            )
                        }
                    }

                    item(key = "padding_options") {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            SectionMicroHeader(text = "Padding & Pages")
                            InsetGroupedCard(contentPadding = PaddingValues(16.dp)) {
                                Text(
                                    text = "Keep breathing room around content",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = palette.textSecondary
                                )
                                Spacer(modifier = Modifier.height(10.dp))
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    items(
                                        items = CropPaddingPreset.entries,
                                        key = { it.name },
                                        contentType = { "padding_chip" }
                                    ) { preset ->
                                        FilterChip(
                                            selected = uiState.paddingPreset == preset,
                                            onClick = { viewModel.selectPaddingPreset(preset) },
                                            label = { Text(preset.label) },
                                            colors = FilterChipDefaults.filterChipColors(
                                                selectedContainerColor = CropFrameGreen.copy(alpha = 0.14f),
                                                selectedLabelColor = CropFrameGreen
                                            )
                                        )
                                    }
                                }

                                InsetDivider(
                                    startPadding = 0.dp,
                                    modifier = Modifier.padding(vertical = 14.dp)
                                )

                                OutlinedTextField(
                                    value = uiState.pageRangeExpression,
                                    onValueChange = viewModel::updatePageRange,
                                    label = { Text("Pages (optional)") },
                                    placeholder = { Text("All pages (e.g. 1-10)") },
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

    if (uiState.requiresPassword) {
        MarginCropPasswordDialog(
            fileName = uiState.fileName,
            errorText = uiState.passwordError,
            onUnlock = viewModel::submitPassword,
            onDismiss = viewModel::dismissPasswordPrompt
        )
    }

    uiState.progressPercent?.let { percent ->
        ProcessingProgressDialog(
            percent = percent,
            message = uiState.progressMessage,
            onCancel = viewModel::cancelWork
        )
    }

    uiState.successOutput?.let { output ->
        val skippedNote = if (output.skippedBlankPagesCount > 0) {
            " • ${output.skippedBlankPagesCount} blank page(s) untouched"
        } else {
            ""
        }
        val summary = "Cropped ${output.croppedPagesCount} page(s) (~${output.averageTrimmedPercent}% avg margin trimmed)$skippedNote."
        ExportSuccessDialog(
            title = "Margins Cropped",
            summary = summary,
            outputUris = listOf(output.outputUri),
            onOpenPdf = { uri ->
                viewModel.dismissSuccess()
                onOpenPdf(uri)
            },
            onShare = {
                shareExportedUris(
                    context = context,
                    uris = listOf(output.outputUri),
                    appLockManager = appLockManager
                )
            },
            onDismiss = viewModel::dismissSuccess
        )
    }
}

@Composable
private fun MarginCropPreviewCard(
    bitmap: Bitmap?,
    isLoading: Boolean,
    detectedCrop: NormalizedCropBox?,
    trimmedPercent: Int
) {
    val palette = PdfAllTheme.colors
    val aspectRatio = remember(bitmap) {
        if (bitmap != null && bitmap.height > 0) {
            (bitmap.width.toFloat() / bitmap.height.toFloat()).coerceIn(0.55f, 1.8f)
        } else {
            595f / 842f
        }
    }

    InsetGroupedCard(contentPadding = PaddingValues(14.dp)) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(0.76f)
                    .aspectRatio(aspectRatio)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color.White),
                contentAlignment = Alignment.Center
            ) {
                if (bitmap != null) {
                    Image(
                        bitmap = bitmap.asImageBitmap(),
                        contentDescription = "Page 1 margin crop preview",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize()
                    )

                    if (detectedCrop != null) {
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            val cropLeft = detectedCrop.left * size.width
                            val cropTop = detectedCrop.top * size.height
                            val cropWidth = detectedCrop.width * size.width
                            val cropHeight = detectedCrop.height * size.height

                            val maskPath = Path().apply {
                                fillType = PathFillType.EvenOdd
                                addRect(Rect(Offset.Zero, size))
                                addRect(Rect(Offset(cropLeft, cropTop), Size(cropWidth, cropHeight)))
                            }
                            drawPath(
                                path = maskPath,
                                color = Color.Black.copy(alpha = 0.34f)
                            )
                            drawRect(
                                color = CropFrameGreen,
                                topLeft = Offset(cropLeft, cropTop),
                                size = Size(cropWidth, cropHeight),
                                style = Stroke(
                                    width = 2.dp.toPx(),
                                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 8f), 0f)
                                )
                            )
                        }
                    }
                } else if (isLoading) {
                    CircularProgressIndicator(
                        color = palette.pdfRed,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(26.dp)
                    )
                }
            }

            Surface(
                shape = RoundedCornerShape(8.dp),
                color = if (detectedCrop != null && trimmedPercent > 0) {
                    CropFrameGreen.copy(alpha = 0.14f)
                } else {
                    palette.elevatedSurface
                },
                border = BorderStroke(
                    width = 0.5.dp,
                    color = if (detectedCrop != null && trimmedPercent > 0) {
                        CropFrameGreen.copy(alpha = 0.4f)
                    } else {
                        palette.hairline
                    }
                )
            ) {
                val badgeText = when {
                    isLoading -> "Analyzing page margins..."
                    detectedCrop == null -> "Page 1 appears blank — untouched"
                    trimmedPercent <= 0 -> "No excess white margin detected"
                    else -> "~$trimmedPercent% blank margin removed"
                }
                Text(
                    text = badgeText,
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold)
                        .withTabularNumbers(),
                    color = if (detectedCrop != null && trimmedPercent > 0) {
                        CropFrameGreen
                    } else {
                        palette.textSecondary
                    },
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                )
            }
        }
    }
}

@Composable
private fun MarginCropPasswordDialog(
    fileName: String,
    errorText: String?,
    onUnlock: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val palette = PdfAllTheme.colors
    var password by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = palette.surface,
        title = {
            Text(
                text = "Password Required",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = palette.textPrimary
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Enter the password to analyze and crop \"$fileName\".",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("PDF password") },
                    singleLine = true,
                    isError = errorText != null,
                    supportingText = errorText?.let { err -> { Text(err, color = palette.pdfRed) } },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        autoCorrectEnabled = false,
                        imeAction = ImeAction.Done
                    ),
                    colors = editorialTextFieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onUnlock(password) }) {
                Text("Unlock", color = palette.pdfRed, fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = palette.textSecondary)
            }
        }
    )
}
