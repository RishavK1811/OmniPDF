package com.offlinepdf.app.ui.home

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.automirrored.outlined.ViewList
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import com.offlinepdf.app.domain.model.RecentFile
import com.offlinepdf.app.ui.components.InsetDivider
import com.offlinepdf.app.ui.components.InsetGroupedCard
import com.offlinepdf.app.ui.components.LocalAppLockManager
import com.offlinepdf.app.ui.components.PdfMiniDocumentBadge
import com.offlinepdf.app.ui.components.bounceClick
import com.offlinepdf.app.ui.components.editorialTextFieldColors
import com.offlinepdf.app.ui.components.formatFileSize
import com.offlinepdf.app.ui.components.shareExportedUris
import com.offlinepdf.app.ui.components.takePersistableReadPermission
import com.offlinepdf.app.ui.theme.LaunchEntranceController
import com.offlinepdf.app.ui.theme.OmniMotion
import com.offlinepdf.app.ui.theme.PdfAllTheme
import com.offlinepdf.app.ui.theme.rememberOmniMotionPolicy
import com.offlinepdf.app.ui.theme.withTabularNumbers
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FilesScreen(
    onOpenPdfViewer: (Uri) -> Unit,
    onNavigateToSettings: () -> Unit,
    bottomBarPadding: PaddingValues = PaddingValues(0.dp),
    viewModel: HomeViewModel = hiltViewModel()
) {
    val context = LocalContext.current
    val appLockManager = LocalAppLockManager.current
    val palette = PdfAllTheme.colors
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val coroutineScope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current
    val motionPolicy = rememberOmniMotionPolicy()
    val entrancePlan = remember {
        LaunchEntranceController.ProcessShared.consumeHomeEntrance(motionPolicy)
    }
    val entranceProgress = remember {
        Animatable(if (entrancePlan.shouldAnimate) 0f else 1f)
    }

    LaunchedEffect(Unit) {
        if (entrancePlan.shouldAnimate && entranceProgress.value < 1f) {
            entranceProgress.animateTo(
                targetValue = 1f,
                animationSpec = tween(
                    durationMillis = entrancePlan.durationMs,
                    easing = OmniMotion.NavGlideEasing
                )
            )
        }
    }

    var isSearchExpanded by remember { mutableStateOf(false) }
    var activeRecentFileForSheet by remember { mutableStateOf<RecentFile?>(null) }
    var showClearRecentsConfirm by remember { mutableStateOf(false) }

    DisposableEffect(lifecycleOwner, viewModel) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.clearFailedThumbnailCache()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val openPdfLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            takePersistableReadPermission(context, uri)
            onOpenPdfViewer(uri)
        }
    }

    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                is HomeEvent.OpenPdfViewer -> onOpenPdfViewer(event.uri)
                is HomeEvent.ShowMessage -> snackbarHostState.showSnackbar(event.message)
            }
        }
    }

    val isSearching = uiState.searchQuery.isNotBlank()
    val heroFile = remember(uiState.recentFiles, isSearching) {
        if (!isSearching) uiState.recentFiles.firstOrNull() else null
    }
    val gridFiles = remember(uiState.filteredRecentFiles, heroFile, isSearching) {
        when {
            isSearching -> uiState.filteredRecentFiles
            heroFile != null && uiState.recentFiles.size > 1 -> uiState.recentFiles.drop(1)
            else -> emptyList()
        }
    }

    val handleOpenFile = remember(viewModel) {
        { file: RecentFile -> viewModel.onRecentFileClicked(file) }
    }
    val handleMoreClick = remember {
        { file: RecentFile -> activeRecentFileForSheet = file }
    }

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer {
                val p = entranceProgress.value
                alpha = entrancePlan.initialAlpha + (1f - entrancePlan.initialAlpha) * p
                val s = entrancePlan.initialScale + (1f - entrancePlan.initialScale) * p
                scaleX = s
                scaleY = s
                translationY = (entrancePlan.initialTranslationYDp * density) * (1f - p)
            },
        containerColor = palette.background,
        snackbarHost = {
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier.padding(bottom = bottomBarPadding.calculateBottomPadding())
            )
        },
        topBar = {
            HomeMinimalTopBar(
                isSearchExpanded = isSearchExpanded,
                onSearchToggle = {
                    if (isSearchExpanded) {
                        isSearchExpanded = false
                        viewModel.updateSearchQuery("")
                    } else {
                        isSearchExpanded = true
                    }
                },
                onSettingsClick = onNavigateToSettings
            )
        }
    ) { innerPadding ->
        LazyVerticalGrid(
            columns = GridCells.Fixed(2),
            modifier = Modifier
                .fillMaxSize()
                .padding(top = innerPadding.calculateTopPadding()),
            contentPadding = PaddingValues(
                start = 20.dp,
                end = 20.dp,
                top = 8.dp,
                bottom = bottomBarPadding.calculateBottomPadding() + 28.dp
            ),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item(
                key = "inline_search",
                span = { GridItemSpan(2) },
                contentType = "search_bar"
            ) {
                AnimatedVisibility(
                    visible = isSearchExpanded,
                    enter = expandVertically() + fadeIn(),
                    exit = shrinkVertically() + fadeOut()
                ) {
                    OutlinedTextField(
                        value = uiState.searchQuery,
                        onValueChange = viewModel::updateSearchQuery,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 4.dp),
                        placeholder = { Text("Search recent documents") },
                        singleLine = true,
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Outlined.Search,
                                contentDescription = null,
                                tint = palette.textSecondary,
                                modifier = Modifier.size(18.dp)
                            )
                        },
                        trailingIcon = {
                            if (uiState.searchQuery.isNotEmpty()) {
                                IconButton(onClick = { viewModel.updateSearchQuery("") }) {
                                    Icon(
                                        imageVector = Icons.Outlined.Close,
                                        contentDescription = "Clear search",
                                        tint = palette.textSecondary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        },
                        shape = RoundedCornerShape(14.dp),
                        colors = editorialTextFieldColors()
                    )
                }
            }

            if (uiState.recentFiles.isEmpty()) {
                item(
                    key = "empty_state",
                    span = { GridItemSpan(2) },
                    contentType = "empty_state"
                ) {
                    FilesEmptyState(
                        onOpenPdf = {
                            appLockManager?.suppressNextLockOnce()
                            openPdfLauncher.launch(arrayOf("application/pdf"))
                        }
                    )
                }
            } else if (isSearching && uiState.filteredRecentFiles.isEmpty()) {
                item(
                    key = "no_matches",
                    span = { GridItemSpan(2) },
                    contentType = "empty_state"
                ) {
                    NoMatchesCard(
                        onClearSearch = { viewModel.updateSearchQuery("") }
                    )
                }
            } else {
                if (heroFile != null) {
                    item(
                        key = "continue_reading_hero",
                        span = { GridItemSpan(2) },
                        contentType = "hero_card"
                    ) {
                        ContinueReadingCard(
                            file = heroFile,
                            thumbnailVersion = uiState.thumbnailVersion,
                            viewModel = viewModel,
                            onResume = { handleOpenFile(heroFile) }
                        )
                    }
                }

                if (gridFiles.isNotEmpty()) {
                    item(
                        key = "recent_header",
                        span = { GridItemSpan(2) },
                        contentType = "section_header"
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = if (heroFile != null) 4.dp else 0.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Recent Documents",
                                style = MaterialTheme.typography.titleMedium.copy(
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.Bold
                                ),
                                color = palette.textPrimary
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                if (!isSearching) {
                                    Text(
                                        text = "Clear",
                                        style = MaterialTheme.typography.labelMedium.copy(
                                            fontWeight = FontWeight.Medium
                                        ),
                                        color = palette.primaryAction,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(8.dp))
                                            .clickable { showClearRecentsConfirm = true }
                                            .padding(horizontal = 8.dp, vertical = 6.dp)
                                    )
                                }
                                IconButton(
                                    onClick = viewModel::toggleViewMode,
                                    modifier = Modifier.size(34.dp)
                                ) {
                                    Icon(
                                        imageVector = if (uiState.isGridView) {
                                            Icons.AutoMirrored.Outlined.ViewList
                                        } else {
                                            Icons.Outlined.GridView
                                        },
                                        contentDescription = if (uiState.isGridView) {
                                            "Switch to list view"
                                        } else {
                                            "Switch to grid view"
                                        },
                                        tint = palette.textSecondary,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                        }
                    }

                    if (uiState.isGridView) {
                        items(
                            items = gridFiles,
                            key = { it.id },
                            contentType = { "recent_grid_card" }
                        ) { file ->
                            RecentDocumentCoverCard(
                                file = file,
                                thumbnailVersion = uiState.thumbnailVersion,
                                viewModel = viewModel,
                                onClick = { handleOpenFile(file) },
                                onMoreClick = { handleMoreClick(file) }
                            )
                        }
                    } else {
                        items(
                            items = gridFiles,
                            key = { it.id },
                            span = { GridItemSpan(2) },
                            contentType = { "recent_list_row" }
                        ) { file ->
                            RecentDocumentListCard(
                                file = file,
                                thumbnailVersion = uiState.thumbnailVersion,
                                viewModel = viewModel,
                                onClick = { handleOpenFile(file) },
                                onMoreClick = { handleMoreClick(file) }
                            )
                        }
                    }
                }
            }
        }
    }

    activeRecentFileForSheet?.let { selectedFile ->
        RecentDocumentActionsSheet(
            file = selectedFile,
            onDismiss = { activeRecentFileForSheet = null },
            onOpen = {
                activeRecentFileForSheet = null
                viewModel.onRecentFileClicked(selectedFile)
            },
            onShare = {
                activeRecentFileForSheet = null
                viewModel.onRecentFileShareClicked(selectedFile) { uri ->
                    val launched = shareExportedUris(
                        context = context,
                        uris = listOf(uri),
                        isImageOutput = false,
                        appLockManager = appLockManager
                    )
                    if (!launched) {
                        coroutineScope.launch {
                            snackbarHostState.showSnackbar("No app available to share this file.")
                        }
                    }
                }
            },
            onRemove = {
                activeRecentFileForSheet = null
                viewModel.removeRecentFile(selectedFile)
            }
        )
    }

    if (showClearRecentsConfirm) {
        AlertDialog(
            onDismissRequest = { showClearRecentsConfirm = false },
            containerColor = palette.surface,
            titleContentColor = palette.textPrimary,
            textContentColor = palette.textSecondary,
            title = {
                Text(
                    text = "Clear Recent Files?",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                )
            },
            text = {
                Text(
                    text = "This removes your recent files history only. Your actual PDF files on device storage will not be deleted.",
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearRecentsConfirm = false
                        viewModel.clearAllRecentFiles()
                    }
                ) {
                    Text(
                        text = "Clear",
                        color = palette.pdfRed,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearRecentsConfirm = false }) {
                    Text(
                        text = "Cancel",
                        color = palette.textSecondary
                    )
                }
            }
        )
    }
}

