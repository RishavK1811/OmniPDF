package com.offlinepdf.app.ui.lock

import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import androidx.fragment.app.FragmentActivity
import com.offlinepdf.app.data.local.AppLockPreferences
import com.offlinepdf.app.data.local.PinVerificationResult
import com.offlinepdf.app.data.security.BiometricAuthHelper
import com.offlinepdf.app.data.security.SecureClipboardHelper
import com.offlinepdf.app.ui.components.PrimaryActionButton
import com.offlinepdf.app.ui.components.editorialTextFieldColors
import com.offlinepdf.app.ui.theme.PdfAllTheme
import com.offlinepdf.app.ui.theme.withTabularNumbers
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface RecoveryClipboardEntryPoint {
    fun secureClipboardHelper(): SecureClipboardHelper
}

private enum class ForgotPinStep {
    CHOOSE_METHOD,
    ENTER_RECOVERY_KEY,
    SET_NEW_PIN,
    CONFIRM_NEW_PIN
}

@Composable
fun RecoveryKeyDisplayDialog(
    recoveryKey: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    isRotation: Boolean = false,
    requireAcknowledgement: Boolean = false
) {
    val palette = PdfAllTheme.colors
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val secureClipboardHelper = remember(context) {
        runCatching {
            EntryPointAccessors.fromApplication(
                context.applicationContext,
                RecoveryClipboardEntryPoint::class.java
            ).secureClipboardHelper()
        }.getOrNull()
    }
    var copied by remember(recoveryKey) { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = { if (!requireAcknowledgement) onDismiss() },
        properties = DialogProperties(
            dismissOnBackPress = !requireAcknowledgement,
            dismissOnClickOutside = !requireAcknowledgement
        ),
        modifier = modifier,
        containerColor = palette.surface,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = Icons.Outlined.Key,
                    contentDescription = null,
                    tint = palette.pdfRed,
                    modifier = Modifier.size(22.dp)
                )
                Text(
                    text = if (isRotation) "New Recovery Key Saved" else "Save Your Offline Recovery Key",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = palette.textPrimary
                )
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = if (isRotation) {
                        "Your previous recovery key is now invalid. Save this new key somewhere safe — it will only be shown once."
                    } else {
                        "Store this key somewhere safe. If you forget your PIN, it lets you reset it offline without losing your PDFs, bookmarks, or signatures. It will only be shown once."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary
                )

                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = palette.elevatedSurface,
                    border = BorderStroke(1.dp, palette.hairline),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = recoveryKey,
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.2.sp
                        ),
                        color = palette.textPrimary,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 14.dp, horizontal = 12.dp)
                    )
                }

                OutlinedButton(
                    onClick = {
                        coroutineScope.launch {
                            val didCopy = runCatching {
                                secureClipboardHelper?.copySensitiveText(
                                    text = recoveryKey,
                                    label = "OmniPDF Recovery Key",
                                    forceAutoClear = true
                                )
                            }.isSuccess && secureClipboardHelper != null
                            if (didCopy) {
                                copied = true
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.ContentCopy,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(text = if (copied) "Copied · clears in 45s" else "Copy Key")
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(
                    text = "I've Saved It",
                    color = palette.pdfRed,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ForgotPinBottomSheet(
    activity: FragmentActivity?,
    hasRecoveryKey: Boolean,
    recoveryLockoutUntilMs: Long,
    onVerifyRecoveryKey: suspend (String) -> PinVerificationResult,
    onResetPinPreservingData: suspend (String) -> String,
    onRecovered: (recoveredViaKey: Boolean, rotatedRecoveryKey: String) -> Unit,
    onDismiss: () -> Unit
) {
    val palette = PdfAllTheme.colors
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val coroutineScope = rememberCoroutineScope()
    val hasDeviceLock = remember(context) { BiometricAuthHelper.isDeviceScreenLockSet(context) }

    var step by remember { mutableStateOf(ForgotPinStep.CHOOSE_METHOD) }
    var recoveredViaKey by remember { mutableStateOf(false) }
    var recoveryInput by remember { mutableStateOf("") }
    var statusError by remember { mutableStateOf<String?>(null) }
    var isBusy by remember { mutableStateOf(false) }
    var newPinDraft by remember { mutableStateOf("") }
    var pinDigits by remember { mutableStateOf("") }
    var remainingRecoveryLockoutSeconds by remember(recoveryLockoutUntilMs) { mutableIntStateOf(0) }

    LaunchedEffect(recoveryLockoutUntilMs) {
        while (true) {
            val remainingMs = recoveryLockoutUntilMs - System.currentTimeMillis()
            if (remainingMs <= 0L) {
                remainingRecoveryLockoutSeconds = 0
                break
            }
            remainingRecoveryLockoutSeconds = ((remainingMs + 999L) / 1000L).toInt().coerceAtLeast(1)
            delay(500L)
        }
    }

    val legacyCredentialLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            recoveredViaKey = false
            statusError = null
            pinDigits = ""
            step = ForgotPinStep.SET_NEW_PIN
        } else {
            statusError = "Device lock verification canceled."
        }
    }

    ModalBottomSheet(
        onDismissRequest = { if (!isBusy) onDismiss() },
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
                .padding(horizontal = 24.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            when (step) {
                ForgotPinStep.CHOOSE_METHOD -> {
                    Text(
                        text = "Forgot PIN?",
                        style = MaterialTheme.typography.titleLarge,
                        color = palette.textPrimary
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = palette.elevatedSurface,
                        border = BorderStroke(0.5.dp, palette.hairline),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Shield,
                                contentDescription = null,
                                tint = palette.pdfRed,
                                modifier = Modifier.size(20.dp)
                            )
                            Text(
                                text = "Resetting your PIN will NOT delete your PDFs, bookmarks, signatures, or app data.",
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.textSecondary
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(16.dp))

                    RecoveryOptionRow(
                        icon = Icons.Outlined.PhoneAndroid,
                        title = "Verify with Phone Lock",
                        subtitle = if (hasDeviceLock) {
                            "Use your phone PIN, pattern, password, or biometric"
                        } else {
                            "Enable a screen lock in Android Settings to use this option"
                        },
                        enabled = hasDeviceLock && activity != null,
                        onClick = {
                            val hostActivity = activity ?: return@RecoveryOptionRow
                            statusError = null
                            BiometricAuthHelper.authenticateWithDeviceCredential(
                                activity = hostActivity,
                                onSuccess = {
                                    recoveredViaKey = false
                                    statusError = null
                                    pinDigits = ""
                                    step = ForgotPinStep.SET_NEW_PIN
                                },
                                onError = { message ->
                                    statusError = message
                                },
                                onLaunchLegacyIntent = { intent ->
                                    legacyCredentialLauncher.launch(intent)
                                }
                            )
                        }
                    )

                    HorizontalDivider(thickness = 0.5.dp, color = palette.hairline)

                    RecoveryOptionRow(
                        icon = Icons.Outlined.Key,
                        title = "Use 16-Character Recovery Key",
                        subtitle = if (hasRecoveryKey) {
                            "Enter the offline key saved when you enabled App Lock"
                        } else {
                            "No offline recovery key configured"
                        },
                        enabled = hasRecoveryKey,
                        onClick = {
                            statusError = null
                            step = ForgotPinStep.ENTER_RECOVERY_KEY
                        }
                    )

                    if (statusError != null) {
                        Spacer(modifier = Modifier.height(10.dp))
                        Text(
                            text = statusError.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.pdfRed,
                            textAlign = TextAlign.Center
                        )
                    }

                    Spacer(modifier = Modifier.height(12.dp))
                    TextButton(onClick = onDismiss) {
                        Text("Cancel", color = palette.textSecondary)
                    }
                }

                ForgotPinStep.ENTER_RECOVERY_KEY -> {
                    val isLockedOut = remainingRecoveryLockoutSeconds > 0
                    Text(
                        text = "Enter Recovery Key",
                        style = MaterialTheme.typography.titleLarge,
                        color = palette.textPrimary
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Enter your 16-character key (hyphens optional).",
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.textSecondary,
                        textAlign = TextAlign.Center
                    )
                    Spacer(modifier = Modifier.height(16.dp))

                    OutlinedTextField(
                        value = recoveryInput,
                        onValueChange = { updated ->
                            recoveryInput = updated.uppercase(Locale.US)
                            statusError = null
                        },
                        enabled = !isBusy && !isLockedOut,
                        singleLine = true,
                        label = { Text("XXXX-XXXX-XXXX-XXXX") },
                        textStyle = MaterialTheme.typography.bodyLarge.copy(
                            fontFamily = FontFamily.Monospace,
                            letterSpacing = 0.8.sp
                        ),
                        keyboardOptions = KeyboardOptions(
                            capitalization = KeyboardCapitalization.Characters,
                            keyboardType = KeyboardType.Password,
                            autoCorrectEnabled = false
                        ),
                        colors = editorialTextFieldColors(),
                        modifier = Modifier.fillMaxWidth()
                    )

                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = when {
                            isLockedOut -> "Too many attempts. Wait ${remainingRecoveryLockoutSeconds}s"
                            statusError != null -> statusError.orEmpty()
                            else -> " "
                        },
                        style = MaterialTheme.typography.bodySmall.withTabularNumbers(),
                        color = if (isLockedOut || statusError != null) palette.pdfRed else Color.Transparent,
                        textAlign = TextAlign.Center
                    )

                    Spacer(modifier = Modifier.height(12.dp))
                    PrimaryActionButton(
                        text = if (isBusy) "Verifying..." else "Verify Recovery Key",
                        enabled = !isBusy && !isLockedOut &&
                            AppLockPreferences.normalizeRecoveryKey(recoveryInput).isNotEmpty(),
                        onClick = {
                            isBusy = true
                            statusError = null
                            coroutineScope.launch {
                                when (val res = onVerifyRecoveryKey(recoveryInput)) {
                                    PinVerificationResult.Success -> {
                                        recoveredViaKey = true
                                        pinDigits = ""
                                        statusError = null
                                        step = ForgotPinStep.SET_NEW_PIN
                                    }

                                    is PinVerificationResult.Incorrect -> {
                                        statusError = if (res.remainingAttemptsBeforeLockout in 1..2) {
                                            "Invalid recovery key (${res.remainingAttemptsBeforeLockout} attempts left)"
                                        } else {
                                            "Invalid recovery key"
                                        }
                                    }

                                    is PinVerificationResult.LockedOut -> {
                                        statusError = "Too many attempts. Wait ${res.remainingSeconds}s"
                                    }
                                }
                                isBusy = false
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    )

                    TextButton(
                        onClick = {
                            statusError = null
                            step = ForgotPinStep.CHOOSE_METHOD
                        },
                        enabled = !isBusy
                    ) {
                        Text("Back", color = palette.textSecondary)
                    }
                }

                ForgotPinStep.SET_NEW_PIN,
                ForgotPinStep.CONFIRM_NEW_PIN -> {
                    val isConfirm = step == ForgotPinStep.CONFIRM_NEW_PIN
                    Text(
                        text = if (isConfirm) "Confirm New PIN" else "Set New PIN",
                        style = MaterialTheme.typography.titleLarge,
                        color = palette.textPrimary
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = if (isConfirm) {
                            "Re-enter your new 4-digit PIN"
                        } else {
                            "Choose a new 4-digit PIN — all app data stays safe"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.textSecondary,
                        textAlign = TextAlign.Center
                    )
                    Spacer(modifier = Modifier.height(16.dp))

                    PinDotsRow(
                        enteredCount = pinDigits.length,
                        totalDigits = 4,
                        isError = statusError != null
                    )

                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = statusError ?: " ",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (statusError != null) palette.pdfRed else Color.Transparent,
                        textAlign = TextAlign.Center
                    )
                    Spacer(modifier = Modifier.height(12.dp))

                    PinNumberPad(
                        showFingerprintShortcut = false,
                        padEnabled = !isBusy,
                        onDigitClick = { digit ->
                            if (isBusy || pinDigits.length >= 4) return@PinNumberPad
                            statusError = null
                            val updated = pinDigits + digit
                            pinDigits = updated
                            if (updated.length == 4) {
                                if (!isConfirm) {
                                    newPinDraft = updated
                                    pinDigits = ""
                                    step = ForgotPinStep.CONFIRM_NEW_PIN
                                } else if (updated != newPinDraft) {
                                    newPinDraft = ""
                                    pinDigits = ""
                                    statusError = "PINs did not match. Try again."
                                    step = ForgotPinStep.SET_NEW_PIN
                                } else {
                                    isBusy = true
                                    coroutineScope.launch {
                                        val resetResult = try {
                                            Result.success(onResetPinPreservingData(updated))
                                        } catch (e: CancellationException) {
                                            throw e
                                        } catch (t: Throwable) {
                                            Result.failure(t)
                                        }
                                        isBusy = false
                                        resetResult
                                            .onSuccess { rotatedKey ->
                                                onRecovered(recoveredViaKey, rotatedKey)
                                            }
                                            .onFailure {
                                                pinDigits = ""
                                                statusError = "Unable to reset PIN right now. Please try again."
                                            }
                                    }
                                }
                            }
                        },
                        onBackspaceClick = {
                            if (!isBusy && pinDigits.isNotEmpty()) {
                                statusError = null
                                pinDigits = pinDigits.dropLast(1)
                            }
                        }
                    )

                    TextButton(onClick = onDismiss, enabled = !isBusy) {
                        Text("Cancel", color = palette.textSecondary)
                    }
                }
            }
        }
    }
}

@Composable
private fun RecoveryOptionRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    enabled: Boolean,
    onClick: () -> Unit
) {
    val palette = PdfAllTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (enabled) 1f else 0.5f)
            .clip(RoundedCornerShape(12.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(vertical = 14.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Surface(
            modifier = Modifier.size(40.dp),
            shape = RoundedCornerShape(10.dp),
            color = palette.pdfRed.copy(alpha = 0.12f)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = palette.pdfRed,
                modifier = Modifier.padding(9.dp)
            )
        }
        Spacer(modifier = Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                color = palette.textPrimary
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = palette.textSecondary
            )
        }
    }
}
