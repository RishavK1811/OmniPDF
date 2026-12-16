package com.offlinepdf.app.ui.tools.watermark

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.BrandingWatermark
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.offlinepdf.app.domain.model.PageNumberPosition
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
import kotlin.math.roundToInt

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
    val appLockManager = LocalAppLockManager.current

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
                            icon = Icons.AutoMirrored.Outlined.BrandingWatermark,
                            title = "Select a PDF to Stamp",
                            subtitle = "Add subtle text watermarks and automatic page numbers on device.",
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

                    item(key = "watermark_card") {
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
                                        OutlinedTextField(
                                            value = uiState.watermarkText,
                                            onValueChange = viewModel::updateWatermarkText,
                                            label = { Text("Watermark text") },
                                            singleLine = true,
                                            shape = RoundedCornerShape(12.dp),
                                            colors = editorialTextFieldColors(),
                                            modifier = Modifier.fillMaxWidth()
                                        )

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
                                                colors = SliderDefaults.colors(
                                                    thumbColor = palette.primaryAction,
                                                    activeTrackColor = palette.primaryAction,
                                                    inactiveTrackColor = palette.hairline
                                                )
                                            )
                                        }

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
                                                        WatermarkPosition.DIAGONAL_CENTER -> "Diagonal"
                                                        WatermarkPosition.TOP_HEADER -> "Header"
                                                        WatermarkPosition.BOTTOM_FOOTER -> "Footer"
                                                    }
                                                },
                                                onItemSelected = viewModel::selectWatermarkPosition
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    item(key = "page_numbers_card") {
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
