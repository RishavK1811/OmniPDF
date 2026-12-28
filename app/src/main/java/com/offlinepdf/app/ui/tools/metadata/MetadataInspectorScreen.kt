package com.offlinepdf.app.ui.tools.metadata

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ManageSearch
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.offlinepdf.app.data.engine.PdfMetadataReport
import com.offlinepdf.app.ui.components.EmptyPickerCard
import com.offlinepdf.app.ui.components.FileIntegrityCard
import com.offlinepdf.app.ui.components.InlineErrorBanner
import com.offlinepdf.app.ui.components.InsetDivider
import com.offlinepdf.app.ui.components.InsetGroupedCard
import com.offlinepdf.app.ui.components.LocalAppLockManager
import com.offlinepdf.app.ui.components.PrimaryActionButton
import com.offlinepdf.app.ui.components.ProcessingProgressDialog
import com.offlinepdf.app.ui.components.SectionMicroHeader
import com.offlinepdf.app.ui.components.SelectedFileTile
import com.offlinepdf.app.ui.components.SolidBottomActionBar
import com.offlinepdf.app.ui.components.ToolTopBar
import com.offlinepdf.app.ui.components.editorialTextFieldColors
import com.offlinepdf.app.ui.components.formatFileSize
import com.offlinepdf.app.ui.components.shareExportedUris
import com.offlinepdf.app.ui.components.takePersistableReadPermission
import com.offlinepdf.app.ui.theme.PdfAllTheme
import com.offlinepdf.app.ui.theme.withTabularNumbers

@Composable
fun MetadataInspectorScreen(
    onBack: () -> Unit,
    onOpenPdf: (Uri) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: MetadataInspectorViewModel = hiltViewModel()
) {
    val palette = PdfAllTheme.colors
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val appLockManager = LocalAppLockManager.current

    val pickPdfLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            takePersistableReadPermission(context, uri)
            viewModel.selectPdf(uri)
        }
    }

    val report = uiState.report
    val canWipe = report?.hasSensitiveMetadata == true && !uiState.isWiping && !uiState.isInspecting

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = palette.background,
        topBar = {
            ToolTopBar(
                title = "Metadata Inspector",
                onBack = onBack
            )
        },
        bottomBar = {
            if (report != null) {
                SolidBottomActionBar(
                    buttonText = "Wipe All Metadata & Save Clean Copy",
                    onClick = viewModel::wipeMetadata,
                    enabled = canWipe
                )
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            if (uiState.isInspecting) {
                LinearProgressIndicator(
                    color = palette.pdfRed,
                    trackColor = palette.elevatedSurface,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 18.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp)
            ) {
                uiState.errorMessage?.let { error ->
                    item(key = "error", contentType = "error_banner") {
                        InlineErrorBanner(
                            message = error,
                            onDismiss = viewModel::dismissError
                        )
                    }
                }

                when {
                    uiState.selectedUri == null -> {
                        item(key = "empty_picker", contentType = "empty_picker") {
                            EmptyPickerCard(
                                icon = Icons.AutoMirrored.Outlined.ManageSearch,
                                title = "Select a PDF to Inspect",
                                subtitle = "Reveal hidden author, tool, date, custom Info keys, and XMP streams — then wipe them without flattening.",
                                buttonText = "Choose PDF",
                                onPickClick = {
                                    appLockManager?.suppressNextLockOnce()
                                    pickPdfLauncher.launch(arrayOf("application/pdf"))
                                }
                            )
                        }
                    }

                    uiState.requiresPassword -> {
                        item(key = "password_card", contentType = "password_prompt") {
                            MetadataPasswordCard(
                                fileName = uiState.fileName,
                                errorMessage = uiState.passwordError,
                                isBusy = uiState.isInspecting,
                                onSubmitPassword = viewModel::submitPassword,
                                onChooseAnother = {
                                    appLockManager?.suppressNextLockOnce()
                                    pickPdfLauncher.launch(arrayOf("application/pdf"))
                                }
                            )
                        }
                    }

                    report != null -> {
                        item(key = "selected_file", contentType = "file_tile") {
                            SelectedFileTile(
                                name = report.fileName,
                                details = "${report.pageCount} pages • ${formatFileSize(report.fileSizeBytes)}",
                                onRemove = viewModel::clearFile
                            )
                        }

                        uiState.cleanOutputUri?.let { cleanUri ->
                            item(key = "clean_success", contentType = "success_card") {
                                CleanCopySuccessCard(
                                    outputName = uiState.cleanOutputName ?: "OmniPDF_CleanMetadata.pdf",
                                    onOpenPdf = { onOpenPdf(cleanUri) },
                                    onShare = {
                                        shareExportedUris(
                                            context = context,
                                            uris = listOf(cleanUri),
                                            isImageOutput = false,
                                            appLockManager = appLockManager
                                        )
                                    },
                                    onInspectCleanCopy = viewModel::inspectCleanCopy
                                )
                            }
                        }

                        item(key = "privacy_banner", contentType = "status_banner") {
                            PrivacyStatusBanner(report = report)
                        }

                        item(key = "technical_summary", contentType = "tech_card") {
                            TechnicalSummaryCard(report = report)
                        }

                        item(key = "file_integrity", contentType = "integrity_card") {
                            FileIntegrityCard(
                                sha256Hex = uiState.sha256Hex,
                                isComputing = uiState.isComputingHash,
                                errorMessage = uiState.hashErrorMessage
                            )
                        }

                        item(key = "hidden_fields", contentType = "fields_card") {
                            HiddenMetadataFieldsCard(report = report)
                        }
                    }
                }
            }
        }
    }

    if (uiState.isWiping) {
        ProcessingProgressDialog(
            percent = uiState.wipeProgressPercent,
            message = uiState.wipeStatusMessage.ifBlank { "Wiping metadata..." },
            onCancel = viewModel::cancelWipe
        )
    }
}

