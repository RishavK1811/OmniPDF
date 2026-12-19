package com.offlinepdf.app.ui.tools.imagestopdf

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AddPhotoAlternate
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.offlinepdf.app.domain.model.MarginOption
import com.offlinepdf.app.domain.model.PageSizeOption
import com.offlinepdf.app.ui.components.EmptyPickerCard
import com.offlinepdf.app.ui.components.ExportSuccessDialog
import com.offlinepdf.app.ui.components.InlineErrorBanner
import com.offlinepdf.app.ui.components.InsetDivider
import com.offlinepdf.app.ui.components.InsetGroupedCard
import com.offlinepdf.app.ui.components.LocalAppLockManager
import com.offlinepdf.app.ui.components.ProcessingProgressDialog
import com.offlinepdf.app.ui.components.SectionMicroHeader
import com.offlinepdf.app.ui.components.SegmentedPillSelector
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
fun ImagesToPdfScreen(
    onBack: () -> Unit,
    onOpenPdf: (Uri) -> Unit,
    modifier: Modifier = Modifier,
    pendingExternalUris: List<Uri> = emptyList(),
    onConsumeExternalUris: () -> Unit = {},
    viewModel: ImagesToPdfViewModel = hiltViewModel()
) {
    val palette = PdfAllTheme.colors
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val appLockManager = LocalAppLockManager.current

    LaunchedEffect(pendingExternalUris) {
        if (pendingExternalUris.isNotEmpty()) {
            viewModel.addImages(pendingExternalUris)
            onConsumeExternalUris()
        }
    }

    val pickImagesLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            uris.forEach { takePersistableReadPermission(context, it) }
            viewModel.addImages(uris)
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = palette.background,
        topBar = {
            ToolTopBar(
                title = "Images to PDF",
                onBack = onBack
            )
        },
        bottomBar = {
            if (uiState.selectedImages.isNotEmpty()) {
                SolidBottomActionBar(
                    buttonText = "Convert ${uiState.selectedImages.size} Image(s)",
                    onClick = viewModel::convertToPdf,
                    enabled = uiState.progressPercent == null
                )
            }
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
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

            if (uiState.selectedImages.isEmpty()) {
                item(key = "empty") {
                    EmptyPickerCard(
                        icon = Icons.Outlined.Image,
                        title = "Select Images to Convert",
                        subtitle = "Pick JPG, PNG, or WebP photos and combine them into a PDF.",
                        buttonText = "Choose Images",
                        onPickClick = {
                            appLockManager?.suppressNextLockOnce()
                            pickImagesLauncher.launch(
                                arrayOf("image/jpeg", "image/png", "image/webp")
                            )
                        }
                    )
                }
            } else {
                item(key = "preview_header") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        SectionMicroHeader(text = "${uiState.selectedImages.size} images selected")
                        Surface(
                            modifier = Modifier.bounceClick {
                                appLockManager?.suppressNextLockOnce()
                                pickImagesLauncher.launch(
                                    arrayOf("image/jpeg", "image/png", "image/webp")
                                )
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
                                    imageVector = Icons.Outlined.AddPhotoAlternate,
                                    contentDescription = null,
                                    tint = palette.textPrimary,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "Add Images",
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                    color = palette.textPrimary
                                )
                            }
                        }
                    }
                }

                item(key = "preview_strip") {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        itemsIndexed(
                            items = uiState.selectedImages,
                            key = { _, item -> item.uri.toString() },
                            contentType = { _, _ -> "image_preview" }
                        ) { index, item ->
                            Surface(
                                modifier = Modifier
                                    .width(128.dp)
                                    .animateItem(
                                        fadeInSpec = tween(180),
                                        placementSpec = MotionSpecs.snappySpring(),
                                        fadeOutSpec = tween(MotionSpecs.FastDuration)
                                    ),
                                shape = RoundedCornerShape(14.dp),
                                color = palette.surface,
                                border = BorderStroke(0.5.dp, palette.hairline)
                            ) {
                                Column(
                                    modifier = Modifier.padding(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    AsyncImage(
                                        model = item.uri,
                                        contentDescription = item.displayName,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(110.dp)
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(palette.elevatedSurface)
                                    )
                                    Text(
                                        text = "${index + 1}. ${item.displayName}",
                                        style = MaterialTheme.typography.labelMedium.withTabularNumbers(),
                                        color = palette.textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = formatFileSize(item.sizeBytes),
                                        style = MaterialTheme.typography.labelMedium.withTabularNumbers(),
                                        color = palette.textSecondary,
                                        maxLines = 1
                                    )
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        IconButton(
                                            onClick = { viewModel.moveImage(index, index - 1) },
                                            enabled = index > 0,
                                            modifier = Modifier.size(28.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Outlined.ArrowUpward,
                                                contentDescription = "Move earlier",
                                                tint = if (index > 0) palette.textPrimary else palette.textTertiary,
                                                modifier = Modifier.size(15.dp)
                                            )
                                        }
                                        IconButton(
                                            onClick = { viewModel.moveImage(index, index + 1) },
                                            enabled = index < uiState.selectedImages.lastIndex,
                                            modifier = Modifier.size(28.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Outlined.ArrowDownward,
                                                contentDescription = "Move later",
                                                tint = if (index < uiState.selectedImages.lastIndex) {
                                                    palette.textPrimary
                                                } else {
                                                    palette.textTertiary
                                                },
                                                modifier = Modifier.size(15.dp)
                                            )
                                        }
                                        IconButton(
                                            onClick = { viewModel.removeImage(index) },
                                            modifier = Modifier.size(28.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Outlined.Close,
                                                contentDescription = "Remove image",
                                                tint = palette.pdfRed,
                                                modifier = Modifier.size(15.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                item(key = "options_card") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        SectionMicroHeader(text = "Page & Quality")
                        InsetGroupedCard(contentPadding = PaddingValues(16.dp)) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(
                                    text = "Page Size",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = palette.textSecondary
                                )
                                SegmentedPillSelector(
                                    items = PageSizeOption.entries,
                                    selectedItem = uiState.pageSize,
                                    itemLabel = {
                                        when (it) {
                                            PageSizeOption.A4 -> "A4"
                                            PageSizeOption.LETTER -> "Letter"
                                            PageSizeOption.FIT_TO_IMAGE -> "Fit"
                                        }
                                    },
                                    onItemSelected = viewModel::selectPageSize
                                )
                            }

                            InsetDivider(
                                startPadding = 0.dp,
                                modifier = Modifier.padding(vertical = 14.dp)
                            )

                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(
                                    text = "Margins",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = palette.textSecondary
                                )
                                SegmentedPillSelector(
                                    items = MarginOption.entries,
                                    selectedItem = uiState.margin,
                                    itemLabel = {
                                        when (it) {
                                            MarginOption.NONE -> "None"
                                            MarginOption.SMALL -> "Small"
                                            MarginOption.MEDIUM -> "Medium"
                                        }
                                    },
                                    onItemSelected = viewModel::selectMargin
                                )
                            }

                            InsetDivider(
                                startPadding = 0.dp,
                                modifier = Modifier.padding(vertical = 14.dp)
                            )

                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = "JPEG Quality",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = palette.textSecondary
                                    )
                                    Text(
                                        text = "${uiState.jpegQualityPercent}%",
                                        style = MaterialTheme.typography.bodyMedium.withTabularNumbers().copy(
                                            fontWeight = FontWeight.SemiBold
                                        ),
                                        color = palette.textPrimary
                                    )
                                }
                                Slider(
                                    value = uiState.jpegQualityPercent.toFloat(),
                                    onValueChange = viewModel::updateJpegQuality,
                                    valueRange = 50f..100f,
                                    colors = SliderDefaults.colors(
                                        thumbColor = palette.primaryAction,
                                        activeTrackColor = palette.primaryAction,
                                        inactiveTrackColor = palette.hairline
                                    )
                                )
                            }

                            InsetDivider(
                                startPadding = 0.dp,
                                modifier = Modifier.padding(bottom = 14.dp)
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

    uiState.progressPercent?.let { percent ->
        ProcessingProgressDialog(
            percent = percent,
            message = uiState.progressMessage,
            onCancel = viewModel::cancelWork
        )
    }

    uiState.successOutputUri?.let { outputUri ->
        ExportSuccessDialog(
            title = "PDF Created",
            summary = uiState.successSummary,
            outputUris = listOf(outputUri),
            onOpenPdf = { uri ->
                viewModel.dismissSuccess()
                onOpenPdf(uri)
            },
            onShare = {
                shareExportedUris(context, listOf(outputUri), appLockManager = appLockManager)
            },
            onDismiss = viewModel::dismissSuccess
        )
    }
}
