package com.offlinepdf.app.ui.lock

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.biometric.BiometricPrompt
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Backspace
import androidx.compose.material.icons.outlined.Fingerprint
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import com.offlinepdf.app.data.local.AppLockMode
import com.offlinepdf.app.data.local.PinVerificationResult
import com.offlinepdf.app.data.security.BiometricAuthHelper
import com.offlinepdf.app.ui.components.PrimaryActionButton
import com.offlinepdf.app.ui.theme.MotionSpecs
import com.offlinepdf.app.ui.theme.PdfAllTheme
import com.offlinepdf.app.ui.theme.withTabularNumbers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val PIN_LENGTH = 4

@Composable
fun AppLockOverlay(
    lockMode: AppLockMode,
    onBiometricSuccess: () -> Unit,
    onVerifyPin: suspend (String) -> Boolean,
    modifier: Modifier = Modifier,
    lockCycleId: Long = 0L,
    lockoutUntilMs: Long = 0L,
    onVerifyPinStatus: (suspend (String) -> PinVerificationResult)? = null,
    hasRecoveryKey: Boolean = false,
    recoveryLockoutUntilMs: Long = 0L,
    onVerifyRecoveryKey: (suspend (String) -> PinVerificationResult)? = null,
    onResetPinPreservingData: (suspend (String) -> String)? = null,
    onPinRecovered: (recoveredViaKey: Boolean, rotatedRecoveryKey: String) -> Unit = { _, _ -> }
) {
    val palette = PdfAllTheme.colors
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val activity = remember(context) { BiometricAuthHelper.findFragmentActivity(context) }
    val lifecycleOwner = LocalLifecycleOwner.current
    val lifecycleState by lifecycleOwner.lifecycle.currentStateAsState()
    val isWindowFocused = LocalWindowInfo.current.isWindowFocused
    val coroutineScope = rememberCoroutineScope()
    val shakeOffsetDp = remember { Animatable(0f) }

    var showPinPad by rememberSaveable(lockMode, lockCycleId) {
        mutableStateOf(lockMode == AppLockMode.PIN_ONLY)
    }
    var enteredPin by remember(lockMode, lockCycleId) { mutableStateOf("") }
    var pinError by remember(lockMode, lockCycleId) { mutableStateOf<String?>(null) }
    var isVerifyingPin by remember(lockMode, lockCycleId) { mutableStateOf(false) }
    var biometricLockedOut by remember(lockMode, lockCycleId) { mutableStateOf(false) }
    var biometricStatusHint by remember(lockMode, lockCycleId) { mutableStateOf<String?>(null) }
    var hasAutoPrompted by remember(lockMode, lockCycleId) { mutableStateOf(false) }
    var showForgotPinSheet by remember(lockMode, lockCycleId) { mutableStateOf(false) }
    var activePrompt by remember { mutableStateOf<BiometricPrompt?>(null) }
    var remainingLockoutSeconds by remember(lockoutUntilMs) { mutableIntStateOf(0) }

    LaunchedEffect(lockoutUntilMs) {
        while (true) {
            val remainingMs = lockoutUntilMs - System.currentTimeMillis()
            if (remainingMs <= 0L) {
                remainingLockoutSeconds = 0
                break
            }
            remainingLockoutSeconds = ((remainingMs + 999L) / 1000L).toInt().coerceAtLeast(1)
            delay(500L)
        }
    }

    val legacyCredentialLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            biometricLockedOut = false
            biometricStatusHint = null
            onBiometricSuccess()
        } else {
            biometricStatusHint = "Device lock verification canceled."
        }
    }

    BackHandler(enabled = true) {
        (activity ?: context as? Activity)?.moveTaskToBack(true)
    }

    fun launchBiometricPrompt(useDeviceCredentialFallback: Boolean = false) {
        val fragmentActivity = activity ?: run {
            biometricStatusHint = "Unable to open fingerprint prompt. Please retry."
            if (lockMode == AppLockMode.BOTH) {
                showPinPad = true
            }
            return
        }
        // Cleanly cancel any stale/interrupted prompt before launching a fresh one.
        activePrompt?.let { previous ->
            activePrompt = null
            runCatching { previous.cancelAuthentication() }
        }
        if (useDeviceCredentialFallback) {
            BiometricAuthHelper.authenticateWithDeviceCredential(
                activity = fragmentActivity,
                title = "Unlock OmniPDF",
                subtitle = "Confirm your phone PIN, pattern, or biometric to unlock OmniPDF",
                onSuccess = {
                    biometricLockedOut = false
                    biometricStatusHint = null
                    onBiometricSuccess()
                },
                onError = { message ->
                    biometricStatusHint = message
                },
                onLaunchLegacyIntent = { intent ->
                    legacyCredentialLauncher.launch(intent)
                }
            )
            return
        }
        val executor = ContextCompat.getMainExecutor(fragmentActivity)
        val callback = object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                activePrompt = null
                biometricLockedOut = false
                biometricStatusHint = null
                onBiometricSuccess()
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                activePrompt = null
                when (errorCode) {
                    BiometricPrompt.ERROR_NEGATIVE_BUTTON -> {
                        if (lockMode == AppLockMode.BOTH) {
                            showPinPad = true
                        }
                    }

                    BiometricPrompt.ERROR_USER_CANCELED -> {
                        biometricStatusHint = null
                    }

                    BiometricPrompt.ERROR_CANCELED -> {
                        biometricStatusHint = "Fingerprint prompt canceled. Tap below to retry."
                    }

                    BiometricPrompt.ERROR_LOCKOUT,
                    BiometricPrompt.ERROR_LOCKOUT_PERMANENT -> {
                        if (lockMode == AppLockMode.BOTH) {
                            showPinPad = true
                            biometricStatusHint = "Fingerprint temporarily locked. Enter PIN."
                        } else {
                            biometricLockedOut = true
                            biometricStatusHint = errString.toString()
                        }
                    }

                    BiometricPrompt.ERROR_NO_BIOMETRICS -> {
                        if (lockMode == AppLockMode.BOTH) {
                            showPinPad = true
                            biometricStatusHint = "No fingerprint enrolled in Android Settings"
                        } else {
                            biometricLockedOut = true
                            biometricStatusHint = "No fingerprint enrolled in Android Settings"
                        }
                    }

                    BiometricPrompt.ERROR_HW_NOT_PRESENT,
                    BiometricPrompt.ERROR_HW_UNAVAILABLE -> {
                        if (lockMode == AppLockMode.BOTH) {
                            showPinPad = true
                            biometricStatusHint = "Fingerprint sensor unavailable. Enter PIN."
                        } else {
                            biometricLockedOut = true
                            biometricStatusHint = errString.toString()
                        }
                    }

                    else -> {
                        biometricStatusHint = errString.toString()
                    }
                }
            }
        }

        val prompt = BiometricPrompt(fragmentActivity, executor, callback)
        activePrompt = prompt

        val promptInfo = BiometricAuthHelper.buildBiometricPromptInfo(
            title = "Unlock OmniPDF",
            subtitle = if (lockMode == AppLockMode.BOTH) {
                "Touch sensor or use your PIN"
            } else {
                "Touch fingerprint sensor to unlock"
            },
            negativeButtonText = if (lockMode == AppLockMode.BOTH) "Use PIN" else "Cancel"
        )

        runCatching {
            prompt.authenticate(promptInfo)
        }.onFailure {
            activePrompt = null
            biometricStatusHint = "Fingerprint prompt failed to start. Tap below to retry."
            if (lockMode == AppLockMode.BOTH) {
                showPinPad = true
            }
        }
    }

    // Wait until the activity is RESUMED and the window actually has focus (with a brief delay)
    // so unlocking the phone via a power-button/side-mounted fingerprint sensor does not
    // immediately cancel the app's biometric prompt.
    LaunchedEffect(lockMode, lockCycleId, lifecycleState, isWindowFocused) {
        if (BiometricAuthHelper.shouldAutoTriggerPrompt(
                lockMode = lockMode,
                hasAutoPrompted = hasAutoPrompted,
                showPinPad = showPinPad,
                isResumed = lifecycleState == Lifecycle.State.RESUMED,
                isWindowFocused = isWindowFocused
            )
        ) {
            delay(BiometricAuthHelper.AUTO_PROMPT_FOCUS_DELAY_MS)
            if (BiometricAuthHelper.shouldAutoTriggerPrompt(
                    lockMode = lockMode,
                    hasAutoPrompted = hasAutoPrompted,
                    showPinPad = showPinPad,
                    isResumed = lifecycleState == Lifecycle.State.RESUMED,
                    isWindowFocused = isWindowFocused
                )
            ) {
                hasAutoPrompted = true
                launchBiometricPrompt(useDeviceCredentialFallback = false)
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            runCatching { activePrompt?.cancelAuthentication() }
            activePrompt = null
        }
    }

    fun triggerPinShake() {
        coroutineScope.launch {
            val keyframes = listOf(-14f, 14f, -8f, 8f, 0f)
            val stepMs = MotionSpecs.StandardDuration / keyframes.size
            keyframes.forEach { target ->
                shakeOffsetDp.animateTo(target, animationSpec = tween(stepMs))
            }
        }
    }

    fun handleDigitTap(digit: String) {
        if (isVerifyingPin || remainingLockoutSeconds > 0 || enteredPin.length >= PIN_LENGTH) return
        pinError = null
        val updated = enteredPin + digit
        enteredPin = updated
        if (updated.length == PIN_LENGTH) {
            isVerifyingPin = true
            coroutineScope.launch {
                val verification = if (onVerifyPinStatus != null) {
                    onVerifyPinStatus(updated)
                } else {
                    if (onVerifyPin(updated)) {
                        PinVerificationResult.Success
                    } else {
                        PinVerificationResult.Incorrect(1, 4)
                    }
                }

                when (verification) {
                    PinVerificationResult.Success -> Unit
                    is PinVerificationResult.Incorrect -> {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        pinError = if (verification.remainingAttemptsBeforeLockout in 1..2) {
                            "Incorrect PIN (${verification.remainingAttemptsBeforeLockout} attempts left)"
                        } else {
                            "Incorrect PIN"
                        }
                        enteredPin = ""
                        triggerPinShake()
                    }

                    is PinVerificationResult.LockedOut -> {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        pinError = "Too many attempts. Wait ${verification.remainingSeconds}s"
                        enteredPin = ""
                        triggerPinShake()
                    }
                }
                isVerifyingPin = false
            }
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(palette.background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 24.dp, vertical = 24.dp)
    ) {
        if (showPinPad) {
            val isCooldownActive = remainingLockoutSeconds > 0
            val statusMessage = when {
                isCooldownActive -> "Too many wrong attempts. Try again in ${remainingLockoutSeconds}s"
                pinError != null -> pinError
                biometricStatusHint != null -> biometricStatusHint
                else -> " "
            }
            val isErrorState = isCooldownActive || pinError != null

            Column(
                modifier = Modifier.fillMaxSize(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.padding(top = 32.dp)
                ) {
                    AppLockLogo(size = 68.dp)
                    Spacer(modifier = Modifier.height(16.dp))
                    Text(
                        text = "OmniPDF",
                        style = MaterialTheme.typography.titleLarge,
                        color = palette.textPrimary
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Enter your 4-digit PIN",
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.textSecondary
                    )

                    Spacer(modifier = Modifier.height(28.dp))

                    PinDotsRow(
                        enteredCount = enteredPin.length,
                        totalDigits = PIN_LENGTH,
                        isError = isErrorState,
                        modifier = Modifier.graphicsLayer {
                            translationX = shakeOffsetDp.value.dp.toPx()
                        }
                    )

                    Spacer(modifier = Modifier.height(14.dp))

                    Text(
                        text = statusMessage ?: " ",
                        style = MaterialTheme.typography.bodyMedium.withTabularNumbers(),
                        color = if (isErrorState) palette.pdfRed else palette.textSecondary,
                        textAlign = TextAlign.Center
                    )
                }

                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    PinNumberPad(
                        showFingerprintShortcut = lockMode == AppLockMode.BOTH,
                        padEnabled = !isCooldownActive && !isVerifyingPin,
                        onDigitClick = ::handleDigitTap,
                        onBackspaceClick = {
                            if (!isVerifyingPin && !isCooldownActive && enteredPin.isNotEmpty()) {
                                pinError = null
                                enteredPin = enteredPin.dropLast(1)
                            }
                        },
                        onFingerprintClick = {
                            hasAutoPrompted = true
                            showPinPad = false
                            launchBiometricPrompt(useDeviceCredentialFallback = false)
                        }
                    )
                    if (onResetPinPreservingData != null) {
                        TextButton(onClick = { showForgotPinSheet = true }) {
                            Text(
                                text = "Forgot PIN?",
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontWeight = FontWeight.Medium
                                ),
                                color = palette.textSecondary
                            )
                        }
                    }
                }
            }
        } else {
            Column(
                modifier = Modifier.fillMaxSize(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                Spacer(modifier = Modifier.height(24.dp))

                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    AppLockLogo(size = 72.dp)
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "OmniPDF",
                        style = MaterialTheme.typography.titleLarge,
                        color = palette.textPrimary
                    )
                    Text(
                        text = biometricStatusHint
                            ?: "Touch the fingerprint sensor to access your documents.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.textSecondary,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(horizontal = 16.dp)
                    )
                }

                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    PrimaryActionButton(
                        text = "Unlock with Fingerprint",
                        onClick = {
                            hasAutoPrompted = true
                            launchBiometricPrompt(useDeviceCredentialFallback = false)
                        },
                        modifier = Modifier.fillMaxWidth()
                    )

                    if (lockMode == AppLockMode.BOTH) {
                        TextButton(onClick = { showPinPad = true }) {
                            Text(
                                text = "Use PIN Instead",
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontWeight = FontWeight.SemiBold
                                ),
                                color = palette.textPrimary
                            )
                        }
                    } else if (biometricLockedOut && BiometricAuthHelper.canUseDeviceCredential(context)) {
                        TextButton(
                            onClick = { launchBiometricPrompt(useDeviceCredentialFallback = true) }
                        ) {
                            Text(
                                text = "Use Device PIN / Pattern",
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontWeight = FontWeight.SemiBold
                                ),
                                color = palette.textPrimary
                            )
                        }
                    }
                }
            }
        }
        if (showForgotPinSheet && onResetPinPreservingData != null) {
            ForgotPinBottomSheet(
                activity = activity,
                hasRecoveryKey = hasRecoveryKey,
                recoveryLockoutUntilMs = recoveryLockoutUntilMs,
                onVerifyRecoveryKey = onVerifyRecoveryKey ?: {
                    PinVerificationResult.Incorrect(1, 4)
                },
                onResetPinPreservingData = onResetPinPreservingData,
                onRecovered = { recoveredViaKey, rotatedKey ->
                    showForgotPinSheet = false
                    enteredPin = ""
                    pinError = null
                    onPinRecovered(recoveredViaKey, rotatedKey)
                },
                onDismiss = { showForgotPinSheet = false }
            )
        }
    }
}