@Composable
private fun PrivacyStatusBanner(report: PdfMetadataReport) {
    val palette = PdfAllTheme.colors
    val hasHidden = report.hasSensitiveMetadata
    val accentColor = if (hasHidden) {
        if (palette.isDark) Color(0xFFFF9F0A) else Color(0xFFB45309)
    } else {
        if (palette.isDark) Color(0xFF30D158) else Color(0xFF15803D)
    }
    val containerColor = accentColor.copy(alpha = if (palette.isDark) 0.14f else 0.10f)
    val fieldCount = report.nonEmptyStandardFields.size + report.customFields.size

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = containerColor,
        border = BorderStroke(0.75.dp, accentColor.copy(alpha = 0.4f))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(accentColor.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (hasHidden) Icons.Outlined.WarningAmber else Icons.Outlined.VerifiedUser,
                    contentDescription = null,
                    tint = accentColor,
                    modifier = Modifier.size(22.dp)
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (hasHidden) "Hidden Metadata Found" else "Clean — No Hidden Metadata",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = accentColor
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = if (hasHidden) {
                        val xmpText = if (report.hasXmpMetadata) " + XMP stream" else ""
                        "$fieldCount Info field(s)$xmpText detected. Wipe creates a clean copy without flattening text."
                    } else {
                        "No standard Info keys, custom fields, or XMP streams were found."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textPrimary.copy(alpha = 0.85f)
                )
            }
        }
    }
}

@Composable
private fun TechnicalSummaryCard(report: PdfMetadataReport) {
    val rows = listOf(
        "PDF Version" to if (report.pdfVersion.isNotBlank()) report.pdfVersion else "Unknown",
        "Pages" to report.pageCount.toString(),
        "File Size" to formatFileSize(report.fileSizeBytes),
        "Encryption" to if (report.isEncrypted) "Encrypted" else "None",
        "XMP Stream" to if (report.hasXmpMetadata) "Present" else "None"
    )

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionMicroHeader(text = "Technical Summary")
        InsetGroupedCard {
            rows.forEachIndexed { index, (label, value) ->
                MetadataKeyValueRow(label = label, value = value)
                if (index < rows.lastIndex) {
                    InsetDivider(startPadding = 16.dp)
                }
            }
        }
    }
}

