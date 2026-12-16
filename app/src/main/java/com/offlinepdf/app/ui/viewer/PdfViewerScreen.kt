package com.offlinepdf.app.ui.viewer

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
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
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.LightMode
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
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
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.offlinepdf.app.ui.components.PrimaryActionButton
import com.offlinepdf.app.ui.components.editorialTextFieldColors
import com.offlinepdf.app.ui.theme.MotionSpecs
import com.offlinepdf.app.ui.theme.OfflinePdfTheme
import com.offlinepdf.app.ui.theme.PdfAllTheme
import com.offlinepdf.app.ui.theme.withTabularNumbers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private val NightInvertColorMatrix = ColorMatrix(
    floatArrayOf(
        -1f, 0f, 0f, 0f, 255f,
        0f, -1f, 0f, 0f, 255f,
        0f, 0f, -1f, 0f, 255f,
        0f, 0f, 0f, 1f, 0f
    )
)

@Composable
fun PdfViewerScreen(
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: PdfViewerViewModel = hiltViewModel()
) {
    OfflinePdfTheme(darkTheme = true) {
        PdfViewerContent(
            onNavigateBack = onNavigateBack,
            modifier = modifier,
            viewModel = viewModel
        )
    }
}

@Composable
private fun PdfViewerContent(
    onNavigateBack: () -> Unit,
    modifier: Modifier,
    viewModel: PdfViewerViewModel
) {
    val palette = PdfAllTheme.colors
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()
    val coroutineScope = rememberCoroutineScope()

    val scaleAnim = remember { Animatable(1f) }
    val offsetAnim = remember { Animatable(Offset.Zero, Offset.VectorConverter) }
    var currentScale by remember { mutableFloatStateOf(1f) }
    var currentOffset by remember { mutableStateOf(Offset.Zero) }
    var viewportSize by remember { mutableStateOf(IntSize.Zero) }
    var areControlsVisible by remember { mutableStateOf(true) }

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
        Box(
            modifier = Modifier
                .fillMaxSize()
                .onSizeChanged { viewportSize = it }
                .pointerInput(Unit) {
                    detectTapGestures(
                        onTap = {
                            areControlsVisible = !areControlsVisible
                        },
                        onDoubleTap = { tapOffset ->
                            coroutineScope.launch {
                                if (currentScale > 1.05f) {
                                    currentScale = 1f
                                    currentOffset = Offset.Zero
                                    launch { scaleAnim.animateTo(1f) }
                                    launch { offsetAnim.animateTo(Offset.Zero) }
                                } else {
                                    val targetScale = 2.2f
                                    val center = Offset(
                                        x = viewportSize.width / 2f,
                                        y = viewportSize.height / 2f
                                    )
                                    val rawOffset = (center - tapOffset) * (targetScale - 1f)
                                    val clamped = clampPanOffset(rawOffset, targetScale, viewportSize)
                                    currentScale = targetScale
                                    currentOffset = clamped
                                    launch { scaleAnim.animateTo(targetScale) }
                                    launch { offsetAnim.animateTo(clamped) }
                                }
                            }
                        }
                    )
                }
                .pointerInput(Unit) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false)
                        var isZooming = false
                        do {
                            val event = awaitPointerEvent()
                            val pointerCount = event.changes.count { it.pressed }
                            val shouldHandle = pointerCount >= 2 || currentScale > 1.01f || isZooming
                            if (shouldHandle) {
                                val zoomChange = event.calculateZoom()
                                val panChange = event.calculatePan()
                                val nextScale = (currentScale * zoomChange).coerceIn(1f, 4f)
                                val nextOffset = if (nextScale <= 1.01f) {
                                    Offset.Zero
                                } else {
                                    clampPanOffset(
                                        offset = currentOffset + panChange,
                                        scale = nextScale,
                                        viewport = viewportSize
                                    )
                                }
                                if (pointerCount >= 2 || zoomChange != 1f || currentScale > 1.01f) {
                                    isZooming = true
                                    currentScale = nextScale
                                    currentOffset = nextOffset
                                    coroutineScope.launch {
                                        scaleAnim.snapTo(nextScale)
                                        offsetAnim.snapTo(nextOffset)
                                    }
                                    event.changes.forEach { change ->
                                        if (change.pressed) {
                                            change.consume()
                                        }
                                    }
                                }
                            }
                        } while (event.changes.any { it.pressed })
                    }
                }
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
                    val colorFilter = remember(uiState.isNightMode) {
                        if (uiState.isNightMode) {
                            ColorFilter.colorMatrix(NightInvertColorMatrix)
                        } else {
                            null
                        }
                    }

                    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                        val targetRenderWidthPx = with(density) {
                            (maxWidth - 24.dp).toPx().roundToInt().coerceAtLeast(320)
                        }

                        LazyColumn(
                            state = listState,
                            userScrollEnabled = currentScale <= 1.01f,
                            contentPadding = PaddingValues(
                                start = 12.dp,
                                end = 12.dp,
                                top = 96.dp,
                                bottom = 104.dp
                            ),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    scaleX = scaleAnim.value
                                    scaleY = scaleAnim.value
                                    translationX = offsetAnim.value.x
                                    translationY = offsetAnim.value.y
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
                                    if (bitmap == null) {
                                        viewModel.requestPageRender(pageIndex, targetRenderWidthPx)
                                    }
                                }

                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = if (uiState.isNightMode) palette.surface else Color.White,
                                    border = BorderStroke(0.5.dp, palette.hairline),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .aspectRatio(aspectRatio)
                                ) {
                                    if (bitmap != null) {
                                        Image(
                                            bitmap = bitmap.asImageBitmap(),
                                            contentDescription = "Page ${pageIndex + 1}",
                                            contentScale = ContentScale.Fit,
                                            colorFilter = colorFilter,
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
                                }
                            }
                        }
                    }
                }
            }
        }

        AnimatedVisibility(
            visible = areControlsVisible || uiState.errorMessage != null,
            enter = fadeIn(tween(180, easing = MotionSpecs.EmphasizedDecelerate)) +
                slideInVertically(tween(180, easing = MotionSpecs.EmphasizedDecelerate)) { -it },
            exit = fadeOut(tween(MotionSpecs.FastDuration, easing = MotionSpecs.CrispEasing)) +
                slideOutVertically(tween(180, easing = MotionSpecs.CrispEasing)) { -it },
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 10.dp)
        ) {
            FloatingViewerTopBar(
                fileName = uiState.fileName,
                currentPage = uiState.currentPage,
                pageCount = uiState.pageCount,
                isNightMode = uiState.isNightMode,
                onBackClick = onNavigateBack,
                onToggleNightMode = viewModel::toggleNightMode
            )
        }

        AnimatedVisibility(
            visible = areControlsVisible &&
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
                .padding(horizontal = 20.dp, vertical = 14.dp)
        ) {
            FloatingPageScrubberBar(
                currentPage = uiState.currentPage,
                pageCount = uiState.pageCount,
                onPageSelected = { targetPage ->
                    viewModel.onCurrentPageChanged(targetPage)
                    coroutineScope.launch {
                        listState.scrollToItem(targetPage)
                    }
                }
            )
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
    }
}

