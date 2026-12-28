package com.offlinepdf.app.ui.viewer

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import android.provider.OpenableColumns
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateCentroidSize
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.ManageSearch
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Crop
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.Draw
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Fingerprint
import androidx.compose.material.icons.outlined.LightMode
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.outlined.ScreenLockPortrait
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.TextFields
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.ViewDay
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.outlined.WbSunny
import androidx.compose.material.icons.outlined.ZoomIn
import androidx.compose.material.icons.outlined.ZoomOut
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.offlinepdf.app.data.engine.EditableTextSpan
import com.offlinepdf.app.data.engine.NormalizedPageRect
import com.offlinepdf.app.data.engine.PageEditabilityStatus
import com.offlinepdf.app.data.engine.PdfSearchMatch
import com.offlinepdf.app.data.engine.ZoomTileGeometry
import com.offlinepdf.app.data.engine.ZoomTileState
import com.offlinepdf.app.domain.model.PdfAnnotation
import com.offlinepdf.app.domain.model.PlacedSignature
import com.offlinepdf.app.domain.model.RedactionBox
import com.offlinepdf.app.ui.components.ExportSuccessDialog
import com.offlinepdf.app.ui.components.FileIntegrityDialog
import com.offlinepdf.app.ui.components.LocalAppLockManager
import com.offlinepdf.app.ui.components.PrimaryActionButton
import com.offlinepdf.app.ui.components.ProcessingProgressDialog
import com.offlinepdf.app.ui.components.editorialTextFieldColors
import com.offlinepdf.app.ui.components.subtlePressScale
import com.offlinepdf.app.ui.components.shareExportedUris
import com.offlinepdf.app.ui.theme.MotionSpecs
import com.offlinepdf.app.ui.theme.OfflinePdfTheme
import com.offlinepdf.app.ui.theme.PdfAllTheme
import com.offlinepdf.app.ui.theme.MotionPolicy
import com.offlinepdf.app.ui.theme.rememberOmniMotionPolicy
import com.offlinepdf.app.ui.theme.withTabularNumbers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

private const val MIN_ZOOM_SCALE = PdfZoomTransformMath.MIN_ZOOM_SCALE
private const val MAX_ZOOM_SCALE = PdfZoomTransformMath.MAX_ZOOM_SCALE
private const val DOUBLE_TAP_ZOOM_THRESHOLD = PdfZoomTransformMath.DOUBLE_TAP_ZOOM_THRESHOLD
private const val DOUBLE_TAP_TARGET_SCALE = PdfZoomTransformMath.DOUBLE_TAP_TARGET_SCALE
private const val ZOOM_ACTIVE_THRESHOLD = PdfZoomTransformMath.ZOOM_ACTIVE_THRESHOLD
private const val DOUBLE_TAP_ANIM_DURATION_MS = 240
private const val PAGE_INDICATOR_AUTO_HIDE_MS = 1500L

private sealed interface ZoomTileSnapshot {
    data object Clear : ZoomTileSnapshot
    data object Hold : ZoomTileSnapshot
    data class Request(
        val pageIndex: Int,
        val scale: Float,
        val region: NormalizedPageRect
    ) : ZoomTileSnapshot
}

private sealed interface TextDialogTarget {
    data class New(
        val pageIndex: Int,
        val xNormalized: Float,
        val yNormalized: Float,
        val pageWidthPx: Float
    ) : TextDialogTarget

    data class Edit(
        val annotation: PdfAnnotation.TextAnnotation,
        val pageWidthPx: Float
    ) : TextDialogTarget
}

