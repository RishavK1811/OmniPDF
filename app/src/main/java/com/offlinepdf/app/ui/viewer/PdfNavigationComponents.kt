package com.offlinepdf.app.ui.viewer

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Bookmark
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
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
import androidx.compose.material3.SecondaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRowDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.offlinepdf.app.data.engine.PdfOutlineNode
import com.offlinepdf.app.data.local.BookmarkEntity
import com.offlinepdf.app.ui.components.editorialTextFieldColors
import com.offlinepdf.app.ui.theme.PdfAllTheme
import com.offlinepdf.app.ui.theme.withTabularNumbers

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ContentsAndBookmarksSheet(
    activeTab: Int,
    outlineNodes: List<PdfOutlineNode>,
    isLoadingOutline: Boolean,
    bookmarks: List<BookmarkEntity>,
    onSelectTab: (Int) -> Unit,
    onSelectPage: (Int) -> Unit,
    onRenameBookmark: (id: Long, newLabel: String) -> Unit,
    onDeleteBookmark: (id: Long) -> Unit,
    onDismiss: () -> Unit
) {
    val palette = PdfAllTheme.colors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var editingBookmark by remember { mutableStateOf<BookmarkEntity?>(null) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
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
                .padding(bottom = 16.dp)
        ) {
            Text(
                text = "Contents & Bookmarks",
                style = MaterialTheme.typography.titleLarge,
                color = palette.textPrimary,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp)
            )

            Spacer(modifier = Modifier.height(8.dp))

            SecondaryTabRow(
                selectedTabIndex = activeTab.coerceIn(0, 1),
                containerColor = palette.surface,
                contentColor = palette.textPrimary,
                indicator = {
                    TabRowDefaults.SecondaryIndicator(
                        modifier = Modifier.tabIndicatorOffset(activeTab.coerceIn(0, 1)),
                        color = palette.pdfRed
                    )
                },
                divider = { HorizontalDivider(thickness = 0.5.dp, color = palette.hairline) }
            ) {
                val chaptersLabel = if (outlineNodes.isNotEmpty()) {
                    "Chapters (${outlineNodes.size})"
                } else {
                    "Chapters"
                }
                val bookmarksLabel = if (bookmarks.isNotEmpty()) {
                    "Bookmarks (${bookmarks.size})"
                } else {
                    "Bookmarks"
                }

                Tab(
                    selected = activeTab == 0,
                    onClick = { onSelectTab(0) },
                    text = {
                        Text(
                            text = chaptersLabel,
                            style = MaterialTheme.typography.labelLarge,
                            color = if (activeTab == 0) palette.textPrimary else palette.textSecondary
                        )
                    }
                )
                Tab(
                    selected = activeTab == 1,
                    onClick = { onSelectTab(1) },
                    text = {
                        Text(
                            text = bookmarksLabel,
                            style = MaterialTheme.typography.labelLarge,
                            color = if (activeTab == 1) palette.textPrimary else palette.textSecondary
                        )
                    }
                )
            }

            when (activeTab) {
                0 -> {
                    when {
                        isLoadingOutline -> {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(180.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                CircularProgressIndicator(color = palette.pdfRed)
                            }
                        }

                        outlineNodes.isEmpty() -> {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 24.dp, vertical = 40.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "This PDF has no embedded table of contents",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = palette.textSecondary
                                )
                            }
                        }

                        else -> {
                            LazyColumn(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 160.dp, max = 420.dp),
                                contentPadding = PaddingValues(vertical = 8.dp)
                            ) {
                                itemsIndexed(
                                    items = outlineNodes,
                                    key = { index, node -> "${node.pageIndex}_${node.depth}_$index" },
                                    contentType = { _, _ -> "outline_node" }
                                ) { _, node ->
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable {
                                                onSelectPage(node.pageIndex)
                                                onDismiss()
                                            }
                                            .padding(
                                                start = (20 + node.depth.coerceIn(0, 6) * 16).dp,
                                                end = 20.dp,
                                                top = 12.dp,
                                                bottom = 12.dp
                                            ),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                                    ) {
                                        Text(
                                            text = node.title,
                                            style = MaterialTheme.typography.bodyMedium.copy(
                                                fontWeight = if (node.depth == 0) FontWeight.SemiBold else FontWeight.Normal
                                            ),
                                            color = palette.textPrimary,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f)
                                        )
                                        Surface(
                                            shape = RoundedCornerShape(8.dp),
                                            color = palette.elevatedSurface,
                                            border = BorderStroke(0.5.dp, palette.hairline)
                                        ) {
                                            Text(
                                                text = "${node.pageIndex + 1}",
                                                style = MaterialTheme.typography.labelMedium.withTabularNumbers(),
                                                color = palette.textSecondary,
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                            )
                                        }
                                    }
                                    HorizontalDivider(
                                        thickness = 0.5.dp,
                                        color = palette.hairline,
                                        modifier = Modifier.padding(start = 20.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                else -> {
                    if (bookmarks.isEmpty()) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 24.dp, vertical = 40.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "No bookmarks saved for this document yet.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = palette.textSecondary
                            )
                        }
                    } else {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 160.dp, max = 420.dp),
                            contentPadding = PaddingValues(vertical = 8.dp)
                        ) {
                            items(
                                items = bookmarks,
                                key = { it.id },
                                contentType = { "bookmark" }
                            ) { bookmark ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            onSelectPage(bookmark.pageIndex)
                                            onDismiss()
                                        }
                                        .padding(horizontal = 20.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Bookmark,
                                        contentDescription = null,
                                        tint = palette.pdfRed,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = bookmark.label,
                                            style = MaterialTheme.typography.bodyMedium.copy(
                                                fontWeight = FontWeight.Medium
                                            ),
                                            color = palette.textPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = "Page ${bookmark.pageIndex + 1}",
                                            style = MaterialTheme.typography.labelSmall.withTabularNumbers(),
                                            color = palette.textSecondary
                                        )
                                    }
                                    IconButton(
                                        onClick = { editingBookmark = bookmark },
                                        modifier = Modifier.size(34.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Outlined.Edit,
                                            contentDescription = "Rename bookmark",
                                            tint = palette.textSecondary,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                    IconButton(
                                        onClick = { onDeleteBookmark(bookmark.id) },
                                        modifier = Modifier.size(34.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Outlined.DeleteOutline,
                                            contentDescription = "Delete bookmark",
                                            tint = palette.textSecondary,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                                HorizontalDivider(
                                    thickness = 0.5.dp,
                                    color = palette.hairline,
                                    modifier = Modifier.padding(start = 48.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    editingBookmark?.let { target ->
        RenameBookmarkDialog(
            initialLabel = target.label,
            onConfirm = { newLabel ->
                onRenameBookmark(target.id, newLabel)
                editingBookmark = null
            },
            onDismiss = { editingBookmark = null }
        )
    }
}

@Composable
private fun RenameBookmarkDialog(
    initialLabel: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val palette = PdfAllTheme.colors
    var label by remember(initialLabel) { mutableStateOf(initialLabel) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = palette.surface,
        title = { Text("Rename Bookmark", color = palette.textPrimary) },
        text = {
            OutlinedTextField(
                value = label,
                onValueChange = { label = it },
                singleLine = true,
                label = { Text("Bookmark label") },
                colors = editorialTextFieldColors(),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(label) },
                enabled = label.isNotBlank()
            ) {
                Text(
                    text = "Save",
                    color = if (label.isNotBlank()) palette.pdfRed else palette.textTertiary,
                    fontWeight = FontWeight.SemiBold
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = palette.textSecondary)
            }
        }
    )
}

@Composable
internal fun GoToPageDialog(
    currentPage: Int,
    pageCount: Int,
    onJumpToPage: (Int) -> Unit,
    onDismiss: () -> Unit
) {
    val palette = PdfAllTheme.colors
    var input by remember { mutableStateOf((currentPage + 1).toString()) }
    val focusRequester = remember { FocusRequester() }
    val parsedPage = input.trim().toIntOrNull()
    val isValid = parsedPage != null && parsedPage in 1..pageCount

    LaunchedEffect(Unit) {
        focusRequester.requestFocus()
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = palette.surface,
        title = { Text("Go to Page", color = palette.textPrimary) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = input,
                    onValueChange = { next ->
                        if (next.length <= 6 && next.all { it.isDigit() }) {
                            input = next
                        }
                    },
                    singleLine = true,
                    label = { Text("Page (1–$pageCount)") },
                    isError = input.isNotEmpty() && !isValid,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Number,
                        imeAction = ImeAction.Go
                    ),
                    keyboardActions = KeyboardActions(
                        onGo = {
                            if (parsedPage != null && parsedPage in 1..pageCount) {
                                onJumpToPage(parsedPage - 1)
                                onDismiss()
                            }
                        }
                    ),
                    colors = editorialTextFieldColors(),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(focusRequester)
                )
                if (input.isNotEmpty() && !isValid) {
                    Text(
                        text = "Enter a page between 1 and $pageCount",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.pdfRed
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    if (parsedPage != null) {
                        onJumpToPage(parsedPage - 1)
                        onDismiss()
                    }
                },
                enabled = isValid
            ) {
                Text(
                    text = "Go",
                    color = if (isValid) palette.pdfRed else palette.textTertiary,
                    fontWeight = FontWeight.SemiBold
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = palette.textSecondary)
            }
        }
    )
}
