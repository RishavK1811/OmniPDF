package com.offlinepdf.app.ui.tools.organize

import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.RotateRight
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.RestoreFromTrash
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.offlinepdf.app.domain.model.PageConfig
import com.offlinepdf.app.ui.components.EmptyPickerCard
import com.offlinepdf.app.ui.components.ExportSuccessDialog
import com.offlinepdf.app.ui.components.InlineErrorBanner
import com.offlinepdf.app.ui.components.InsetGroupedCard
import com.offlinepdf.app.ui.components.LocalAppLockManager
import com.offlinepdf.app.ui.components.ProcessingProgressDialog
import com.offlinepdf.app.ui.components.SectionMicroHeader
import com.offlinepdf.app.ui.components.SolidBottomActionBar
import com.offlinepdf.app.ui.components.ToolTopBar
import com.offlinepdf.app.ui.components.editorialTextFieldColors
import com.offlinepdf.app.ui.components.shareExportedUris
import com.offlinepdf.app.ui.components.takePersistableReadPermission
import com.offlinepdf.app.ui.theme.MotionSpecs
import com.offlinepdf.app.ui.theme.PdfAllTheme
import com.offlinepdf.app.ui.theme.withTabularNumbers

@Composable
fun OrganizePagesScreen(
    onBack: () -> Unit,
    onOpenPdf: (Uri) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: OrganizePagesViewModel = hiltViewModel()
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

    val activePagesCount by remember(uiState.pageConfigs) {
        derivedStateOf { uiState.pageConfigs.count { !it.isDeleted } }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = palette.background,
        topBar = {
            ToolTopBar(
                title = "Organize Pages",
                onBack = onBack,
                actions = {
                    if (uiState.selectedFile != null) {
                        TextButton(onClick = viewModel::clearFile) {
                            Text("Change", color = palette.textPrimary)
                        }
                    }
                }
            )
        },
        bottomBar = {
            if (uiState.selectedFile != null) {
                SolidBottomActionBar(
                    buttonText = "Save $activePagesCount Page(s)",
                    onClick = viewModel::saveOrganizedPdf,
                    enabled = activePagesCount > 0 && uiState.progressPercent == null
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

            uiState.errorMessage?.let { error ->
                InlineErrorBanner(
                    message = error,
                    onDismiss = viewModel::dismissError,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp)
                )
            }

            if (uiState.selectedFile == null) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 20.dp, vertical = 18.dp)
                ) {
                    EmptyPickerCard(
                        icon = Icons.Outlined.GridView,
                        title = "Select a PDF to Organize",
                        subtitle = "Reorder pages, rotate 90°, or remove unwanted pages on device.",
                        buttonText = "Choose PDF",
                        onPickClick = {
                            appLockManager?.suppressNextLockOnce()
                            pickPdfLauncher.launch(arrayOf("application/pdf"))
                        }
                    )
                }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(3),
                    contentPadding = PaddingValues(
                        start = 16.dp,
                        end = 16.dp,
                        top = 16.dp,
                        bottom = 24.dp
                    ),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    itemsIndexed(
                        items = uiState.pageConfigs,
                        key = { _, item -> item.originalPageIndex },
                        contentType = { _, _ -> "page_card" }
                    ) { gridIndex, pageConfig ->
                        val thumbnail = remember(
                            pageConfig.originalPageIndex,
                            uiState.thumbnailVersion
                        ) {
                            viewModel.getThumbnail(pageConfig.originalPageIndex)
                        }

                        LaunchedEffect(pageConfig.originalPageIndex, uiState.selectedFile?.uri, thumbnail) {
                            if (thumbnail == null) {
                                viewModel.requestThumbnail(pageConfig.originalPageIndex)
                            }
                        }

                        OrganizePageGridCard(
                            pageConfig = pageConfig,
                            thumbnail = thumbnail,
                            canMoveLeft = gridIndex > 0,
                            canMoveRight = gridIndex < uiState.pageConfigs.lastIndex,
                            onRotate = { viewModel.rotatePage(gridIndex) },
                            onMoveLeft = { viewModel.movePage(gridIndex, gridIndex - 1) },
                            onMoveRight = { viewModel.movePage(gridIndex, gridIndex + 1) },
                            onToggleDelete = { viewModel.toggleDeletePage(gridIndex) },
                            modifier = Modifier.animateItem(
                                fadeInSpec = tween(180),
                                placementSpec = MotionSpecs.snappySpring(),
                                fadeOutSpec = tween(MotionSpecs.FastDuration)
                            )
                        )
                    }

                    item(
                        key = "output_filename_card",
                        span = { GridItemSpan(maxLineSpan) },
                        contentType = "output_card"
                    ) {
                        Column(
                            modifier = Modifier.padding(top = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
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
            title = "PDF Organized",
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

@Composable
private fun OrganizePageGridCard(
    pageConfig: PageConfig,
    thumbnail: Bitmap?,
    canMoveLeft: Boolean,
    canMoveRight: Boolean,
    onRotate: () -> Unit,
    onMoveLeft: () -> Unit,
    onMoveRight: () -> Unit,
    onToggleDelete: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = PdfAllTheme.colors
    val animatedRotation by animateFloatAsState(
        targetValue = pageConfig.rotationDegrees.toFloat(),
        animationSpec = MotionSpecs.SnappySpring,
        label = "page_rotation"
    )
    val cardAlpha = if (pageConfig.isDeleted) 0.35f else 1f
    val borderColor = if (pageConfig.isDeleted) palette.pdfRed else palette.hairline

    Surface(
        modifier = modifier.alpha(cardAlpha),
        shape = RoundedCornerShape(14.dp),
        color = palette.surface,
        border = BorderStroke(if (pageConfig.isDeleted) 1.dp else 0.5.dp, borderColor)
    ) {
        Column(
            modifier = Modifier.padding(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(0.75f)
                    .clip(RoundedCornerShape(9.dp))
                    .background(Color.White),
                contentAlignment = Alignment.Center
            ) {
                if (thumbnail != null && !thumbnail.isRecycled) {
                    Image(
                        bitmap = thumbnail.asImageBitmap(),
                        contentDescription = "Page ${pageConfig.originalPageIndex + 1}",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer { rotationZ = animatedRotation }
                    )
                } else {
                    CircularProgressIndicator(
                        color = palette.pdfRed,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(18.dp)
                    )
                }

                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = palette.surface.copy(alpha = 0.92f),
                    border = BorderStroke(0.5.dp, palette.hairline),
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(4.dp)
                ) {
                    Text(
                        text = "${pageConfig.originalPageIndex + 1}",
                        style = MaterialTheme.typography.labelMedium.withTabularNumbers().copy(
                            textDecoration = if (pageConfig.isDeleted) {
                                TextDecoration.LineThrough
                            } else {
                                TextDecoration.None
                            }
                        ),
                        color = if (pageConfig.isDeleted) palette.pdfRed else palette.textPrimary,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = onMoveLeft,
                    enabled = canMoveLeft,
                    modifier = Modifier.size(28.dp)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowLeft,
                        contentDescription = "Move left",
                        tint = if (canMoveLeft) palette.textPrimary else palette.textTertiary,
                        modifier = Modifier.size(16.dp)
                    )
                }
                IconButton(
                    onClick = onRotate,
                    modifier = Modifier.size(28.dp)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.RotateRight,
                        contentDescription = "Rotate 90 degrees",
                        tint = palette.textPrimary,
                        modifier = Modifier.size(16.dp)
                    )
                }
                IconButton(
                    onClick = onToggleDelete,
                    modifier = Modifier.size(28.dp)
                ) {
                    Icon(
                        imageVector = if (pageConfig.isDeleted) {
                            Icons.Outlined.RestoreFromTrash
                        } else {
                            Icons.Outlined.DeleteOutline
                        },
                        contentDescription = if (pageConfig.isDeleted) "Restore page" else "Delete page",
                        tint = if (pageConfig.isDeleted) palette.textPrimary else palette.pdfRed,
                        modifier = Modifier.size(16.dp)
                    )
                }
                IconButton(
                    onClick = onMoveRight,
                    enabled = canMoveRight,
                    modifier = Modifier.size(28.dp)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                        contentDescription = "Move right",
                        tint = if (canMoveRight) palette.textPrimary else palette.textTertiary,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }
    }
}