@Composable
fun PdfViewerScreen(
    onNavigateBack: () -> Unit,
    onInspectMetadata: (Uri) -> Unit = {},
    onExportAsImages: (Uri) -> Unit = {},
    onAutoCropMargins: (Uri) -> Unit = {},
    modifier: Modifier = Modifier,
    viewModel: PdfViewerViewModel = hiltViewModel(),
    directTextEditViewModel: DirectTextEditViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val editState by directTextEditViewModel.uiState.collectAsStateWithLifecycle()
    val view = LocalView.current

    DisposableEffect(view, uiState.keepScreenOn) {
        val window = view.context.findActivity()?.window
        if (uiState.keepScreenOn) {
            window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        onDispose {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    DisposableEffect(view, uiState.isNightMode) {
        val window = view.context.findActivity()?.window
        val controller = window?.let { WindowCompat.getInsetsController(it, view) }
        val previousLightStatus = controller?.isAppearanceLightStatusBars
        val previousLightNav = controller?.isAppearanceLightNavigationBars
        if (controller != null) {
            controller.isAppearanceLightStatusBars = !uiState.isNightMode
            controller.isAppearanceLightNavigationBars = !uiState.isNightMode
        }
        onDispose {
            if (controller != null && previousLightStatus != null && previousLightNav != null) {
                controller.isAppearanceLightStatusBars = previousLightStatus
                controller.isAppearanceLightNavigationBars = previousLightNav
            }
        }
    }

    OfflinePdfTheme(darkTheme = uiState.isNightMode) {
        PdfViewerContent(
            uiState = uiState,
            editState = editState,
            onNavigateBack = onNavigateBack,
            onInspectMetadata = onInspectMetadata,
            onExportAsImages = onExportAsImages,
            onAutoCropMargins = onAutoCropMargins,
            modifier = modifier,
            viewModel = viewModel,
            directTextEditViewModel = directTextEditViewModel
        )
    }
}

@Composable
private fun PdfViewerContent(
    uiState: PdfViewerUiState,
    editState: DirectTextEditUiState,
    onNavigateBack: () -> Unit,
    onInspectMetadata: (Uri) -> Unit,
    onExportAsImages: (Uri) -> Unit,
    onAutoCropMargins: (Uri) -> Unit,
    modifier: Modifier,
    viewModel: PdfViewerViewModel,
    directTextEditViewModel: DirectTextEditViewModel
) {
    val palette = PdfAllTheme.colors
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val motionPolicy = rememberOmniMotionPolicy()
    val appLockManager = LocalAppLockManager.current
    val listState = rememberLazyListState()
    val pagerState = rememberPagerState(
        initialPage = uiState.currentPage.coerceIn(0, (uiState.pageCount - 1).coerceAtLeast(0)),
        pageCount = { uiState.pageCount.coerceAtLeast(0) }
    )
    val snackbarHostState = remember { SnackbarHostState() }
    val coroutineScope = rememberCoroutineScope()

    var currentScale by remember { mutableFloatStateOf(MIN_ZOOM_SCALE) }
    var currentOffset by remember { mutableStateOf(Offset.Zero) }
    var isGestureActive by remember { mutableStateOf(false) }
    var doubleTapAnimJob by remember { mutableStateOf<Job?>(null) }
    var viewportSize by remember { mutableStateOf(IntSize.Zero) }
    var areControlsVisible by remember { mutableStateOf(true) }
    var textDialogTarget by remember { mutableStateOf<TextDialogTarget?>(null) }
    var showGoToPageDialog by remember { mutableStateOf(false) }
    var showApplyRedactionDialog by remember { mutableStateOf(false) }
    var showPageScrubber by remember { mutableStateOf(false) }
    var showMoreActionsSheet by remember { mutableStateOf(false) }
    var showToolsSheet by remember { mutableStateOf(false) }
    var isPageIndicatorVisible by remember { mutableStateOf(false) }

    val isDrawingMode = uiState.isAnnotationMode || uiState.isRedactMode
    val isDirectEditMode = editState.isActive
    val closeViewerAndNavigateBack: () -> Unit = {
        if (isDirectEditMode) {
            directTextEditViewModel.confirmExitEditMode()
        }
        viewModel.closeDocument()
        onNavigateBack()
    }
    val showEditingChrome = isDrawingMode || uiState.isSignMode || isDirectEditMode
    val isZoomedIn by remember {
        derivedStateOf { currentScale > DOUBLE_TAP_ZOOM_THRESHOLD }
    }

    val saveEditedCopyLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/pdf")
    ) { destinationUri ->
        if (destinationUri != null) {
            val resolvedName = resolveSafDisplayName(context, destinationUri)
                ?: directTextEditViewModel.suggestEditedFileName(editState.sourceDisplayName)
            directTextEditViewModel.saveCopyToUri(
                destinationUri = destinationUri,
                displayName = resolvedName
            )
        }
    }

    val launchSaveEditedCopy: () -> Unit = {
        val suggested = directTextEditViewModel.suggestEditedFileName(editState.sourceDisplayName)
        appLockManager?.suppressNextLockOnce()
        saveEditedCopyLauncher.launch(suggested)
    }

    val latestCurrentPage by rememberUpdatedState(uiState.currentPage)
    val enterDirectTextEditMode: () -> Unit = {
        showPageScrubber = false
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        val activePage = if (uiState.horizontalPageMode) {
            pagerState.currentPage
        } else {
            resolveActivePageIndex(
                layoutInfo = listState.layoutInfo,
                pageCount = uiState.pageCount,
                fallbackPageIndex = latestCurrentPage
            )
        }
        viewModel.onCurrentPageChanged(activePage)
        viewModel.closeConflictingModesForDirectEdit()
        directTextEditViewModel.enterEditMode(
            sourcePdfFile = viewModel.getSourcePdfFileForDirectEdit(),
            sourceUri = uiState.documentUri,
            sourceDisplayName = uiState.fileName,
            password = viewModel.getUnlockedPasswordForDirectEdit(),
            currentPage = activePage,
            pageCount = uiState.pageCount
        )
    }

    val exitDirectTextEditSafely: () -> Unit = {
        if (!editState.isSaving) {
            if (editState.hasUnsavedChanges) {
                directTextEditViewModel.requestExitEditMode()
            } else {
                viewModel.restoreOriginalRenderer {
                    directTextEditViewModel.confirmExitEditMode()
                }
            }
        }
    }

    BackHandler(enabled = isDirectEditMode) {
        exitDirectTextEditSafely()
    }

    BackHandler(enabled = !isDirectEditMode) {
        closeViewerAndNavigateBack()
    }

    val handleDirectEditSpanTap = remember(directTextEditViewModel) {
        { span: EditableTextSpan ->
            directTextEditViewModel.onSpanSelected(span.id)
        }
    }
    val latestEditState by rememberUpdatedState(editState)
    val annotationsByPage = remember(uiState.annotations) {
        uiState.annotations.groupBy { it.pageIndex }
    }
    val redactionsByPage = remember(uiState.redactionBoxes) {
        uiState.redactionBoxes.groupBy { it.pageIndex }
    }
    val signaturesByPage = remember(uiState.placedSignatures) {
        uiState.placedSignatures.groupBy { it.pageIndex }
    }
    val matchesByPage = remember(uiState.searchMatches) {
        uiState.searchMatches.groupBy { it.pageIndex }
    }
    val activeSearchMatch = remember(uiState.searchMatches, uiState.activeMatchIndex) {
        uiState.searchMatches.getOrNull(uiState.activeMatchIndex)
    }

    LaunchedEffect(viewModel) {
        viewModel.snackbarMessages.collect { message ->
            snackbarHostState.showSnackbar(message)
        }
    }

    LaunchedEffect(directTextEditViewModel) {
        directTextEditViewModel.events.collect { event ->
            when (event) {
                DirectTextEditEvent.FontFallbackNotice -> {
                    snackbarHostState.showSnackbar(FONT_FALLBACK_SNACKBAR_MESSAGE)
                }

                is DirectTextEditEvent.SavedCopy -> {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    snackbarHostState.showSnackbar("Saved edited copy: ${event.fileName}")
                }

                is DirectTextEditEvent.Error -> {
                    val activeEdit = latestEditState
                    if (activeEdit.isActive) {
                        viewModel.reattachOverrideRendererIfDetached(activeEdit.workingPdfFile)
                    }
                    snackbarHostState.showSnackbar(event.message)
                }

                is DirectTextEditEvent.PageUpdated -> {
                    viewModel.applyDirectEditWorkingFile(event.workingFile)
                }

                DirectTextEditEvent.ExitedEditMode -> {
                    viewModel.restoreOriginalRenderer()
                }
            }
        }
    }

    LaunchedEffect(uiState.activeMatchScrollRequest, uiState.horizontalPageMode) {
        val targetPage = uiState.activeMatchScrollRequest?.first ?: return@LaunchedEffect
        if (targetPage in 0 until uiState.pageCount) {
            if (uiState.horizontalPageMode) {
                pagerState.animateScrollToPage(targetPage)
            } else {
                listState.animateScrollToItem(targetPage)
            }
        }
    }

    LaunchedEffect(uiState.horizontalPageMode, uiState.pageCount) {
        doubleTapAnimJob?.cancel()
        currentScale = MIN_ZOOM_SCALE
        currentOffset = Offset.Zero
        isGestureActive = false
        viewModel.clearZoomTile()
        if (uiState.pageCount > 0) {
            val clamped = uiState.currentPage.coerceIn(0, uiState.pageCount - 1)
            if (uiState.horizontalPageMode) {
                pagerState.scrollToPage(clamped)
            } else {
                listState.scrollToItem(clamped)
            }
        }
    }

    LaunchedEffect(uiState.pageCount) {
        if (uiState.pageCount <= 0) {
            doubleTapAnimJob?.cancel()
            currentScale = MIN_ZOOM_SCALE
            currentOffset = Offset.Zero
            isGestureActive = false
            viewModel.clearZoomTile()
        }
    }

    LaunchedEffect(listState, pagerState, uiState.pageCount, uiState.horizontalPageMode) {
        snapshotFlow {
            if (uiState.horizontalPageMode) {
                pagerState.currentPage
            } else {
                resolveActivePageIndex(
                    layoutInfo = listState.layoutInfo,
                    pageCount = uiState.pageCount,
                    fallbackPageIndex = latestCurrentPage
                )
            }
        }
            .distinctUntilChanged()
            .collect { index ->
                viewModel.onCurrentPageChanged(index)
                directTextEditViewModel.onPageChanged(index)
            }
    }

    val readingBackdropColor = if (palette.isDark) {
        MaterialTheme.colorScheme.background
    } else {
        Color(0xFFEAEEF4)
    }
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(readingBackdropColor)
    ) {
        when {
            uiState.isLoading -> {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(color = palette.pdfRed)
                }
            }

            uiState.errorMessage != null -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                        color = palette.surface,
                        border = BorderStroke(0.5.dp, palette.hairline)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Text(
                                text = uiState.errorMessage ?: "Unable to open document.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = palette.pdfRed
                            )
                            TextButton(onClick = closeViewerAndNavigateBack) {
                                Text("Go Back", color = palette.textPrimary)
                            }
                        }
                    }
                }
            }

            uiState.pageCount > 0 -> {
                val density = LocalDensity.current
                val currentIsDrawingMode by rememberUpdatedState(isDrawingMode)
                val currentIsSignMode by rememberUpdatedState(uiState.isSignMode)
                val currentIsHorizontalMode by rememberUpdatedState(uiState.horizontalPageMode)

                BoxWithConstraints(
                    modifier = Modifier
                        .fillMaxSize()
                        .onSizeChanged { viewportSize = it }
                        .pointerInput(isDrawingMode, uiState.isSignMode, isDirectEditMode) {
                            if (!isDrawingMode) {
                                detectTapGestures(
                                    onTap = {
                                        when {
                                            uiState.isSignMode -> viewModel.selectPlacedSignature(null)
                                            isDirectEditMode -> Unit
                                            else -> areControlsVisible = !areControlsVisible
                                        }
                                    },
                                    onDoubleTap = { tapOffset ->
                                        doubleTapAnimJob?.cancel()
                                        doubleTapAnimJob = coroutineScope.launch {
                                            isGestureActive = true
                                            val startScale = currentScale
                                            val startOffset = currentOffset
                                            val (targetScale, targetOffset) = computeDoubleTapTarget(
                                                currentScale = startScale,
                                                currentOffset = startOffset,
                                                tapOffset = tapOffset,
                                                viewport = viewportSize
                                            )
                                            val anim = Animatable(0f)
                                            try {
                                                anim.animateTo(
                                                    targetValue = 1f,
                                                    animationSpec = motionPolicy.gentleSpring()
                                                ) {
                                                    val t = value
                                                    currentScale = startScale + (targetScale - startScale) * t
                                                    currentOffset = Offset(
                                                        x = startOffset.x + (targetOffset.x - startOffset.x) * t,
                                                        y = startOffset.y + (targetOffset.y - startOffset.y) * t
                                                    )
                                                }
                                                currentScale = targetScale
                                                currentOffset = targetOffset
                                            } finally {
                                                isGestureActive = false
                                            }
                                        }
                                    }
                                )
                            }
                        }
                        .pointerInput(Unit) {
                            awaitEachGesture {
                                awaitFirstDown(
                                    requireUnconsumed = false,
                                    pass = PointerEventPass.Initial
                                )
                                var isPinching = false
                                var isPanning = false
                                var singlePointerClaimedByChild = false
                                var panAccumulator = Offset.Zero
                                var previousPressedCount = currentEvent.changes.count { it.pressed }
                                val touchSlop = viewConfiguration.touchSlop

                                // Handle simultaneous two-finger down on the very first frame.
                                if (previousPressedCount >= 2) {
                                    isPinching = true
                                    doubleTapAnimJob?.cancel()
                                    isGestureActive = true
                                    currentEvent.changes.forEach { it.consume() }
                                }

                                try {
                                    while (true) {
                                        val initialEvent = awaitPointerEvent(pass = PointerEventPass.Initial)
                                        val pointerCount = initialEvent.changes.count { it.pressed }
                                        val drawingMode = currentIsDrawingMode
                                        val signMode = currentIsSignMode
                                        val horizontalMode = currentIsHorizontalMode

                                        if (pointerCount >= 2) {
                                            val wasPinching = isPinching
                                            isPinching = true
                                            isPanning = false
                                            doubleTapAnimJob?.cancel()
                                            isGestureActive = true

                                            // Only transform when the active finger count is stable so
                                            // 1->2 or 2->3 transitions never jump from prior drift.
                                            if (wasPinching && pointerCount == previousPressedCount) {
                                                val zoomChange = initialEvent.calculateZoom()
                                                val panChange = initialEvent.calculatePan()
                                                val oldScale = currentScale
                                                val centroid = initialEvent.calculateCentroid(useCurrent = false)
                                                val next = PdfZoomTransformMath.applyTransform(
                                                    currentScale = oldScale,
                                                    currentOffsetX = currentOffset.x,
                                                    currentOffsetY = currentOffset.y,
                                                    zoomChange = zoomChange,
                                                    panChangeX = panChange.x,
                                                    panChangeY = panChange.y,
                                                    centroidX = if (centroid != Offset.Unspecified) centroid.x else Float.NaN,
                                                    centroidY = if (centroid != Offset.Unspecified) centroid.y else Float.NaN,
                                                    viewportWidth = viewportSize.width,
                                                    viewportHeight = viewportSize.height
                                                )

                                                if (drawingMode &&
                                                    oldScale <= ZOOM_ACTIVE_THRESHOLD &&
                                                    next.scale <= ZOOM_ACTIVE_THRESHOLD
                                                ) {
                                                    if (!horizontalMode) {
                                                        listState.dispatchRawDelta(-panChange.y)
                                                    }
                                                } else {
                                                    currentScale = next.scale
                                                    currentOffset = Offset(next.offsetX, next.offsetY)
                                                }
                                            }

                                            // Consume immediately on Initial so LazyColumn/HorizontalPager,
                                            // tap detectors, and overlays never steal or cancel the pinch.
                                            initialEvent.changes.forEach { it.consume() }
                                        } else if (isPinching) {
                                            // Remaining finger after a pinch (2->1 or all lifted): keep
                                            // consuming on Initial so releasing a pinch never triggers a
                                            // stray scroll fling or tap.
                                            if (pointerCount == 1 &&
                                                previousPressedCount == 1 &&
                                                !drawingMode &&
                                                currentScale > ZOOM_ACTIVE_THRESHOLD
                                            ) {
                                                val panChange = initialEvent.calculatePan()
                                                val next = PdfZoomTransformMath.applyTransform(
                                                    currentScale = currentScale,
                                                    currentOffsetX = currentOffset.x,
                                                    currentOffsetY = currentOffset.y,
                                                    zoomChange = 1f,
                                                    panChangeX = panChange.x,
                                                    panChangeY = panChange.y,
                                                    centroidX = Float.NaN,
                                                    centroidY = Float.NaN,
                                                    viewportWidth = viewportSize.width,
                                                    viewportHeight = viewportSize.height
                                                )
                                                currentScale = next.scale
                                                currentOffset = Offset(next.offsetX, next.offsetY)
                                            }
                                            initialEvent.changes.forEach { it.consume() }
                                        } else if (pointerCount == 1 &&
                                            !drawingMode &&
                                            !singlePointerClaimedByChild &&
                                            currentScale > ZOOM_ACTIVE_THRESHOLD
                                        ) {
                                            val panChange = initialEvent.calculatePan()
                                            if (!isPanning) {
                                                panAccumulator += panChange
                                                if (signMode) {
                                                    // Let signature drag/resize handles claim the single
                                                    // finger on Main when zoomed in, while still staying
                                                    // alive on Initial to catch a second finger.
                                                    val mainEvent = awaitPointerEvent(pass = PointerEventPass.Main)
                                                    if (mainEvent.changes.any { it.isConsumed }) {
                                                        singlePointerClaimedByChild = true
                                                    } else if (panAccumulator.getDistance() > touchSlop) {
                                                        isPanning = true
                                                        doubleTapAnimJob?.cancel()
                                                        isGestureActive = true
                                                        val next = PdfZoomTransformMath.applyTransform(
                                                            currentScale = currentScale,
                                                            currentOffsetX = currentOffset.x,
                                                            currentOffsetY = currentOffset.y,
                                                            zoomChange = 1f,
                                                            panChangeX = panChange.x,
                                                            panChangeY = panChange.y,
                                                            centroidX = Float.NaN,
                                                            centroidY = Float.NaN,
                                                            viewportWidth = viewportSize.width,
                                                            viewportHeight = viewportSize.height
                                                        )
                                                        currentScale = next.scale
                                                        currentOffset = Offset(next.offsetX, next.offsetY)
                                                        mainEvent.changes.forEach { it.consume() }
                                                    }
                                                } else if (panAccumulator.getDistance() > touchSlop) {
                                                    isPanning = true
                                                    doubleTapAnimJob?.cancel()
                                                    isGestureActive = true
                                                    val next = PdfZoomTransformMath.applyTransform(
                                                        currentScale = currentScale,
                                                        currentOffsetX = currentOffset.x,
                                                        currentOffsetY = currentOffset.y,
                                                        zoomChange = 1f,
                                                        panChangeX = panChange.x,
                                                        panChangeY = panChange.y,
                                                        centroidX = Float.NaN,
                                                        centroidY = Float.NaN,
                                                        viewportWidth = viewportSize.width,
                                                        viewportHeight = viewportSize.height
                                                    )
                                                    currentScale = next.scale
                                                    currentOffset = Offset(next.offsetX, next.offsetY)
                                                    initialEvent.changes.forEach { it.consume() }
                                                }
                                            } else {
                                                val next = PdfZoomTransformMath.applyTransform(
                                                    currentScale = currentScale,
                                                    currentOffsetX = currentOffset.x,
                                                    currentOffsetY = currentOffset.y,
                                                    zoomChange = 1f,
                                                    panChangeX = panChange.x,
                                                    panChangeY = panChange.y,
                                                    centroidX = Float.NaN,
                                                    centroidY = Float.NaN,
                                                    viewportWidth = viewportSize.width,
                                                    viewportHeight = viewportSize.height
                                                )
                                                currentScale = next.scale
                                                currentOffset = Offset(next.offsetX, next.offsetY)
                                                initialEvent.changes.forEach { it.consume() }
                                            }
                                        } else if (isPanning) {
                                            initialEvent.changes.forEach { it.consume() }
                                        }
                                        // At scale <= ZOOM_ACTIVE_THRESHOLD with 1 finger down, do NOT
                                        // consume and do NOT break if LazyColumn consumes the drag —
                                        // keep listening on Initial so a late 2nd finger still triggers pinch.

                                        previousPressedCount = pointerCount
                                        if (pointerCount == 0) break
                                    }
                                } finally {
                                    if (isPinching || isPanning) {
                                        val settled = PdfZoomTransformMath.settleAfterGesture(
                                            scale = currentScale,
                                            offsetX = currentOffset.x,
                                            offsetY = currentOffset.y
                                        )
                                        if (settled.scale == MIN_ZOOM_SCALE &&
                                            (currentScale != MIN_ZOOM_SCALE || currentOffset != Offset.Zero) &&
                                            !motionPolicy.isReducedMotion
                                        ) {
                                            val startScale = currentScale
                                            val startOffset = currentOffset
                                            doubleTapAnimJob?.cancel()
                                            doubleTapAnimJob = coroutineScope.launch {
                                                val anim = Animatable(0f)
                                                try {
                                                    anim.animateTo(
                                                        targetValue = 1f,
                                                        animationSpec = motionPolicy.gentleSpring()
                                                    ) {
                                                        val t = value
                                                        currentScale = startScale + (MIN_ZOOM_SCALE - startScale) * t
                                                        currentOffset = Offset(
                                                            x = startOffset.x * (1f - t),
                                                            y = startOffset.y * (1f - t)
                                                        )
                                                    }
                                                    currentScale = MIN_ZOOM_SCALE
                                                    currentOffset = Offset.Zero
                                                } finally {
                                                    isGestureActive = false
                                                }
                                            }
                                        } else {
                                            currentScale = settled.scale
                                            currentOffset = Offset(settled.offsetX, settled.offsetY)
                                            isGestureActive = false
                                        }
                                    }
                                }
                            }
                        }
                ) {
                    val baseRenderWidthPx = with(density) {
                        (maxWidth - 24.dp).toPx().roundToInt()
                            .coerceIn(320, PdfViewerViewModel.MAX_BASE_RENDER_WIDTH_PX)
                    }
                    val currentPageState by rememberUpdatedState(uiState.currentPage)
                    val zoomAnchorPage by remember(uiState.horizontalPageMode) {
                        derivedStateOf {
                            if (uiState.horizontalPageMode) {
                                pagerState.currentPage
                            } else {
                                val visible = listState.layoutInfo.visibleItemsInfo
                                if (visible.isEmpty()) {
                                    currentPageState
                                } else {
                                    val center = (listState.layoutInfo.viewportStartOffset +
                                        listState.layoutInfo.viewportEndOffset) / 2
                                    visible.minByOrNull { item ->
                                        abs((item.offset + item.size / 2) - center)
                                    }?.index ?: currentPageState
                                }
                            }
                        }
                    }
                    val isZoomed by remember {
                        derivedStateOf { currentScale > ZOOM_ACTIVE_THRESHOLD }
                    }
                    val isZoomTileVisible by remember {
                        derivedStateOf { currentScale >= ZoomTileGeometry.MIN_ZOOM_TILE_SCALE }
                    }

                    val bottomPadding = when {
                        uiState.isSignMode -> 220.dp
                        isDrawingMode -> 176.dp
                        isDirectEditMode -> 112.dp
                        else -> 116.dp
                    }
                    val horizontalPadPx = with(density) { 12.dp.toPx() }
                    val topPadPx = with(density) { 96.dp.toPx() }
                    val bottomPadPx = with(density) { bottomPadding.toPx() }
                    val pageAspectsState by rememberUpdatedState(uiState.pageAspectRatios)

                    LaunchedEffect(
                        listState,
                        pagerState,
                        uiState.horizontalPageMode,
                        uiState.pageCount,
                        viewportSize,
                        horizontalPadPx,
                        topPadPx,
                        bottomPadPx
                    ) {
                        snapshotFlow {
                            val scale = currentScale
                            val vw = viewportSize.width.toFloat()
                            val vh = viewportSize.height.toFloat()
                            if (scale < ZoomTileGeometry.MIN_ZOOM_TILE_SCALE || vw <= 0f || vh <= 0f) {
                                ZoomTileSnapshot.Clear
                            } else if (isGestureActive) {
                                ZoomTileSnapshot.Hold
                            } else {
                                val anchor = zoomAnchorPage.coerceIn(0, (uiState.pageCount - 1).coerceAtLeast(0))
                                val pageW = (vw - horizontalPadPx * 2f).coerceAtLeast(1f)
                                val pageOriginX = horizontalPadPx
                                val pageH: Float
                                val pageOriginY: Float
                                if (uiState.horizontalPageMode) {
                                    val aspect = pageAspectsState[anchor]
                                        ?: PdfViewerViewModel.DEFAULT_PAGE_ASPECT_RATIO
                                    pageH = (pageW / aspect).coerceAtLeast(1f)
                                    val availH = (vh - topPadPx - bottomPadPx).coerceAtLeast(1f)
                                    pageOriginY = topPadPx + (availH - pageH) / 2f
                                } else {
                                    val item = listState.layoutInfo.visibleItemsInfo
                                        .firstOrNull { parsePdfPageItemKey(it.key) == anchor }
                                    if (item == null || item.size <= 0) {
                                        return@snapshotFlow ZoomTileSnapshot.Hold
                                    }
                                    pageH = item.size.toFloat()
                                    pageOriginY = item.offset.toFloat() -
                                        listState.layoutInfo.viewportStartOffset.toFloat()
                                }
                                val region = ZoomTileGeometry.computeVisiblePageRegion(
                                    scale = scale,
                                    offsetX = currentOffset.x,
                                    offsetY = currentOffset.y,
                                    viewportWidthPx = vw,
                                    viewportHeightPx = vh,
                                    pageDisplayWidthPx = pageW,
                                    pageDisplayHeightPx = pageH,
                                    overscanFraction = 0f,
                                    pageOriginXInViewportPx = pageOriginX,
                                    pageOriginYInViewportPx = pageOriginY
                                )
                                ZoomTileSnapshot.Request(
                                    pageIndex = anchor,
                                    scale = scale,
                                    region = region
                                )
                            }
                        }
                            .distinctUntilChanged()
                            .collect { snapshot ->
                                when (snapshot) {
                                    ZoomTileSnapshot.Clear -> viewModel.clearZoomTile()
                                    ZoomTileSnapshot.Hold -> Unit
                                    is ZoomTileSnapshot.Request -> {
                                        viewModel.requestZoomTile(
                                            pageIndex = snapshot.pageIndex,
                                            scale = snapshot.scale,
                                            visibleRegion = snapshot.region
                                        )
                                    }
                                }
                            }
                    }

                    val zoomModifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            scaleX = currentScale
                            scaleY = currentScale
                            translationX = currentOffset.x
                            translationY = currentOffset.y
                        }

                    val handleTextDialogTarget = remember {
                        { target: TextDialogTarget -> textDialogTarget = target }
                    }

                    if (uiState.horizontalPageMode) {
                        HorizontalPager(
                            state = pagerState,
                            userScrollEnabled = !isZoomed && !isDrawingMode && !uiState.isSignMode,
                            contentPadding = PaddingValues(
                                start = 12.dp,
                                end = 12.dp,
                                top = 96.dp,
                                bottom = bottomPadding
                            ),
                            pageSpacing = 12.dp,
                            key = { index -> index },
                            modifier = zoomModifier
                        ) { pageIndex ->
                            Box(
                                modifier = Modifier.fillMaxSize(),
                                contentAlignment = Alignment.Center
                            ) {
                                PdfPageItemCard(
                                    pageIndex = pageIndex,
                                    baseRenderWidthPx = baseRenderWidthPx,
                                    isZoomTileVisible = isZoomTileVisible,
                                    uiState = uiState,
                                    editState = editState,
                                    matchesByPage = matchesByPage,
                                    activeSearchMatch = activeSearchMatch,
                                    annotationsByPage = annotationsByPage,
                                    redactionsByPage = redactionsByPage,
                                    signaturesByPage = signaturesByPage,
                                    motionPolicy = motionPolicy,
                                    viewModel = viewModel,
                                    onTextDialogTarget = handleTextDialogTarget,
                                    onDirectEditSpanTap = handleDirectEditSpanTap
                                )
                            }
                        }
                    } else {
                        LazyColumn(
                            state = listState,
                            userScrollEnabled = !isDrawingMode && !isZoomed,
                            contentPadding = PaddingValues(
                                start = 12.dp,
                                end = 12.dp,
                                top = 96.dp,
                                bottom = bottomPadding
                            ),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = zoomModifier
                        ) {
                            items(
                                count = uiState.pageCount,
                                key = { pageIndex -> pdfPageItemKey(pageIndex) },
                                contentType = { "pdf_page" }
                            ) { pageIndex ->
                                PdfPageItemCard(
                                    pageIndex = pageIndex,
                                    baseRenderWidthPx = baseRenderWidthPx,
                                    isZoomTileVisible = isZoomTileVisible,
                                    uiState = uiState,
                                    editState = editState,
                                    matchesByPage = matchesByPage,
                                    activeSearchMatch = activeSearchMatch,
                                    annotationsByPage = annotationsByPage,
                                    redactionsByPage = redactionsByPage,
                                    signaturesByPage = signaturesByPage,
                                    motionPolicy = motionPolicy,
                                    viewModel = viewModel,
                                    onTextDialogTarget = handleTextDialogTarget,
                                    onDirectEditSpanTap = handleDirectEditSpanTap
                                )
                            }
                        }
                    }
                }
            }
        }

        val showTopChrome = areControlsVisible || showEditingChrome || uiState.isSearchBarOpen || uiState.errorMessage != null
        val topChromeProgress by animateFloatAsState(
            targetValue = if (showTopChrome) 1f else 0f,
            animationSpec = motionPolicy.calmFadeSpec(),
            label = "viewer_top_chrome"
        )
        val isTopChromeRendered by remember {
            derivedStateOf { topChromeProgress > 0.005f }
        }
        if (showTopChrome || isTopChromeRendered) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .graphicsLayer {
                        alpha = topChromeProgress
                        translationY = -18.dp.toPx() * (1f - topChromeProgress)
                    }
            ) {
                if (uiState.isSearchBarOpen) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 10.dp)
                ) {
                    FloatingViewerSearchBar(
                        query = uiState.searchQuery,
                        isSearching = uiState.isSearching,
                        matchCount = uiState.searchMatches.size,
                        activeMatchIndex = uiState.activeMatchIndex,
                        hasAnySearchableText = uiState.hasAnySearchableText,
                        onQueryChange = viewModel::onSearchQueryChanged,
                        onPreviousMatch = viewModel::previousSearchMatch,
                        onNextMatch = viewModel::nextSearchMatch,
                        onClose = viewModel::closeSearch
                    )
                }
            } else {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    FloatingViewerTopBar(
                        fileName = uiState.fileName,
                        hasUnsavedChanges = uiState.annotations.isNotEmpty() || editState.hasUnsavedChanges,
                        canActOnDocument = uiState.pageCount > 0 && !uiState.requiresPassword && uiState.errorMessage == null,
                        hasAnnotations = uiState.annotations.isNotEmpty(),
                        isAnnotationMode = uiState.isAnnotationMode,
                        isRedactMode = uiState.isRedactMode,
                        isSignMode = uiState.isSignMode,
                        isDirectEditMode = isDirectEditMode,
                        isSaving = uiState.isSaving || editState.isSaving,
                        onBackClick = {
                            if (isDirectEditMode) {
                                exitDirectTextEditSafely()
                            } else {
                                closeViewerAndNavigateBack()
                            }
                        },
                        onOpenGoToPage = { showGoToPageDialog = true },
                        onOpenSearch = {
                            if (isDirectEditMode) {
                                exitDirectTextEditSafely()
                            } else {
                                viewModel.openSearch()
                            }
                        },
                        onOpenMoreMenu = { showMoreActionsSheet = true },
                        onSaveAnnotations = viewModel::saveAnnotatedPdf,
                        onToggleAnnotationMode = {
                            if (isDirectEditMode) {
                                exitDirectTextEditSafely()
                            } else {
                                viewModel.toggleAnnotationMode()
                            }
                        }
                    )

                    val bannerStatus = editState.pageStatus
                    if (isDirectEditMode &&
                        (bannerStatus == PageEditabilityStatus.SCANNED_NO_TEXT ||
                            bannerStatus == PageEditabilityStatus.ENCRYPTED_OR_UNSUPPORTED)
                    ) {
                        DirectTextEditBanner(
                            status = bannerStatus,
                            reason = editState.pageReason,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                        )
                    }
                }
            }
        }
        }

        val showBottomChrome = (areControlsVisible || showEditingChrome) &&
            uiState.pageCount > 0 &&
            !uiState.requiresPassword &&
            uiState.errorMessage == null
        val bottomChromeProgress by animateFloatAsState(
            targetValue = if (showBottomChrome) 1f else 0f,
            animationSpec = motionPolicy.calmFadeSpec(),
            label = "viewer_bottom_chrome"
        )
        val isBottomChromeRendered by remember {
            derivedStateOf { bottomChromeProgress > 0.005f }
        }
        val isViewerScrolling by remember(uiState.horizontalPageMode) {
            derivedStateOf {
                if (uiState.horizontalPageMode) {
                    pagerState.isScrollInProgress
                } else {
                    listState.isScrollInProgress
                }
            }
        }
        LaunchedEffect(isViewerScrolling, uiState.currentPage, uiState.pageCount) {
            if (uiState.pageCount <= 0) {
                isPageIndicatorVisible = false
                return@LaunchedEffect
            }
            if (isViewerScrolling) {
                isPageIndicatorVisible = true
            } else {
                isPageIndicatorVisible = true
                delay(PAGE_INDICATOR_AUTO_HIDE_MS)
                isPageIndicatorVisible = false
            }
        }
        val showFloatingPagePill = isPageIndicatorVisible &&
            !showPageScrubber &&
            !showEditingChrome &&
            !uiState.isSearchBarOpen &&
            uiState.pageCount > 0 &&
            !uiState.requiresPassword &&
            uiState.errorMessage == null
        val pagePillAlpha by animateFloatAsState(
            targetValue = if (showFloatingPagePill) 1f else 0f,
            animationSpec = motionPolicy.calmFadeSpec(),
            label = "viewer_page_pill"
        )
        val isPagePillRendered by remember {
            derivedStateOf { pagePillAlpha > 0.005f }
        }
        if (showFloatingPagePill || isPagePillRendered) {
            val pillBottomOffset = if (areControlsVisible) 90.dp else 18.dp
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
                shadowElevation = 3.dp,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = pillBottomOffset)
                    .graphicsLayer { alpha = pagePillAlpha }
                    .clickable(enabled = uiState.pageCount > 0) {
                        showGoToPageDialog = true
                    }
            ) {
                Text(
                    text = "${uiState.currentPage + 1} / ${uiState.pageCount}",
                    style = MaterialTheme.typography.labelMedium.withTabularNumbers().copy(
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 12.sp
                    ),
                    color = palette.textPrimary,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                )
            }
        }

        if (showBottomChrome || isBottomChromeRendered) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 12.dp)
                    .graphicsLayer {
                        alpha = bottomChromeProgress
                        translationY = 18.dp.toPx() * (1f - bottomChromeProgress)
                    }
            ) {
                when {
                    isDirectEditMode -> {
                        DirectTextEditToolbar(
                            canUndo = editState.canUndo,
                            canRedo = editState.canRedo,
                            isBusy = editState.isAnalyzing || editState.isApplyingEdit,
                            isSaving = editState.isSaving,
                            hasUnsavedChanges = editState.hasUnsavedChanges,
                            onUndo = {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                viewModel.detachOverrideRendererForWrite {
                                    directTextEditViewModel.undo()
                                }
                            },
                            onRedo = {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                viewModel.detachOverrideRendererForWrite {
                                    directTextEditViewModel.redo()
                                }
                            },
                            onSaveCopy = launchSaveEditedCopy,
                            onExit = exitDirectTextEditSafely
                        )
                    }

                uiState.isSignMode -> {
                    SignatureBottomBar(
                        savedSignatures = uiState.savedSignatures,
                        signatureBitmaps = uiState.signatureBitmaps,
                        placedCount = uiState.placedSignatures.size,
                        canUndo = uiState.canUndoSignature,
                        canRedo = uiState.canRedoSignature,
                        isSaving = uiState.isSaving,
                        onAddNewSignature = viewModel::openSignaturePad,
                        onPlaceSignature = viewModel::placeSavedSignature,
                        onDeleteSavedSignature = viewModel::deleteSavedSignature,
                        onUndo = viewModel::undoSignature,
                        onRedo = viewModel::redoSignature,
                        onExitSignMode = viewModel::toggleSignMode,
                        onSaveSignedPdf = viewModel::saveSignedPdf
                    )
                }

                uiState.isRedactMode -> {
                    val pageCountWithBoxes = redactionsByPage.count { it.value.isNotEmpty() }
                    RedactionBottomBar(
                        totalBoxes = uiState.redactionBoxes.size,
                        pageCountWithBoxes = pageCountWithBoxes,
                        currentPageHasBoxes = redactionsByPage[uiState.currentPage]?.isNotEmpty() == true,
                        canUndo = uiState.canUndoRedaction,
                        canRedo = uiState.canRedoRedaction,
                        onUndo = viewModel::undoRedaction,
                        onRedo = viewModel::redoRedaction,
                        onClearCurrentPage = { viewModel.clearPageRedactions(uiState.currentPage) },
                        onExitRedactMode = viewModel::toggleRedactMode,
                        onApplyRedactionClick = { showApplyRedactionDialog = true }
                    )
                }

                uiState.isAnnotationMode -> {
                    AnnotationBottomBar(
                        activeTool = uiState.activeTool,
                        activeColorArgb = uiState.activeColorArgb,
                        penStrokeWidthDp = uiState.penStrokeWidthDp,
                        highlighterStrokeWidthDp = uiState.highlighterStrokeWidthDp,
                        textFontSizeSp = uiState.textFontSizeSp,
                        canUndo = uiState.canUndo,
                        canRedo = uiState.canRedo,
                        onSelectTool = viewModel::selectAnnotationTool,
                        onSelectColor = viewModel::setActiveToolColor,
                        onPenWidthChange = viewModel::setPenStrokeWidthDp,
                        onHighlighterWidthChange = viewModel::setHighlighterStrokeWidthDp,
                        onTextSizeChange = viewModel::setTextFontSizeSp,
                        onUndo = viewModel::undoAnnotation,
                        onRedo = viewModel::redoAnnotation
                    )
                }

                else -> {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        AnimatedVisibility(
                            visible = showPageScrubber && uiState.pageCount > 0,
                            enter = fadeIn(tween(MotionSpecs.FastDuration)) +
                                slideInVertically(tween(180, easing = MotionSpecs.EmphasizedDecelerate)) { it / 2 },
                            exit = fadeOut(tween(MotionSpecs.FastDuration)) +
                                slideOutVertically(tween(140, easing = MotionSpecs.CrispEasing)) { it / 2 }
                        ) {
                            FloatingPageScrubberBar(
                                currentPage = uiState.currentPage,
                                pageCount = uiState.pageCount,
                                onPageSelected = { targetPage ->
                                    viewModel.onCurrentPageChanged(targetPage)
                                    coroutineScope.launch {
                                        if (uiState.horizontalPageMode) {
                                            pagerState.scrollToPage(targetPage)
                                        } else {
                                            listState.scrollToItem(targetPage)
                                        }
                                    }
                                },
                                onOpenGoToPage = { showGoToPageDialog = true },
                                onOpenContents = {
                                    showPageScrubber = false
                                    viewModel.openContentsSheet()
                                }
                            )
                        }

                        FloatingViewerPillDock(
                            isPagesActive = showPageScrubber,
                            isEditTextActive = isDirectEditMode,
                            isAnnotateActive = uiState.isAnnotationMode,
                            isToolsActive = showToolsSheet,
                            onPagesClick = { showPageScrubber = !showPageScrubber },
                            onEditTextClick = enterDirectTextEditMode,
                            onAnnotateClick = {
                                if (isDirectEditMode) {
                                    exitDirectTextEditSafely()
                                } else {
                                    viewModel.toggleAnnotationMode()
                                }
                            },
                            onToolsClick = { showToolsSheet = true }
                        )
                    }
                }
            }
        }
        }

        if (uiState.requiresPassword) {
            EncryptedPdfPasswordSheet(
                fileName = uiState.fileName,
                isUnlocking = uiState.isUnlocking,
                errorMessage = uiState.passwordError,
                onSubmitPassword = viewModel::submitPassword,
                onDismiss = closeViewerAndNavigateBack
            )
        }

        val pendingTextTarget = textDialogTarget
        if (pendingTextTarget != null) {
            val density = LocalDensity.current
            when (pendingTextTarget) {
                is TextDialogTarget.New -> {
                    AnnotationTextDialog(
                        initialText = "",
                        initialFontSizeSp = uiState.textFontSizeSp,
                        initialColorArgb = uiState.textColorArgb,
                        isEditingExisting = false,
                        onConfirm = { enteredText, fontSizeSp, colorArgb ->
                            val fontSizePx = with(density) { fontSizeSp.sp.toPx() }
                            val fontSizeNormalized = (fontSizePx / pendingTextTarget.pageWidthPx.coerceAtLeast(1f))
                                .coerceIn(0.01f, 0.2f)
                            viewModel.setTextFontSizeSp(fontSizeSp)
                            viewModel.setActiveToolColor(colorArgb)
                            viewModel.addTextAnnotation(
                                pageIndex = pendingTextTarget.pageIndex,
                                xNormalized = pendingTextTarget.xNormalized,
                                yNormalized = pendingTextTarget.yNormalized,
                                text = enteredText,
                                colorArgb = colorArgb,
                                fontSizeSp = fontSizeSp,
                                fontSizeNormalized = fontSizeNormalized
                            )
                            textDialogTarget = null
                        },
                        onDismiss = { textDialogTarget = null }
                    )
                }

                is TextDialogTarget.Edit -> {
                    AnnotationTextDialog(
                        initialText = pendingTextTarget.annotation.text,
                        initialFontSizeSp = pendingTextTarget.annotation.fontSizeSp,
                        initialColorArgb = pendingTextTarget.annotation.colorArgb,
                        isEditingExisting = true,
                        onConfirm = { enteredText, fontSizeSp, colorArgb ->
                            val fontSizePx = with(density) { fontSizeSp.sp.toPx() }
                            val fontSizeNormalized = (fontSizePx / pendingTextTarget.pageWidthPx.coerceAtLeast(1f))
                                .coerceIn(0.01f, 0.2f)
                            viewModel.updateTextAnnotation(
                                id = pendingTextTarget.annotation.id,
                                text = enteredText,
                                colorArgb = colorArgb,
                                fontSizeSp = fontSizeSp,
                                fontSizeNormalized = fontSizeNormalized
                            )
                            textDialogTarget = null
                        },
                        onDelete = {
                            viewModel.deleteAnnotation(pendingTextTarget.annotation.id)
                            textDialogTarget = null
                        },
                        onDismiss = { textDialogTarget = null }
                    )
                }
            }
        }

        if (uiState.isSaving) {
            ProcessingProgressDialog(
                percent = uiState.saveProgressPercent,
                message = uiState.saveStatusMessage ?: "Saving PDF...",
                onCancel = viewModel::cancelSave
            )
        }

        if (uiState.isSignaturePadVisible) {
            SignaturePadSheet(
                isSaving = uiState.isSavingSignatureToVault,
                errorMessage = uiState.signaturePadError,
                onSaveSignature = viewModel::saveSignatureToVault,
                onDismiss = viewModel::dismissSignaturePad
            )
        }

        uiState.savedDocumentUri?.let { savedUri ->
            ExportSuccessDialog(
                title = uiState.savedDocumentTitle,
                summary = "Saved to Downloads/OmniPDF/${uiState.savedDocumentName ?: "Output.pdf"}",
                outputUris = listOf(savedUri),
                onOpenPdf = { uri ->
                    viewModel.dismissSaveSuccess()
                    viewModel.openDocument(uri)
                },
                onShare = {
                    shareExportedUris(
                        context = context,
                        uris = listOf(savedUri),
                        isImageOutput = false,
                        appLockManager = appLockManager
                    )
                },
                onDismiss = viewModel::dismissSaveSuccess
            )
        }

        uiState.saveErrorMessage?.let { errorText ->
            AlertDialog(
                onDismissRequest = viewModel::dismissSaveError,
                containerColor = palette.surface,
                title = { Text("Save Failed", color = palette.textPrimary) },
                text = { Text(errorText, color = palette.textSecondary) },
                confirmButton = {
                    TextButton(onClick = viewModel::dismissSaveError) {
                        Text("OK", color = palette.pdfRed)
                    }
                }
            )
        }

        if (uiState.isExtractSheetVisible) {
            ExtractPageTextSheet(
                pageIndex = uiState.extractedPageIndex,
                isExtracting = uiState.isExtractingText,
                extractedText = uiState.extractedPageText,
                autoClearClipboardEnabled = uiState.autoClearClipboardEnabled,
                onCopyFullPage = viewModel::copyExtractedPageText,
                onDismiss = viewModel::dismissExtractTextSheet
            )
        }

        if (uiState.isContentsSheetVisible) {
            ContentsAndBookmarksSheet(
                activeTab = uiState.activeContentsTab,
                outlineNodes = uiState.outlineNodes,
                isLoadingOutline = uiState.isLoadingOutline,
                bookmarks = uiState.bookmarks,
                onSelectTab = viewModel::selectContentsTab,
                onSelectPage = { targetPage ->
                    viewModel.onCurrentPageChanged(targetPage)
                    coroutineScope.launch {
                        if (uiState.horizontalPageMode) {
                            pagerState.scrollToPage(targetPage)
                        } else {
                            listState.scrollToItem(targetPage)
                        }
                    }
                },
                onRenameBookmark = viewModel::renameBookmark,
                onDeleteBookmark = viewModel::deleteBookmark,
                onDismiss = viewModel::dismissContentsSheet
            )
        }

        if (showGoToPageDialog && uiState.pageCount > 0) {
            GoToPageDialog(
                currentPage = uiState.currentPage,
                pageCount = uiState.pageCount,
                onJumpToPage = { targetPage ->
                    viewModel.onCurrentPageChanged(targetPage)
                    coroutineScope.launch {
                        if (uiState.horizontalPageMode) {
                            pagerState.scrollToPage(targetPage)
                        } else {
                            listState.scrollToItem(targetPage)
                        }
                    }
                },
                onDismiss = { showGoToPageDialog = false }
            )
        }

        if (showApplyRedactionDialog && uiState.redactionBoxes.isNotEmpty()) {
            val pageCountWithBoxes = redactionsByPage.count { it.value.isNotEmpty() }
            ApplyRedactionConfirmDialog(
                totalBoxes = uiState.redactionBoxes.size,
                pageCountWithBoxes = pageCountWithBoxes,
                onConfirm = { stripMetadata ->
                    showApplyRedactionDialog = false
                    viewModel.applyRedactions(stripMetadata = stripMetadata)
                },
                onDismiss = { showApplyRedactionDialog = false }
            )
        }

        if (uiState.isIntegrityDialogVisible) {
            FileIntegrityDialog(
                fileName = uiState.fileName,
                sha256Hex = uiState.integritySha256Hex,
                isComputing = uiState.isComputingIntegrityHash,
                errorMessage = uiState.integrityHashError,
                onDismiss = viewModel::dismissIntegrityDialog
            )
        }

        val selectedDirectEditSpan = remember(editState.spans, editState.selectedSpanId) {
            editState.selectedSpanId?.let { id -> editState.spans.firstOrNull { it.id == id } }
        }
        if (isDirectEditMode && editState.showEditSheet && selectedDirectEditSpan != null) {
            TextEditBottomSheet(
                span = selectedDirectEditSpan,
                isApplying = editState.isApplyingEdit,
                errorMessage = editState.errorMessage,
                onApply = { newText ->
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    viewModel.detachOverrideRendererForWrite {
                        directTextEditViewModel.applySpanEdit(newText)
                    }
                },
                onDismiss = directTextEditViewModel::dismissEditSheet
            )
        }

        if (isDirectEditMode && editState.showDiscardDialog) {
            DiscardDirectEditsDialog(
                onDiscard = {
                    directTextEditViewModel.dismissDiscardDialog()
                    viewModel.restoreOriginalRenderer {
                        directTextEditViewModel.confirmExitEditMode()
                    }
                },
                onKeepEditing = directTextEditViewModel::dismissDiscardDialog,
                onSaveCopy = launchSaveEditedCopy
            )
        }

        if (showToolsSheet) {
            ViewerToolsSheet(
                isZoomedIn = isZoomedIn,
                onDismiss = { showToolsSheet = false },
                onSignClick = {
                    showToolsSheet = false
                    if (isDirectEditMode) {
                        exitDirectTextEditSafely()
                    } else {
                        viewModel.toggleSignMode()
                    }
                },
                onRedactClick = {
                    showToolsSheet = false
                    if (isDirectEditMode) {
                        exitDirectTextEditSafely()
                    } else {
                        viewModel.toggleRedactMode()
                    }
                },
                onZoomClick = {
                    showToolsSheet = false
                    doubleTapAnimJob?.cancel()
                    doubleTapAnimJob = coroutineScope.launch {
                        isGestureActive = true
                        val startScale = currentScale
                        val startOffset = currentOffset
                        val center = Offset(
                            x = viewportSize.width / 2f,
                            y = viewportSize.height / 2f
                        )
                        val (targetScale, targetOffset) = computeDoubleTapTarget(
                            currentScale = startScale,
                            currentOffset = startOffset,
                            tapOffset = center,
                            viewport = viewportSize
                        )
                        val anim = Animatable(0f)
                        try {
                            anim.animateTo(
                                targetValue = 1f,
                                animationSpec = motionPolicy.gentleSpring()
                            ) {
                                val t = value
                                currentScale = startScale + (targetScale - startScale) * t
                                currentOffset = Offset(
                                    x = startOffset.x + (targetOffset.x - startOffset.x) * t,
                                    y = startOffset.y + (targetOffset.y - startOffset.y) * t
                                )
                            }
                            currentScale = targetScale
                            currentOffset = targetOffset
                        } finally {
                            isGestureActive = false
                        }
                    }
                },
                onContentsClick = {
                    showToolsSheet = false
                    viewModel.openContentsSheet()
                },
                onCopyTextClick = {
                    showToolsSheet = false
                    if (isDirectEditMode) {
                        exitDirectTextEditSafely()
                    } else {
                        viewModel.openExtractTextSheet()
                    }
                },
                onAutoCropMargins = uiState.documentUri?.let { uri ->
                    {
                        showToolsSheet = false
                        onAutoCropMargins(uri)
                    }
                },
                onExportAsImages = uiState.documentUri?.let { uri ->
                    {
                        showToolsSheet = false
                        onExportAsImages(uri)
                    }
                },
                onInspectMetadata = uiState.documentUri?.let { uri ->
                    {
                        showToolsSheet = false
                        onInspectMetadata(uri)
                    }
                }
            )
        }

        if (showMoreActionsSheet) {
            ViewerMoreActionsSheet(
                isCurrentPageBookmarked = uiState.currentPage in uiState.bookmarkedPages,
                horizontalPageMode = uiState.horizontalPageMode,
                keepScreenOn = uiState.keepScreenOn,
                isNightMode = uiState.isNightMode,
                onDismiss = { showMoreActionsSheet = false },
                onToggleBookmark = {
                    showMoreActionsSheet = false
                    viewModel.toggleCurrentPageBookmark()
                },
                onShareDocument = uiState.documentUri?.let { uri ->
                    {
                        showMoreActionsSheet = false
                        shareExportedUris(
                            context = context,
                            uris = listOf(uri),
                            isImageOutput = false,
                            appLockManager = appLockManager
                        )
                    }
                },
                onOpenContents = {
                    showMoreActionsSheet = false
                    viewModel.openContentsSheet()
                },
                onExtractPageText = {
                    showMoreActionsSheet = false
                    if (isDirectEditMode) {
                        exitDirectTextEditSafely()
                    } else {
                        viewModel.openExtractTextSheet()
                    }
                },
                onInspectMetadata = uiState.documentUri?.let { uri ->
                    {
                        showMoreActionsSheet = false
                        onInspectMetadata(uri)
                    }
                },
                onExportAsImages = uiState.documentUri?.let { uri ->
                    {
                        showMoreActionsSheet = false
                        onExportAsImages(uri)
                    }
                },
                onAutoCropMargins = uiState.documentUri?.let { uri ->
                    {
                        showMoreActionsSheet = false
                        onAutoCropMargins(uri)
                    }
                },
                onOpenIntegrityDialog = uiState.documentUri?.let {
                    {
                        showMoreActionsSheet = false
                        viewModel.openIntegrityDialog()
                    }
                },
                onToggleHorizontalPageMode = {
                    showMoreActionsSheet = false
                    viewModel.toggleHorizontalPageMode()
                },
                onToggleKeepScreenOn = {
                    showMoreActionsSheet = false
                    viewModel.toggleKeepScreenOn()
                },
                onToggleNightMode = {
                    showMoreActionsSheet = false
                    viewModel.toggleNightMode()
                }
            )
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = if (isDirectEditMode) 88.dp else 76.dp)
        )
    }
}

