package com.offlinepdf.app.ui.tools

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.BrandingWatermark
import androidx.compose.material.icons.automirrored.outlined.ManageSearch
import androidx.compose.material.icons.automirrored.outlined.MergeType
import androidx.compose.material.icons.outlined.CleaningServices
import androidx.compose.material.icons.outlined.Compress
import androidx.compose.material.icons.outlined.ContentCut
import androidx.compose.material.icons.outlined.Crop
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.DocumentScanner
import androidx.compose.material.icons.outlined.Draw
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.offlinepdf.app.ui.components.AmoledFlatRow
import com.offlinepdf.app.ui.components.AmoledInlineSearchBar
import com.offlinepdf.app.ui.components.AmoledSectionHeader
import com.offlinepdf.app.ui.components.LocalAppLockManager
import com.offlinepdf.app.ui.components.takePersistableReadPermission
import com.offlinepdf.app.ui.theme.AmoledAccent
import com.offlinepdf.app.ui.theme.AmoledBackground
import com.offlinepdf.app.ui.theme.AmoledTextPrimary
import com.offlinepdf.app.ui.theme.AmoledTextSecondary
import com.offlinepdf.app.ui.theme.PdfAllTheme
import com.offlinepdf.app.ui.tools.security.SecurityToolMode

private data class FlatToolItem(
    val id: String,
    val category: String,
    val title: String,
    val subtitle: String,
    val icon: ImageVector,
    val keywords: String,
    val onClick: () -> Unit
)

