package com.offlinepdf.app.ui.tools.scanner

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.drag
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.RotateRight
import androidx.compose.material.icons.outlined.AddAPhoto
import androidx.compose.material.icons.outlined.AutoFixHigh
import androidx.compose.material.icons.outlined.CameraAlt
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Crop
import androidx.compose.material.icons.outlined.CropFree
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.FlashAuto
import androidx.compose.material.icons.outlined.FlashOff
import androidx.compose.material.icons.outlined.FlashOn
import androidx.compose.material.icons.outlined.FlashlightOff
import androidx.compose.material.icons.outlined.FlashlightOn
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.offlinepdf.app.data.engine.DocumentEdgeDetector
import com.offlinepdf.app.data.engine.ScanCorners
import com.offlinepdf.app.data.engine.ScanFilter
import com.offlinepdf.app.domain.model.NormalizedPoint
import com.offlinepdf.app.ui.components.ExportSuccessDialog
import com.offlinepdf.app.ui.components.InlineErrorBanner
import com.offlinepdf.app.ui.components.InsetGroupedCard
import com.offlinepdf.app.ui.components.LocalAppLockManager
import com.offlinepdf.app.ui.components.ProcessingProgressDialog
import com.offlinepdf.app.ui.components.SectionMicroHeader
import com.offlinepdf.app.ui.components.SegmentedPillSelector
import com.offlinepdf.app.ui.components.SolidBottomActionBar
import com.offlinepdf.app.ui.components.ToolTopBar
import com.offlinepdf.app.ui.components.editorialTextFieldColors
import com.offlinepdf.app.ui.components.shareExportedUris
import com.offlinepdf.app.ui.theme.PdfAllTheme
import com.offlinepdf.app.ui.theme.withTabularNumbers
import kotlinx.coroutines.delay
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.hypot

@Composable
fun DocumentScannerScreen(
    onBack: () -> Unit,
    onOpenPdf: (Uri) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: DocumentScannerViewModel = hiltViewModel()
) {
    val context = LocalContext.current
    val appLockManager = LocalAppLockManager.current
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        appLockManager?.clearSuppression()
        hasCameraPermission = granted
    }

    val importImageLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        appLockManager?.clearSuppression()
        if (uri != null) {
            viewModel.importPhotoUri(uri)
        }
    }

    LaunchedEffect(Unit) {
        if (!hasCameraPermission) {
            appLockManager?.suppressNextLockOnce()
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        when (uiState.stage) {
            ScannerStage.CAPTURE -> {
                if (hasCameraPermission) {
                    ScannerCaptureStage(
                        flashMode = uiState.flashMode,
                        torchEnabled = uiState.torchEnabled,
                        autoCropEnabled = uiState.autoCropEnabled,
                        liveDetectedCorners = uiState.liveDetectedCorners,
                        isCapturing = uiState.isCapturing,
                        scannedCount = uiState.scannedPages.size,
                        errorMessage = uiState.errorMessage,
                        onBack = onBack,
                        onCycleFlash = viewModel::cycleFlashMode,
                        onToggleTorch = viewModel::toggleTorch,
                        onToggleAutoCrop = viewModel::toggleAutoCrop,
                        onLiveCornersChanged = viewModel::updateLiveCorners,
                        onImportPhoto = {
                            appLockManager?.suppressNextLockOnce()
                            importImageLauncher.launch(arrayOf("image/*"))
                        },
                        onCreateRawFile = viewModel::createRawCaptureFile,
                        onCaptureStarted = { viewModel.setCapturing(true) },
                        onCaptureSucceeded = viewModel::onPhotoCaptured,
                        onCaptureError = viewModel::onCaptureFailed,
                        onOpenReview = viewModel::openReviewStage,
                        onDismissError = viewModel::dismissError
                    )
                } else {
                    CameraPermissionRationaleView(
                        onBack = onBack,
                        onRequestPermission = {
                            appLockManager?.suppressNextLockOnce()
                            permissionLauncher.launch(Manifest.permission.CAMERA)
                        },
                        onOpenSettings = {
                            appLockManager?.suppressNextLockOnce()
                            val intent = Intent(
                                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                "package:${context.packageName}".toUri()
                            )
                            runCatching { context.startActivity(intent) }
                                .onFailure { appLockManager?.clearSuppression() }
                        },
                        onImportPhoto = {
                            appLockManager?.suppressNextLockOnce()
                            importImageLauncher.launch(arrayOf("image/*"))
                        }
                    )
                }
            }

            ScannerStage.CROP_FILTER -> {
                ScannerCropFilterStage(
                    bitmap = uiState.filteredPreviewBitmap ?: uiState.activeRawBitmap,
                    corners = uiState.cropCorners,
                    selectedFilter = uiState.selectedFilter,
                    isAutoCroppedPreview = uiState.isAutoCroppedPreview,
                    isProcessing = uiState.isProcessingPage,
                    autoCropNotice = uiState.autoCropNotice,
                    errorMessage = uiState.errorMessage,
                    onCornersChange = viewModel::updateCorners,
                    onSelectFilter = viewModel::selectFilter,
                    onAutoDetect = viewModel::autoDetectCurrentPage,
                    onAdjustCrop = viewModel::adjustCropManually,
                    onRotate90 = viewModel::rotateCropImage90,
                    onRetake = viewModel::retakeCurrentPage,
                    onKeepPage = viewModel::keepCurrentPage,
                    onDismissNotice = viewModel::dismissAutoCropNotice,
                    onDismissError = viewModel::dismissError
                )
            }

            ScannerStage.REVIEW -> {
                ScannerReviewStage(
                    pages = uiState.scannedPages,
                    scanQuality = uiState.scanQuality,
                    outputFileName = uiState.outputFileName,
                    isSaving = uiState.progressPercent != null,
                    errorMessage = uiState.errorMessage,
                    onBack = viewModel::openCaptureStage,
                    onMovePage = viewModel::movePage,
                    onDeletePage = viewModel::deleteScannedPage,
                    onScanAnother = viewModel::openCaptureStage,
                    onSelectQuality = viewModel::selectQuality,
                    onUpdateOutputName = viewModel::updateOutputFileName,
                    onSavePdf = viewModel::saveScannedPdf,
                    onDismissError = viewModel::dismissError
                )
            }
        }
    }

    uiState.progressPercent?.let { percent ->
        ProcessingProgressDialog(
            percent = percent,
            message = uiState.progressMessage.ifBlank { "Saving scanned PDF..." },
            onCancel = viewModel::cancelSave
        )
    }

    uiState.successOutputUri?.let { outputUri ->
        ExportSuccessDialog(
            title = "Scanned PDF Saved",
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
                    isImageOutput = false,
                    appLockManager = appLockManager
                )
            },
            onDismiss = {
                viewModel.dismissSuccess()
                onBack()
            }
        )
    }
}

