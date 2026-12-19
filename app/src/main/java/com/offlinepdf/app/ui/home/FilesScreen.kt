package com.offlinepdf.app.ui.home

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.MergeType
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import androidx.hilt.navigation.compose.hiltViewModel
import com.offlinepdf.app.domain.model.RecentFile
import com.offlinepdf.app.ui.components.InsetDivider
import com.offlinepdf.app.ui.components.InsetGroupedCard
import com.offlinepdf.app.ui.components.LocalAppLockManager
import com.offlinepdf.app.ui.components.PdfMiniDocumentBadge
import com.offlinepdf.app.ui.components.PrimaryActionButton
import com.offlinepdf.app.ui.components.SectionMicroHeader
import com.offlinepdf.app.ui.components.bounceClick
import com.offlinepdf.app.ui.components.editorialTextFieldColors
import com.offlinepdf.app.ui.components.formatFileSize
import com.offlinepdf.app.ui.components.shareExportedUris
import com.offlinepdf.app.ui.components.takePersistableReadPermission
import com.offlinepdf.app.ui.theme.MotionSpecs
import com.offlinepdf.app.ui.theme.PdfAllTheme
import com.offlinepdf.app.ui.theme.withTabularNumbers

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FilesScreen(
    onOpenPdfViewer: (Uri) -> Unit,
    onNavigateToImagesToPdf: () -> Unit,
    onNavigateToMerge: () -> Unit,
    bottomBarPadding: PaddingValues = PaddingValues(0.dp),
    viewModel: HomeViewModel = hiltViewModel()
) {
    val context = LocalContext.current
    val appLockManager = LocalAppLockManager.current
    val palette = PdfAllTheme.colors
    val uiState by viewModel.uiState.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val isTopBarCollapsed by remember {
        derivedStateOf { scrollBehavior.state.collapsedFraction > 0.5f }
    }

    var isSearchExpanded by remember { mutableStateOf(false) }
    var activeRecentFileForSheet by remember { mutableStateOf<RecentFile?>(null) }
    var showQuickActionsSheet by remember { mutableStateOf(false) }

    val openPdfLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            takePersistableReadPermission(context, uri)
            onOpenPdfViewer(uri)
        }
    }

    LaunchedEffect(Unit) {
        viewModel.events.collect { event ->
            when (event) {
                is HomeEvent.OpenPdfViewer -> onOpenPdfViewer(event.uri)
                is HomeEvent.ShowMessage -> snackbarHostState.showSnackbar(event.message)
            }
        }
    }

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .padding(bottom = bottomBarPadding.calculateBottomPadding())
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = palette.background,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            Column {
                LargeTopAppBar(
                    title = {
                        Text(
                            text = "Files",
                            style = if (isTopBarCollapsed) {
                                MaterialTheme.typography.titleMedium
                            } else {
                                MaterialTheme.typography.headlineMedium
                            },
                            color = palette.textPrimary
                        )
                    },
                    actions = {
                        IconButton(
                            onClick = {
                                if (isSearchExpanded) {
                                    isSearchExpanded = false
                                    viewModel.updateSearchQuery("")
                                } else {
                                    isSearchExpanded = true
                                }
                            }
                        ) {
                            Icon(
                                imageVector = if (isSearchExpanded) {
                                    Icons.Outlined.Close
                                } else {
                                    Icons.Outlined.Search
                                },
                                contentDescription = if (isSearchExpanded) "Close search" else "Search files",
                                tint = palette.textPrimary
                            )
                        }
                        IconButton(
                            onClick = {
                                appLockManager?.suppressNextLockOnce()
                                openPdfLauncher.launch(arrayOf("application/pdf"))
                            }
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.FolderOpen,
                                contentDescription = "Open PDF",
                                tint = palette.textPrimary
                            )
                        }
                    },
                    scrollBehavior = scrollBehavior,
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = palette.background,
                        scrolledContainerColor = palette.background,
                        titleContentColor = palette.textPrimary,
                        actionIconContentColor = palette.textPrimary
                    )
                )
                HorizontalDivider(thickness = 0.5.dp, color = palette.hairline)
            }
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = { showQuickActionsSheet = true },
                shape = CircleShape,
                containerColor = palette.primaryAction,
                contentColor = palette.onPrimaryAction,
                elevation = FloatingActionButtonDefaults.elevation(
                    defaultElevation = 2.dp,
                    pressedElevation = 4.dp
                )
            ) {
                Icon(
                    imageVector = Icons.Outlined.Add,
                    contentDescription = "Quick Actions"
                )
            }
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(
                start = 20.dp,
                end = 20.dp,
                top = 16.dp,
                bottom = 92.dp
            ),
            verticalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            item(key = "search_and_quick_actions", contentType = "header") {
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
                            .padding(bottom = 12.dp),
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
                        shape = RoundedCornerShape(12.dp),
                        colors = editorialTextFieldColors()
                    )
                }

                // Compact monochrome quick strip (3 pills)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    QuickActionPill(
                        label = "Open PDF",
                        icon = Icons.Outlined.FolderOpen,
                        onClick = {
                            appLockManager?.suppressNextLockOnce()
                            openPdfLauncher.launch(arrayOf("application/pdf"))
                        },
                        modifier = Modifier.weight(1f)
                    )
                    QuickActionPill(
                        label = "JPG to PDF",
                        icon = Icons.Outlined.Image,
                        onClick = onNavigateToImagesToPdf,
                        modifier = Modifier.weight(1f)
                    )
                    QuickActionPill(
                        label = "Merge",
                        icon = Icons.AutoMirrored.Outlined.MergeType,
                        onClick = onNavigateToMerge,
                        modifier = Modifier.weight(1f)
                    )
                }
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
            } else if (uiState.filteredRecentFiles.isEmpty()) {
                item(key = "no_matches", contentType = "empty_state") {
                    InsetGroupedCard(
                        contentPadding = PaddingValues(horizontal = 24.dp, vertical = 32.dp)
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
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
                        }
                    }
                }
            } else {
                item(key = "recents_section", contentType = "recents_card") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            SectionMicroHeader(text = "Recents")
                            if (uiState.searchQuery.isBlank() && uiState.recentFiles.isNotEmpty()) {
                                Text(
                                    text = "Clear",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = palette.textSecondary,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable { viewModel.clearAllRecentFiles() }
                                        .padding(horizontal = 8.dp, vertical = 4.dp)
                                )
                            }
                        }

                        InsetGroupedCard {
                            val files = uiState.filteredRecentFiles
                            files.forEachIndexed { index, file ->
                                RecentDocumentRow(
                                    file = file,
                                    onClick = { viewModel.onRecentFileClicked(file) },
                                    onMoreClick = { activeRecentFileForSheet = file }
                                )
                                if (index < files.lastIndex) {
                                    InsetDivider(startPadding = 66.dp)
                                }
                            }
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
                shareExportedUris(
                    context = context,
                    uris = listOf(selectedFile.uriString.toUri()),
                    isImageOutput = false,
                    appLockManager = appLockManager
                )
            },
            onRemove = {
                activeRecentFileForSheet = null
                viewModel.removeRecentFile(selectedFile.id)
            }
        )
    }

    if (showQuickActionsSheet) {
        QuickActionSheet(
            onDismiss = { showQuickActionsSheet = false },
            onOpenPdf = {
                showQuickActionsSheet = false
                appLockManager?.suppressNextLockOnce()
                openPdfLauncher.launch(arrayOf("application/pdf"))
            },
            onImagesToPdf = {
                showQuickActionsSheet = false
                onNavigateToImagesToPdf()
            },
            onMergePdfs = {
                showQuickActionsSheet = false
                onNavigateToMerge()
            }
        )
    }
}

