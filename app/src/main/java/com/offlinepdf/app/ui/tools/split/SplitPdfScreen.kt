package com.offlinepdf.app.ui.tools.split

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.CallSplit
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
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

@Composable
fun SplitPdfScreen(
    onBack: () -> Unit,
    onOpenPdf: (Uri) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: SplitPdfViewModel = hiltViewModel()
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
                title = "Split PDF",
                onBack = onBack
            )
        },
        bottomBar = {
            if (uiState.selectedFile != null) {
                SolidBottomActionBar(
                    buttonText = "Split PDF",
                    onClick = viewModel::splitPdf,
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
                            icon = Icons.AutoMirrored.Outlined.CallSplit,
                            title = "Select a PDF to Split",
                            subtitle = "Extract custom page ranges, individual pages, or fixed-size parts.",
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
                            details = "${file.pageCount} pages • ${formatFileSize(file.sizeBytes)}",
                            onRemove = viewModel::clearFile
                        )
                    }

                    item(key = "mode_selector") {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            SectionMicroHeader(text = "Split Mode")
                            SegmentedPillSelector(
                                items = SplitUiMode.entries,
                                selectedItem = uiState.selectedMode,
                                itemLabel = { it.label },
                                onItemSelected = viewModel::selectMode
                            )
                        }
                    }

                    item(key = "mode_options") {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            SectionMicroHeader(text = "Options")
                            InsetGroupedCard(contentPadding = PaddingValues(16.dp)) {
                                AnimatedContent(
                                    targetState = uiState.selectedMode,
                                    transitionSpec = {
                                        (fadeIn(tween(180)) + expandVertically(
                                            tween(200, easing = MotionSpecs.EmphasizedDecelerate)
                                        )).togetherWith(
                                            fadeOut(tween(140)) + shrinkVertically(
                                                tween(MotionSpecs.FastDuration)
                                            )
                                        )
                                    },
                                    label = "split_mode_options"
                                ) { mode ->
                                    when (mode) {
                                        SplitUiMode.PAGE_RANGE -> {
                                            OutlinedTextField(
                                                value = uiState.rangeExpression,
                                                onValueChange = viewModel::updateRangeExpression,
                                                label = { Text("Page ranges (1-${file.pageCount})") },
                                                placeholder = { Text("e.g. 1-3, 5, 8-10") },
                                                singleLine = true,
                                                shape = RoundedCornerShape(12.dp),
                                                colors = editorialTextFieldColors(),
                                                modifier = Modifier.fillMaxWidth()
                                            )
                                        }

                                        SplitUiMode.EXTRACT_ALL -> {
                                            Text(
                                                text = "Every page (1–${file.pageCount}) will be exported as its own PDF file.",
                                                style = MaterialTheme.typography.bodyMedium.withTabularNumbers(),
                                                color = palette.textSecondary
                                            )
                                        }

                                        SplitUiMode.EVERY_N_PAGES -> {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Text(
                                                    text = "Pages per part",
                                                    style = MaterialTheme.typography.bodyLarge,
                                                    color = palette.textPrimary
                                                )
                                                Row(
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                                ) {
                                                    IconButton(
                                                        onClick = { viewModel.stepChunkSize(-1) },
                                                        modifier = Modifier.size(36.dp)
                                                    ) {
                                                        Icon(
                                                            imageVector = Icons.Outlined.Remove,
                                                            contentDescription = "Decrease",
                                                            tint = palette.textPrimary,
                                                            modifier = Modifier.size(18.dp)
                                                        )
                                                    }
                                                    OutlinedTextField(
                                                        value = uiState.chunkSizeText,
                                                        onValueChange = viewModel::updateChunkSizeText,
                                                        singleLine = true,
                                                        keyboardOptions = KeyboardOptions(
                                                            keyboardType = KeyboardType.Number
                                                        ),
                                                        shape = RoundedCornerShape(10.dp),
                                                        colors = editorialTextFieldColors(),
                                                        modifier = Modifier.width(68.dp)
                                                    )
                                                    IconButton(
                                                        onClick = { viewModel.stepChunkSize(1) },
                                                        modifier = Modifier.size(36.dp)
                                                    ) {
                                                        Icon(
                                                            imageVector = Icons.Outlined.Add,
                                                            contentDescription = "Increase",
                                                            tint = palette.textPrimary,
                                                            modifier = Modifier.size(18.dp)
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }

                                InsetDivider(
                                    startPadding = 0.dp,
                                    modifier = Modifier.padding(vertical = 14.dp)
                                )

                                OutlinedTextField(
                                    value = uiState.baseOutputName,
                                    onValueChange = viewModel::updateBaseOutputName,
                                    label = { Text("Base output name") },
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

    val exportedUris = uiState.successOutputUris
    if (exportedUris.isNotEmpty()) {
        ExportSuccessDialog(
            title = "PDF Split Complete",
            summary = uiState.successSummary,
            outputUris = exportedUris,
            onOpenPdf = if (exportedUris.size == 1) {
                { opened ->
                    viewModel.dismissSuccess()
                    onOpenPdf(opened)
                }
            } else {
                null
            },
            onShare = {
                shareExportedUris(context, exportedUris, appLockManager = appLockManager)
            },
            onDismiss = viewModel::dismissSuccess
        )
    }
}