@Composable
private fun HiddenMetadataFieldsCard(report: PdfMetadataReport) {
    val palette = PdfAllTheme.colors
    val allEntries = remember(report) {
        buildList {
            addAll(report.nonEmptyStandardFields)
            report.customFields.entries.forEach { (key, value) ->
                add(key to value)
            }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionMicroHeader(text = "Hidden Metadata Fields")
        InsetGroupedCard {
            if (allEntries.isEmpty() && !report.hasXmpMetadata) {
                Text(
                    text = "No Info dictionary metadata fields found in this document.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.textSecondary,
                    modifier = Modifier.padding(16.dp)
                )
            } else {
                if (allEntries.isEmpty()) {
                    Text(
                        text = "No standard or custom Info fields found, but an embedded XMP metadata stream is present.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.textSecondary,
                        modifier = Modifier.padding(16.dp)
                    )
                } else {
                    allEntries.forEachIndexed { index, (key, value) ->
                        MetadataKeyValueRow(label = key, value = value)
                        if (index < allEntries.lastIndex) {
                            InsetDivider(startPadding = 16.dp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MetadataKeyValueRow(label: String, value: String) {
    val palette = PdfAllTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = palette.textSecondary,
            modifier = Modifier
                .weight(0.4f)
                .padding(end = 12.dp)
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium.withTabularNumbers().copy(
                fontWeight = FontWeight.Medium
            ),
            color = palette.textPrimary,
            maxLines = 4,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(0.6f)
        )
    }
}

@Composable
private fun CleanCopySuccessCard(
    outputName: String,
    onOpenPdf: () -> Unit,
    onShare: () -> Unit,
    onInspectCleanCopy: () -> Unit
) {
    val palette = PdfAllTheme.colors
    val okColor = if (palette.isDark) Color(0xFF30D158) else Color(0xFF15803D)

    InsetGroupedCard(contentPadding = PaddingValues(16.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = Icons.Outlined.CheckCircle,
                    contentDescription = null,
                    tint = okColor,
                    modifier = Modifier.size(22.dp)
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Clean Copy Saved",
                        style = MaterialTheme.typography.titleMedium,
                        color = palette.textPrimary
                    )
                    Text(
                        text = "Downloads/OmniPDF/$outputName",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = onOpenPdf,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = palette.primaryAction,
                        contentColor = palette.onPrimaryAction
                    ),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.PictureAsPdf,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Open PDF", maxLines = 1)
                }
                OutlinedButton(
                    onClick = onShare,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(0.75.dp, palette.hairline),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Share,
                        contentDescription = null,
                        tint = palette.textPrimary,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Share", color = palette.textPrimary, maxLines = 1)
                }
            }

            OutlinedButton(
                onClick = onInspectCleanCopy,
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(0.75.dp, okColor.copy(alpha = 0.5f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.ManageSearch,
                    contentDescription = null,
                    tint = okColor,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text("Inspect Clean Copy", color = okColor, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun MetadataPasswordCard(
    fileName: String,
    errorMessage: String?,
    isBusy: Boolean,
    onSubmitPassword: (String) -> Unit,
    onChooseAnother: () -> Unit
) {
    val palette = PdfAllTheme.colors
    var password by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }

    InsetGroupedCard(contentPadding = PaddingValues(18.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(palette.elevatedSurface),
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
                        style = MaterialTheme.typography.titleMedium,
                        color = palette.textPrimary
                    )
                    Text(
                        text = "\"$fileName\" is encrypted.",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            OutlinedTextField(
                value = password,
                onValueChange = { password = it },
                enabled = !isBusy,
                singleLine = true,
                label = { Text("PDF password") },
                isError = errorMessage != null,
                visualTransformation = if (showPassword) {
                    VisualTransformation.None
                } else {
                    PasswordVisualTransformation()
                },
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Password,
                    autoCorrectEnabled = false,
                    imeAction = ImeAction.Done
                ),
                keyboardActions = KeyboardActions(
                    onDone = { if (!isBusy && password.isNotBlank()) onSubmitPassword(password) }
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
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.pdfRed
                )
            }

            PrimaryActionButton(
                text = if (isBusy) "Inspecting..." else "Unlock & Inspect",
                enabled = !isBusy && password.isNotBlank(),
                onClick = { onSubmitPassword(password) }
            )

            OutlinedButton(
                onClick = onChooseAnother,
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(0.75.dp, palette.hairline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Choose Another PDF", color = palette.textSecondary)
            }
        }
    }
}