@Composable
private fun QuickActionPill(
    label: String,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = PdfAllTheme.colors
    val shape = RoundedCornerShape(12.dp)
    Surface(
        modifier = modifier
            .height(44.dp)
            .bounceClick(onClick = onClick),
        shape = shape,
        color = palette.surface,
        border = BorderStroke(0.5.dp, palette.hairline)
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = palette.textPrimary,
                modifier = Modifier.size(16.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontWeight = FontWeight.Medium,
                    fontSize = 13.sp
                ),
                color = palette.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun RecentDocumentRow(
    file: RecentFile,
    onClick: () -> Unit,
    onMoreClick: () -> Unit
) {
    val palette = PdfAllTheme.colors
    val subtitleParts = buildList {
        add(formatFileSize(file.sizeBytes))
        if (file.pageCount > 0) {
            add("${file.pageCount} ${if (file.pageCount == 1) "page" else "pages"}")
        }
        add(file.toolUsed)
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(start = 16.dp, end = 6.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        PdfMiniDocumentBadge(size = 38.dp)
        Spacer(modifier = Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = file.name,
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                color = palette.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = subtitleParts.joinToString(" • "),
                style = MaterialTheme.typography.bodyMedium.withTabularNumbers(),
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

@Composable
private fun FilesEmptyState(
    onOpenPdf: () -> Unit
) {
    val palette = PdfAllTheme.colors
    InsetGroupedCard(
        contentPadding = PaddingValues(horizontal = 24.dp, vertical = 36.dp)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally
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
                    imageVector = Icons.Outlined.Description,
                    contentDescription = null,
                    tint = palette.textPrimary,
                    modifier = Modifier.size(26.dp)
                )
            }
            Spacer(modifier = Modifier.height(16.dp))
            Text(
                text = "No documents yet",
                style = MaterialTheme.typography.titleMedium,
                color = palette.textPrimary,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "Open a PDF from your device to read or edit",
                style = MaterialTheme.typography.bodyMedium,
                color = palette.textSecondary,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(22.dp))
            PrimaryActionButton(
                text = "Open PDF",
                onClick = onOpenPdf,
                modifier = Modifier.width(180.dp)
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
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        containerColor = palette.surface,
        dragHandle = {
            BottomSheetDefaults.DragHandle(color = palette.textTertiary.copy(alpha = 0.5f))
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
                        text = "${formatFileSize(file.sizeBytes)} • ${file.toolUsed}",
                        style = MaterialTheme.typography.bodyMedium.withTabularNumbers(),
                        color = palette.textSecondary
                    )
                }
            }

            Spacer(modifier = Modifier.height(4.dp))

            InsetGroupedCard {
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun QuickActionSheet(
    onDismiss: () -> Unit,
    onOpenPdf: () -> Unit,
    onImagesToPdf: () -> Unit,
    onMergePdfs: () -> Unit
) {
    val palette = PdfAllTheme.colors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        containerColor = palette.surface,
        dragHandle = {
            BottomSheetDefaults.DragHandle(color = palette.textTertiary.copy(alpha = 0.5f))
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "Quick Action",
                style = MaterialTheme.typography.titleLarge,
                color = palette.textPrimary
            )
            InsetGroupedCard {
                SheetActionRow(
                    icon = Icons.Outlined.FolderOpen,
                    label = "Open PDF",
                    onClick = onOpenPdf
                )
                InsetDivider(startPadding = 52.dp)
                SheetActionRow(
                    icon = Icons.Outlined.Image,
                    label = "Images to PDF",
                    onClick = onImagesToPdf
                )
                InsetDivider(startPadding = 52.dp)
                SheetActionRow(
                    icon = Icons.AutoMirrored.Outlined.MergeType,
                    label = "Merge PDFs",
                    onClick = onMergePdfs
                )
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
