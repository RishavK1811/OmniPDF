package com.offlinepdf.app.ui.tools

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.BrandingWatermark
import androidx.compose.material.icons.automirrored.outlined.ManageSearch
import androidx.compose.material.icons.automirrored.outlined.MergeType
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.CleaningServices
import androidx.compose.material.icons.outlined.Compress
import androidx.compose.material.icons.outlined.ContentCut
import androidx.compose.material.icons.outlined.Crop
import androidx.compose.material.icons.outlined.DocumentScanner
import androidx.compose.material.icons.outlined.Draw
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.offlinepdf.app.ui.components.InsetDivider
import com.offlinepdf.app.ui.components.InsetGroupedCard
import com.offlinepdf.app.ui.components.LocalAppLockManager
import com.offlinepdf.app.ui.components.SectionMicroHeader
import com.offlinepdf.app.ui.components.takePersistableReadPermission
import com.offlinepdf.app.ui.theme.PdfAllTheme
import com.offlinepdf.app.ui.tools.security.SecurityToolMode

private data class ToolDirectoryRowItem(
    val title: String,
    val subtitle: String,
    val icon: ImageVector,
    val onClick: () -> Unit
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ToolsScreen(
    onNavigateToImagesToPdf: () -> Unit,
    onNavigateToPdfToImages: () -> Unit,
    onNavigateToMerge: () -> Unit,
    onNavigateToSplit: () -> Unit,
    onNavigateToOrganize: () -> Unit,
    onNavigateToCompress: () -> Unit,
    onNavigateToWatermark: () -> Unit,
    onNavigateToSecurity: (SecurityToolMode) -> Unit,
    onOpenPdfForRedaction: (Uri) -> Unit,
    onOpenPdfForSigning: (Uri) -> Unit,
    onNavigateToMetadataInspector: () -> Unit,
    onNavigateToScanner: () -> Unit,
    onNavigateToMarginCrop: () -> Unit,
    bottomBarPadding: PaddingValues = PaddingValues(0.dp)
) {
    val palette = PdfAllTheme.colors
    val context = LocalContext.current
    val appLockManager = LocalAppLockManager.current
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val isTopBarCollapsed by remember {
        derivedStateOf { scrollBehavior.state.collapsedFraction > 0.5f }
    }

    val redactPdfPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            takePersistableReadPermission(context, uri)
            onOpenPdfForRedaction(uri)
        }
    }

    val signPdfPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            takePersistableReadPermission(context, uri)
            onOpenPdfForSigning(uri)
        }
    }

    val sections = listOf(
        "Convert" to listOf(
            ToolDirectoryRowItem(
                title = "Scan Document",
                subtitle = "Offline camera scanner with perspective crop & filters",
                icon = Icons.Outlined.DocumentScanner,
                onClick = onNavigateToScanner
            ),
            ToolDirectoryRowItem(
                title = "Images to PDF",
                subtitle = "Combine photos into a PDF",
                icon = Icons.Outlined.Image,
                onClick = onNavigateToImagesToPdf
            ),
            ToolDirectoryRowItem(
                title = "PDF to Images",
                subtitle = "Export pages as JPG or PNG",
                icon = Icons.Outlined.PhotoLibrary,
                onClick = onNavigateToPdfToImages
            )
        ),
        "Organize" to listOf(
            ToolDirectoryRowItem(
                title = "Merge PDFs",
                subtitle = "Combine multiple files in order",
                icon = Icons.AutoMirrored.Outlined.MergeType,
                onClick = onNavigateToMerge
            ),
            ToolDirectoryRowItem(
                title = "Split PDF",
                subtitle = "Extract ranges or every N pages",
                icon = Icons.Outlined.ContentCut,
                onClick = onNavigateToSplit
            ),
            ToolDirectoryRowItem(
                title = "Organize Pages",
                subtitle = "Reorder, rotate, or delete pages",
                icon = Icons.Outlined.GridView,
                onClick = onNavigateToOrganize
            )
        ),
        "Optimize & Edit" to listOf(
            ToolDirectoryRowItem(
                title = "Compress PDF",
                subtitle = "Shrink size with quality presets",
                icon = Icons.Outlined.Compress,
                onClick = onNavigateToCompress
            ),
            ToolDirectoryRowItem(
                title = "Auto-Crop Margins",
                subtitle = "Trim blank borders without losing text sharpness",
                icon = Icons.Outlined.Crop,
                onClick = onNavigateToMarginCrop
            ),
            ToolDirectoryRowItem(
                title = "Watermark & Page Numbers",
                subtitle = "Stamp custom text or numbering",
                icon = Icons.AutoMirrored.Outlined.BrandingWatermark,
                onClick = onNavigateToWatermark
            ),
            ToolDirectoryRowItem(
                title = "Sign PDF",
                subtitle = "Save signatures & stamp PDFs on device",
                icon = Icons.Outlined.Draw,
                onClick = {
                    appLockManager?.suppressNextLockOnce()
                    signPdfPicker.launch(arrayOf("application/pdf"))
                }
            )
        ),
        "Security" to listOf(
            ToolDirectoryRowItem(
                title = "Lock PDF (AES-256)",
                subtitle = "Protect with password encryption",
                icon = Icons.Outlined.Lock,
                onClick = { onNavigateToSecurity(SecurityToolMode.LOCK) }
            ),
            ToolDirectoryRowItem(
                title = "Unlock PDF",
                subtitle = "Remove password protection",
                icon = Icons.Outlined.LockOpen,
                onClick = { onNavigateToSecurity(SecurityToolMode.UNLOCK) }
            ),
            ToolDirectoryRowItem(
                title = "Clean Metadata",
                subtitle = "Strip author and hidden XMP",
                icon = Icons.Outlined.CleaningServices,
                onClick = { onNavigateToSecurity(SecurityToolMode.CLEAN_METADATA) }
            ),
            ToolDirectoryRowItem(
                title = "Metadata Inspector",
                subtitle = "Inspect & wipe hidden info without flattening",
                icon = Icons.AutoMirrored.Outlined.ManageSearch,
                onClick = onNavigateToMetadataInspector
            ),
            ToolDirectoryRowItem(
                title = "Redact PDF",
                subtitle = "Permanently black out & flatten sensitive info",
                icon = Icons.Outlined.VisibilityOff,
                onClick = {
                    appLockManager?.suppressNextLockOnce()
                    redactPdfPicker.launch(arrayOf("application/pdf"))
                }
            )
        )
    )

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .padding(bottom = bottomBarPadding.calculateBottomPadding())
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = palette.background,
        topBar = {
            Column {
                LargeTopAppBar(
                    title = {
                        Text(
                            text = "Tools",
                            style = if (isTopBarCollapsed) {
                                MaterialTheme.typography.titleMedium
                            } else {
                                MaterialTheme.typography.headlineMedium
                            },
                            color = palette.textPrimary
                        )
                    },
                    scrollBehavior = scrollBehavior,
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = palette.background,
                        scrolledContainerColor = palette.background,
                        titleContentColor = palette.textPrimary
                    )
                )
                HorizontalDivider(thickness = 0.5.dp, color = palette.hairline)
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
                top = 18.dp,
                bottom = 28.dp
            ),
            verticalArrangement = Arrangement.spacedBy(22.dp)
        ) {
            sections.forEach { (sectionTitle, items) ->
                item(key = sectionTitle, contentType = "tool_section") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        SectionMicroHeader(text = sectionTitle)
                        InsetGroupedCard {
                            items.forEachIndexed { index, item ->
                                ToolDirectoryRow(item = item)
                                if (index < items.lastIndex) {
                                    InsetDivider(startPadding = 66.dp)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ToolDirectoryRow(item: ToolDirectoryRowItem) {
    val palette = PdfAllTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = item.onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(palette.elevatedSurface)
                .border(0.5.dp, palette.hairline, RoundedCornerShape(10.dp)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = item.icon,
                contentDescription = null,
                tint = palette.textPrimary,
                modifier = Modifier.size(20.dp)
            )
        }
        Spacer(modifier = Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.title,
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                color = palette.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = item.subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = palette.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        Icon(
            imageVector = Icons.Outlined.ChevronRight,
            contentDescription = null,
            tint = palette.textTertiary,
            modifier = Modifier.size(18.dp)
        )
    }
}