@Composable
private fun HomeMinimalTopBar(
    isSearchExpanded: Boolean,
    onSearchToggle: () -> Unit,
    onSettingsClick: () -> Unit
) {
    val palette = PdfAllTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(palette.background)
            .statusBarsPadding()
            .padding(start = 20.dp, end = 8.dp, top = 12.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "OmniPDF",
                style = MaterialTheme.typography.headlineSmall.copy(
                    fontSize = 22.sp,
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = (-0.5).sp
                ),
                color = palette.textPrimary
            )
            Surface(
                shape = RoundedCornerShape(50),
                color = palette.primarySoft
            ) {
                Text(
                    text = "100% OFFLINE",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.4.sp
                    ),
                    color = palette.primaryAction,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                )
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onSearchToggle) {
                Icon(
                    imageVector = if (isSearchExpanded) Icons.Outlined.Close else Icons.Outlined.Search,
                    contentDescription = if (isSearchExpanded) "Close search" else "Search documents",
                    tint = palette.textPrimary
                )
            }
            IconButton(onClick = onSettingsClick) {
                Icon(
                    imageVector = Icons.Outlined.Settings,
                    contentDescription = "Settings",
                    tint = palette.textPrimary
                )
            }
        }
    }
}

@Composable
private fun ContinueReadingCard(
    file: RecentFile,
    thumbnailVersion: Long,
    viewModel: HomeViewModel,
    onResume: () -> Unit
) {
    val palette = PdfAllTheme.colors
    val cardShape = RoundedCornerShape(20.dp)
    val metaText = remember(file.sizeBytes, file.pageCount, file.lastAccessedAt) {
        buildList {
            if (file.pageCount > 0) {
                add("${file.pageCount} ${if (file.pageCount == 1) "page" else "pages"}")
            }
            add(formatFileSize(file.sizeBytes))
            add(formatRelativeTime(file.lastAccessedAt))
        }.joinToString(" • ")
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (!palette.isDark) {
                    Modifier.shadow(
                        elevation = 8.dp,
                        shape = cardShape,
                        ambientColor = Color(0xFF0F172A).copy(alpha = 0.06f),
                        spotColor = Color(0xFF0F172A).copy(alpha = 0.08f)
                    )
                } else {
                    Modifier
                }
            )
            .bounceClick(onClick = onResume),
        shape = cardShape,
        color = palette.surface,
        border = BorderStroke(1.dp, palette.hairline)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "Continue Reading",
                style = MaterialTheme.typography.titleMedium.copy(
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold
                ),
                color = palette.textPrimary
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                DocumentCoverThumbnail(
                    file = file,
                    thumbnailVersion = thumbnailVersion,
                    viewModel = viewModel,
                    cornerRadius = 10.dp,
                    modifier = Modifier
                        .width(74.dp)
                        .aspectRatio(0.75f)
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = file.name,
                        style = MaterialTheme.typography.bodyLarge.copy(
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            lineHeight = 20.sp
                        ),
                        color = palette.textPrimary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = metaText,
                        style = MaterialTheme.typography.bodyMedium.withTabularNumbers().copy(
                            fontSize = 12.sp
                        ),
                        color = palette.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = palette.primaryAction
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = "Resume",
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.SemiBold
                                ),
                                color = palette.onPrimaryAction
                            )
                            Icon(
                                imageVector = Icons.AutoMirrored.Outlined.ArrowForward,
                                contentDescription = null,
                                tint = palette.onPrimaryAction,
                                modifier = Modifier.size(14.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RecentDocumentCoverCard(
    file: RecentFile,
    thumbnailVersion: Long,
    viewModel: HomeViewModel,
    onClick: () -> Unit,
    onMoreClick: () -> Unit
) {
    val palette = PdfAllTheme.colors
    val cardShape = RoundedCornerShape(16.dp)
    val metaText = remember(file.sizeBytes, file.pageCount) {
        buildList {
            add(formatFileSize(file.sizeBytes))
            if (file.pageCount > 0) {
                add("${file.pageCount}p")
            }
        }.joinToString(" • ")
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (!palette.isDark) {
                    Modifier.shadow(
                        elevation = 4.dp,
                        shape = cardShape,
                        ambientColor = Color(0xFF0F172A).copy(alpha = 0.04f),
                        spotColor = Color(0xFF0F172A).copy(alpha = 0.06f)
                    )
                } else {
                    Modifier
                }
            )
            .bounceClick(onClick = onClick),
        shape = cardShape,
        color = palette.surface,
        border = BorderStroke(1.dp, palette.hairline)
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 10.dp, end = 10.dp, top = 10.dp)
            ) {
                DocumentCoverThumbnail(
                    file = file,
                    thumbnailVersion = thumbnailVersion,
                    viewModel = viewModel,
                    cornerRadius = 10.dp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(0.84f)
                )
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 4.dp, top = 10.dp, bottom = 8.dp)
            ) {
                Text(
                    text = file.name,
                    style = MaterialTheme.typography.bodyLarge.copy(
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        lineHeight = 17.sp
                    ),
                    color = palette.textPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(end = 8.dp)
                )
                Spacer(modifier = Modifier.height(2.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = metaText,
                        style = MaterialTheme.typography.bodyMedium.withTabularNumbers().copy(
                            fontSize = 11.5.sp
                        ),
                        color = palette.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(
                        onClick = onMoreClick,
                        modifier = Modifier.size(30.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.MoreVert,
                            contentDescription = "Document options",
                            tint = palette.textSecondary,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RecentDocumentListCard(
    file: RecentFile,
    thumbnailVersion: Long,
    viewModel: HomeViewModel,
    onClick: () -> Unit,
    onMoreClick: () -> Unit
) {
    val palette = PdfAllTheme.colors
    val cardShape = RoundedCornerShape(16.dp)
    val metaText = remember(file.sizeBytes, file.pageCount, file.lastAccessedAt) {
        buildList {
            add(formatFileSize(file.sizeBytes))
            if (file.pageCount > 0) {
                add("${file.pageCount} ${if (file.pageCount == 1) "page" else "pages"}")
            }
            add(formatRelativeTime(file.lastAccessedAt))
        }.joinToString(" • ")
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .bounceClick(onClick = onClick),
        shape = cardShape,
        color = palette.surface,
        border = BorderStroke(1.dp, palette.hairline)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            DocumentCoverThumbnail(
                file = file,
                thumbnailVersion = thumbnailVersion,
                viewModel = viewModel,
                cornerRadius = 8.dp,
                modifier = Modifier
                    .width(42.dp)
                    .aspectRatio(0.75f)
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = file.name,
                    style = MaterialTheme.typography.bodyLarge.copy(
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.SemiBold
                    ),
                    color = palette.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = metaText,
                    style = MaterialTheme.typography.bodyMedium.withTabularNumbers().copy(
                        fontSize = 12.sp
                    ),
                    color = palette.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(onClick = onMoreClick) {
                Icon(
                    imageVector = Icons.Outlined.MoreVert,
                    contentDescription = "Document options",
                    tint = palette.textSecondary,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@Composable
private fun DocumentCoverThumbnail(
    file: RecentFile,
    thumbnailVersion: Long,
    viewModel: HomeViewModel,
    cornerRadius: Dp,
    modifier: Modifier = Modifier
) {
    val palette = PdfAllTheme.colors
    val thumbnail = remember(file.uriString, thumbnailVersion) {
        viewModel.getThumbnail(file.uriString)
    }

    LaunchedEffect(file.uriString, thumbnail, thumbnailVersion) {
        if (thumbnail == null) {
            viewModel.requestThumbnail(file)
        }
    }

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(cornerRadius),
        color = if (thumbnail != null) Color.White else palette.elevatedSurface,
        border = BorderStroke(0.75.dp, palette.hairline)
    ) {
        if (thumbnail != null && !thumbnail.isRecycled) {
            Image(
                bitmap = thumbnail.asImageBitmap(),
                contentDescription = file.name,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Description,
                        contentDescription = null,
                        tint = palette.primaryAction.copy(alpha = 0.72f),
                        modifier = Modifier.size(22.dp)
                    )
                    Text(
                        text = "PDF",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.6.sp
                        ),
                        color = palette.textTertiary
                    )
                }
            }
        }
    }
}

@Composable
private fun FilesEmptyState(
    onOpenPdf: () -> Unit
) {
    val palette = PdfAllTheme.colors
    val cardShape = RoundedCornerShape(20.dp)
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (!palette.isDark) {
                    Modifier.shadow(
                        elevation = 6.dp,
                        shape = cardShape,
                        ambientColor = Color(0xFF0F172A).copy(alpha = 0.05f),
                        spotColor = Color(0xFF0F172A).copy(alpha = 0.07f)
                    )
                } else {
                    Modifier
                }
            ),
        shape = cardShape,
        color = palette.surface,
        border = BorderStroke(1.dp, palette.hairline)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 40.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Surface(
                modifier = Modifier.size(64.dp),
                shape = RoundedCornerShape(18.dp),
                color = palette.primarySoft
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Outlined.PictureAsPdf,
                        contentDescription = null,
                        tint = palette.primaryAction,
                        modifier = Modifier.size(30.dp)
                    )
                }
            }
            Spacer(modifier = Modifier.height(18.dp))
            Text(
                text = "No documents yet",
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                color = palette.textPrimary,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "Open a PDF from your device to read, search, sign, or edit 100% offline.",
                style = MaterialTheme.typography.bodyMedium,
                color = palette.textSecondary,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(22.dp))
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = palette.primaryAction,
                modifier = Modifier.bounceClick(onClick = onOpenPdf)
            ) {
                Text(
                    text = "Open PDF",
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold
                    ),
                    color = palette.onPrimaryAction,
                    modifier = Modifier.padding(horizontal = 28.dp, vertical = 13.dp)
                )
            }
        }
    }
}

