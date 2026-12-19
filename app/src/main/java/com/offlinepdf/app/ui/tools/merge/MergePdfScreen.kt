package com.offlinepdf.app.ui.tools.merge

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.MergeType
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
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
import com.offlinepdf.app.ui.components.bounceClick
import com.offlinepdf.app.ui.components.editorialTextFieldColors
import com.offlinepdf.app.ui.components.formatFileSize
import com.offlinepdf.app.ui.components.shareExportedUris
import com.offlinepdf.app.ui.components.takePersistableReadPermission
import com.offlinepdf.app.ui.theme.MotionSpecs
import com.offlinepdf.app.ui.theme.PdfAllTheme
import com.offlinepdf.app.ui.theme.withTabularNumbers

@Composable
fun MergePdfScreen(
    onBack: () -> Unit,
    onOpenPdf: (Uri) -> Unit,
    modifier: Modifier = Modifier,
    pendingExternalUris: List<Uri> = emptyList(),
    onConsumeExternalUris: () -> Unit = {},
    viewModel: MergePdfViewModel = hiltViewModel()
) {
    val palette = PdfAllTheme.colors
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val appLockManager = LocalAppLockManager.current

    LaunchedEffect(pendingExternalUris) {
        if (pendingExternalUris.isNotEmpty()) {
            viewModel.addPdfUris(pendingExternalUris)
            onConsumeExternalUris()
        }
    }

    val pickPdfsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            uris.forEach { takePersistableReadPermission(context, it) }
            viewModel.addPdfUris(uris)
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = palette.background,
        topBar = {
            ToolTopBar(
                title = "Merge PDFs",
                onBack = onBack
            )
        },
        bottomBar = {
            if (uiState.selectedFiles.isNotEmpty()) {
                val canMerge = uiState.selectedFiles.size >= 2 &&
                    !uiState.isInspecting &&
                    uiState.progressPercent == null
                SolidBottomActionBar(
                    buttonText = "Merge PDFs (${uiState.selectedFiles.size})",
                    onClick = viewModel::mergePdfs,
                    enabled = canMerge,
                    helperText = if (uiState.selectedFiles.size < 2) {
                        "Select at least 2 PDF files"
                    } else {
                        null
                    }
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
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                uiState.errorMessage?.let { error ->
                    item(key = "error") {
                        InlineErrorBanner(
                            message = error,
                            onDismiss = viewModel::dismissError
                        )
                    }
                }

                if (uiState.selectedFiles.isEmpty()) {
                    item(key = "empty") {
                        EmptyPickerCard(
                            icon = Icons.AutoMirrored.Outlined.MergeType,
                            title = "Select PDFs to Merge",
                            subtitle = "Pick 2 or more PDFs and arrange their order before merging on device.",
                            buttonText = "Choose PDFs",
                            onPickClick = {
                                appLockManager?.suppressNextLockOnce()
                                pickPdfsLauncher.launch(arrayOf("application/pdf"))
                            }
                        )
                    }
                } else {
                    item(key = "actions_row") {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            SectionMicroHeader(
                                text = "${uiState.selectedFiles.size} files selected",
                                modifier = Modifier
                            )
                            Surface(
                                modifier = Modifier.bounceClick {
                                    appLockManager?.suppressNextLockOnce()
                                    pickPdfsLauncher.launch(arrayOf("application/pdf"))
                                },
                                shape = RoundedCornerShape(10.dp),
                                color = palette.surface,
                                border = BorderStroke(0.5.dp, palette.hairline)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Add,
                                        contentDescription = null,
                                        tint = palette.textPrimary,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = "Add PDFs",
                                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                        color = palette.textPrimary
                                    )
                                }
                            }
                        }
                    }

                    itemsIndexed(
                        items = uiState.selectedFiles,
                        key = { _, info -> info.uri.toString() },
                        contentType = { _, _ -> "merge_file" }
                    ) { index, info ->
                        SelectedFileTile(
                            name = info.name,
                            details = "${info.pageCount} pages • ${formatFileSize(info.sizeBytes)}",
                            onRemove = { viewModel.removeFile(index) },
                            modifier = Modifier.animateItem(
                                fadeInSpec = tween(180),
                                placementSpec = MotionSpecs.snappySpring(),
                                fadeOutSpec = tween(MotionSpecs.FastDuration)
                            ),
                            trailingActions = {
                                IconButton(
                                    onClick = { viewModel.moveFile(index, index - 1) },
                                    enabled = index > 0,
                                    modifier = Modifier.size(36.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.ArrowUpward,
                                        contentDescription = "Move Up",
                                        tint = if (index > 0) palette.textPrimary else palette.textTertiary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                                IconButton(
                                    onClick = { viewModel.moveFile(index, index + 1) },
                                    enabled = index < uiState.selectedFiles.lastIndex,
                                    modifier = Modifier.size(36.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.ArrowDownward,
                                        contentDescription = "Move Down",
                                        tint = if (index < uiState.selectedFiles.lastIndex) {
                                            palette.textPrimary
                                        } else {
                                            palette.textTertiary
                                        },
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        )
                    }

                    item(key = "output_name") {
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

    uiState.progressPercent?.let { percent ->
        ProcessingProgressDialog(
            percent = percent,
            message = uiState.progressMessage,
            onCancel = viewModel::cancelWork
        )
    }

    uiState.successOutputUri?.let { uri ->
        ExportSuccessDialog(
            title = "PDFs Merged",
            summary = uiState.successSummary,
            outputUris = listOf(uri),
            onOpenPdf = { opened ->
                viewModel.dismissSuccess()
                onOpenPdf(opened)
            },
            onShare = {
                shareExportedUris(context, listOf(uri), appLockManager = appLockManager)
            },
            onDismiss = viewModel::dismissSuccess
        )
    }
}