@Composable
private fun CameraPermissionRationaleView(
    onBack: () -> Unit,
    onRequestPermission: () -> Unit,
    onOpenSettings: () -> Unit,
    onImportPhoto: () -> Unit
) {
    val palette = PdfAllTheme.colors
    Scaffold(
        containerColor = palette.background,
        topBar = {
            ToolTopBar(title = "Scan Document", onBack = onBack)
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(24.dp),
            contentAlignment = Alignment.Center
        ) {
            InsetGroupedCard(contentPadding = PaddingValues(24.dp)) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(56.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(palette.elevatedSurface)
                            .border(0.5.dp, palette.hairline, RoundedCornerShape(14.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.CameraAlt,
                            contentDescription = null,
                            tint = palette.textPrimary,
                            modifier = Modifier.size(28.dp)
                        )
                    }
                    Text(
                        text = "Camera Access Needed",
                        style = MaterialTheme.typography.titleMedium,
                        color = palette.textPrimary,
                        textAlign = TextAlign.Center
                    )
                    Text(
                        text = "OmniPDF uses the camera strictly on device to capture and crop documents. No photos are ever uploaded.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.textSecondary,
                        textAlign = TextAlign.Center
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Button(
                        onClick = onRequestPermission,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = palette.primaryAction,
                            contentColor = palette.onPrimaryAction
                        ),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Grant Camera", fontWeight = FontWeight.SemiBold)
                    }
                    OutlinedButton(
                        onClick = onOpenSettings,
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(0.75.dp, palette.hairline),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Open Settings", color = palette.textPrimary)
                    }
                    TextButton(onClick = onImportPhoto) {
                        Text("Import Photo Instead", color = palette.pdfRed)
                    }
                }
            }
        }
    }
}