@Composable
fun ToolsScreen(
    onNavigateToImagesToPdf: () -> Unit,
    onNavigateToWordToPdf: () -> Unit,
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
    val isDark = palette.isDark
    val bgColor = if (isDark) AmoledBackground else palette.background
    val primaryText = if (isDark) AmoledTextPrimary else palette.textPrimary
    val secondaryText = if (isDark) AmoledTextSecondary else palette.textSecondary
    val accent = if (isDark) AmoledAccent else palette.primaryAction
    val context = LocalContext.current
    val appLockManager = LocalAppLockManager.current

    var searchQuery by remember { mutableStateOf("") }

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

    val allTools = remember(appLockManager, redactPdfPicker, signPdfPicker) {
        listOf(
            // Create & Convert
            FlatToolItem(
                id = "scan",
                category = "Create & Convert",
                title = "Scan Document",
                subtitle = "Offline camera scanner & auto perspective crop",
                icon = Icons.Outlined.DocumentScanner,
                keywords = "camera photo scan ocr crop perspective",
                onClick = onNavigateToScanner
            ),
            FlatToolItem(
                id = "word_to_pdf",
                category = "Create & Convert",
                title = "Word to PDF",
                subtitle = "Convert .docx files to searchable A4 PDF offline",
                icon = Icons.Outlined.Description,
                keywords = "docx doc word office convert",
                onClick = onNavigateToWordToPdf
            ),
            FlatToolItem(
                id = "images_to_pdf",
                category = "Create & Convert",
                title = "Images to PDF",
                subtitle = "Combine JPG, PNG, or WebP photos into a PDF",
                icon = Icons.Outlined.Image,
                keywords = "jpg png webp gallery photo picture convert",
                onClick = onNavigateToImagesToPdf
            ),
            FlatToolItem(
                id = "pdf_to_images",
                category = "Create & Convert",
                title = "PDF to Images",
                subtitle = "Export pages as JPG, PNG, or TIFF images",
                icon = Icons.Outlined.PhotoLibrary,
                keywords = "export jpg png tiff rasterize render dpi",
                onClick = onNavigateToPdfToImages
            ),

            // Edit & Organize
            FlatToolItem(
                id = "merge",
                category = "Edit & Organize",
                title = "Merge PDFs",
                subtitle = "Combine multiple PDFs in exact order",
                icon = Icons.AutoMirrored.Outlined.MergeType,
                keywords = "join combine concat append",
                onClick = onNavigateToMerge
            ),
            FlatToolItem(
                id = "split",
                category = "Edit & Organize",
                title = "Split PDF",
                subtitle = "Extract page ranges into separate files",
                icon = Icons.Outlined.ContentCut,
                keywords = "extract cut separate pages",
                onClick = onNavigateToSplit
            ),
            FlatToolItem(
                id = "organize",
                category = "Edit & Organize",
                title = "Organize Pages",
                subtitle = "Reorder, rotate, or delete pages",
                icon = Icons.Outlined.GridView,
                keywords = "reorder rotate delete sort arrange",
                onClick = onNavigateToOrganize
            ),
            FlatToolItem(
                id = "watermark",
                category = "Edit & Organize",
                title = "Watermark & Page Numbers",
                subtitle = "Stamp custom text, KYC marks, or numbering",
                icon = Icons.AutoMirrored.Outlined.BrandingWatermark,
                keywords = "stamp kyc footer header number text",
                onClick = onNavigateToWatermark
            ),
            FlatToolItem(
                id = "sign",
                category = "Edit & Organize",
                title = "Sign PDF",
                subtitle = "Place a handwritten signature directly on pages",
                icon = Icons.Outlined.Draw,
                keywords = "signature sign draw autograph",
                onClick = {
                    appLockManager?.suppressNextLockOnce()
                    signPdfPicker.launch(arrayOf("application/pdf"))
                }
            ),

            // Optimize & Clean
            FlatToolItem(
                id = "compress",
                category = "Optimize & Clean",
                title = "Compress PDF",
                subtitle = "Shrink file size or target an exact KB/MB limit",
                icon = Icons.Outlined.Compress,
                keywords = "reduce shrink size optimize kb mb quality",
                onClick = onNavigateToCompress
            ),
            FlatToolItem(
                id = "crop",
                category = "Optimize & Clean",
                title = "Margin Crop",
                subtitle = "Trim blank white borders automatically",
                icon = Icons.Outlined.Crop,
                keywords = "trim border margin whitespace",
                onClick = onNavigateToMarginCrop
            ),

            // Security
            FlatToolItem(
                id = "lock",
                category = "Security",
                title = "Lock PDF (AES-256)",
                subtitle = "Password protect documents locally",
                icon = Icons.Outlined.Lock,
                keywords = "encrypt password protect aes security",
                onClick = { onNavigateToSecurity(SecurityToolMode.LOCK) }
            ),
            FlatToolItem(
                id = "unlock",
                category = "Security",
                title = "Unlock PDF",
                subtitle = "Remove password protection from PDFs",
                icon = Icons.Outlined.LockOpen,
                keywords = "decrypt password remove unlock",
                onClick = { onNavigateToSecurity(SecurityToolMode.UNLOCK) }
            ),
            FlatToolItem(
                id = "redact",
                category = "Security",
                title = "Redact PDF",
                subtitle = "Permanently black out sensitive text & images",
                icon = Icons.Outlined.VisibilityOff,
                keywords = "blackout hide censor privacy permanent",
                onClick = {
                    appLockManager?.suppressNextLockOnce()
                    redactPdfPicker.launch(arrayOf("application/pdf"))
                }
            ),
            FlatToolItem(
                id = "clean_metadata",
                category = "Security",
                title = "Clean Metadata",
                subtitle = "Strip hidden author, title & XMP tags",
                icon = Icons.Outlined.CleaningServices,
                keywords = "sanitize strip exif xmp privacy author",
                onClick = { onNavigateToSecurity(SecurityToolMode.CLEAN_METADATA) }
            ),
            FlatToolItem(
                id = "metadata_inspector",
                category = "Security",
                title = "Metadata Inspector",
                subtitle = "Inspect & wipe hidden info without flattening",
                icon = Icons.AutoMirrored.Outlined.ManageSearch,
                keywords = "inspect properties xmp info audit",
                onClick = onNavigateToMetadataInspector
            )
        )
    }

    val groupedTools = remember(searchQuery, allTools) {
        val q = searchQuery.trim().lowercase()
        val filtered = if (q.isEmpty()) {
            allTools
        } else {
            allTools.filter { tool ->
                tool.title.lowercase().contains(q) ||
                    tool.subtitle.lowercase().contains(q) ||
                    tool.category.lowercase().contains(q) ||
                    tool.keywords.lowercase().contains(q)
            }
        }
        filtered.groupBy { it.category }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = bgColor
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = innerPadding.calculateTopPadding())
                .statusBarsPadding(),
            contentPadding = PaddingValues(
                top = 12.dp,
                bottom = bottomBarPadding.calculateBottomPadding() + 32.dp
            )
        ) {
            item(key = "tools_header", contentType = "header") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 8.dp)
                ) {
                    Text(
                        text = "Tools",
                        fontSize = 26.sp,
                        lineHeight = 30.sp,
                        fontWeight = FontWeight.Bold,
                        color = primaryText
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "${allTools.size} offline tools",
                        fontSize = 13.sp,
                        color = secondaryText
                    )
                }
            }

            item(key = "tools_search", contentType = "search") {
                AmoledInlineSearchBar(
                    query = searchQuery,
                    onQueryChange = { searchQuery = it },
                    placeholder = "Search tools..."
                )
            }

            if (groupedTools.isEmpty()) {
                item(key = "tools_empty", contentType = "empty") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 32.dp, vertical = 56.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = "No matching tools",
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = primaryText
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "No tools match \"$searchQuery\".",
                            fontSize = 13.sp,
                            color = secondaryText,
                            textAlign = TextAlign.Center
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        TextButton(onClick = { searchQuery = "" }) {
                            Text(
                                text = "Clear search",
                                color = accent,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            } else {
                groupedTools.forEach { (category, tools) ->
                    item(key = "header_$category", contentType = "section_header") {
                        AmoledSectionHeader(title = category)
                    }
                    items(
                        items = tools,
                        key = { it.id },
                        contentType = { "tool_row" }
                    ) { item ->
                        AmoledFlatRow(
                            icon = item.icon,
                            title = item.title,
                            subtitle = item.subtitle,
                            maxTitleLines = 1,
                            maxSubtitleLines = 1,
                            onClick = item.onClick
                        )
                    }
                }
            }
        }
    }
}
