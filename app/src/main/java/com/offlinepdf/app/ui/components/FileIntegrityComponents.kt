package com.offlinepdf.app.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Fingerprint
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.offlinepdf.app.data.security.FileIntegrityHelper
import com.offlinepdf.app.ui.theme.PdfAllTheme

/**
 * Reusable streaming SHA-256 display, Copy Hash button, and live Verify Expected Hash input.
 */
@Composable
fun FileIntegrityContent(
    sha256Hex: String?,
    isComputing: Boolean,
    errorMessage: String?,
    onCopied: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val palette = PdfAllTheme.colors
    val context = LocalContext.current
    var expectedHash by remember(sha256Hex) { mutableStateOf("") }
    var copiedFeedback by remember(sha256Hex) { mutableStateOf(false) }

    val okColor = if (palette.isDark) Color(0xFF30D158) else Color(0xFF15803D)
    val mismatchColor = palette.pdfRed

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        when {
            isComputing -> {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.padding(vertical = 6.dp)
                ) {
                    CircularProgressIndicator(
                        color = palette.pdfRed,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "Streaming SHA-256 checksum...",
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.textSecondary
                    )
                }
            }

            errorMessage != null -> {
                Text(
                    text = errorMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = mismatchColor
                )
            }

            !sha256Hex.isNullOrBlank() -> {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(palette.elevatedSurface)
                        .padding(12.dp)
                ) {
                    Text(
                        text = sha256Hex,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.5.sp,
                        lineHeight = 16.sp,
                        color = palette.textPrimary
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = palette.elevatedSurface,
                        border = BorderStroke(0.5.dp, palette.hairline),
                        onClick = {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            cm?.setPrimaryClip(ClipData.newPlainText("SHA-256", sha256Hex))
                            copiedFeedback = true
                            onCopied?.invoke()
                        }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = if (copiedFeedback) {
                                    Icons.Outlined.CheckCircle
                                } else {
                                    Icons.Outlined.ContentCopy
                                },
                                contentDescription = "Copy SHA-256 hash",
                                tint = if (copiedFeedback) okColor else palette.textPrimary,
                                modifier = Modifier.size(15.dp)
                            )
                            Text(
                                text = if (copiedFeedback) "Copied" else "Copy Hash",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = if (copiedFeedback) okColor else palette.textPrimary
                            )
                        }
                    }
                }

                OutlinedTextField(
                    value = expectedHash,
                    onValueChange = { expectedHash = it },
                    label = { Text("Verify Expected Hash") },
                    placeholder = { Text("Paste 64-character SHA-256") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    colors = editorialTextFieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )

                if (expectedHash.isNotBlank()) {
                    val isMatch = FileIntegrityHelper.hashesMatch(sha256Hex, expectedHash)
                    val badgeColor = if (isMatch) okColor else mismatchColor
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = badgeColor.copy(alpha = if (palette.isDark) 0.14f else 0.10f),
                        border = BorderStroke(0.75.dp, badgeColor.copy(alpha = 0.45f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = if (isMatch) {
                                    Icons.Outlined.CheckCircle
                                } else {
                                    Icons.Outlined.ErrorOutline
                                },
                                contentDescription = null,
                                tint = badgeColor,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = if (isMatch) {
                                    "Match — File integrity verified"
                                } else {
                                    "Mismatch — Hash does not match"
                                },
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = badgeColor
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun FileIntegrityCard(
    sha256Hex: String?,
    isComputing: Boolean,
    errorMessage: String?,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        SectionMicroHeader(text = "File Integrity (SHA-256)")
        InsetGroupedCard(contentPadding = PaddingValues(16.dp)) {
            FileIntegrityContent(
                sha256Hex = sha256Hex,
                isComputing = isComputing,
                errorMessage = errorMessage
            )
        }
    }
}

@Composable
fun FileIntegrityDialog(
    fileName: String,
    sha256Hex: String?,
    isComputing: Boolean,
    errorMessage: String?,
    onDismiss: () -> Unit
) {
    val palette = PdfAllTheme.colors
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = palette.surface,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Outlined.Fingerprint,
                    contentDescription = null,
                    tint = palette.textPrimary,
                    modifier = Modifier.size(20.dp)
                )
                Text("File Integrity (SHA-256)", color = palette.textPrimary)
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = fileName,
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary
                )
                FileIntegrityContent(
                    sha256Hex = sha256Hex,
                    isComputing = isComputing,
                    errorMessage = errorMessage
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Close", color = palette.textPrimary, fontWeight = FontWeight.SemiBold)
            }
        }
    )
}
