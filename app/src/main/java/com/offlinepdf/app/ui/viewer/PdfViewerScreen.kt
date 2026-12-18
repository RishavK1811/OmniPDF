package com.offlinepdf.app.ui.viewer

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.LightMode
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.offlinepdf.app.domain.model.PdfAnnotation
import com.offlinepdf.app.ui.components.ExportSuccessDialog
import com.offlinepdf.app.ui.components.LocalAppLockManager
import com.offlinepdf.app.ui.components.PrimaryActionButton
import com.offlinepdf.app.ui.components.ProcessingProgressDialog
import com.offlinepdf.app.ui.components.editorialTextFieldColors
import com.offlinepdf.app.ui.components.shareExportedUris
import com.offlinepdf.app.ui.theme.MotionSpecs
import com.offlinepdf.app.ui.theme.OfflinePdfTheme
import com.offlinepdf.app.ui.theme.PdfAllTheme
import com.offlinepdf.app.ui.theme.withTabularNumbers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

private const val MIN_ZOOM_SCALE = 1.0f
private const val MAX_ZOOM_SCALE = 5.0f
private const val DOUBLE_TAP_ZOOM_THRESHOLD = 1.1f
private const val DOUBLE_TAP_TARGET_SCALE = 2.5f
private const val ZOOM_ACTIVE_THRESHOLD = 1.01f
private const val MAX_RENDER_ZOOM_MULTIPLIER = 2.8f
private const val DOUBLE_TAP_ANIM_DURATION_MS = 240
private const val RENDER_SETTLE_DEBOUNCE_MS = 120L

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
    modifier: Modifier = Modifier,
    viewModel: PdfViewerViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val view = LocalView.current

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
            onNavigateBack = onNavigateBack,
            modifier = modifier,
            viewModel = viewModel
        )
    }
}

