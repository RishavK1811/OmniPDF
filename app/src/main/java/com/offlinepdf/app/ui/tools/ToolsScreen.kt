package com.offlinepdf.app.ui.tools

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.automirrored.outlined.BrandingWatermark
import androidx.compose.material.icons.automirrored.outlined.ManageSearch
import androidx.compose.material.icons.automirrored.outlined.MergeType
import androidx.compose.material.icons.outlined.ChevronRight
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
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.offlinepdf.app.ui.components.InsetDivider
import com.offlinepdf.app.ui.components.LocalAppLockManager
import com.offlinepdf.app.ui.components.bounceClick
import com.offlinepdf.app.ui.components.takePersistableReadPermission
import com.offlinepdf.app.ui.theme.CategoryTint
import com.offlinepdf.app.ui.theme.PdfAllTheme
import com.offlinepdf.app.ui.tools.security.SecurityToolMode

private data class ToolCardItem(
    val title: String,
    val subtitle: String,
    val icon: ImageVector,
    val tint: CategoryTint,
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
    val categories = PdfAllTheme.categories
    val context = LocalContext.current
    val appLockManager = LocalAppLockManager.current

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

    val securityTools = listOf(
        ToolCardItem(
            title = "Lock PDF (AES-256)",
            subtitle = "Password protect documents",
            icon = Icons.Outlined.Lock,
            tint = categories.mint,
            onClick = { onNavigateToSecurity(SecurityToolMode.LOCK) }
        ),
        ToolCardItem(
            title = "Unlock PDF",
            subtitle = "Remove password protection",
            icon = Icons.Outlined.LockOpen,
            tint = categories.mint,
            onClick = { onNavigateToSecurity(SecurityToolMode.UNLOCK) }
        ),
        ToolCardItem(
            title = "Redact PDF",
            subtitle = "Permanently black out text & images",
            icon = Icons.Outlined.VisibilityOff,
            tint = categories.mint,
            onClick = {
                appLockManager?.suppressNextLockOnce()
                redactPdfPicker.launch(arrayOf("application/pdf"))
            }
        ),
        ToolCardItem(
            title = "Clean Metadata",
            subtitle = "Strip hidden author & XMP tags",
            icon = Icons.Outlined.CleaningServices,
            tint = categories.mint,
            onClick = { onNavigateToSecurity(SecurityToolMode.CLEAN_METADATA) }
        ),
        ToolCardItem(
            title = "Metadata Inspector",
            subtitle = "Inspect & wipe hidden info without flattening",
            icon = Icons.AutoMirrored.Outlined.ManageSearch,
            tint = categories.mint,
            onClick = onNavigateToMetadataInspector
        )
    )

    val moreTools = listOf(
        ToolCardItem(
            title = "Word to PDF",
            subtitle = "Convert .docx files to searchable A4 PDF offline",
            icon = Icons.Outlined.Description,
            tint = categories.sky,
            onClick = onNavigateToWordToPdf
        ),
        ToolCardItem(
            title = "Images to PDF",
            subtitle = "Combine JPG, PNG, or WebP photos into a PDF",
            icon = Icons.Outlined.Image,
            tint = categories.sky,
            onClick = onNavigateToImagesToPdf
        ),
        ToolCardItem(
            title = "PDF to Images",
            subtitle = "Export pages as JPG or PNG images",
            icon = Icons.Outlined.PhotoLibrary,
            tint = categories.indigo,
            onClick = onNavigateToPdfToImages
        ),
        ToolCardItem(
            title = "Organize Pages",
            subtitle = "Reorder, rotate, or delete pages",
            icon = Icons.Outlined.GridView,
            tint = categories.peach,
            onClick = onNavigateToOrganize
        ),
        ToolCardItem(
            title = "Watermark & Page Numbers",
            subtitle = "Stamp custom text, KYC marks, or numbering",
            icon = Icons.AutoMirrored.Outlined.BrandingWatermark,
            tint = categories.lavender,
            onClick = onNavigateToWatermark
        )
    )

    // 2 Hero + 4 Quick Actions + 5 Security Vault + 5 More Tools = 16 offline tools.
    val totalToolCount = 2 + 4 + securityTools.size + moreTools.size

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = palette.background
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = innerPadding.calculateTopPadding()),
            contentPadding = PaddingValues(
                start = 20.dp,
                end = 20.dp,
                top = 14.dp,
                bottom = bottomBarPadding.calculateBottomPadding() + 30.dp
            ),
            verticalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            item(key = "tools_header", contentType = "header") {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "Tools",
                        style = MaterialTheme.typography.headlineMedium.copy(
                            fontSize = 26.sp,
                            fontWeight = FontWeight.ExtraBold,
                            letterSpacing = (-0.5).sp
                        ),
                        color = palette.textPrimary
                    )
                    Text(
                        text = "$totalToolCount offline tools",
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.textSecondary
                    )
                }
            }

            item(key = "hero_row", contentType = "hero_row") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(IntrinsicSize.Max),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    HeroToolCard(
                        title = "Scan Document",
                        subtitle = "Offline camera scanner & perspective crop",
                        actionLabel = "Scan now",
                        icon = Icons.Outlined.DocumentScanner,
                        tint = categories.sky,
                        onClick = onNavigateToScanner,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                    )
                    HeroToolCard(
                        title = "Merge PDFs",
                        subtitle = "Combine files in exact order",
                        actionLabel = "Merge files",
                        icon = Icons.AutoMirrored.Outlined.MergeType,
                        tint = categories.peach,
                        onClick = onNavigateToMerge,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                    )
                }
            }

            item(key = "quick_actions_row", contentType = "quick_actions") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    CircularQuickToolButton(
                        label = "Compress",
                        icon = Icons.Outlined.Compress,
                        tint = categories.mint,
                        onClick = onNavigateToCompress,
                        modifier = Modifier.weight(1f)
                    )
                    CircularQuickToolButton(
                        label = "Split",
                        icon = Icons.Outlined.ContentCut,
                        tint = categories.lavender,
                        onClick = onNavigateToSplit,
                        modifier = Modifier.weight(1f)
                    )
                    CircularQuickToolButton(
                        label = "Sign",
                        icon = Icons.Outlined.Draw,
                        tint = categories.amber,
                        onClick = {
                            appLockManager?.suppressNextLockOnce()
                            signPdfPicker.launch(arrayOf("application/pdf"))
                        },
                        modifier = Modifier.weight(1f)
                    )
                    CircularQuickToolButton(
                        label = "Crop",
                        icon = Icons.Outlined.Crop,
                        tint = categories.indigo,
                        onClick = onNavigateToMarginCrop,
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            item(key = "security_vault", contentType = "security_vault") {
                val vaultShape = RoundedCornerShape(22.dp)
                val mintBorder = categories.mint.content.copy(
                    alpha = if (palette.isDark) 0.24f else 0.18f
                )
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = vaultShape,
                    color = categories.mint.container,
                    border = BorderStroke(1.dp, mintBorder)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier.padding(bottom = 2.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(
                                        categories.mint.content.copy(
                                            alpha = if (palette.isDark) 0.18f else 0.14f
                                        )
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Shield,
                                    contentDescription = null,
                                    tint = categories.mint.content,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                            Column {
                                Text(
                                    text = "Security Vault",
                                    style = MaterialTheme.typography.titleMedium.copy(
                                        fontSize = 16.sp,
                                        fontWeight = FontWeight.Bold
                                    ),
                                    color = palette.textPrimary
                                )
                                Text(
                                    text = "100% local encryption & privacy",
                                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 12.5.sp),
                                    color = palette.textSecondary
                                )
                            }
                        }

                        securityTools.forEach { item ->
                            SecurityVaultInnerRow(item = item)
                        }
                    }
                }
            }

            item(key = "more_tools", contentType = "more_tools") {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "Convert & Organize",
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold
                        ),
                        color = palette.textPrimary,
                        modifier = Modifier.padding(horizontal = 2.dp)
                    )
                    val cardShape = RoundedCornerShape(20.dp)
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
                            ),
                        shape = cardShape,
                        color = palette.surface,
                        border = BorderStroke(1.dp, palette.hairline)
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            moreTools.forEachIndexed { index, item ->
                                MoreToolRow(item = item)
                                if (index < moreTools.lastIndex) {
                                    InsetDivider(startPadding = 68.dp)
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
private fun HeroToolCard(
    title: String,
    subtitle: String,
    actionLabel: String,
    icon: ImageVector,
    tint: CategoryTint,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = PdfAllTheme.colors
    val shape = RoundedCornerShape(20.dp)
    val borderColor = tint.content.copy(alpha = if (palette.isDark) 0.24f else 0.16f)

    Surface(
        modifier = modifier.bounceClick(onClick = onClick),
        shape = shape,
        color = tint.container,
        border = BorderStroke(1.dp, borderColor)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Column {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(tint.content.copy(alpha = if (palette.isDark) 0.18f else 0.12f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = tint.content,
                        modifier = Modifier.size(26.dp)
                    )
                }
                Spacer(modifier = Modifier.height(14.dp))
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontSize = 15.5.sp,
                        fontWeight = FontWeight.Bold
                    ),
                    color = palette.textPrimary
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontSize = 12.5.sp,
                        lineHeight = 16.5.sp
                    ),
                    color = palette.textSecondary,
                    maxLines = 3
                )
            }

            Spacer(modifier = Modifier.height(14.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = actionLabel,
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Bold
                    ),
                    color = tint.content
                )
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.ArrowForward,
                    contentDescription = null,
                    tint = tint.content,
                    modifier = Modifier.size(14.dp)
                )
            }
        }
    }
}

