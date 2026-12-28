package com.offlinepdf.app.ui.tools.security

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CleaningServices
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.offlinepdf.app.ui.components.EmptyPickerCard
import com.offlinepdf.app.ui.components.ExportSuccessDialog
import com.offlinepdf.app.ui.components.InlineErrorBanner
import com.offlinepdf.app.ui.components.InsetDivider
import com.offlinepdf.app.ui.components.InsetGroupedCard
import com.offlinepdf.app.ui.components.LocalAppLockManager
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

@Composable
fun SecurityToolScreen(
    onBack: () -> Unit,
    onOpenPdf: (Uri) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: SecurityToolViewModel = hiltViewModel()
) {
    val palette = PdfAllTheme.colors
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val appLockManager = LocalAppLockManager.current

    var showPassword by remember { mutableStateOf(false) }
    var showConfirmPassword by remember { mutableStateOf(false) }

    val pickPdfLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            takePersistableReadPermission(context, uri)
            viewModel.selectPdf(uri)
        }
    }

    val ctaLabel = when (uiState.mode) {
        SecurityToolMode.LOCK -> "Lock PDF"
        SecurityToolMode.UNLOCK -> "Unlock PDF"
        SecurityToolMode.CLEAN_METADATA -> "Clean Metadata"
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = palette.background,
        topBar = {
            ToolTopBar(
                title = uiState.mode.title,
                onBack = onBack
            )
        },
        bottomBar = {
            if (uiState.selectedFile != null) {
                SolidBottomActionBar(
                    buttonText = ctaLabel,
                    onClick = viewModel::executeAction,
                    enabled = !uiState.isInspecting && uiState.progressPercent == null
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
                    item(key = "error") {
                        InlineErrorBanner(
                            message = error,
                            onDismiss = viewModel::dismissError
                        )
                    }
                }

                val file = uiState.selectedFile
                if (file == null) {
                    item(key = "empty") {
                        val (icon, title, subtitle) = when (uiState.mode) {
                            SecurityToolMode.LOCK -> Triple(
                                Icons.Outlined.Lock,
                                "Select a PDF to Lock",
                                "Encrypt your PDF locally with AES-256 password protection."
                            )

                            SecurityToolMode.UNLOCK -> Triple(
                                Icons.Outlined.LockOpen,
                                "Select an Encrypted PDF",
                                "Enter its password to create an unlocked copy on device."
                            )

                            SecurityToolMode.CLEAN_METADATA -> Triple(
                                Icons.Outlined.CleaningServices,
                                "Select a PDF to Clean",
                                "Strip hidden Author, Producer, Creator, and XMP metadata."
                            )
                        }
                        EmptyPickerCard(
                            icon = icon,
                            title = title,
                            subtitle = subtitle,
                            buttonText = "Choose PDF",
                            onPickClick = {
                                appLockManager?.suppressNextLockOnce()
                                pickPdfLauncher.launch(arrayOf("application/pdf"))
                            }
                        )
                    }
                } else {
                    item(key = "file") {
                        val details = if (file.isEncrypted) {
                            "Encrypted • ${formatFileSize(file.sizeBytes)}"
                        } else {
                            "${file.pageCount} pages • ${formatFileSize(file.sizeBytes)}"
                        }
                        SelectedFileTile(
                            name = file.name,
                            details = details,
                            onRemove = viewModel::clearFile
                        )
                    }

                    item(key = "mode_card") {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            SectionMicroHeader(
                                text = when (uiState.mode) {
                                    SecurityToolMode.LOCK -> "Encryption & Output"
                                    SecurityToolMode.UNLOCK -> "Decryption & Output"
                                    SecurityToolMode.CLEAN_METADATA -> "Metadata Removal"
                                }
                            )
                            InsetGroupedCard(contentPadding = PaddingValues(16.dp)) {
                                Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                                    when (uiState.mode) {
                                        SecurityToolMode.LOCK -> {
                                            Surface(
                                                shape = RoundedCornerShape(8.dp),
                                                color = palette.elevatedSurface,
                                                border = BorderStroke(0.5.dp, palette.hairline)
                                            ) {
                                                Row(
                                                    modifier = Modifier.padding(
                                                        horizontal = 10.dp,
                                                        vertical = 6.dp
                                                    ),
                                                    verticalAlignment = Alignment.CenterVertically
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Outlined.Shield,
                                                        contentDescription = null,
                                                        tint = palette.textPrimary,
                                                        modifier = Modifier.size(14.dp)
                                                    )
                                                    Spacer(modifier = Modifier.width(6.dp))
                                                    Text(
                                                        text = "AES-256 Encryption",
                                                        style = MaterialTheme.typography.labelMedium,
                                                        color = palette.textPrimary
                                                    )
                                                }
                                            }

                                            OutlinedTextField(
                                                value = uiState.password,
                                                onValueChange = viewModel::updatePassword,
                                                label = { Text("Password") },
                                                singleLine = true,
                                                visualTransformation = if (showPassword) {
                                                    VisualTransformation.None
                                                } else {
                                                    PasswordVisualTransformation()
                                                },
                                                keyboardOptions = KeyboardOptions(
                                                    keyboardType = KeyboardType.Password,
                                                    autoCorrectEnabled = false
                                                ),
                                                trailingIcon = {
                                                    IconButton(
                                                        onClick = { showPassword = !showPassword }
                                                    ) {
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

                                            val strength = SecurityToolViewModel.evaluatePasswordStrength(
                                                uiState.password
                                            )
                                            if (strength != PasswordStrength.EMPTY) {
                                                val strengthColor = when (strength) {
                                                    PasswordStrength.WEAK -> palette.pdfRed
                                                    PasswordStrength.MEDIUM -> palette.textSecondary
                                                    PasswordStrength.STRONG -> palette.textPrimary
                                                    PasswordStrength.EMPTY -> palette.hairline
                                                }
                                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                                    Row(
                                                        modifier = Modifier.fillMaxWidth(),
                                                        horizontalArrangement = Arrangement.SpaceBetween
                                                    ) {
                                                        Text(
                                                            text = "Password strength",
                                                            style = MaterialTheme.typography.bodyMedium,
                                                            color = palette.textSecondary
                                                        )
                                                        Text(
                                                            text = strength.label,
                                                            style = MaterialTheme.typography.bodyMedium.copy(
                                                                fontWeight = FontWeight.Medium
                                                            ),
                                                            color = strengthColor
                                                        )
                                                    }
                                                    LinearProgressIndicator(
                                                        progress = { strength.fraction },
                                                        color = strengthColor,
                                                        trackColor = palette.hairline,
                                                        strokeCap = StrokeCap.Round,
                                                        modifier = Modifier
                                                            .fillMaxWidth()
                                                            .height(4.dp)
                                                    )
                                                }
                                            }

                                            OutlinedTextField(
                                                value = uiState.confirmPassword,
                                                onValueChange = viewModel::updateConfirmPassword,
                                                label = { Text("Confirm password") },
                                                singleLine = true,
                                                visualTransformation = if (showConfirmPassword) {
                                                    VisualTransformation.None
                                                } else {
                                                    PasswordVisualTransformation()
                                                },
                                                keyboardOptions = KeyboardOptions(
                                                    keyboardType = KeyboardType.Password,
                                                    autoCorrectEnabled = false
                                                ),
                                                trailingIcon = {
                                                    IconButton(
                                                        onClick = {
                                                            showConfirmPassword = !showConfirmPassword
                                                        }
                                                    ) {
                                                        Icon(
                                                            imageVector = if (showConfirmPassword) {
                                                                Icons.Outlined.VisibilityOff
                                                            } else {
                                                                Icons.Outlined.Visibility
                                                            },
                                                            contentDescription = "Toggle confirm password visibility",
                                                            tint = palette.textSecondary
                                                        )
                                                    }
                                                },
                                                shape = RoundedCornerShape(12.dp),
                                                colors = editorialTextFieldColors(),
                                                modifier = Modifier.fillMaxWidth()
                                            )
                                        }

                                        SecurityToolMode.UNLOCK -> {
                                            OutlinedTextField(
                                                value = uiState.password,
                                                onValueChange = viewModel::updatePassword,
                                                label = { Text("Current PDF password") },
                                                singleLine = true,
                                                visualTransformation = if (showPassword) {
                                                    VisualTransformation.None
                                                } else {
                                                    PasswordVisualTransformation()
                                                },
                                                keyboardOptions = KeyboardOptions(
                                                    keyboardType = KeyboardType.Password,
                                                    autoCorrectEnabled = false
                                                ),
                                                trailingIcon = {
                                                    IconButton(
                                                        onClick = { showPassword = !showPassword }
                                                    ) {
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
                                        }

                                        SecurityToolMode.CLEAN_METADATA -> {
                                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                                Text(
                                                    text = "Metadata Fields to Strip",
                                                    style = MaterialTheme.typography.bodyLarge.copy(
                                                        fontWeight = FontWeight.SemiBold
                                                    ),
                                                    color = palette.textPrimary
                                                )
                                                Text(
                                                    text = "• Author, Title, Subject & Keywords\n• Creator & Producer signatures\n• Embedded XMP Metadata Stream",
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    color = palette.textSecondary
                                                )
                                            }
                                        }
                                    }

                                    InsetDivider(startPadding = 0.dp)

                                    OutlinedTextField(
                                        value = uiState.outputFileName,
                                        onValueChange = viewModel::updateOutputFileName,
                                        label = { Text("Output file name") },
                                        singleLine = true,
                                        shape = RoundedCornerShape(12.dp),
                                        colors = editorialTextFieldColors(),
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    uiState.progressPercent?.let { percent ->
        ProcessingProgressDialog(
            percent = percent,
            message = uiState.progressMessage,
            onCancel = viewModel::cancelWork
        )
    }

    uiState.successOutputUri?.let { outputUri ->
        ExportSuccessDialog(
            title = "${uiState.mode.title} Complete",
            summary = uiState.successSummary,
            outputUris = listOf(outputUri),
            onOpenPdf = { uri ->
                viewModel.dismissSuccess()
                onOpenPdf(uri)
            },
            onShare = {
                shareExportedUris(
                    context = context,
                    uris = listOf(outputUri),
                    appLockManager = appLockManager
                )
            },
            onDismiss = viewModel::dismissSuccess
        )
    }
}