@Composable
private fun PdfViewerContent(
    uiState: PdfViewerUiState,
    onNavigateBack: () -> Unit,
    modifier: Modifier,
    viewModel: PdfViewerViewModel
) {
    val palette = PdfAllTheme.colors
    val context = LocalContext.current
    val appLockManager = LocalAppLockManager.current
    val listState = rememberLazyListState()
    val snackbarHostState = remember { SnackbarHostState() }
    val coroutineScope = rememberCoroutineScope()

    var currentScale by remember { mutableFloatStateOf(MIN_ZOOM_SCALE) }
    var currentOffset by remember { mutableStateOf(Offset.Zero) }
    var settledZoomScale by remember { mutableFloatStateOf(MIN_ZOOM_SCALE) }
    var isGestureActive by remember { mutableStateOf(false) }
    var doubleTapAnimJob by remember { mutableStateOf<Job?>(null) }
    var viewportSize by remember { mutableStateOf(IntSize.Zero) }
    var areControlsVisible by remember { mutableStateOf(true) }
    var textDialogTarget by remember { mutableStateOf<TextDialogTarget?>(null) }
    var showGoToPageDialog by remember { mutableStateOf(false) }
    var showApplyRedactionDialog by remember { mutableStateOf(false) }

    val isDrawingMode = uiState.isAnnotationMode || uiState.isRedactMode
    val annotationsByPage = remember(uiState.annotations) {
        uiState.annotations.groupBy { it.pageIndex }
    }
    val redactionsByPage = remember(uiState.redactionBoxes) {
        uiState.redactionBoxes.groupBy { it.pageIndex }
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

    LaunchedEffect(uiState.activeMatchScrollRequest) {
        val targetPage = uiState.activeMatchScrollRequest?.first ?: return@LaunchedEffect
        if (targetPage in 0 until uiState.pageCount) {
            listState.animateScrollToItem(targetPage)
        }
    }

    LaunchedEffect(uiState.pageCount) {
        if (uiState.pageCount <= 0) {
            doubleTapAnimJob?.cancel()
            currentScale = MIN_ZOOM_SCALE
            currentOffset = Offset.Zero
            settledZoomScale = MIN_ZOOM_SCALE
            isGestureActive = false
        }
    }

    LaunchedEffect(currentScale, isGestureActive) {
        if (!isGestureActive) {
            delay(RENDER_SETTLE_DEBOUNCE_MS)
            settledZoomScale = currentScale
        }
    }

    LaunchedEffect(listState, uiState.pageCount) {
        snapshotFlow { listState.firstVisibleItemIndex }
            .distinctUntilChanged()
            .collect { index ->
                viewModel.onCurrentPageChanged(index)
            }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(palette.background)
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
                            TextButton(onClick = onNavigateBack) {
                                Text("Go Back", color = palette.textPrimary)
                            }
                        }
                    }
                }
            }

            uiState.pageCount > 0 -> {
                val density = LocalDensity.current

                BoxWithConstraints(
                    modifier = Modifier
                        .fillMaxSize()
                        .onSizeChanged { viewportSize = it }
                        .pointerInput(isDrawingMode) {
                            if (!isDrawingMode) {
                                detectTapGestures(
                                    onTap = {
                                        areControlsVisible = !areControlsVisible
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
                                                    animationSpec = tween(
                                                        durationMillis = DOUBLE_TAP_ANIM_DURATION_MS,
                                                        easing = FastOutSlowInEasing
                                                    )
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
                                                settledZoomScale = currentScale
                                            }
                                        }
                                    }
                                )
                            }
                        }
                        .pointerInput(isDrawingMode) {
                            awaitEachGesture {
                                awaitFirstDown(requireUnconsumed = false)
                                var pastTouchSlop = false
                                var panAccumulator = Offset.Zero
                                var zoomAccumulator = 1f
                                val touchSlop = viewConfiguration.touchSlop

                                try {
                                    do {
                                        val event = awaitPointerEvent()
                                        val canceled = event.changes.any { it.isConsumed }
                                        if (canceled) break

                                        val pointerCount = event.changes.count { it.pressed }
                                        val zoomChange = event.calculateZoom()
                                        val panChange = event.calculatePan()

                                        if (!pastTouchSlop) {
                                            if (pointerCount >= 2) {
                                                zoomAccumulator *= zoomChange
                                                panAccumulator += panChange
                                                val centroidSize = event.calculateCentroidSize(useCurrent = false)
                                                val zoomMotion = abs(1f - zoomAccumulator) * centroidSize
                                                val panMotion = panAccumulator.getDistance()
                                                if (zoomMotion > touchSlop || panMotion > touchSlop || zoomChange != 1f) {
                                                    pastTouchSlop = true
                                                }
                                            } else if (!isDrawingMode && currentScale > ZOOM_ACTIVE_THRESHOLD) {
                                                panAccumulator += panChange
                                                if (panAccumulator.getDistance() > touchSlop) {
                                                    pastTouchSlop = true
                                                }
                                            }
                                        }

                                        val canTransform = if (isDrawingMode) {
                                            pointerCount >= 2
                                        } else {
                                            pointerCount >= 2 || currentScale > ZOOM_ACTIVE_THRESHOLD
                                        }

                                        if (pastTouchSlop && canTransform) {
                                            doubleTapAnimJob?.cancel()
                                            isGestureActive = true

                                            val oldScale = currentScale
                                            val nextScale = (oldScale * zoomChange)
                                                .coerceIn(MIN_ZOOM_SCALE, MAX_ZOOM_SCALE)
                                            if (isDrawingMode &&
                                                oldScale <= ZOOM_ACTIVE_THRESHOLD &&
                                                nextScale <= ZOOM_ACTIVE_THRESHOLD
                                            ) {
                                                listState.dispatchRawDelta(-panChange.y)
                                            } else {
                                                val zoomRatio = if (oldScale > 0f) nextScale / oldScale else 1f
                                                val viewportCenter = Offset(
                                                    x = viewportSize.width / 2f,
                                                    y = viewportSize.height / 2f
                                                )
                                                val centroid = event.calculateCentroid(useCurrent = false)
                                                val focalDelta = if (centroid != Offset.Unspecified && zoomRatio != 1f) {
                                                    (centroid - viewportCenter) * (1f - zoomRatio)
                                                } else {
                                                    Offset.Zero
                                                }
                                                val rawOffset = currentOffset * zoomRatio + focalDelta + panChange
                                                val nextOffset = if (nextScale <= ZOOM_ACTIVE_THRESHOLD) {
                                                    Offset.Zero
                                                } else {
                                                    clampPanOffset(
                                                        offset = rawOffset,
                                                        scale = nextScale,
                                                        viewport = viewportSize
                                                    )
                                                }

                                                currentScale = nextScale
                                                currentOffset = nextOffset
                                            }

                                            event.changes.forEach { change ->
                                                if (change.pressed) {
                                                    change.consume()
                                                }
                                            }
                                        }
                                    } while (event.changes.any { it.pressed })
                                } finally {
                                    if (pastTouchSlop) {
                                        isGestureActive = false
                                        settledZoomScale = currentScale
                                    }
                                }
                            }
                        }
                ) {
                    val baseRenderWidthPx = with(density) {
                        (maxWidth - 24.dp).toPx().roundToInt().coerceAtLeast(320)
                    }
                    val renderZoomMultiplier = settledZoomScale
                        .coerceIn(MIN_ZOOM_SCALE, MAX_RENDER_ZOOM_MULTIPLIER)
                    val targetRenderWidthPx = (baseRenderWidthPx * renderZoomMultiplier)
                        .roundToInt()
                        .coerceAtLeast(baseRenderWidthPx)

                    LazyColumn(
                        state = listState,
                        userScrollEnabled = !isDrawingMode && currentScale <= ZOOM_ACTIVE_THRESHOLD,
                        contentPadding = PaddingValues(
                            start = 12.dp,
                            end = 12.dp,
                            top = 96.dp,
                            bottom = if (isDrawingMode) 176.dp else 104.dp
                        ),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                scaleX = currentScale
                                scaleY = currentScale
                                translationX = currentOffset.x
                                translationY = currentOffset.y
                            }
                    ) {
                        items(
                            count = uiState.pageCount,
                            key = { index -> index }
                        ) { pageIndex ->
                            val aspectRatio = uiState.pageAspectRatios[pageIndex]
                                ?: PdfViewerViewModel.DEFAULT_PAGE_ASPECT_RATIO
                            val bitmap = remember(pageIndex, uiState.renderVersion) {
                                viewModel.getCachedBitmap(pageIndex)
                            }

                            LaunchedEffect(pageIndex, targetRenderWidthPx, uiState.pageCount) {
                                viewModel.requestPageRender(pageIndex, targetRenderWidthPx)
                            }

                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = Color.White,
                                border = BorderStroke(0.5.dp, palette.hairline),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .aspectRatio(aspectRatio)
                            ) {
                                Box(modifier = Modifier.fillMaxSize()) {
                                    if (bitmap != null) {
                                        Image(
                                            bitmap = bitmap.asImageBitmap(),
                                            contentDescription = "Page ${pageIndex + 1}",
                                            contentScale = ContentScale.Fit,
                                            modifier = Modifier.fillMaxSize()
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
                                        onRequestAddText = { idx, nx, ny, pageWidthPx ->
                                            textDialogTarget = TextDialogTarget.New(idx, nx, ny, pageWidthPx)
                                        },
                                        onEditText = { existing, pageWidthPx ->
                                            textDialogTarget = TextDialogTarget.Edit(existing, pageWidthPx)
                                        },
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
                                }
                            }
                        }
                    }
                }
            }
        }

        AnimatedVisibility(
            visible = areControlsVisible || isDrawingMode || uiState.isSearchBarOpen || uiState.errorMessage != null,
            enter = fadeIn(tween(180, easing = MotionSpecs.EmphasizedDecelerate)) +
                slideInVertically(tween(180, easing = MotionSpecs.EmphasizedDecelerate)) { -it },
            exit = fadeOut(tween(MotionSpecs.FastDuration, easing = MotionSpecs.CrispEasing)) +
                slideOutVertically(tween(180, easing = MotionSpecs.CrispEasing)) { -it },
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 10.dp)
        ) {
            if (uiState.isSearchBarOpen) {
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
            } else {
                FloatingViewerTopBar(
                    fileName = uiState.fileName,
                    currentPage = uiState.currentPage,
                    pageCount = uiState.pageCount,
                    isNightMode = uiState.isNightMode,
                    isAnnotationMode = uiState.isAnnotationMode,
                    isRedactMode = uiState.isRedactMode,
                    canAnnotate = uiState.pageCount > 0 && !uiState.requiresPassword && uiState.errorMessage == null,
                    hasAnnotations = uiState.annotations.isNotEmpty(),
                    isCurrentPageBookmarked = uiState.currentPage in uiState.bookmarkedPages,
                    isSaving = uiState.isSaving,
                    onBackClick = onNavigateBack,
                    onOpenSearch = viewModel::openSearch,
                    onToggleBookmark = viewModel::toggleCurrentPageBookmark,
                    onOpenContents = viewModel::openContentsSheet,
                    onOpenGoToPage = { showGoToPageDialog = true },
                    onExtractPageText = viewModel::openExtractTextSheet,
                    onToggleAnnotationMode = viewModel::toggleAnnotationMode,
                    onToggleRedactMode = viewModel::toggleRedactMode,
                    onSaveAnnotations = viewModel::saveAnnotatedPdf,
                    onToggleNightMode = viewModel::toggleNightMode
                )
            }
        }

        AnimatedVisibility(
            visible = (areControlsVisible || isDrawingMode) &&
                uiState.pageCount > 0 &&
                !uiState.requiresPassword &&
                uiState.errorMessage == null,
            enter = fadeIn(tween(180, easing = MotionSpecs.EmphasizedDecelerate)) +
                slideInVertically(tween(180, easing = MotionSpecs.EmphasizedDecelerate)) { it },
            exit = fadeOut(tween(MotionSpecs.FastDuration, easing = MotionSpecs.CrispEasing)) +
                slideOutVertically(tween(180, easing = MotionSpecs.CrispEasing)) { it },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 14.dp)
        ) {
            when {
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
                    FloatingPageScrubberBar(
                        currentPage = uiState.currentPage,
                        pageCount = uiState.pageCount,
                        onPageSelected = { targetPage ->
                            viewModel.onCurrentPageChanged(targetPage)
                            coroutineScope.launch {
                                listState.scrollToItem(targetPage)
                            }
                        },
                        onOpenGoToPage = { showGoToPageDialog = true }
                    )
                }
            }
        }

        if (uiState.requiresPassword) {
            EncryptedPdfPasswordSheet(
                fileName = uiState.fileName,
                isUnlocking = uiState.isUnlocking,
                errorMessage = uiState.passwordError,
                onSubmitPassword = viewModel::submitPassword,
                onDismiss = onNavigateBack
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
                message = uiState.saveStatusMessage ?: "Saving annotated PDF...",
                onCancel = viewModel::cancelSave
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
                        listState.scrollToItem(targetPage)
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
                        listState.scrollToItem(targetPage)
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

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 76.dp)
        )
    }
}