@Composable
private fun ScannerCaptureStage(
    flashMode: ScannerFlashMode,
    torchEnabled: Boolean,
    autoCropEnabled: Boolean,
    liveDetectedCorners: ScanCorners?,
    isCapturing: Boolean,
    scannedCount: Int,
    errorMessage: String?,
    onBack: () -> Unit,
    onCycleFlash: () -> Unit,
    onToggleTorch: () -> Unit,
    onToggleAutoCrop: () -> Unit,
    onLiveCornersChanged: (ScanCorners?, Float) -> Unit,
    onImportPhoto: () -> Unit,
    onCreateRawFile: () -> java.io.File,
    onCaptureStarted: () -> Unit,
    onCaptureSucceeded: (java.io.File) -> Unit,
    onCaptureError: (String, java.io.File?) -> Unit,
    onOpenReview: () -> Unit,
    onDismissError: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val palette = PdfAllTheme.colors
    val mainExecutor = remember(context) { ContextCompat.getMainExecutor(context) }
    val analysisExecutor = remember { Executors.newSingleThreadExecutor() }

    val latestOnLiveCornersChanged = rememberUpdatedState(onLiveCornersChanged)
    val latestAutoCropEnabled = rememberUpdatedState(autoCropEnabled)
    val latestTorchEnabled = rememberUpdatedState(torchEnabled)
    val latestFlashMode = rememberUpdatedState(flashMode)

    var previewViewRef by remember { mutableStateOf<PreviewView?>(null) }
    var cameraProviderRef by remember { mutableStateOf<ProcessCameraProvider?>(null) }
    var cameraRef by remember { mutableStateOf<Camera?>(null) }
    var imageCaptureRef by remember { mutableStateOf<ImageCapture?>(null) }
    var focusIndicator by remember { mutableStateOf<Offset?>(null) }
    var analysisFrameSize by remember { mutableStateOf(IntSize.Zero) }

    val lastAnalysisMs = remember { AtomicLong(0L) }
    val liveStabilizer = remember { LiveCornerStabilizer() }

    LaunchedEffect(autoCropEnabled) {
        if (!autoCropEnabled) {
            liveStabilizer.reset()
            analysisFrameSize = IntSize.Zero
            latestOnLiveCornersChanged.value(null, 0f)
        }
    }

    LaunchedEffect(focusIndicator) {
        if (focusIndicator != null) {
            delay(750L)
            focusIndicator = null
        }
    }

    LaunchedEffect(flashMode, imageCaptureRef) {
        imageCaptureRef?.flashMode = when (flashMode) {
            ScannerFlashMode.OFF -> ImageCapture.FLASH_MODE_OFF
            ScannerFlashMode.AUTO -> ImageCapture.FLASH_MODE_AUTO
            ScannerFlashMode.ON -> ImageCapture.FLASH_MODE_ON
        }
    }

    LaunchedEffect(torchEnabled, cameraRef) {
        runCatching { cameraRef?.cameraControl?.enableTorch(torchEnabled) }
    }

    DisposableEffect(lifecycleOwner) {
        onDispose {
            runCatching { cameraProviderRef?.unbindAll() }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            analysisExecutor.shutdown()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        // Top controls bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                shape = CircleShape,
                color = Color.Black.copy(alpha = 0.55f)
            ) {
                IconButton(onClick = onBack) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                        contentDescription = "Back",
                        tint = Color.White
                    )
                }
            }

            // High-contrast Auto Crop ON / Manual toggle pill
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = if (autoCropEnabled) palette.pdfRed else Color.Black.copy(alpha = 0.65f),
                border = BorderStroke(
                    width = 1.dp,
                    color = if (autoCropEnabled) palette.pdfRed else Color.White.copy(alpha = 0.45f)
                ),
                modifier = Modifier.clickable(onClick = onToggleAutoCrop)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = if (autoCropEnabled) Icons.Outlined.AutoFixHigh else Icons.Outlined.Crop,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = if (autoCropEnabled) "Auto Crop: ON" else "Manual",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White
                    )
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Surface(
                    shape = CircleShape,
                    color = Color.Black.copy(alpha = 0.55f)
                ) {
                    IconButton(onClick = onCycleFlash) {
                        Icon(
                            imageVector = when (flashMode) {
                                ScannerFlashMode.OFF -> Icons.Outlined.FlashOff
                                ScannerFlashMode.AUTO -> Icons.Outlined.FlashAuto
                                ScannerFlashMode.ON -> Icons.Outlined.FlashOn
                            },
                            contentDescription = "Flash mode: ${flashMode.name}",
                            tint = Color.White
                        )
                    }
                }
                Surface(
                    shape = CircleShape,
                    color = if (torchEnabled) palette.pdfRed else Color.Black.copy(alpha = 0.55f)
                ) {
                    IconButton(onClick = onToggleTorch) {
                        Icon(
                            imageVector = if (torchEnabled) {
                                Icons.Outlined.FlashlightOn
                            } else {
                                Icons.Outlined.FlashlightOff
                            },
                            contentDescription = "Toggle torch",
                            tint = Color.White
                        )
                    }
                }
            }
        }

        // Centered 3:4 viewfinder matching captured 4:3/3:4 photo bounds without overlapping controls
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .clipToBounds(),
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(3f / 4f)
            ) {
                AndroidView(
                    factory = { ctx ->
                        PreviewView(ctx).apply {
                            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                            scaleType = PreviewView.ScaleType.FIT_CENTER
                            previewViewRef = this
                        }
                    },
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(cameraRef, previewViewRef) {
                            detectTapGestures { tapOffset ->
                                val pv = previewViewRef ?: return@detectTapGestures
                                val cam = cameraRef ?: return@detectTapGestures
                                focusIndicator = tapOffset
                                val point = pv.meteringPointFactory.createPoint(tapOffset.x, tapOffset.y)
                                val action = FocusMeteringAction.Builder(point, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE)
                                    .setAutoCancelDuration(3, TimeUnit.SECONDS)
                                    .build()
                                runCatching { cam.cameraControl.startFocusAndMetering(action) }
                            }
                        }
                )

                // Subtle document corner guide overlay + live detected quad + tap-to-focus ring
                Canvas(
                    modifier = Modifier
                        .fillMaxSize()
                        .clipToBounds()
                ) {
                    val activeLive = if (autoCropEnabled) liveDetectedCorners else null
                    val padX = size.width * 0.08f
                    val padTop = size.height * 0.08f
                    val padBottom = size.height * 0.08f
                    val rectW = (size.width - padX * 2f).coerceAtLeast(1f)
                    val rectH = (size.height - padTop - padBottom).coerceAtLeast(1f)
                    val cornerLen = 30.dp.toPx()
                    val stroke = Stroke(width = 2.5.dp.toPx())
                    val guideColor = Color.White.copy(alpha = if (activeLive != null) 0.28f else 0.72f)

                    val left = padX
                    val top = padTop
                    val right = padX + rectW
                    val bottom = padTop + rectH

                    // Top-left
                    drawPath(
                        Path().apply {
                            moveTo(left, top + cornerLen)
                            lineTo(left, top)
                            lineTo(left + cornerLen, top)
                        },
                        color = guideColor,
                        style = stroke
                    )
                    // Top-right
                    drawPath(
                        Path().apply {
                            moveTo(right - cornerLen, top)
                            lineTo(right, top)
                            lineTo(right, top + cornerLen)
                        },
                        color = guideColor,
                        style = stroke
                    )
                    // Bottom-right
                    drawPath(
                        Path().apply {
                            moveTo(right, bottom - cornerLen)
                            lineTo(right, bottom)
                            lineTo(right - cornerLen, bottom)
                        },
                        color = guideColor,
                        style = stroke
                    )
                    // Bottom-left
                    drawPath(
                        Path().apply {
                            moveTo(left + cornerLen, bottom)
                            lineTo(left, bottom)
                            lineTo(left, bottom - cornerLen)
                        },
                        color = guideColor,
                        style = stroke
                    )

                    // Live detected document quad mapped to PreviewView FIT_CENTER coordinates
                    if (activeLive != null) {
                        val frameW = if (analysisFrameSize.width > 0) analysisFrameSize.width.toFloat() else size.width
                        val frameH = if (analysisFrameSize.height > 0) analysisFrameSize.height.toFloat() else size.height
                        val mappedRect = computeFitRectBounds(
                            containerW = size.width,
                            containerH = size.height,
                            imageW = frameW,
                            imageH = frameH
                        )
                        val tl = Offset(mappedRect.left + activeLive.topLeft.x * mappedRect.width, mappedRect.top + activeLive.topLeft.y * mappedRect.height)
                        val tr = Offset(mappedRect.left + activeLive.topRight.x * mappedRect.width, mappedRect.top + activeLive.topRight.y * mappedRect.height)
                        val br = Offset(mappedRect.left + activeLive.bottomRight.x * mappedRect.width, mappedRect.top + activeLive.bottomRight.y * mappedRect.height)
                        val bl = Offset(mappedRect.left + activeLive.bottomLeft.x * mappedRect.width, mappedRect.top + activeLive.bottomLeft.y * mappedRect.height)
                        val livePath = Path().apply {
                            moveTo(tl.x, tl.y)
                            lineTo(tr.x, tr.y)
                            lineTo(br.x, br.y)
                            lineTo(bl.x, bl.y)
                            close()
                        }
                        drawPath(path = livePath, color = palette.pdfRed.copy(alpha = 0.16f))
                        drawPath(
                            path = livePath,
                            color = palette.pdfRed,
                            style = Stroke(width = 2.5.dp.toPx())
                        )
                        listOf(tl, tr, br, bl).forEach { pt ->
                            drawCircle(color = Color.White, radius = 5.dp.toPx(), center = pt)
                            drawCircle(color = palette.pdfRed, radius = 5.dp.toPx(), center = pt, style = Stroke(width = 2.dp.toPx()))
                        }
                    }

                    focusIndicator?.let { pt ->
                        drawCircle(
                            color = Color.White.copy(alpha = 0.85f),
                            radius = 28.dp.toPx(),
                            center = pt,
                            style = Stroke(width = 1.5.dp.toPx())
                        )
                    }
                }
            }

            if (errorMessage != null) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 8.dp, start = 20.dp, end = 20.dp)
                ) {
                    InlineErrorBanner(message = errorMessage, onDismiss = onDismissError)
                }
            }
        }

        LaunchedEffect(previewViewRef, lifecycleOwner, autoCropEnabled) {
            val previewView = previewViewRef ?: return@LaunchedEffect
            val providerFuture = ProcessCameraProvider.getInstance(context)
            providerFuture.addListener({
                runCatching {
                    val provider = providerFuture.get()
                    cameraProviderRef = provider
                    val resolutionSelector = ResolutionSelector.Builder()
                        .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                        .build()
                    val preview = Preview.Builder()
                        .setResolutionSelector(resolutionSelector)
                        .build()
                        .also {
                            it.surfaceProvider = previewView.surfaceProvider
                        }
                    val capture = ImageCapture.Builder()
                        .setResolutionSelector(resolutionSelector)
                        .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                        .setFlashMode(
                            when (latestFlashMode.value) {
                                ScannerFlashMode.OFF -> ImageCapture.FLASH_MODE_OFF
                                ScannerFlashMode.AUTO -> ImageCapture.FLASH_MODE_AUTO
                                ScannerFlashMode.ON -> ImageCapture.FLASH_MODE_ON
                            }
                        )
                        .build()
                    imageCaptureRef = capture
                    provider.unbindAll()
                    val camera = if (autoCropEnabled) {
                        val analysis = ImageAnalysis.Builder()
                            .setResolutionSelector(resolutionSelector)
                            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
                            .build()
                        analysis.setAnalyzer(analysisExecutor) { imageProxy ->
                            try {
                                if (!latestAutoCropEnabled.value) return@setAnalyzer
                                val now = System.currentTimeMillis()
                                val prev = lastAnalysisMs.get()
                                if (now - prev < LIVE_ANALYSIS_INTERVAL_MS) return@setAnalyzer
                                if (!lastAnalysisMs.compareAndSet(prev, now)) return@setAnalyzer

                                val yPlane = imageProxy.planes.firstOrNull() ?: return@setAnalyzer
                                val rot = imageProxy.imageInfo.rotationDegrees
                                val detected = DocumentEdgeDetector.detectDocumentCornersFromYBuffer(
                                    yBuffer = yPlane.buffer,
                                    width = imageProxy.width,
                                    height = imageProxy.height,
                                    rowStride = yPlane.rowStride,
                                    pixelStride = yPlane.pixelStride,
                                    rotationDegrees = rot,
                                    maxAnalysisEdge = DocumentEdgeDetector.DEFAULT_PREVIEW_MAX_EDGE
                                )
                                val uprightW = if (rot % 180 == 90) imageProxy.height else imageProxy.width
                                val uprightH = if (rot % 180 == 90) imageProxy.width else imageProxy.height
                                val aspectRatio = if (uprightH > 0) uprightW.toFloat() / uprightH.toFloat() else 0f

                                val stabilized = liveStabilizer.onFrame(detected)
                                mainExecutor.execute {
                                    if (latestAutoCropEnabled.value) {
                                        if (stabilized != null) {
                                            analysisFrameSize = IntSize(uprightW, uprightH)
                                        }
                                        latestOnLiveCornersChanged.value(
                                            stabilized,
                                            if (stabilized != null) aspectRatio else 0f
                                        )
                                    }
                                }
                            } finally {
                                imageProxy.close()
                            }
                        }
                        provider.bindToLifecycle(
                            lifecycleOwner,
                            CameraSelector.DEFAULT_BACK_CAMERA,
                            preview,
                            capture,
                            analysis
                        )
                    } else {
                        provider.bindToLifecycle(
                            lifecycleOwner,
                            CameraSelector.DEFAULT_BACK_CAMERA,
                            preview,
                            capture
                        )
                    }
                    cameraRef = camera
                    camera.cameraControl.enableTorch(latestTorchEnabled.value)
                }.onFailure { err ->
                    onCaptureError(err.message ?: "Unable to start camera.", null)
                }
            }, mainExecutor)
        }

        // Bottom shutter bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp, vertical = 22.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                shape = CircleShape,
                color = Color.Black.copy(alpha = 0.5f),
                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.35f))
            ) {
                IconButton(
                    onClick = onImportPhoto,
                    enabled = !isCapturing
                ) {
                    Icon(
                        imageVector = Icons.Outlined.PhotoLibrary,
                        contentDescription = "Import photo",
                        tint = Color.White
                    )
                }
            }

            Box(
                modifier = Modifier
                    .size(76.dp)
                    .clip(CircleShape)
                    .border(3.dp, Color.White, CircleShape)
                    .padding(6.dp)
                    .clip(CircleShape)
                    .background(if (isCapturing) Color.Gray else Color.White)
                    .clickable(enabled = !isCapturing) {
                        val capture = imageCaptureRef ?: return@clickable
                        val outFile = onCreateRawFile()
                        onCaptureStarted()
                        val options = ImageCapture.OutputFileOptions.Builder(outFile).build()
                        capture.takePicture(
                            options,
                            mainExecutor,
                            object : ImageCapture.OnImageSavedCallback {
                                override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                                    onCaptureSucceeded(outFile)
                                }

                                override fun onError(exception: ImageCaptureException) {
                                    onCaptureError(exception.message ?: "Capture failed.", outFile)
                                }
                            }
                        )
                    },
                contentAlignment = Alignment.Center
            ) {
                if (isCapturing) {
                    CircularProgressIndicator(
                        color = palette.pdfRed,
                        strokeWidth = 2.5.dp,
                        modifier = Modifier.size(26.dp)
                    )
                }
            }

            if (scannedCount > 0) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = palette.pdfRed,
                    modifier = Modifier.clickable(onClick = onOpenReview)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = if (scannedCount == 1) "1 page" else "$scannedCount pages",
                            style = MaterialTheme.typography.labelMedium.withTabularNumbers(),
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White
                        )
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.ArrowForward,
                            contentDescription = "Review scanned pages",
                            tint = Color.White,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            } else {
                Spacer(modifier = Modifier.size(48.dp))
            }
        }
    }
}