@Composable
private fun NoMatchesCard(
    onClearSearch: () -> Unit
) {
    val palette = PdfAllTheme.colors
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = palette.surface,
        border = BorderStroke(1.dp, palette.hairline)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = "No matching documents",
                style = MaterialTheme.typography.titleMedium,
                color = palette.textPrimary
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "Try a different filename or clear the search filter.",
                style = MaterialTheme.typography.bodyMedium,
                color = palette.textSecondary,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(8.dp))
            TextButton(onClick = onClearSearch) {
                Text(
                    text = "Clear search",
                    color = palette.primaryAction,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RecentDocumentActionsSheet(
    file: RecentFile,
    onDismiss: () -> Unit,
    onOpen: () -> Unit,
    onShare: () -> Unit,
    onRemove: () -> Unit
) {
    val palette = PdfAllTheme.colors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        containerColor = palette.surface,
        dragHandle = {
            BottomSheetDefaults.DragHandle(color = palette.textTertiary.copy(alpha = 0.45f))
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                PdfMiniDocumentBadge(size = 38.dp)
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = file.name,
                        style = MaterialTheme.typography.titleMedium,
                        color = palette.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${formatFileSize(file.sizeBytes)} • ${formatRelativeTime(file.lastAccessedAt)}",
                        style = MaterialTheme.typography.bodyMedium.withTabularNumbers(),
                        color = palette.textSecondary
                    )
                }
            }

            Spacer(modifier = Modifier.height(4.dp))

            InsetGroupedCard(cornerRadius = 18.dp) {
                SheetActionRow(
                    icon = Icons.Outlined.PictureAsPdf,
                    label = "Open",
                    onClick = onOpen
                )
                InsetDivider(startPadding = 52.dp)
                SheetActionRow(
                    icon = Icons.Outlined.Share,
                    label = "Share",
                    onClick = onShare
                )
                InsetDivider(startPadding = 52.dp)
                SheetActionRow(
                    icon = Icons.Outlined.DeleteOutline,
                    label = "Remove from Recents",
                    tint = palette.pdfRed,
                    onClick = onRemove
                )
            }

            Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                TextButton(onClick = onDismiss) {
                    Text("Cancel", color = palette.textSecondary)
                }
            }
        }
    }
}

@Composable
private fun SheetActionRow(
    icon: ImageVector,
    label: String,
    tint: Color = PdfAllTheme.colors.textPrimary,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(20.dp)
        )
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
            color = tint
        )
    }
}

private fun formatRelativeTime(
    timestampMs: Long,
    nowMs: Long = System.currentTimeMillis()
): String {
    if (timestampMs <= 0L) return "Recent"
    val diffMs = (nowMs - timestampMs).coerceAtLeast(0L)
    val minutes = diffMs / 60_000L
    val hours = diffMs / 3_600_000L
    val days = diffMs / 86_400_000L
    return when {
        minutes < 1L -> "Just now"
        minutes < 60L -> "${minutes}m ago"
        hours < 24L -> "${hours}h ago"
        days == 1L -> "Yesterday"
        days < 7L -> "${days}d ago"
        else -> SimpleDateFormat("d MMM", Locale.ENGLISH).format(Date(timestampMs))
    }
}