@Composable
private fun AppLockLogo(
    size: Dp,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val palette = PdfAllTheme.colors
    val density = LocalDensity.current
    val sizePx = with(density) { size.roundToPx() }.coerceAtLeast(1)
    // Load via PackageManager + toBitmap to safely handle <adaptive-icon> XML without crashing painterResource.
    val logoBitmap = remember(context, sizePx) {
        runCatching {
            val drawable = context.packageManager.getApplicationIcon(context.packageName)
            drawable.toBitmap(width = sizePx, height = sizePx).asImageBitmap()
        }.getOrNull()
    }
    val squircle = RoundedCornerShape(18.dp)
    Box(
        modifier = modifier
            .size(size)
            .clip(squircle)
            .background(palette.elevatedSurface)
            .border(0.5.dp, palette.hairline, squircle),
        contentAlignment = Alignment.Center
    ) {
        if (logoBitmap != null) {
            Image(
                bitmap = logoBitmap,
                contentDescription = "OmniPDF",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Icon(
                imageVector = Icons.Outlined.Lock,
                contentDescription = "OmniPDF",
                tint = palette.textPrimary,
                modifier = Modifier.size(size * 0.45f)
            )
        }
    }
}

@Composable
fun PinDotsRow(
    enteredCount: Int,
    modifier: Modifier = Modifier,
    totalDigits: Int = PIN_LENGTH,
    isError: Boolean = false
) {
    val palette = PdfAllTheme.colors
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(18.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        repeat(totalDigits) { index ->
            val filled = index < enteredCount
            val dotScale by animateFloatAsState(
                targetValue = if (filled) 1f else 0.72f,
                animationSpec = MotionSpecs.SnappySpring,
                label = "pin_dot_scale"
            )
            val dotColor by animateColorAsState(
                targetValue = when {
                    isError -> palette.pdfRed
                    filled -> palette.textPrimary
                    else -> Color.Transparent
                },
                animationSpec = tween(MotionSpecs.FastDuration),
                label = "pin_dot_fill"
            )
            val borderColor by animateColorAsState(
                targetValue = when {
                    isError -> palette.pdfRed
                    filled -> palette.textPrimary
                    else -> palette.textTertiary
                },
                animationSpec = tween(MotionSpecs.FastDuration),
                label = "pin_dot_border"
            )

            Box(
                modifier = Modifier
                    .size(14.dp)
                    .graphicsLayer {
                        scaleX = dotScale
                        scaleY = dotScale
                    }
                    .clip(CircleShape)
                    .background(dotColor, CircleShape)
                    .border(1.5.dp, borderColor, CircleShape)
            )
        }
    }
}

@Composable
fun PinNumberPad(
    showFingerprintShortcut: Boolean,
    onDigitClick: (String) -> Unit,
    onBackspaceClick: () -> Unit,
    onFingerprintClick: () -> Unit = {},
    padEnabled: Boolean = true
) {
    val palette = PdfAllTheme.colors
    val haptic = LocalHapticFeedback.current
    Column(
        verticalArrangement = Arrangement.spacedBy(14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.padding(bottom = 12.dp)
    ) {
        val rows = listOf(
            listOf("1", "2", "3"),
            listOf("4", "5", "6"),
            listOf("7", "8", "9")
        )
        rows.forEach { rowDigits ->
            Row(horizontalArrangement = Arrangement.spacedBy(22.dp)) {
                rowDigits.forEach { digit ->
                    PinKeyButton(
                        label = digit,
                        enabled = padEnabled,
                        onClick = { onDigitClick(digit) }
                    )
                }
            }
        }

        Row(
            horizontalArrangement = Arrangement.spacedBy(22.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val actionKeyBg = if (palette.isDark) MaterialTheme.colorScheme.surfaceContainer else palette.elevatedSurface
            val actionKeyBorder = if (palette.isDark) MaterialTheme.colorScheme.outlineVariant else Color.Transparent
            if (showFingerprintShortcut) {
                Box(
                    modifier = Modifier
                        .size(68.dp)
                        .clip(CircleShape)
                        .background(actionKeyBg)
                        .border(0.5.dp, actionKeyBorder, CircleShape)
                        .clickable {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onFingerprintClick()
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Fingerprint,
                        contentDescription = "Unlock with fingerprint",
                        tint = palette.textPrimary,
                        modifier = Modifier.size(24.dp)
                    )
                }
            } else {
                Spacer(modifier = Modifier.size(68.dp))
            }

            PinKeyButton(
                label = "0",
                enabled = padEnabled,
                onClick = { onDigitClick("0") }
            )

            Box(
                modifier = Modifier
                    .size(68.dp)
                    .alpha(if (padEnabled) 1f else 0.45f)
                    .clip(CircleShape)
                    .background(actionKeyBg)
                    .border(0.5.dp, actionKeyBorder, CircleShape)
                    .clickable(enabled = padEnabled) {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onBackspaceClick()
                    },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.Backspace,
                    contentDescription = "Delete digit",
                    tint = palette.textSecondary,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}

@Composable
private fun PinKeyButton(
    label: String,
    enabled: Boolean,
    onClick: () -> Unit
) {
    val palette = PdfAllTheme.colors
    val haptic = LocalHapticFeedback.current
    val keyBg = if (palette.isDark) MaterialTheme.colorScheme.surfaceContainer else palette.elevatedSurface
    val keyBorder = if (palette.isDark) MaterialTheme.colorScheme.outlineVariant else Color.Transparent
    Box(
        modifier = Modifier
            .size(68.dp)
            .alpha(if (enabled) 1f else 0.45f)
            .clip(CircleShape)
            .background(keyBg)
            .border(0.5.dp, keyBorder, CircleShape)
            .clickable(enabled = enabled) {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onClick()
            },
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.headlineSmall.withTabularNumbers(),
            fontSize = 24.sp,
            fontWeight = FontWeight.Medium,
            color = palette.textPrimary
        )
    }
}
