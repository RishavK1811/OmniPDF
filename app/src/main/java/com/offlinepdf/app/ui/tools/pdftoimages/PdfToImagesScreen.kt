package com.offlinepdf.app.ui.tools.pdftoimages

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
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.offlinepdf.app.domain.model.ImageOutputFormat
import com.offlinepdf.app.domain.model.RenderScale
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

@Composable
fun PdfToImagesScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: PdfToImagesViewModel = hiltViewModel()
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
                title = "PDF to Images",
                onBack = onBack
            )
        },
        bottomBar = {
            if (uiState.selectedFile != null) {
                SolidBottomActionBar(
                    buttonText = "Export ${uiState.format.name} Images",
                    onClick = viewModel::exportImages,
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
                            icon = Icons.Outlined.PhotoLibrary,
                            title = "Select a PDF to Export",
                            subtitle = "Render PDF pages as crisp JPG or PNG images into your gallery.",
                            buttonText = "Choose PDF",
                            onPickClick = {
                                appLockManager?.suppressNextLockOnce()
                                pickPdfLauncher.launch(arrayOf("application/pdf"))
                            }
                        )
                    }
                } else {
                    item(key = "file") {
                        SelectedFileTile(
                            name = file.name,
                            details = "${file.pageCount} pages • ${formatFileSize(file.sizeBytes)}",
                            onRemove = viewModel::clearFile
                        )
                    }

                    item(key = "options") {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            SectionMicroHeader(text = "Export Settings")
                            InsetGroupedCard(contentPadding = PaddingValues(16.dp)) {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(
                                        text = "Image Format",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = palette.textSecondary
                                    )
                                    SegmentedPillSelector(
                                        items = ImageOutputFormat.entries,
                                        selectedItem = uiState.format,
                                        itemLabel = { it.name },
                                        onItemSelected = viewModel::selectFormat
                                    )
                                }

                                InsetDivider(
                                    startPadding = 0.dp,
                                    modifier = Modifier.padding(vertical = 14.dp)
                                )

                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(
                                        text = "Resolution",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = palette.textSecondary
                                    )
                                    SegmentedPillSelector(
                                        items = RenderScale.entries,
                                        selectedItem = uiState.scale,
                                        itemLabel = { it.label },
                                        onItemSelected = viewModel::selectScale
                                    )
                                }

                                InsetDivider(
                                    startPadding = 0.dp,
                                    modifier = Modifier.padding(vertical = 14.dp)
                                )

                                OutlinedTextField(
                                    value = uiState.pageRangeFilter,
                                    onValueChange = viewModel::updatePageRangeFilter,
                                    label = { Text("Page range (optional, 1-${file.pageCount})") },
                                    placeholder = { Text("Blank = all pages, or e.g. 1-3, 5") },
                                    singleLine = true,
                                    shape = RoundedCornerShape(12.dp),
                                    colors = editorialTextFieldColors(),
                                    modifier = Modifier.fillMaxWidth()
                                )

                                InsetDivider(
                                    startPadding = 0.dp,
                                    modifier = Modifier.padding(vertical = 14.dp)
                                )

                                OutlinedTextField(
                                    value = uiState.outputFolderName,
                                    onValueChange = viewModel::updateOutputFolderName,
                                    label = { Text("Output folder under Pictures/PDFAll-RK/") },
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

    if (uiState.successOutputUris.isNotEmpty()) {
        ExportSuccessDialog(
            title = "Images Exported",
            summary = uiState.successSummary,
            outputUris = uiState.successOutputUris,
            isImageOutput = true,
            onShare = {
                shareExportedUris(
                    context = context,
                    uris = uiState.successOutputUris,
                    isImageOutput = true,
                    appLockManager = appLockManager
                )
            },
            onDismiss = viewModel::dismissSuccess
        )
    }
}