@Composable
private fun ScannerCropFilterStage(
    bitmap: Bitmap?,
    corners: ScanCorners,
    selectedFilter: ScanFilter,
    isAutoCroppedPreview: Boolean,
    isProcessing: Boolean,
    autoCropNotice: String?,
    errorMessage: String?,
    onCornersChange: (ScanCorners) -> Unit,
    onSelectFilter: (ScanFilter) -> Unit,
    onAutoDetect: () -> Unit,
    onAdjustCrop: () -> Unit,
    onRotate90: () -> Unit,
    onRetake: () -> Unit,
    onKeepPage: () -> Unit,
    onDismissNotice: () -> Unit,
    onDismissError: () -> Unit
) {
    val palette = PdfAllTheme.colors
    var containerSize by remember { mutableStateOf(IntSize.Zero) }
    var localCorners by remember { mutableStateOf(corners) }
    var activeCornerIndex by remember { mutableStateOf<Int?>(null) }

    LaunchedEffect(corners) {
        if (activeCornerIndex == null) {
            localCorners = corners
        }
    }

    LaunchedEffect(autoCropNotice) {
        if (autoCropNotice != null) {
            delay(4_000L)
            onDismissNotice()
        }
    }

    val latestOnCornersChange = rememberUpdatedState(onCornersChange)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        // Top bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = if (isAutoCroppedPreview) "Preview & Filter" else "Adjust Crop & Filter",
                style = MaterialTheme.typography.titleMedium,
                color = Color.White,
                modifier = Modifier.padding(start = 8.dp)
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                if (isAutoCroppedPreview) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = Color(0xFF1A1A20),
                        border = BorderStroke(0.75.dp, Color.White.copy(alpha = 0.25f)),
                        modifier = Modifier.clickable(enabled = bitmap != null && !isProcessing) {
                            onAdjustCrop()
                        }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Crop,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = "Adjust Crop",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = Color.White
                            )
                        }
                    }
                } else {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = Color(0xFF1A1A20),
                        border = BorderStroke(0.75.dp, Color.White.copy(alpha = 0.25f)),
                        modifier = Modifier.clickable(enabled = bitmap != null && !isProcessing) {
                            onAutoDetect()
                        }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.AutoFixHigh,
                                contentDescription = "Auto detect page edges",
                                tint = Color.White,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = "Auto",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = Color.White
                            )
                        }
                    }
                    IconButton(
                        onClick = {
                            localCorners = ScanCorners.FULL
                            onCornersChange(ScanCorners.FULL)
                        },
                        enabled = bitmap != null && !isProcessing
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.CropFree,
                            contentDescription = "Reset corners to full frame",
                            tint = Color.White
                        )
                    }
                }
                IconButton(
                    onClick = onRotate90,
                    enabled = bitmap != null && !isProcessing
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.RotateRight,
                        contentDescription = "Rotate 90 degrees",
                        tint = Color.White
                    )
                }
            }
        }

        if (errorMessage != null) {
            Box(modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                InlineErrorBanner(message = errorMessage, onDismiss = onDismissError)
            }
        }

        if (autoCropNotice != null) {
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = Color(0xFF1A1A22),
                border = BorderStroke(0.75.dp, Color.White.copy(alpha = 0.22f)),
                modifier = Modifier
                    .align(Alignment.CenterHorizontally)
                    .padding(horizontal = 16.dp, vertical = 4.dp)
                    .clickable(onClick = onDismissNotice)
            ) {
                Text(
                    text = autoCropNotice,
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.White.copy(alpha = 0.9f),
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                )
            }
        }

        // Image + 4 draggable corner handles (inner padding keeps 0..1 handles clear of OS edge gestures)
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 16.dp)
                .onSizeChanged { containerSize = it },
            contentAlignment = Alignment.Center
        ) {
            if (bitmap != null && !bitmap.isRecycled && containerSize.width > 0 && containerSize.height > 0) {
                val fitBounds = computeFitRectBounds(
                    containerW = containerSize.width.toFloat(),
                    containerH = containerSize.height.toFloat(),
                    imageW = bitmap.width.toFloat(),
                    imageH = bitmap.height.toFloat()
                )
                val imageRect = Rect(fitBounds.left, fitBounds.top, fitBounds.right, fitBounds.bottom)
                val latestFitBounds = rememberUpdatedState(fitBounds)

                Image(
                    bitmap = bitmap.asImageBitmap(),
                    contentDescription = "Captured page preview",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize()
                )

                if (!isAutoCroppedPreview) {
                Canvas(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(Unit) {
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                val rect = latestFitBounds.value
                                val handleHitRadius = 48.dp.toPx()
                                val current = localCorners
                                val handleOffsets = listOf(
                                    Offset(
                                        rect.left + current.topLeft.x * rect.width,
                                        rect.top + current.topLeft.y * rect.height
                                    ),
                                    Offset(
                                        rect.left + current.topRight.x * rect.width,
                                        rect.top + current.topRight.y * rect.height
                                    ),
                                    Offset(
                                        rect.left + current.bottomRight.x * rect.width,
                                        rect.top + current.bottomRight.y * rect.height
                                    ),
                                    Offset(
                                        rect.left + current.bottomLeft.x * rect.width,
                                        rect.top + current.bottomLeft.y * rect.height
                                    )
                                )
                                val grabbedIndex = handleOffsets
                                    .mapIndexed { idx, pt -> idx to hypot(pt.x - down.position.x, pt.y - down.position.y) }
                                    .filter { it.second <= handleHitRadius }
                                    .minByOrNull { it.second }
                                    ?.first ?: return@awaitEachGesture

                                activeCornerIndex = grabbedIndex
                                down.consume()
                                try {
                                    drag(down.id) { change ->
                                        change.consume()
                                        val latestRect = latestFitBounds.value
                                        val mapped = mapTouchToNormalizedPoint(
                                            touchX = change.position.x,
                                            touchY = change.position.y,
                                            imageRect = latestRect
                                        )
                                        localCorners = moveCornerSmoothly(
                                            corners = localCorners,
                                            cornerIndex = grabbedIndex,
                                            rawX = mapped.x,
                                            rawY = mapped.y
                                        )
                                    }
                                } finally {
                                    activeCornerIndex = null
                                    latestOnCornersChange.value(localCorners.clamped())
                                }
                            }
                        }
                ) {
                    val drawCorners = localCorners
                    val tl = Offset(imageRect.left + drawCorners.topLeft.x * imageRect.width, imageRect.top + drawCorners.topLeft.y * imageRect.height)
                    val tr = Offset(imageRect.left + drawCorners.topRight.x * imageRect.width, imageRect.top + drawCorners.topRight.y * imageRect.height)
                    val br = Offset(imageRect.left + drawCorners.bottomRight.x * imageRect.width, imageRect.top + drawCorners.bottomRight.y * imageRect.height)
                    val bl = Offset(imageRect.left + drawCorners.bottomLeft.x * imageRect.width, imageRect.top + drawCorners.bottomLeft.y * imageRect.height)

                    // Semi-transparent polygon mask outside the crop quad
                    val maskPath = Path().apply {
                        fillType = PathFillType.EvenOdd
                        addRect(imageRect)
                        moveTo(tl.x, tl.y)
                        lineTo(tr.x, tr.y)
                        lineTo(br.x, br.y)
                        lineTo(bl.x, bl.y)
                        close()
                    }
                    drawPath(maskPath, color = Color.Black.copy(alpha = 0.48f))

                    val quadPath = Path().apply {
                        moveTo(tl.x, tl.y)
                        lineTo(tr.x, tr.y)
                        lineTo(br.x, br.y)
                        lineTo(bl.x, bl.y)
                        close()
                    }
                    drawPath(
                        path = quadPath,
                        color = palette.pdfRed,
                        style = Stroke(width = 2.dp.toPx())
                    )

                    listOf(tl, tr, br, bl).forEachIndexed { idx, corner ->
                        val isActive = activeCornerIndex == idx
                        if (isActive) {
                            drawCircle(
                                color = palette.pdfRed.copy(alpha = 0.28f),
                                radius = 26.dp.toPx(),
                                center = corner
                            )
                        }
                        val handleRadius = if (isActive) 13.dp.toPx() else 10.dp.toPx()
                        drawCircle(
                            color = Color.White,
                            radius = handleRadius,
                            center = corner
                        )
                        drawCircle(
                            color = palette.pdfRed,
                            radius = handleRadius,
                            center = corner,
                            style = Stroke(width = if (isActive) 3.dp.toPx() else 2.5.dp.toPx())
                        )
                        if (isActive) {
                            drawCircle(
                                color = palette.pdfRed,
                                radius = 3.dp.toPx(),
                                center = corner
                            )
                        }
                    }
                }
                }
            } else {
                CircularProgressIndicator(color = palette.pdfRed)
            }

            if (isProcessing && bitmap != null) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.4f)),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(color = Color.White)
                }
            }
        }

        // Filter chips
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(
                items = ScanFilter.entries,
                key = { it.name },
                contentType = { "scan_filter_chip" }
            ) { filter ->
                val selected = filter == selectedFilter
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = if (selected) palette.pdfRed else Color(0xFF121216),
                    border = BorderStroke(0.5.dp, if (selected) palette.pdfRed else Color(0xFF26262E)),
                    modifier = Modifier.clickable(enabled = !isProcessing) { onSelectFilter(filter) }
                ) {
                    Text(
                        text = filter.label,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        color = Color.White,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                    )
                }
            }
        }

        // Bottom actions: Retake / Keep Page
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            OutlinedButton(
                onClick = onRetake,
                enabled = !isProcessing,
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, Color(0xFF26262E)),
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    imageVector = Icons.Outlined.Refresh,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text("Retake", color = Color.White)
            }
            Button(
                onClick = onKeepPage,
                enabled = bitmap != null && !isProcessing,
                colors = ButtonDefaults.buttonColors(
                    containerColor = palette.pdfRed,
                    contentColor = Color.White
                ),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    imageVector = Icons.Outlined.Check,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text("Keep Page", fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun ScannerReviewStage(
    pages: List<ScannedPageItem>,
    scanQuality: ScanQuality,
    outputFileName: String,
    isSaving: Boolean,
    errorMessage: String?,
    onBack: () -> Unit,
    onMovePage: (from: Int, to: Int) -> Unit,
    onDeletePage: (id: String) -> Unit,
    onScanAnother: () -> Unit,
    onSelectQuality: (ScanQuality) -> Unit,
    onUpdateOutputName: (String) -> Unit,
    onSavePdf: () -> Unit,
    onDismissError: () -> Unit
) {
    val palette = PdfAllTheme.colors
    Scaffold(
        containerColor = palette.background,
        topBar = {
            ToolTopBar(
                title = "Review Scan (${pages.size})",
                onBack = onBack
            )
        },
        bottomBar = {
            SolidBottomActionBar(
                buttonText = "Save as PDF (${pages.size} Page${if (pages.size == 1) "" else "s"})",
                onClick = onSavePdf,
                enabled = pages.isNotEmpty() && !isSaving
            )
        }
    ) { innerPadding ->
        LazyVerticalGrid(
            columns = GridCells.Fixed(2),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = 16.dp,
                bottom = 24.dp
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            if (errorMessage != null) {
                item(
                    key = "review_error",
                    span = { GridItemSpan(maxLineSpan) },
                    contentType = "error_banner"
                ) {
                    InlineErrorBanner(message = errorMessage, onDismiss = onDismissError)
                }
            }

            itemsIndexed(
                items = pages,
                key = { _, item -> item.id },
                contentType = { _, _ -> "scanned_page_card" }
            ) { index, item ->
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = palette.surface,
                    border = BorderStroke(0.5.dp, palette.hairline)
                ) {
                    Column(
                        modifier = Modifier.padding(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .aspectRatio(0.75f)
                                .clip(RoundedCornerShape(10.dp))
                                .background(Color.White),
                            contentAlignment = Alignment.Center
                        ) {
                            val thumb = item.thumbnail
                            if (thumb != null && !thumb.isRecycled) {
                                Image(
                                    bitmap = thumb.asImageBitmap(),
                                    contentDescription = "Scanned page ${index + 1}",
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier.fillMaxSize()
                                )
                            }
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = palette.surface.copy(alpha = 0.92f),
                                border = BorderStroke(0.5.dp, palette.hairline),
                                modifier = Modifier
                                    .align(Alignment.TopStart)
                                    .padding(6.dp)
                            ) {
                                Text(
                                    text = "${index + 1}",
                                    style = MaterialTheme.typography.labelMedium.withTabularNumbers(),
                                    fontWeight = FontWeight.SemiBold,
                                    color = palette.textPrimary,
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
                                onClick = { onMovePage(index, index - 1) },
                                enabled = index > 0 && !isSaving,
                                modifier = Modifier.size(32.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowLeft,
                                    contentDescription = "Move page left",
                                    tint = if (index > 0) palette.textPrimary else palette.textTertiary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            IconButton(
                                onClick = { onDeletePage(item.id) },
                                enabled = !isSaving,
                                modifier = Modifier.size(32.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.DeleteOutline,
                                    contentDescription = "Delete scanned page",
                                    tint = palette.pdfRed,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            IconButton(
                                onClick = { onMovePage(index, index + 1) },
                                enabled = index < pages.lastIndex && !isSaving,
                                modifier = Modifier.size(32.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                                    contentDescription = "Move page right",
                                    tint = if (index < pages.lastIndex) palette.textPrimary else palette.textTertiary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            }

            item(
                key = "add_another_btn",
                span = { GridItemSpan(maxLineSpan) },
                contentType = "action_btn"
            ) {
                OutlinedButton(
                    onClick = onScanAnother,
                    enabled = !isSaving,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(0.75.dp, palette.hairline),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(
                        imageVector = Icons.Outlined.AddAPhoto,
                        contentDescription = null,
                        tint = palette.textPrimary,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("+ Scan Another Page", color = palette.textPrimary, fontWeight = FontWeight.Medium)
                }
            }

            item(
                key = "output_options",
                span = { GridItemSpan(maxLineSpan) },
                contentType = "output_options"
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SectionMicroHeader(text = "Output Settings")
                    InsetGroupedCard(contentPadding = PaddingValues(16.dp)) {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(
                                    text = "Quality",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = palette.textSecondary
                                )
                                SegmentedPillSelector(
                                    items = ScanQuality.entries,
                                    selectedItem = scanQuality,
                                    itemLabel = { it.label },
                                    onItemSelected = onSelectQuality
                                )
                            }

                            OutlinedTextField(
                                value = outputFileName,
                                onValueChange = onUpdateOutputName,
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

internal data class FitRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
) {
    val width: Float get() = (right - left).coerceAtLeast(0f)
    val height: Float get() = (bottom - top).coerceAtLeast(0f)
}

internal const val MIN_CROP_SPAN = 0.08f
private const val LIVE_ANALYSIS_INTERVAL_MS = 220L
private const val LIVE_MISS_HIDE_THRESHOLD = 3
private const val LIVE_CONFIRM_MAX_DELTA = 0.08f
private const val LIVE_EMA_ALPHA = 0.35f
private const val LIVE_EMA_SNAP_DELTA = 0.20f

internal fun maxCornerDelta(a: ScanCorners, b: ScanCorners): Float = maxOf(
    hypot(a.topLeft.x - b.topLeft.x, a.topLeft.y - b.topLeft.y),
    hypot(a.topRight.x - b.topRight.x, a.topRight.y - b.topRight.y),
    hypot(a.bottomRight.x - b.bottomRight.x, a.bottomRight.y - b.bottomRight.y),
    hypot(a.bottomLeft.x - b.bottomLeft.x, a.bottomLeft.y - b.bottomLeft.y)
)

/**
 * Temporal stabilizer for live preview auto-crop overlay:
 * - Requires 2 consecutive valid frames within [LIVE_CONFIRM_MAX_DELTA] before showing/snapping.
 * - Applies EMA smoothing ([LIVE_EMA_ALPHA]) while tracking an active quad.
 * - Keeps showing the last smooth quad for up to 2 missed frames before clearing on the 3rd miss.
 */
internal class LiveCornerStabilizer {
    private var activeCorners: ScanCorners? = null
    private var pendingCorners: ScanCorners? = null
    private var missedFrames: Int = 0

    @Synchronized
    fun reset() {
        activeCorners = null
        pendingCorners = null
        missedFrames = 0
    }

    @Synchronized
    fun onFrame(detected: ScanCorners?): ScanCorners? {
        if (detected != null && detected.isValidConvexQuad()) {
            missedFrames = 0
            val active = activeCorners
            if (active != null) {
                if (maxCornerDelta(active, detected) <= LIVE_CONFIRM_MAX_DELTA) {
                    pendingCorners = null
                    val smoothed = smoothCornersEma(active, detected, LIVE_EMA_ALPHA)
                    activeCorners = smoothed
                    return smoothed
                }
                val pending = pendingCorners
                return if (pending != null && maxCornerDelta(pending, detected) <= LIVE_CONFIRM_MAX_DELTA) {
                    pendingCorners = null
                    val snapped = smoothCornersEma(pending, detected, LIVE_EMA_ALPHA)
                    activeCorners = snapped
                    snapped
                } else {
                    pendingCorners = detected
                    active
                }
            }
            val pending = pendingCorners
            return if (pending != null && maxCornerDelta(pending, detected) <= LIVE_CONFIRM_MAX_DELTA) {
                pendingCorners = null
                val initial = smoothCornersEma(pending, detected, LIVE_EMA_ALPHA)
                activeCorners = initial
                initial
            } else {
                pendingCorners = detected
                null
            }
        }

        pendingCorners = null
        val active = activeCorners ?: return null
        missedFrames++
        if (missedFrames >= LIVE_MISS_HIDE_THRESHOLD) {
            activeCorners = null
            missedFrames = 0
            return null
        }
        return active
    }
}

internal fun computeFillCenterRect(
    containerW: Float,
    containerH: Float,
    imageW: Float,
    imageH: Float
): FitRect {
    if (!containerW.isFinite() || !containerH.isFinite() ||
        !imageW.isFinite() || !imageH.isFinite() ||
        containerW <= 0f || containerH <= 0f || imageW <= 0f || imageH <= 0f
    ) {
        val safeW = if (containerW.isFinite()) containerW.coerceAtLeast(1f) else 1f
        val safeH = if (containerH.isFinite()) containerH.coerceAtLeast(1f) else 1f
        return FitRect(0f, 0f, safeW, safeH)
    }
    val scale = maxOf(containerW / imageW, containerH / imageH)
    val drawnW = imageW * scale
    val drawnH = imageH * scale
    val left = (containerW - drawnW) / 2f
    val top = (containerH - drawnH) / 2f
    return FitRect(left, top, left + drawnW, top + drawnH)
}

internal fun smoothCornersEma(
    previous: ScanCorners?,
    current: ScanCorners,
    alpha: Float = LIVE_EMA_ALPHA
): ScanCorners {
    val safeCur = current.clamped()
    val safePrev = previous?.clamped() ?: return safeCur
    val avgDelta = (
        hypot(safeCur.topLeft.x - safePrev.topLeft.x, safeCur.topLeft.y - safePrev.topLeft.y) +
            hypot(safeCur.topRight.x - safePrev.topRight.x, safeCur.topRight.y - safePrev.topRight.y) +
            hypot(safeCur.bottomRight.x - safePrev.bottomRight.x, safeCur.bottomRight.y - safePrev.bottomRight.y) +
            hypot(safeCur.bottomLeft.x - safePrev.bottomLeft.x, safeCur.bottomLeft.y - safePrev.bottomLeft.y)
        ) / 4f
    if (!avgDelta.isFinite() || avgDelta > LIVE_EMA_SNAP_DELTA) return safeCur

    val a = alpha.coerceIn(0.05f, 1f)
    val b = 1f - a
    fun blend(p: NormalizedPoint, c: NormalizedPoint) = NormalizedPoint(
        x = (p.x * b + c.x * a).coerceIn(0f, 1f),
        y = (p.y * b + c.y * a).coerceIn(0f, 1f)
    )
    val blended = ScanCorners(
        topLeft = blend(safePrev.topLeft, safeCur.topLeft),
        topRight = blend(safePrev.topRight, safeCur.topRight),
        bottomRight = blend(safePrev.bottomRight, safeCur.bottomRight),
        bottomLeft = blend(safePrev.bottomLeft, safeCur.bottomLeft)
    )
    return if (blended.isValidConvexQuad()) blended else safeCur
}

internal fun computeFitRectBounds(
    containerW: Float,
    containerH: Float,
    imageW: Float,
    imageH: Float
): FitRect {
    if (!containerW.isFinite() || !containerH.isFinite() ||
        !imageW.isFinite() || !imageH.isFinite() ||
        containerW <= 0f || containerH <= 0f || imageW <= 0f || imageH <= 0f
    ) {
        val safeW = if (containerW.isFinite()) containerW.coerceAtLeast(1f) else 1f
        val safeH = if (containerH.isFinite()) containerH.coerceAtLeast(1f) else 1f
        return FitRect(0f, 0f, safeW, safeH)
    }
    val scale = minOf(containerW / imageW, containerH / imageH)
    val drawnW = imageW * scale
    val drawnH = imageH * scale
    val left = (containerW - drawnW) / 2f
    val top = (containerH - drawnH) / 2f
    return FitRect(left, top, left + drawnW, top + drawnH)
}

internal fun mapTouchToNormalizedPoint(
    touchX: Float,
    touchY: Float,
    imageRect: FitRect
): NormalizedPoint {
    val safeW = if (imageRect.width.isFinite() && imageRect.width > 0f) imageRect.width else 1f
    val safeH = if (imageRect.height.isFinite() && imageRect.height > 0f) imageRect.height else 1f
    val nx = if (touchX.isFinite() && imageRect.left.isFinite()) {
        ((touchX - imageRect.left) / safeW).coerceIn(0f, 1f)
    } else {
        0f
    }
    val ny = if (touchY.isFinite() && imageRect.top.isFinite()) {
        ((touchY - imageRect.top) / safeH).coerceIn(0f, 1f)
    } else {
        0f
    }
    return NormalizedPoint(nx, ny)
}

private fun ScanCorners.withCorner(index: Int, pt: NormalizedPoint): ScanCorners = when (index) {
    0 -> copy(topLeft = pt)
    1 -> copy(topRight = pt)
    2 -> copy(bottomRight = pt)
    3 -> copy(bottomLeft = pt)
    else -> this
}

/**
 * Updates corner [cornerIndex] (`0=TL, 1=TR, 2=BR, 3=BL`) smoothly while enforcing finite `[0..1]`
 * bounds, a minimum [minSpan] gap from opposite edges, and non-crossing / convex ordering so
 * dragging past a boundary slides along the valid axis instead of freezing or forming a bowtie.
 */
internal fun moveCornerSmoothly(
    corners: ScanCorners,
    cornerIndex: Int,
    rawX: Float,
    rawY: Float,
    minSpan: Float = MIN_CROP_SPAN
): ScanCorners {
    val safe = corners.clamped()
    val safeSpan = if (minSpan.isFinite()) minSpan.coerceIn(0.01f, 0.45f) else MIN_CROP_SPAN
    val tx = if (rawX.isFinite()) rawX.coerceIn(0f, 1f) else 0f
    val ty = if (rawY.isFinite()) rawY.coerceIn(0f, 1f) else 0f

    val candidate = when (cornerIndex) {
        0 -> {
            val maxX = (minOf(safe.topRight.x, safe.bottomRight.x) - safeSpan).coerceAtLeast(0f)
            val maxY = (minOf(safe.bottomLeft.y, safe.bottomRight.y) - safeSpan).coerceAtLeast(0f)
            safe.copy(topLeft = NormalizedPoint(tx.coerceIn(0f, maxX), ty.coerceIn(0f, maxY)))
        }
        1 -> {
            val minX = (maxOf(safe.topLeft.x, safe.bottomLeft.x) + safeSpan).coerceAtMost(1f)
            val maxY = (minOf(safe.bottomRight.y, safe.bottomLeft.y) - safeSpan).coerceAtLeast(0f)
            safe.copy(topRight = NormalizedPoint(tx.coerceIn(minX, 1f), ty.coerceIn(0f, maxY)))
        }
        2 -> {
            val minX = (maxOf(safe.bottomLeft.x, safe.topLeft.x) + safeSpan).coerceAtMost(1f)
            val minY = (maxOf(safe.topRight.y, safe.topLeft.y) + safeSpan).coerceAtMost(1f)
            safe.copy(bottomRight = NormalizedPoint(tx.coerceIn(minX, 1f), ty.coerceIn(minY, 1f)))
        }
        3 -> {
            val maxX = (minOf(safe.bottomRight.x, safe.topRight.x) - safeSpan).coerceAtLeast(0f)
            val minY = (maxOf(safe.topLeft.y, safe.topRight.y) + safeSpan).coerceAtMost(1f)
            safe.copy(bottomLeft = NormalizedPoint(tx.coerceIn(0f, maxX), ty.coerceIn(minY, 1f)))
        }
        else -> safe
    }

    if (candidate.isValidConvexQuad()) {
        return candidate
    }
    val prev = when (cornerIndex) {
        0 -> safe.topLeft
        1 -> safe.topRight
        2 -> safe.bottomRight
        else -> safe.bottomLeft
    }
    val moved = when (cornerIndex) {
        0 -> candidate.topLeft
        1 -> candidate.topRight
        2 -> candidate.bottomRight
        else -> candidate.bottomLeft
    }
    val xOnly = safe.withCorner(cornerIndex, NormalizedPoint(moved.x, prev.y))
    if (xOnly.isValidConvexQuad()) return xOnly
    val yOnly = safe.withCorner(cornerIndex, NormalizedPoint(prev.x, moved.y))
    if (yOnly.isValidConvexQuad()) return yOnly
    return safe
}
