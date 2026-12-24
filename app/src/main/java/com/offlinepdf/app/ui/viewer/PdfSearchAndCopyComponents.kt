package com.offlinepdf.app.ui.viewer

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.offlinepdf.app.data.engine.PdfSearchMatch
import com.offlinepdf.app.ui.components.PrimaryActionButton
import com.offlinepdf.app.ui.theme.PdfAllTheme
import com.offlinepdf.app.ui.theme.withTabularNumbers

@Composable
internal fun FloatingViewerSearchBar(
    query: String,
    isSearching: Boolean,
    matchCount: Int,
    activeMatchIndex: Int,
    hasAnySearchableText: Boolean,
    onQueryChange: (String) -> Unit,
    onPreviousMatch: () -> Unit,
    onNextMatch: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = PdfAllTheme.colors
    val focusRequester = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        focusRequester.requestFocus()
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .height(52.dp),
        shape = RoundedCornerShape(16.dp),
        color = palette.surface.copy(alpha = 0.96f),
        border = BorderStroke(0.5.dp, palette.hairline)
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(
                imageVector = Icons.Outlined.Search,
                contentDescription = null,
                tint = palette.textSecondary,
                modifier = Modifier
                    .padding(start = 4.dp)
                    .size(18.dp)
            )

            Box(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 4.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                if (query.isEmpty()) {
                    Text(
                        text = "Search in PDF…",
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.textTertiary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                BasicTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(
                        color = palette.textPrimary
                    ),
                    cursorBrush = SolidColor(palette.pdfRed),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(
                        onSearch = {
                            if (matchCount > 0) onNextMatch()
                        }
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(focusRequester)
                )
            }

            if (isSearching) {
                CircularProgressIndicator(
                    color = palette.pdfRed,
                    strokeWidth = 2.dp,
                    modifier = Modifier
                        .padding(horizontal = 4.dp)
                        .size(16.dp)
                )
            } else if (query.isNotBlank()) {
                val statusLabel = when {
                    matchCount > 0 -> "${activeMatchIndex + 1} / $matchCount"
                    !hasAnySearchableText -> "No searchable text"
                    else -> "No matches"
                }
                Text(
                    text = statusLabel,
                    style = MaterialTheme.typography.labelSmall.withTabularNumbers(),
                    color = if (matchCount > 0) palette.textSecondary else palette.pdfRed,
                    maxLines = 1,
                    modifier = Modifier.padding(horizontal = 4.dp)
                )
            }

            IconButton(
                onClick = onPreviousMatch,
                enabled = matchCount > 0,
                modifier = Modifier.size(34.dp)
            ) {
                Icon(
                    imageVector = Icons.Outlined.KeyboardArrowUp,
                    contentDescription = "Previous match",
                    tint = if (matchCount > 0) palette.textPrimary else palette.textTertiary,
                    modifier = Modifier.size(20.dp)
                )
            }

            IconButton(
                onClick = onNextMatch,
                enabled = matchCount > 0,
                modifier = Modifier.size(34.dp)
            ) {
                Icon(
                    imageVector = Icons.Outlined.KeyboardArrowDown,
                    contentDescription = "Next match",
                    tint = if (matchCount > 0) palette.textPrimary else palette.textTertiary,
                    modifier = Modifier.size(20.dp)
                )
            }

            IconButton(
                onClick = onClose,
                modifier = Modifier.size(34.dp)
            ) {
                Icon(
                    imageVector = Icons.Outlined.Close,
                    contentDescription = "Close search",
                    tint = palette.textSecondary,
                    modifier = Modifier.size(19.dp)
                )
            }
        }
    }
}

private val SearchActiveFillColor = Color(0xFFFF9500).copy(alpha = 0.44f)
private val SearchInactiveFillColor = Color(0xFFFFEB3B).copy(alpha = 0.36f)
private val SearchActiveStrokeColor = Color(0xFFFF6D00).copy(alpha = 0.9f)

@Composable
internal fun PageSearchHighlightOverlay(
    pageMatches: List<PdfSearchMatch>,
    activeMatch: PdfSearchMatch?,
    modifier: Modifier = Modifier
) {
    if (pageMatches.isEmpty()) return

    val density = LocalDensity.current
    val cornerRadius = remember(density) {
        with(density) { CornerRadius(2.dp.toPx(), 2.dp.toPx()) }
    }
    val activeStroke = remember(density) {
        with(density) { Stroke(width = 1.2.dp.toPx()) }
    }

    Canvas(modifier = modifier.fillMaxSize()) {
        pageMatches.forEach { match ->
            val isActive = activeMatch != null &&
                match.pageIndex == activeMatch.pageIndex &&
                match.matchIndexOnPage == activeMatch.matchIndexOnPage

            val fillColor = if (isActive) SearchActiveFillColor else SearchInactiveFillColor

            match.rects.forEach { rect ->
                val left = rect.left * size.width
                val top = rect.top * size.height
                val width = ((rect.right - rect.left) * size.width).coerceAtLeast(2f)
                val height = ((rect.bottom - rect.top) * size.height).coerceAtLeast(2f)

                drawRoundRect(
                    color = fillColor,
                    topLeft = Offset(left, top),
                    size = Size(width, height),
                    cornerRadius = cornerRadius
                )
                if (isActive) {
                    drawRoundRect(
                        color = SearchActiveStrokeColor,
                        topLeft = Offset(left, top),
                        size = Size(width, height),
                        cornerRadius = cornerRadius,
                        style = activeStroke
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ExtractPageTextSheet(
    pageIndex: Int,
    isExtracting: Boolean,
    extractedText: String,
    autoClearClipboardEnabled: Boolean,
    onCopyFullPage: () -> Unit,
    onDismiss: () -> Unit
) {
    val palette = PdfAllTheme.colors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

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
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "Page ${pageIndex + 1} Text",
                    style = MaterialTheme.typography.titleLarge,
                    color = palette.textPrimary
                )
                if (autoClearClipboardEnabled) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = palette.elevatedSurface,
                        border = BorderStroke(0.5.dp, palette.hairline)
                    ) {
                        Text(
                            text = "Auto-clears clipboard in 45s",
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.textSecondary,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }
            }

            when {
                isExtracting -> {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(140.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(color = palette.pdfRed)
                    }
                }

                extractedText.isBlank() -> {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = palette.elevatedSurface,
                        border = BorderStroke(0.5.dp, palette.hairline),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "This page appears to be a scanned image with no selectable text.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = palette.textSecondary,
                            modifier = Modifier.padding(16.dp)
                        )
                    }
                }

                else -> {
                    Text(
                        text = "Long-press and drag to select specific words, or copy the full page below.",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textSecondary
                    )

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 120.dp, max = 340.dp)
                            .background(palette.elevatedSurface, RoundedCornerShape(12.dp))
                            .border(0.5.dp, palette.hairline, RoundedCornerShape(12.dp))
                            .padding(14.dp)
                            .verticalScroll(rememberScrollState())
                    ) {
                        SelectionContainer {
                            Text(
                                text = extractedText,
                                style = MaterialTheme.typography.bodyMedium,
                                color = palette.textPrimary
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(4.dp))

                    PrimaryActionButton(
                        text = "Copy Full Page",
                        onClick = onCopyFullPage
                    )
                }
            }
        }
    }
}