@Composable
private fun FloatingViewerTopBar(
    fileName: String,
    hasUnsavedChanges: Boolean,
    canActOnDocument: Boolean,
    hasAnnotations: Boolean,
    isAnnotationMode: Boolean,
    isRedactMode: Boolean,
    isSignMode: Boolean,
    isDirectEditMode: Boolean,
    isSaving: Boolean,
    onBackClick: () -> Unit,
    onOpenGoToPage: () -> Unit,
    onOpenSearch: () -> Unit,
    onOpenMoreMenu: () -> Unit,
    onSaveAnnotations: () -> Unit,
    onToggleAnnotationMode: () -> Unit
) {
    val palette = PdfAllTheme.colors
    val isDrawingMode = isAnnotationMode || isRedactMode || isSignMode || isDirectEditMode

    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = palette.surface.copy(alpha = 0.97f),
        shadowElevation = 0.dp
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .height(56.dp)
                    .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                IconButton(
                    onClick = onBackClick,
                    modifier = Modifier.size(44.dp)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                        contentDescription = "Back",
                        tint = palette.textPrimary
                    )
                }

                Row(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(enabled = canActOnDocument, onClick = onOpenGoToPage)
                        .padding(horizontal = 4.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = fileName,
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontSize = 15.5.sp,
                            fontWeight = FontWeight.SemiBold
                        ),
                        color = palette.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (hasUnsavedChanges) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(palette.primaryAction)
                        )
                    }
                }

                if (canActOnDocument && (isAnnotationMode || (hasAnnotations && !isRedactMode && !isSignMode && !isDirectEditMode))) {
                    Surface(
                        shape = CircleShape,
                        color = if (hasAnnotations && !isSaving) palette.primaryAction else palette.elevatedSurface,
                        modifier = Modifier.clickable(
                            enabled = hasAnnotations && !isSaving,
                            onClick = onSaveAnnotations
                        )
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Save,
                                contentDescription = "Save annotated PDF",
                                tint = if (hasAnnotations && !isSaving) palette.onPrimaryAction else palette.textTertiary,
                                modifier = Modifier.size(15.dp)
                            )
                            Text(
                                text = "Save",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = if (hasAnnotations && !isSaving) palette.onPrimaryAction else palette.textTertiary
                            )
                        }
                    }
                }

                if (isAnnotationMode && !isRedactMode && !isSignMode && !isDirectEditMode) {
                    Surface(
                        shape = CircleShape,
                        color = palette.primarySoft,
                        modifier = Modifier.clickable(onClick = onToggleAnnotationMode)
                    ) {
                        Text(
                            text = "Done",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = palette.primaryAction,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                        )
                    }
                }

                if (canActOnDocument && !isDrawingMode) {
                    IconButton(
                        onClick = onOpenSearch,
                        modifier = Modifier.size(44.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Search,
                            contentDescription = "Search in PDF",
                            tint = palette.textPrimary,
                            modifier = Modifier.size(21.dp)
                        )
                    }

                    IconButton(
                        onClick = onOpenMoreMenu,
                        modifier = Modifier.size(44.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.MoreVert,
                            contentDescription = "More actions",
                            tint = palette.textPrimary,
                            modifier = Modifier.size(21.dp)
                        )
                    }
                }
            }
            HorizontalDivider(
                thickness = 0.5.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
            )
        }
    }
}

