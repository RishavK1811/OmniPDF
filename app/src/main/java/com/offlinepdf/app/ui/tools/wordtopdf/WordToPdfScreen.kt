package com.offlinepdf.app.ui.tools.wordtopdf

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.offlinepdf.app.ui.components.EmptyPickerCard
import com.offlinepdf.app.ui.components.ExportSuccessDialog
import com.offlinepdf.app.ui.components.InlineErrorBanner
import com.offlinepdf.app.ui.components.InsetGroupedCard
import com.offlinepdf.app.ui.components.LocalAppLockManager
import com.offlinepdf.app.ui.components.ProcessingProgressDialog
import com.offlinepdf.app.ui.components.SectionMicroHeader
import com.offlinepdf.app.ui.components.SelectedFileTile
import com.offlinepdf.app.ui.components.SolidBottomActionBar
import com.offlinepdf.app.ui.components.ToolTopBar
import com.offlinepdf.app.ui.components.formatFileSize
import com.offlinepdf.app.ui.components.shareExportedUris
import com.offlinepdf.app.ui.components.takePersistableReadPermission
import com.offlinepdf.app.ui.theme.PdfAllTheme

@Composable
fun WordToPdfScreen(
    onBack: () -> Unit,
    onOpenPdf: (Uri) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: WordToPdfViewModel = hiltViewModel()
) {
    val palette = PdfAllTheme.colors
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val appLockManager = LocalAppLockManager.current

    val pickDocxLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            takePersistableReadPermission(context, uri)
            viewModel.selectDocument(uri)
        }
    }

    val launchPicker = {
        appLockManager?.suppressNextLockOnce()
        pickDocxLauncher.launch(
            arrayOf(
                WordToPdfViewModel.DOCX_MIME_TYPE,
                WordToPdfViewModel.LEGACY_DOC_MIME_TYPE
            )
        )
    }

    LaunchedEffect(uiState.outputUri) {
        if (uiState.outputUri != null) {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = palette.background,
        topBar = {
            ToolTopBar(
                title = "Word to PDF",
                onBack = onBack
            )
        },
        bottomBar = {
            val selected = uiState.selectedFile
            val isLegacyDoc = selected != null &&
                selected.name.endsWith(".doc", ignoreCase = true) &&
                !selected.name.endsWith(".docx", ignoreCase = true)
            if (selected != null) {
                SolidBottomActionBar(
                    buttonText = "Convert to PDF",
                    onClick = viewModel::convertToPdf,
                    enabled = !isLegacyDoc && uiState.progressPercent == null
                )
            }
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            uiState.errorMessage?.let { errorMsg ->
                item(key = "error_banner") {
                    InlineErrorBanner(
                        message = errorMsg,
                        onDismiss = viewModel::dismissError
                    )
                }
            }

            val selected = uiState.selectedFile
            if (selected == null) {
                item(key = "picker") {
                    EmptyPickerCard(
                        icon = Icons.Outlined.Description,
                        title = "Select Word Document",
                        subtitle = "Choose a .docx file to convert into a crisp, searchable A4 PDF on your device.",
                        buttonText = "Choose .docx File",
                        onPickClick = launchPicker
                    )
                }
            } else {
                item(key = "selected_header") {
                    SectionMicroHeader(text = "DOCUMENT")
                }
                item(key = "selected_file") {
                    SelectedFileTile(
                        name = selected.name,
                        details = buildString {
                            if (selected.sizeBytes > 0L) {
                                append(formatFileSize(selected.sizeBytes))
                            } else {
                                append("Word document")
                            }
                            append(" • A4 Vector PDF")
                        },
                        onRemove = viewModel::clearSelection,
                        showPdfBadge = false,
                        trailingActions = {
                            TextButton(onClick = launchPicker) {
                                Text("Change", color = palette.pdfRed)
                            }
                        }
                    )
                }
                item(key = "details_card") {
                    InsetGroupedCard(contentPadding = PaddingValues(16.dp)) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Shield,
                                    contentDescription = null,
                                    tint = palette.pdfRed,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = "100% Offline Vector Conversion",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = palette.textPrimary
                                )
                            }
                            Text(
                                text = "Preserves headings, bold/italic/underline styles, lists, tables, page breaks, embedded images, and Unicode text (English, Hindi, ₹) without uploading anything.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = palette.textSecondary
                            )
                        }
                    }
                }
            }
        }
    }

    val progress = uiState.progressPercent
    if (progress != null) {
        ProcessingProgressDialog(
            percent = progress,
            message = uiState.progressMessage.ifBlank { "Converting Word document…" },
            onCancel = viewModel::cancelConversion
        )
    }

    val outputUri = uiState.outputUri
    if (outputUri != null) {
        ExportSuccessDialog(
            title = "PDF Created",
            summary = uiState.outputFileName
                ?.let { "Saved \"$it\" to Downloads/OmniPDF" }
                ?: "Saved to Downloads/OmniPDF",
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
