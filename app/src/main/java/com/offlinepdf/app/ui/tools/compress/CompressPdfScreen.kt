package com.offlinepdf.app.ui.tools.compress

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Compress
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.offlinepdf.app.domain.model.CompressionLevel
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
                SolidBottomActionBar(
                    buttonText = "Compress PDF",
                    onClick = viewModel::compressPdf,
                    enabled = !uiState.isInspecting && uiState.progressPercent == null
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
                            subtitle = "Shrink embedded images on device without sacrificing text sharpness.",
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

                    item(key = "preset_selector") {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            SectionMicroHeader(text = "Compression Level")
                            SegmentedPillSelector(
                                items = CompressionLevel.entries,
                                selectedItem = uiState.selectedLevel,
                                itemLabel = { it.label() },
                                onItemSelected = viewModel::selectLevel
                            )
                        }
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
}
