package com.offlinepdf.app.ui.home

import android.net.Uri
import android.widget.ImageView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.offlinepdf.app.R
import com.offlinepdf.app.domain.model.RecentFile
import com.offlinepdf.app.ui.components.AmoledFlatRow
import com.offlinepdf.app.ui.components.AmoledInlineSearchBar
import com.offlinepdf.app.ui.components.AmoledSectionHeader
import com.offlinepdf.app.ui.components.LocalAppLockManager
import com.offlinepdf.app.ui.components.PdfMiniDocumentBadge
import com.offlinepdf.app.ui.components.formatFileSize
import com.offlinepdf.app.ui.components.shareExportedUris
import com.offlinepdf.app.ui.components.takePersistableReadPermission
import com.offlinepdf.app.ui.theme.AmoledAccent
import com.offlinepdf.app.ui.theme.AmoledAccentPill
import com.offlinepdf.app.ui.theme.AmoledBackground
import com.offlinepdf.app.ui.theme.AmoledBadgeFill
import com.offlinepdf.app.ui.theme.AmoledSheetSurface
import com.offlinepdf.app.ui.theme.AmoledTextPrimary
import com.offlinepdf.app.ui.theme.AmoledTextSecondary
import com.offlinepdf.app.ui.theme.LaunchEntranceController
import com.offlinepdf.app.ui.theme.OmniMotion
import com.offlinepdf.app.ui.theme.PdfAllTheme
import com.offlinepdf.app.ui.theme.rememberOmniMotionPolicy
import com.offlinepdf.app.ui.theme.withTabularNumbers
import kotlinx.coroutines.launch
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
    val isDark = palette.isDark
    val bgColor = if (isDark) AmoledBackground else palette.background
    val primaryText = if (isDark) AmoledTextPrimary else palette.textPrimary
    val secondaryText = if (isDark) AmoledTextSecondary else palette.textSecondary
    val accent = if (isDark) AmoledAccent else palette.primaryAction
    val sheetBg = if (isDark) AmoledSheetSurface else palette.surface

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
    val displayFiles = if (isSearching) uiState.filteredRecentFiles else uiState.recentFiles
    val countSubtitle = remember(uiState.recentFiles.size) {
        when (val n = uiState.recentFiles.size) {
            0 -> "100% offline workspace"
            1 -> "1 recent file • Offline"
            else -> "$n recent files • Offline"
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
        containerColor = bgColor,
        snackbarHost = {
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier.padding(bottom = bottomBarPadding.calculateBottomPadding())
            )
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = {
                    appLockManager?.suppressNextLockOnce()
                    openPdfLauncher.launch(arrayOf("application/pdf"))
                },
                containerColor = if (isDark) AmoledAccentPill else palette.primaryAction,
                contentColor = if (isDark) AmoledAccent else palette.onPrimaryAction,
                elevation = FloatingActionButtonDefaults.elevation(
                    defaultElevation = 0.dp,
                    pressedElevation = 0.dp
                ),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.padding(bottom = bottomBarPadding.calculateBottomPadding())
            ) {
                Icon(
                    imageVector = Icons.Outlined.Add,
                    contentDescription = "Open PDF file",
                    modifier = Modifier.size(24.dp)
                )
            }
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = innerPadding.calculateTopPadding())
                .statusBarsPadding(),
            contentPadding = PaddingValues(
                top = 12.dp,
                bottom = bottomBarPadding.calculateBottomPadding() + 92.dp
            )
        ) {
            // Flat brand header: circular OmniPDF icon + bold title + count subtitle + minimal icons
            item(key = "home_header", contentType = "header") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 20.dp, end = 8.dp, top = 8.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f)
                    ) {
                        AndroidView(
                            factory = { ctx ->
                                ImageView(ctx).apply {
                                    setImageResource(R.mipmap.ic_launcher_round)
                                    scaleType = ImageView.ScaleType.CENTER_CROP
                                }
                            },
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                        )
                        Spacer(modifier = Modifier.width(14.dp))
                        Column {
                            Text(
                                text = "OmniPDF",
                                fontSize = 22.sp,
                                lineHeight = 26.sp,
                                fontWeight = FontWeight.Bold,
                                color = primaryText
                            )
                            Text(
                                text = countSubtitle,
                                fontSize = 13.sp,
                                lineHeight = 16.sp,
                                color = secondaryText
                            )
                        }
                    }

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(
                            onClick = {
                                appLockManager?.suppressNextLockOnce()
                                openPdfLauncher.launch(arrayOf("application/pdf"))
                            },
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.FolderOpen,
                                contentDescription = "Pick PDF file",
                                tint = primaryText,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                        IconButton(
                            onClick = onNavigateToSettings,
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Settings,
                                contentDescription = "Settings",
                                tint = primaryText,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }
                }
            }

            // Borderless inline search bar directly on #000000
            item(key = "home_search", contentType = "search") {
                AmoledInlineSearchBar(
                    query = uiState.searchQuery,
                    onQueryChange = viewModel::updateSearchQuery,
                    placeholder = "Search files..."
                )
            }

            if (uiState.recentFiles.isEmpty()) {
                item(key = "empty_state", contentType = "empty_state") {
                    FilesEmptyState(
                        onOpenPdf = {
                            appLockManager?.suppressNextLockOnce()
                            openPdfLauncher.launch(arrayOf("application/pdf"))
                        }
                    )
                }
            } else if (isSearching && displayFiles.isEmpty()) {
                item(key = "no_matches", contentType = "empty_state") {
                    NoMatchesFlatState(
                        query = uiState.searchQuery,
                        onClearSearch = { viewModel.updateSearchQuery("") }
                    )
                }
            } else {
                item(key = "section_recent", contentType = "section_header") {
                    AmoledSectionHeader(
                        title = if (isSearching) "Matching Files" else "Recent Files",
                        trailing = if (!isSearching) {
                            {
                                TextButton(onClick = { showClearRecentsConfirm = true }) {
                                    Text(
                                        text = "Clear",
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = accent
                                    )
                                }
                            }
                        } else {
                            null
                        }
                    )
                }

                items(
                    items = displayFiles,
                    key = { it.id },
                    contentType = { "recent_flat_row" }
                ) { file ->
                    val metaText = remember(file.sizeBytes, file.pageCount, file.lastAccessedAt) {
                        buildList {
                            add(formatFileSize(file.sizeBytes))
                            if (file.pageCount > 0) {
                                add("${file.pageCount} ${if (file.pageCount == 1) "page" else "pages"}")
                            }
                            add(formatRelativeTime(file.lastAccessedAt))
                        }.joinToString(" • ")
                    }

                    AmoledFlatRow(
                        title = file.name,
                        subtitle = metaText,
                        maxTitleLines = 2,
                        maxSubtitleLines = 1,
                        titleFontWeight = FontWeight.Medium,
                        leadingContent = {
                            DocumentCoverThumbnail(
                                file = file,
                                thumbnailVersion = uiState.thumbnailVersion,
                                viewModel = viewModel,
                                cornerRadius = 6.dp,
                                modifier = Modifier
                                    .width(38.dp)
                                    .aspectRatio(0.75f)
                            )
                        },
                        trailing = {
                            IconButton(
                                onClick = { handleMoreClick(file) },
                                modifier = Modifier.size(48.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.MoreVert,
                                    contentDescription = "Document options for ${file.name}",
                                    tint = secondaryText,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        },
                        onClick = { handleOpenFile(file) }
                    )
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
            containerColor = sheetBg,
            titleContentColor = primaryText,
            textContentColor = secondaryText,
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
                        color = secondaryText
                    )
                }
            }
        )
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
    val isDark = palette.isDark
    val thumbnail = remember(file.uriString, thumbnailVersion) {
        viewModel.getThumbnail(file.uriString)
    }

    LaunchedEffect(file.uriString, thumbnail, thumbnailVersion) {
        if (thumbnail == null) {
            viewModel.requestThumbnail(file)
        }
    }

    Box(
        modifier = modifier
            .clip(RoundedCornerShape(cornerRadius))
            .background(
                when {
                    thumbnail != null -> Color.White
                    isDark -> AmoledBadgeFill
                    else -> palette.elevatedSurface
                }
            ),
        contentAlignment = Alignment.Center
    ) {
        if (thumbnail != null && !thumbnail.isRecycled) {
            Image(
                bitmap = thumbnail.asImageBitmap(),
                contentDescription = file.name,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Icon(
                imageVector = Icons.Outlined.Description,
                contentDescription = null,
                tint = if (isDark) AmoledTextSecondary else palette.textTertiary,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

@Composable
private fun FilesEmptyState(
    onOpenPdf: () -> Unit
) {
    val palette = PdfAllTheme.colors
    val isDark = palette.isDark
    val primaryText = if (isDark) AmoledTextPrimary else palette.textPrimary
    val secondaryText = if (isDark) AmoledTextSecondary else palette.textSecondary
    val pillBg = if (isDark) AmoledAccentPill else palette.primaryAction
    val pillFg = if (isDark) AmoledAccent else palette.onPrimaryAction

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 32.dp, vertical = 72.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(
            imageVector = Icons.Outlined.PictureAsPdf,
            contentDescription = null,
            tint = secondaryText,
            modifier = Modifier.size(40.dp)
        )
        Spacer(modifier = Modifier.height(16.dp))
        Text(
            text = "No documents yet",
            fontSize = 18.sp,
            fontWeight = FontWeight.SemiBold,
            color = primaryText,
            textAlign = TextAlign.Center
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = "Open a PDF from your device to read, search, sign, or edit 100% offline.",
            fontSize = 13.sp,
            lineHeight = 19.sp,
            color = secondaryText,
            textAlign = TextAlign.Center
        )
        Spacer(modifier = Modifier.height(22.dp))
        Surface(
            shape = RoundedCornerShape(999.dp),
            color = pillBg,
            modifier = Modifier.clickable(onClick = onOpenPdf)
        ) {
            Text(
                text = "Open PDF",
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = pillFg,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp)
            )
        }
    }
}

@Composable
private fun NoMatchesFlatState(
    query: String,
    onClearSearch: () -> Unit
) {
    val palette = PdfAllTheme.colors
    val primaryText = if (palette.isDark) AmoledTextPrimary else palette.textPrimary
    val secondaryText = if (palette.isDark) AmoledTextSecondary else palette.textSecondary
    val accent = if (palette.isDark) AmoledAccent else palette.primaryAction

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 32.dp, vertical = 56.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = "No matching documents",
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
            color = primaryText
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = "No recent files match \"$query\".",
            fontSize = 13.sp,
            color = secondaryText,
            textAlign = TextAlign.Center
        )
        Spacer(modifier = Modifier.height(10.dp))
        TextButton(onClick = onClearSearch) {
            Text(
                text = "Clear search",
                color = accent,
                fontWeight = FontWeight.SemiBold
            )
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
    val isDark = palette.isDark
    val sheetBg = if (isDark) AmoledSheetSurface else palette.surface
    val primaryText = if (isDark) AmoledTextPrimary else palette.textPrimary
    val secondaryText = if (isDark) AmoledTextSecondary else palette.textSecondary
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        containerColor = sheetBg,
        dragHandle = {
            BottomSheetDefaults.DragHandle(color = secondaryText.copy(alpha = 0.4f))
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(bottom = 16.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                PdfMiniDocumentBadge(size = 38.dp)
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = file.name,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = primaryText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${formatFileSize(file.sizeBytes)} • ${formatRelativeTime(file.lastAccessedAt)}",
                        style = MaterialTheme.typography.bodySmall.withTabularNumbers(),
                        color = secondaryText
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            AmoledFlatRow(
                icon = Icons.Outlined.PictureAsPdf,
                title = "Open",
                onClick = onOpen
            )
            AmoledFlatRow(
                icon = Icons.Outlined.Share,
                title = "Share",
                onClick = onShare
            )
            AmoledFlatRow(
                icon = Icons.Outlined.DeleteOutline,
                title = "Remove from Recents",
                iconTint = palette.pdfRed,
                onClick = onRemove
            )
        }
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