@Composable
private fun FloatingViewerPillDock(
    isPagesActive: Boolean,
    isEditTextActive: Boolean,
    isAnnotateActive: Boolean,
    isToolsActive: Boolean,
    onPagesClick: () -> Unit,
    onEditTextClick: () -> Unit,
    onAnnotateClick: () -> Unit,
    onToolsClick: () -> Unit
) {
    val pillShape = RoundedCornerShape(28.dp)

    Surface(
        modifier = Modifier
            .widthIn(max = 380.dp)
            .fillMaxWidth(),
        shape = pillShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(
            width = 1.dp,
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
        ),
        shadowElevation = 3.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            ViewerDockAction(
                icon = Icons.AutoMirrored.Outlined.MenuBook,
                label = "Pages",
                selected = isPagesActive,
                onClick = onPagesClick,
                modifier = Modifier.weight(1f)
            )
            ViewerDockAction(
                icon = Icons.Outlined.TextFields,
                label = "Edit Text",
                selected = isEditTextActive,
                onClick = onEditTextClick,
                modifier = Modifier.weight(1f)
            )
            ViewerDockAction(
                icon = Icons.Outlined.Edit,
                label = "Annotate",
                selected = isAnnotateActive,
                onClick = onAnnotateClick,
                modifier = Modifier.weight(1f)
            )
            ViewerDockAction(
                icon = Icons.Outlined.Tune,
                label = "Tools",
                selected = isToolsActive,
                onClick = onToolsClick,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun ViewerDockAction(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = PdfAllTheme.colors
    val interactionSource = remember { MutableInteractionSource() }
    val tint = if (selected) palette.primaryAction else palette.textSecondary
    val bg = if (selected) palette.primarySoft else Color.Transparent

    Column(
        modifier = modifier
            .heightIn(min = 48.dp)
            .subtlePressScale(interactionSource = interactionSource)
            .clip(RoundedCornerShape(22.dp))
            .background(bg)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick
            )
            .padding(vertical = 6.dp, horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = tint,
            modifier = Modifier.size(20.dp)
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(
                fontSize = 10.5.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                letterSpacing = 0.sp
            ),
            color = tint,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ViewerToolsSheet(
    isZoomedIn: Boolean,
    onDismiss: () -> Unit,
    onSignClick: () -> Unit,
    onRedactClick: () -> Unit,
    onZoomClick: () -> Unit,
    onContentsClick: () -> Unit,
    onCopyTextClick: () -> Unit,
    onAutoCropMargins: (() -> Unit)?,
    onExportAsImages: (() -> Unit)?,
    onInspectMetadata: (() -> Unit)?
) {
    val palette = PdfAllTheme.colors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = palette.surface,
        dragHandle = { BottomSheetDefaults.DragHandle(color = palette.textTertiary.copy(alpha = 0.45f)) }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = "Tools",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                color = palette.textPrimary,
                modifier = Modifier.padding(bottom = 8.dp)
            )
            ViewerSheetActionRow(
                icon = Icons.Outlined.Draw,
                label = "Sign PDF",
                tint = palette.primaryAction,
                onClick = onSignClick
            )
            ViewerSheetActionRow(
                icon = Icons.Outlined.VisibilityOff,
                label = "Redact Sensitive Info",
                tint = palette.pdfRed,
                onClick = onRedactClick
            )
            ViewerSheetActionRow(
                icon = if (isZoomedIn) Icons.Outlined.ZoomOut else Icons.Outlined.ZoomIn,
                label = if (isZoomedIn) "Reset Zoom to Fit" else "Zoom In",
                tint = palette.textSecondary,
                onClick = onZoomClick
            )
            ViewerSheetActionRow(
                icon = Icons.AutoMirrored.Outlined.MenuBook,
                label = "Contents & Bookmarks",
                tint = palette.textSecondary,
                onClick = onContentsClick
            )
            ViewerSheetActionRow(
                icon = Icons.Outlined.ContentCopy,
                label = "Copy Page Text",
                tint = palette.textSecondary,
                onClick = onCopyTextClick
            )
            if (onAutoCropMargins != null) {
                ViewerSheetActionRow(
                    icon = Icons.Outlined.Crop,
                    label = "Auto-Crop Margins",
                    tint = palette.textSecondary,
                    onClick = onAutoCropMargins
                )
            }
            if (onExportAsImages != null) {
                ViewerSheetActionRow(
                    icon = Icons.Outlined.PhotoLibrary,
                    label = "Export as Images",
                    tint = palette.textSecondary,
                    onClick = onExportAsImages
                )
            }
            if (onInspectMetadata != null) {
                ViewerSheetActionRow(
                    icon = Icons.AutoMirrored.Outlined.ManageSearch,
                    label = "Inspect Metadata",
                    tint = palette.textSecondary,
                    onClick = onInspectMetadata
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ViewerMoreActionsSheet(
    isCurrentPageBookmarked: Boolean,
    horizontalPageMode: Boolean,
    keepScreenOn: Boolean,
    isNightMode: Boolean,
    onDismiss: () -> Unit,
    onToggleBookmark: () -> Unit,
    onShareDocument: (() -> Unit)?,
    onOpenContents: () -> Unit,
    onExtractPageText: () -> Unit,
    onInspectMetadata: (() -> Unit)?,
    onExportAsImages: (() -> Unit)?,
    onAutoCropMargins: (() -> Unit)?,
    onOpenIntegrityDialog: (() -> Unit)?,
    onToggleHorizontalPageMode: () -> Unit,
    onToggleKeepScreenOn: () -> Unit,
    onToggleNightMode: () -> Unit
) {
    val palette = PdfAllTheme.colors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = palette.surface,
        dragHandle = { BottomSheetDefaults.DragHandle(color = palette.textTertiary.copy(alpha = 0.45f)) }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = "Document",
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                color = palette.textSecondary,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 6.dp)
            )
            ViewerSheetActionRow(
                icon = if (isCurrentPageBookmarked) Icons.Filled.Bookmark else Icons.Outlined.BookmarkBorder,
                label = if (isCurrentPageBookmarked) "Remove Bookmark" else "Bookmark This Page",
                tint = if (isCurrentPageBookmarked) palette.primaryAction else palette.textSecondary,
                onClick = onToggleBookmark
            )
            if (onShareDocument != null) {
                ViewerSheetActionRow(
                    icon = Icons.Outlined.Share,
                    label = "Share PDF",
                    tint = palette.textSecondary,
                    onClick = onShareDocument
                )
            }
            ViewerSheetActionRow(
                icon = Icons.AutoMirrored.Outlined.MenuBook,
                label = "Contents & Bookmarks",
                tint = palette.textSecondary,
                onClick = onOpenContents
            )
            ViewerSheetActionRow(
                icon = Icons.Outlined.ContentCopy,
                label = "Copy Page Text",
                tint = palette.textSecondary,
                onClick = onExtractPageText
            )
            if (onInspectMetadata != null) {
                ViewerSheetActionRow(
                    icon = Icons.AutoMirrored.Outlined.ManageSearch,
                    label = "Document Info & Metadata",
                    tint = palette.textSecondary,
                    onClick = onInspectMetadata
                )
            }
            if (onExportAsImages != null) {
                ViewerSheetActionRow(
                    icon = Icons.Outlined.PhotoLibrary,
                    label = "Export as Images",
                    tint = palette.textSecondary,
                    onClick = onExportAsImages
                )
            }
            if (onAutoCropMargins != null) {
                ViewerSheetActionRow(
                    icon = Icons.Outlined.Crop,
                    label = "Auto-Crop Margins",
                    tint = palette.textSecondary,
                    onClick = onAutoCropMargins
                )
            }
            if (onOpenIntegrityDialog != null) {
                ViewerSheetActionRow(
                    icon = Icons.Outlined.Fingerprint,
                    label = "File Integrity (SHA-256)",
                    tint = palette.textSecondary,
                    onClick = onOpenIntegrityDialog
                )
            }

            HorizontalDivider(
                thickness = 0.5.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
                modifier = Modifier.padding(vertical = 8.dp)
            )

            Text(
                text = "Reading",
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                color = palette.textSecondary,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 6.dp)
            )
            ViewerSheetActionRow(
                icon = if (horizontalPageMode) Icons.Outlined.ViewDay else Icons.AutoMirrored.Outlined.MenuBook,
                label = if (horizontalPageMode) "Vertical Scroll Mode" else "Horizontal Page Swipe",
                tint = palette.textSecondary,
                onClick = onToggleHorizontalPageMode
            )
            ViewerSheetActionRow(
                icon = if (keepScreenOn) Icons.Outlined.WbSunny else Icons.Outlined.ScreenLockPortrait,
                label = if (keepScreenOn) "Keep Screen On: ON" else "Keep Screen On: OFF",
                tint = if (keepScreenOn) palette.primaryAction else palette.textSecondary,
                onClick = onToggleKeepScreenOn
            )
            ViewerSheetActionRow(
                icon = if (isNightMode) Icons.Outlined.LightMode else Icons.Outlined.DarkMode,
                label = if (isNightMode) "Light Reading Theme" else "Dark Reading Theme",
                tint = palette.textSecondary,
                onClick = onToggleNightMode
            )
        }
    }
}

@Composable
private fun ViewerSheetActionRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    tint: Color,
    onClick: () -> Unit
) {
    val palette = PdfAllTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(21.dp)
        )
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = palette.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun FloatingPageScrubberBar(
    currentPage: Int,
    pageCount: Int,
    onPageSelected: (Int) -> Unit,
    onOpenGoToPage: () -> Unit,
    onOpenContents: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = PdfAllTheme.colors
    var isDragging by remember { mutableStateOf(false) }
    var sliderPosition by remember(currentPage, pageCount) {
        mutableFloatStateOf(currentPage.toFloat())
    }
    var lastDispatchedPage by remember(currentPage, pageCount) {
        mutableIntStateOf(currentPage)
    }

    val displayedPage by remember(currentPage, pageCount) {
        derivedStateOf {
            if (isDragging) {
                sliderPosition.roundToInt().coerceIn(0, (pageCount - 1).coerceAtLeast(0))
            } else {
                currentPage
            }
        }
    }

    Column(
        modifier = modifier
            .widthIn(max = 420.dp)
            .fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        AnimatedVisibility(
            visible = isDragging && pageCount > 0,
            enter = fadeIn(tween(MotionSpecs.FastDuration)),
            exit = fadeOut(tween(MotionSpecs.FastDuration))
        ) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = palette.primaryAction
            ) {
                Text(
                    text = "Page ${displayedPage + 1} / $pageCount",
                    style = MaterialTheme.typography.labelMedium.withTabularNumbers().copy(
                        fontWeight = FontWeight.SemiBold
                    ),
                    color = palette.onPrimaryAction,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                )
            }
        }

        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(22.dp),
            color = palette.surface.copy(alpha = 0.95f),
            border = BorderStroke(1.dp, palette.hairline)
        ) {
            Row(
                modifier = Modifier.padding(start = 14.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "${displayedPage + 1}",
                    style = MaterialTheme.typography.labelMedium.withTabularNumbers().copy(
                        fontWeight = FontWeight.SemiBold
                    ),
                    color = palette.primaryAction,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable(onClick = onOpenGoToPage)
                        .padding(horizontal = 4.dp, vertical = 4.dp)
                )

                if (pageCount > 1) {
                    Slider(
                        value = sliderPosition.coerceIn(0f, (pageCount - 1).toFloat()),
                        onValueChange = { value ->
                            isDragging = true
                            sliderPosition = value
                            val target = value.roundToInt().coerceIn(0, pageCount - 1)
                            if (target != lastDispatchedPage) {
                                lastDispatchedPage = target
                                onPageSelected(target)
                            }
                        },
                        onValueChangeFinished = {
                            isDragging = false
                            val target = sliderPosition.roundToInt().coerceIn(0, pageCount - 1)
                            lastDispatchedPage = target
                            onPageSelected(target)
                        },
                        valueRange = 0f..(pageCount - 1).toFloat(),
                        colors = SliderDefaults.colors(
                            thumbColor = palette.primaryAction,
                            activeTrackColor = palette.primaryAction,
                            inactiveTrackColor = palette.hairline
                        ),
                        modifier = Modifier.weight(1f)
                    )
                } else {
                    Spacer(modifier = Modifier.weight(1f))
                }

                Text(
                    text = "of $pageCount",
                    style = MaterialTheme.typography.labelMedium.withTabularNumbers(),
                    color = palette.textSecondary,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable(onClick = onOpenGoToPage)
                        .padding(horizontal = 4.dp, vertical = 4.dp)
                )

                IconButton(
                    onClick = onOpenContents,
                    modifier = Modifier.size(34.dp)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.MenuBook,
                        contentDescription = "Contents and bookmarks",
                        tint = palette.textSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EncryptedPdfPasswordSheet(
    fileName: String,
    isUnlocking: Boolean,
    errorMessage: String?,
    onSubmitPassword: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val palette = PdfAllTheme.colors
    var password by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = { if (!isUnlocking) onDismiss() },
        sheetState = sheetState,
        containerColor = palette.surface,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        dragHandle = {
            BottomSheetDefaults.DragHandle(color = palette.textTertiary.copy(alpha = 0.5f))
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(palette.elevatedSurface)
                        .border(0.5.dp, palette.hairline, RoundedCornerShape(12.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Lock,
                        contentDescription = null,
                        tint = palette.textPrimary,
                        modifier = Modifier.size(20.dp)
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Password Required",
                        style = MaterialTheme.typography.titleLarge,
                        color = palette.textPrimary
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "\"$fileName\" is encrypted.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            OutlinedTextField(
                value = password,
                onValueChange = { password = it },
                enabled = !isUnlocking,
                singleLine = true,
                label = { Text("Enter password") },
                isError = errorMessage != null,
                visualTransformation = if (showPassword) {
                    VisualTransformation.None
                } else {
                    PasswordVisualTransformation()
                },
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Password,
                    autoCorrectEnabled = false,
                    imeAction = ImeAction.Done
                ),
                keyboardActions = KeyboardActions(
                    onDone = {
                        if (!isUnlocking && password.isNotBlank()) {
                            onSubmitPassword(password)
                        }
                    }
                ),
                trailingIcon = {
                    IconButton(onClick = { showPassword = !showPassword }) {
                        Icon(
                            imageVector = if (showPassword) {
                                Icons.Outlined.VisibilityOff
                            } else {
                                Icons.Outlined.Visibility
                            },
                            contentDescription = "Toggle password visibility",
                            tint = palette.textSecondary
                        )
                    }
                },
                shape = RoundedCornerShape(12.dp),
                colors = editorialTextFieldColors(),
                modifier = Modifier.fillMaxWidth()
            )

            if (errorMessage != null) {
                Text(
                    text = errorMessage,
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.pdfRed
                )
            }

            PrimaryActionButton(
                text = if (isUnlocking) "Unlocking…" else "Unlock & Open",
                onClick = { onSubmitPassword(password) },
                enabled = !isUnlocking && password.isNotBlank()
            )

            Box(
                modifier = Modifier.fillMaxWidth(),
                contentAlignment = Alignment.Center
            ) {
                TextButton(
                    onClick = onDismiss,
                    enabled = !isUnlocking
                ) {
                    Text("Cancel", color = palette.textSecondary)
                }
            }
        }
    }
}

internal fun computeDoubleTapTarget(
    currentScale: Float,
    currentOffset: Offset,
    tapOffset: Offset,
    viewport: IntSize
): Pair<Float, Offset> {
    val target = PdfZoomTransformMath.computeDoubleTapTarget(
        currentScale = currentScale,
        currentOffsetX = currentOffset.x,
        currentOffsetY = currentOffset.y,
        tapX = tapOffset.x,
        tapY = tapOffset.y,
        viewportWidth = viewport.width,
        viewportHeight = viewport.height
    )
    return target.scale to Offset(target.offsetX, target.offsetY)
}

internal fun clampPanOffset(
    offset: Offset,
    scale: Float,
    viewport: IntSize
): Offset {
    val (clampedX, clampedY) = PdfZoomTransformMath.clampPanOffset(
        offsetX = offset.x,
        offsetY = offset.y,
        scale = scale,
        viewportWidth = viewport.width,
        viewportHeight = viewport.height
    )
    return Offset(clampedX, clampedY)
}

@Composable
private fun PdfPageItemCard(
    pageIndex: Int,
    baseRenderWidthPx: Int,
    isZoomTileVisible: Boolean,
    uiState: PdfViewerUiState,
    editState: DirectTextEditUiState,
    matchesByPage: Map<Int, List<PdfSearchMatch>>,
    activeSearchMatch: PdfSearchMatch?,
    annotationsByPage: Map<Int, List<PdfAnnotation>>,
    redactionsByPage: Map<Int, List<RedactionBox>>,
    signaturesByPage: Map<Int, List<PlacedSignature>>,
    motionPolicy: MotionPolicy,
    viewModel: PdfViewerViewModel,
    onTextDialogTarget: (TextDialogTarget) -> Unit,
    onDirectEditSpanTap: (EditableTextSpan) -> Unit
) {
    val palette = PdfAllTheme.colors
    val aspectRatio = uiState.pageAspectRatios[pageIndex]
        ?: PdfViewerViewModel.DEFAULT_PAGE_ASPECT_RATIO
    val bitmap = remember(pageIndex, uiState.renderVersion) {
        viewModel.getCachedBitmap(pageIndex)
    }

    LaunchedEffect(pageIndex, baseRenderWidthPx, uiState.pageCount, uiState.documentContentVersion) {
        viewModel.requestPageRender(pageIndex, baseRenderWidthPx)
    }

    val handleRequestAddText = remember(onTextDialogTarget) {
        { idx: Int, nx: Float, ny: Float, pageWidthPx: Float ->
            onTextDialogTarget(TextDialogTarget.New(idx, nx, ny, pageWidthPx))
        }
    }
    val handleEditText = remember(onTextDialogTarget) {
        { existing: PdfAnnotation.TextAnnotation, pageWidthPx: Float ->
            onTextDialogTarget(TextDialogTarget.Edit(existing, pageWidthPx))
        }
    }

    Surface(
        shape = RoundedCornerShape(8.dp),
        color = Color.White,
        border = BorderStroke(
            width = 1.dp,
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f)
        ),
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(aspectRatio)
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            val hadBitmapOnEntry = remember(pageIndex, uiState.documentContentVersion) {
                bitmap != null
            }
            if (bitmap != null) {
                val imageBitmap = remember(bitmap) { bitmap.asImageBitmap() }
                val pageRevealAlpha = remember(pageIndex, uiState.documentContentVersion) {
                    Animatable(if (hadBitmapOnEntry || motionPolicy.isReducedMotion) 1f else 0f)
                }
                LaunchedEffect(pageIndex, uiState.documentContentVersion) {
                    if (pageRevealAlpha.value < 1f) {
                        pageRevealAlpha.animateTo(
                            targetValue = 1f,
                            animationSpec = motionPolicy.pageRevealFadeSpec()
                        )
                    }
                }
                Image(
                    bitmap = imageBitmap,
                    contentDescription = "Page ${pageIndex + 1}",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer { alpha = pageRevealAlpha.value }
                )
            } else {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(
                        color = palette.pdfRed,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(26.dp)
                    )
                }
            }

            val zoomTile = uiState.zoomTile
            if (isZoomTileVisible &&
                zoomTile != null &&
                zoomTile.pageIndex == pageIndex &&
                !zoomTile.bitmap.isRecycled
            ) {
                ZoomTileOverlay(tile = zoomTile)
            }

            PageSearchHighlightOverlay(
                pageMatches = matchesByPage[pageIndex].orEmpty(),
                activeMatch = activeSearchMatch
            )

            PageAnnotationOverlay(
                pageIndex = pageIndex,
                pageAnnotations = annotationsByPage[pageIndex].orEmpty(),
                isAnnotationMode = uiState.isAnnotationMode,
                activeTool = uiState.activeTool,
                activeColorArgb = uiState.activeColorArgb,
                penStrokeWidthDp = uiState.penStrokeWidthDp,
                highlighterStrokeWidthDp = uiState.highlighterStrokeWidthDp,
                onCommitStroke = viewModel::addStrokeAnnotation,
                onRequestAddText = handleRequestAddText,
                onEditText = handleEditText,
                onMoveText = viewModel::moveTextAnnotation,
                onEraseIds = viewModel::eraseAnnotationsByIds
            )

            PageRedactionOverlay(
                pageIndex = pageIndex,
                pageBoxes = redactionsByPage[pageIndex].orEmpty(),
                isRedactMode = uiState.isRedactMode,
                onAddBox = viewModel::addRedactionBox,
                onRemoveBox = viewModel::removeRedactionBox
            )

            PageSignatureOverlay(
                pageSignatures = signaturesByPage[pageIndex].orEmpty(),
                signatureBitmaps = uiState.signatureBitmaps,
                savedSignatures = uiState.savedSignatures,
                isSignMode = uiState.isSignMode,
                selectedSignatureId = uiState.selectedPlacedSignatureId,
                onSelectSignature = viewModel::selectPlacedSignature,
                onUpdateSignature = viewModel::updatePlacedSignature,
                onRemoveSignature = viewModel::removePlacedSignature
            )

            if (editState.isActive &&
                pageIndex == editState.currentPage &&
                (editState.pageStatus == PageEditabilityStatus.EDITABLE ||
                    editState.isAnalyzing ||
                    editState.isApplyingEdit)
            ) {
                DirectTextEditOverlay(
                    pageIndex = pageIndex,
                    spans = if (editState.pageStatus == PageEditabilityStatus.EDITABLE) {
                        editState.spans
                    } else {
                        emptyList()
                    },
                    selectedSpanId = editState.selectedSpanId,
                    isBusy = editState.isAnalyzing || editState.isApplyingEdit || editState.isSaving,
                    onSpanTap = onDirectEditSpanTap
                )
            }
        }
    }
}