@Composable
private fun CircularQuickToolButton(
    label: String,
    icon: ImageVector,
    tint: CategoryTint,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = PdfAllTheme.colors
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Surface(
            modifier = Modifier.size(56.dp),
            shape = CircleShape,
            color = tint.container,
            border = BorderStroke(
                width = 1.dp,
                color = tint.content.copy(alpha = if (palette.isDark) 0.22f else 0.14f)
            )
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = icon,
                    contentDescription = label,
                    tint = tint.content,
                    modifier = Modifier.size(24.dp)
                )
            }
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold
            ),
            color = palette.textPrimary,
            maxLines = 1,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun SecurityVaultInnerRow(item: ToolCardItem) {
    val palette = PdfAllTheme.colors
    val rowShape = RoundedCornerShape(14.dp)
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .bounceClick(onClick = item.onClick),
        shape = rowShape,
        color = palette.surface,
        border = BorderStroke(0.75.dp, palette.hairline)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 13.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = item.icon,
                contentDescription = null,
                tint = if (palette.isDark) item.tint.content else palette.textPrimary,
                modifier = Modifier.size(22.dp)
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.title,
                    style = MaterialTheme.typography.bodyLarge.copy(
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.SemiBold
                    ),
                    color = palette.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(1.dp))
                Text(
                    text = item.subtitle,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontSize = 12.sp,
                        lineHeight = 16.sp
                    ),
                    color = palette.textSecondary,
                    maxLines = 2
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
}

@Composable
private fun MoreToolRow(item: ToolCardItem) {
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
                .size(38.dp)
                .clip(RoundedCornerShape(11.dp))
                .background(item.tint.container),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = item.icon,
                contentDescription = null,
                tint = item.tint.content,
                modifier = Modifier.size(20.dp)
            )
        }
        Spacer(modifier = Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.title,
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
                text = item.subtitle,
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontSize = 12.5.sp,
                    lineHeight = 16.5.sp
                ),
                color = palette.textSecondary,
                maxLines = 2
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