@Composable
private fun FloatingViewerTopBar(
    fileName: String,
    currentPage: Int,
    pageCount: Int,
    isNightMode: Boolean,
    onBackClick: () -> Unit,
    onToggleNightMode: () -> Unit
) {
    val palette = PdfAllTheme.colors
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
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            IconButton(onClick = onBackClick) {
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
                    border = BorderStroke(0.5.dp, palette.hairline)
                ) {
                    Text(
                        text = "${currentPage + 1} / $pageCount",
                        style = MaterialTheme.typography.labelMedium.withTabularNumbers(),
                        fontWeight = FontWeight.Medium,
                        color = palette.textPrimary,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }

            IconButton(onClick = onToggleNightMode) {
                Icon(
                    imageVector = if (isNightMode) {
                        Icons.Outlined.LightMode
                    } else {
                        Icons.Outlined.DarkMode
                    },
                    contentDescription = "Toggle night reading mode",
                    tint = if (isNightMode) palette.primaryAction else palette.textSecondary,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}

@Composable
private fun FloatingPageScrubberBar(
    currentPage: Int,
    pageCount: Int,
    onPageSelected: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = PdfAllTheme.colors
    var isDragging by remember { mutableStateOf(false) }
    var sliderPosition by remember(currentPage, pageCount) {
        mutableFloatStateOf(currentPage.toFloat())
    }

    val displayedPage = if (isDragging) {
        sliderPosition.roundToInt().coerceIn(0, (pageCount - 1).coerceAtLeast(0))
    } else {
        currentPage
    }

    Surface(
        modifier = modifier
            .widthIn(max = 420.dp)
            .fillMaxWidth(),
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
                color = palette.textPrimary
            )

            if (pageCount > 1) {
                Slider(
                    value = sliderPosition.coerceIn(0f, (pageCount - 1).toFloat()),
                    onValueChange = { value ->
                        isDragging = true
                        sliderPosition = value
                        val target = value.roundToInt().coerceIn(0, pageCount - 1)
                        onPageSelected(target)
                    },
                    onValueChangeFinished = {
                        isDragging = false
                        val target = sliderPosition.roundToInt().coerceIn(0, pageCount - 1)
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
                color = palette.textSecondary
            )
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

private fun clampPanOffset(
    offset: Offset,
    scale: Float,
    viewport: IntSize
): Offset {
    if (scale <= 1f || viewport.width <= 0 || viewport.height <= 0) return Offset.Zero
    val maxX = ((viewport.width * (scale - 1f)) / 2f).coerceAtLeast(0f)
    val maxY = ((viewport.height * (scale - 1f)) / 2f).coerceAtLeast(0f)
    return Offset(
        x = offset.x.coerceIn(-maxX, maxX),
        y = offset.y.coerceIn(-maxY, maxY)
    )
}