@Composable
private fun FloatingViewerTopBar(
    fileName: String,
    currentPage: Int,
    pageCount: Int,
    isNightMode: Boolean,
    isAnnotationMode: Boolean,
    isRedactMode: Boolean,
    canAnnotate: Boolean,
    hasAnnotations: Boolean,
    isCurrentPageBookmarked: Boolean,
    isSaving: Boolean,
    onBackClick: () -> Unit,
    onOpenSearch: () -> Unit,
    onToggleBookmark: () -> Unit,
    onOpenContents: () -> Unit,
    onOpenGoToPage: () -> Unit,
    onExtractPageText: () -> Unit,
    onToggleAnnotationMode: () -> Unit,
    onToggleRedactMode: () -> Unit,
    onSaveAnnotations: () -> Unit,
    onToggleNightMode: () -> Unit
) {
    val palette = PdfAllTheme.colors
    var showOverflowMenu by remember { mutableStateOf(false) }
    val isDrawingMode = isAnnotationMode || isRedactMode

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .height(52.dp),
        shape = RoundedCornerShape(16.dp),
        color = palette.surface.copy(alpha = 0.94f),
        border = BorderStroke(0.5.dp, palette.hairline)
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            IconButton(
                onClick = onBackClick,
                modifier = Modifier.size(36.dp)
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                    contentDescription = "Back",
                    tint = palette.textPrimary
                )
            }

            Text(
                text = fileName,
                style = MaterialTheme.typography.titleMedium,
                color = palette.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )

            if (pageCount > 0) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = palette.elevatedSurface,
                    border = BorderStroke(0.5.dp, palette.hairline),
                    modifier = Modifier.clickable(onClick = onOpenGoToPage)
                ) {
                    Text(
                        text = "${currentPage + 1}/$pageCount",
                        style = MaterialTheme.typography.labelSmall.withTabularNumbers(),
                        fontWeight = FontWeight.Medium,
                        color = palette.textPrimary,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
                    )
                }
            }

            if (canAnnotate && !isDrawingMode) {
                IconButton(
                    onClick = onOpenSearch,
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Search,
                        contentDescription = "Search in PDF",
                        tint = palette.textSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                }

                IconButton(
                    onClick = onToggleBookmark,
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        imageVector = if (isCurrentPageBookmarked) {
                            Icons.Filled.Bookmark
                        } else {
                            Icons.Outlined.BookmarkBorder
                        },
                        contentDescription = if (isCurrentPageBookmarked) {
                            "Remove bookmark"
                        } else {
                            "Bookmark page"
                        },
                        tint = if (isCurrentPageBookmarked) palette.pdfRed else palette.textSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                }

                IconButton(
                    onClick = onOpenContents,
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.MenuBook,
                        contentDescription = "Contents and bookmarks",
                        tint = palette.textSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            if (canAnnotate && (isAnnotationMode || (hasAnnotations && !isRedactMode))) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = if (hasAnnotations && !isSaving) palette.pdfRed else palette.elevatedSurface,
                    modifier = Modifier.clickable(
                        enabled = hasAnnotations && !isSaving,
                        onClick = onSaveAnnotations
                    )
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Save,
                            contentDescription = "Save annotated PDF",
                            tint = if (hasAnnotations && !isSaving) Color.White else palette.textTertiary,
                            modifier = Modifier.size(15.dp)
                        )
                        Text(
                            text = "Save",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = if (hasAnnotations && !isSaving) Color.White else palette.textTertiary
                        )
                    }
                }
            }

            if (canAnnotate && !isRedactMode) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = if (isAnnotationMode) palette.primaryAction else Color.Transparent,
                    modifier = Modifier.clickable(onClick = onToggleAnnotationMode)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Edit,
                        contentDescription = "Toggle annotation mode",
                        tint = if (isAnnotationMode) palette.onPrimaryAction else palette.textSecondary,
                        modifier = Modifier
                            .padding(6.dp)
                            .size(17.dp)
                    )
                }
            }

            if (canAnnotate && !isDrawingMode) {
                Box {
                    IconButton(
                        onClick = { showOverflowMenu = true },
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.MoreVert,
                            contentDescription = "More viewer options",
                            tint = palette.textSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    DropdownMenu(
                        expanded = showOverflowMenu,
                        onDismissRequest = { showOverflowMenu = false },
                        containerColor = palette.surface
                    ) {
                        DropdownMenuItem(
                            text = { Text("Redact Sensitive Info", color = palette.textPrimary) },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Outlined.VisibilityOff,
                                    contentDescription = null,
                                    tint = palette.pdfRed
                                )
                            },
                            onClick = {
                                showOverflowMenu = false
                                onToggleRedactMode()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Copy Page Text", color = palette.textPrimary) },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Outlined.ContentCopy,
                                    contentDescription = null,
                                    tint = palette.textSecondary
                                )
                            },
                            onClick = {
                                showOverflowMenu = false
                                onExtractPageText()
                            }
                        )
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = if (isNightMode) "Light Viewer Chrome" else "Night Viewer Chrome",
                                    color = palette.textPrimary
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = if (isNightMode) {
                                        Icons.Outlined.LightMode
                                    } else {
                                        Icons.Outlined.DarkMode
                                    },
                                    contentDescription = null,
                                    tint = palette.textSecondary
                                )
                            },
                            onClick = {
                                showOverflowMenu = false
                                onToggleNightMode()
                            }
                        )
                    }
                }
            } else {
                IconButton(
                    onClick = onToggleNightMode,
                    modifier = Modifier.size(34.dp)
                ) {
                    Icon(
                        imageVector = if (isNightMode) {
                            Icons.Outlined.LightMode
                        } else {
                            Icons.Outlined.DarkMode
                        },
                        contentDescription = "Toggle night reading mode",
                        tint = if (isNightMode) palette.primaryAction else palette.textSecondary,
                        modifier = Modifier.size(19.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun FloatingPageScrubberBar(
    currentPage: Int,
    pageCount: Int,
    onPageSelected: (Int) -> Unit,
    onOpenGoToPage: () -> Unit,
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

    val displayedPage = if (isDragging) {
        sliderPosition.roundToInt().coerceIn(0, (pageCount - 1).coerceAtLeast(0))
    } else {
        currentPage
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
                color = palette.primaryAction,
                border = BorderStroke(0.5.dp, palette.hairline)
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
            shape = RoundedCornerShape(20.dp),
            color = palette.surface.copy(alpha = 0.94f),
            border = BorderStroke(0.5.dp, palette.hairline)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "${displayedPage + 1}",
                    style = MaterialTheme.typography.labelMedium.withTabularNumbers().copy(
                        fontWeight = FontWeight.SemiBold
                    ),
                    color = palette.textPrimary,
                    modifier = Modifier.clickable(onClick = onOpenGoToPage)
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
                            activeTrackColor = palette.pdfRed,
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
                    modifier = Modifier.clickable(onClick = onOpenGoToPage)
                )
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
    if (currentScale > DOUBLE_TAP_ZOOM_THRESHOLD) {
        return MIN_ZOOM_SCALE to Offset.Zero
    }
    val targetScale = DOUBLE_TAP_TARGET_SCALE
    val safeScale = currentScale.coerceAtLeast(MIN_ZOOM_SCALE)
    val ratio = targetScale / safeScale
    val center = Offset(
        x = viewport.width / 2f,
        y = viewport.height / 2f
    )
    val rawOffset = currentOffset * ratio + (tapOffset - center) * (1f - ratio)
    val clamped = clampPanOffset(rawOffset, targetScale, viewport)
    return targetScale to clamped
}

internal fun clampPanOffset(
    offset: Offset,
    scale: Float,
    viewport: IntSize
): Offset {
    if (scale <= MIN_ZOOM_SCALE || viewport.width <= 0 || viewport.height <= 0) return Offset.Zero
    val maxX = ((viewport.width * (scale - MIN_ZOOM_SCALE)) / 2f).coerceAtLeast(0f)
    val maxY = ((viewport.height * (scale - MIN_ZOOM_SCALE)) / 2f).coerceAtLeast(0f)
    return Offset(
        x = offset.x.coerceIn(-maxX, maxX),
        y = offset.y.coerceIn(-maxY, maxY)
    )
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