@Composable
private fun ZoomTileOverlay(tile: ZoomTileState) {
    val region = tile.region
    val imageBitmap = remember(tile.bitmap) { tile.bitmap.asImageBitmap() }
    Layout(
        content = {
            Image(
                bitmap = imageBitmap,
                contentDescription = null,
                contentScale = ContentScale.FillBounds,
                modifier = Modifier.fillMaxSize()
            )
        },
        modifier = Modifier.fillMaxSize()
    ) { measurables, constraints ->
        val parentW = constraints.maxWidth.toFloat()
        val parentH = constraints.maxHeight.toFloat()
        val leftPx = (region.left * parentW).roundToInt().coerceIn(0, constraints.maxWidth)
        val topPx = (region.top * parentH).roundToInt().coerceIn(0, constraints.maxHeight)
        val rightPx = (region.right * parentW).roundToInt().coerceIn(leftPx, constraints.maxWidth)
        val bottomPx = (region.bottom * parentH).roundToInt().coerceIn(topPx, constraints.maxHeight)
        val tileW = (rightPx - leftPx).coerceAtLeast(0)
        val tileH = (bottomPx - topPx).coerceAtLeast(0)
        val placeable = measurables.first().measure(Constraints.fixed(tileW, tileH))
        layout(constraints.maxWidth, constraints.maxHeight) {
            placeable.place(x = leftPx, y = topPx)
        }
    }
}

private fun resolveSafDisplayName(context: Context, uri: Uri): String? {
    return runCatching {
        context.contentResolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME),
            null,
            null,
            null
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (index >= 0) cursor.getString(index)?.takeIf { it.isNotBlank() } else null
            } else {
                null
            }
        }
    }.getOrNull()
}

private fun resolveActivePageIndex(
    layoutInfo: LazyListLayoutInfo,
    pageCount: Int = Int.MAX_VALUE,
    fallbackPageIndex: Int = 0
): Int = resolveActivePageIndex(
    visibleItems = layoutInfo.visibleItemsInfo.map { item ->
        ViewportPageItem(
            index = item.index,
            offset = item.offset,
            size = item.size,
            key = item.key
        )
    },
    viewportStartOffset = layoutInfo.viewportStartOffset,
    viewportEndOffset = layoutInfo.viewportEndOffset,
    pageCount = pageCount,
    fallbackPageIndex = fallbackPageIndex
)

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
