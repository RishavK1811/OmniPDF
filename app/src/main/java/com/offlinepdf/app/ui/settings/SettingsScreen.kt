package com.offlinepdf.app.ui.settings

import androidx.biometric.BiometricPrompt
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.ContentPasteOff
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Fingerprint
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Pin
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material.icons.outlined.TextFields
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.offlinepdf.app.R
import com.offlinepdf.app.data.local.BiometricStatus
import com.offlinepdf.app.data.security.BiometricAuthHelper
import com.offlinepdf.app.data.local.ThemePreference
import com.offlinepdf.app.data.security.UpdateCheckHelper
import com.offlinepdf.app.ui.components.InsetDivider
import com.offlinepdf.app.ui.components.InsetGroupedCard
import com.offlinepdf.app.ui.components.SectionMicroHeader
import com.offlinepdf.app.ui.components.SegmentedPillSelector
import com.offlinepdf.app.ui.lock.PinDotsRow
import com.offlinepdf.app.ui.lock.PinNumberPad
import com.offlinepdf.app.ui.lock.RecoveryKeyDisplayDialog
import com.offlinepdf.app.ui.theme.AppFontOption
import com.offlinepdf.app.ui.theme.CategoryTint
import com.offlinepdf.app.ui.theme.MotionSpecs
import com.offlinepdf.app.ui.theme.PdfAllTheme
import com.offlinepdf.app.ui.theme.fontFamilyFor

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    onBack: (() -> Unit)? = null,
    bottomBarPadding: PaddingValues = PaddingValues(0.dp),
    viewModel: SettingsViewModel = hiltViewModel()
) {
    val palette = PdfAllTheme.colors
    val categories = PdfAllTheme.categories
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    var showLockOptions by remember(uiState.lockMode.isEnabled) {
        mutableStateOf(uiState.lockMode.isEnabled)
    }
    var showFontSheet by remember { mutableStateOf(false) }
    var showLicensesSheet by remember { mutableStateOf(false) }
    var activePrompt by remember { mutableStateOf<BiometricPrompt?>(null) }
    val context = LocalContext.current
    val activity = remember(context) { BiometricAuthHelper.findFragmentActivity(context) }
    val snackbarHostState = remember { SnackbarHostState() }
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val versionName = remember(context) { UpdateCheckHelper.getInstalledVersionName(context) }

    fun cancelActivePrompt() {
        activePrompt?.let { prompt ->
            activePrompt = null
            runCatching { prompt.cancelAuthentication() }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            cancelActivePrompt()
        }
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        viewModel.refreshBiometricStatus()
    }

    LaunchedEffect(viewModel) {
        viewModel.messages.collect { message ->
            snackbarHostState.showSnackbar(message)
        }
    }

    fun verifyBiometricToEnable() {
        val fragmentActivity = activity ?: return
        cancelActivePrompt()
        val executor = ContextCompat.getMainExecutor(fragmentActivity)
        val prompt = BiometricPrompt(
            fragmentActivity,
            executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    activePrompt = null
                    viewModel.onFingerprintConfirmedEnable()
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    activePrompt = null
                    if (errorCode != BiometricPrompt.ERROR_USER_CANCELED &&
                        errorCode != BiometricPrompt.ERROR_NEGATIVE_BUTTON &&
                        errorCode != BiometricPrompt.ERROR_CANCELED
                    ) {
                        viewModel.showMessage(errString.toString())
                    }
                }
            }
        )
        val promptInfo = BiometricAuthHelper.buildBiometricPromptInfo(
            title = "Enable Fingerprint Lock",
            subtitle = "Verify your fingerprint to turn on instant biometric unlock",
            negativeButtonText = "Cancel"
        )
        activePrompt = prompt
        runCatching { prompt.authenticate(promptInfo) }
            .onFailure {
                activePrompt = null
                viewModel.showMessage("Unable to start fingerprint verification.")
            }
    }

    fun verifyBiometricToDisable() {
        val canFallbackToPin = uiState.lockMode.usesPin
        val fragmentActivity = activity ?: run {
            if (canFallbackToPin) {
                viewModel.onFingerprintDisableViaPinRequested()
            } else {
                viewModel.showMessage("Unable to start fingerprint verification.")
            }
            return
        }
        cancelActivePrompt()
        val executor = ContextCompat.getMainExecutor(fragmentActivity)
        val prompt = BiometricPrompt(
            fragmentActivity,
            executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    activePrompt = null
                    viewModel.disableFingerprintLock()
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    activePrompt = null
                    when (errorCode) {
                        BiometricPrompt.ERROR_NEGATIVE_BUTTON,
                        BiometricPrompt.ERROR_LOCKOUT,
                        BiometricPrompt.ERROR_LOCKOUT_PERMANENT,
                        BiometricPrompt.ERROR_NO_BIOMETRICS,
                        BiometricPrompt.ERROR_HW_NOT_PRESENT,
                        BiometricPrompt.ERROR_HW_UNAVAILABLE -> {
                            if (canFallbackToPin) {
                                viewModel.onFingerprintDisableViaPinRequested()
                            } else if (errorCode != BiometricPrompt.ERROR_NEGATIVE_BUTTON) {
                                viewModel.showMessage(errString.toString())
                            }
                        }

                        BiometricPrompt.ERROR_USER_CANCELED,
                        BiometricPrompt.ERROR_CANCELED -> Unit

                        else -> viewModel.showMessage(errString.toString())
                    }
                }
            }
        )
        val promptInfo = BiometricAuthHelper.buildBiometricPromptInfo(
            title = "Disable Fingerprint Lock",
            subtitle = "Verify your identity to turn off fingerprint unlock",
            negativeButtonText = if (canFallbackToPin) "Use PIN" else "Cancel"
        )
        activePrompt = prompt
        runCatching { prompt.authenticate(promptInfo) }
            .onFailure {
                activePrompt = null
                if (canFallbackToPin) {
                    viewModel.onFingerprintDisableViaPinRequested()
                } else {
                    viewModel.showMessage("Unable to start fingerprint verification.")
                }
            }
    }

    fun verifyBiometricToRegenerateRecoveryKey() {
        val fragmentActivity = activity ?: return
        cancelActivePrompt()
        val executor = ContextCompat.getMainExecutor(fragmentActivity)
        val prompt = BiometricPrompt(
            fragmentActivity,
            executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    activePrompt = null
                    viewModel.onBiometricVerifiedRegenerateRecoveryKey()
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    activePrompt = null
                    if (errorCode != BiometricPrompt.ERROR_USER_CANCELED &&
                        errorCode != BiometricPrompt.ERROR_NEGATIVE_BUTTON &&
                        errorCode != BiometricPrompt.ERROR_CANCELED
                    ) {
                        viewModel.showMessage(errString.toString())
                    }
                }
            }
        )
        val promptInfo = BiometricAuthHelper.buildBiometricPromptInfo(
            title = "Verify Fingerprint",
            subtitle = "Confirm your identity to generate a new recovery key",
            negativeButtonText = "Cancel"
        )
        activePrompt = prompt
        runCatching { prompt.authenticate(promptInfo) }
            .onFailure {
                activePrompt = null
                viewModel.showMessage("Unable to start fingerprint verification.")
            }
    }

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .padding(bottom = bottomBarPadding.calculateBottomPadding())
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = palette.background,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            Column {
                LargeTopAppBar(
                    title = {
                        Text(
                            text = "Settings",
                            style = if (scrollBehavior.state.collapsedFraction > 0.5f) {
                                MaterialTheme.typography.titleMedium
                            } else {
                                MaterialTheme.typography.headlineMedium
                            },
                            color = palette.textPrimary
                        )
                    },
                    navigationIcon = {
                        if (onBack != null) {
                            IconButton(onClick = onBack) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                                    contentDescription = "Back",
                                    tint = palette.textPrimary
                                )
                            }
                        }
                    },
                    scrollBehavior = scrollBehavior,
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = palette.background,
                        scrolledContainerColor = palette.background,
                        titleContentColor = palette.textPrimary,
                        navigationIconContentColor = palette.textPrimary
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
            item(key = "appearance") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SectionMicroHeader(text = "Appearance")
                    InsetGroupedCard(cornerRadius = 20.dp) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Text(
                                text = "Theme",
                                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                                color = palette.textPrimary
                            )
                            Spacer(modifier = Modifier.height(10.dp))
                            SegmentedPillSelector(
                                items = ThemePreference.entries,
                                selectedItem = uiState.themePreference,
                                itemLabel = { it.label },
                                onItemSelected = viewModel::selectThemePreference,
                                activeThumbColor = palette.primaryAction,
                                activeTextColor = palette.onPrimaryAction,
                                activeBorderColor = palette.primaryAction
                            )
                        }
                        InsetDivider(startPadding = 68.dp)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { showFontSheet = true }
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            TintedIconContainer(
                                icon = Icons.Outlined.TextFields,
                                tint = categories.lavender
                            )
                            Spacer(modifier = Modifier.width(14.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "App Font",
                                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                                    color = palette.textPrimary
                                )
                                Text(
                                    text = uiState.appFontOption.displayName,
                                    style = MaterialTheme.typography.bodyMedium.copy(
                                        fontFamily = fontFamilyFor(uiState.appFontOption)
                                    ),
                                    color = palette.textSecondary
                                )
                            }
                            Icon(
                                imageVector = Icons.Outlined.ChevronRight,
                                contentDescription = null,
                                tint = palette.textTertiary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }

            item(key = "app_security") {
                val bioAvailable = uiState.biometricStatus == BiometricStatus.AVAILABLE
                val bioSubtitle = when (uiState.biometricStatus) {
                    BiometricStatus.AVAILABLE -> "Instant touch unlock on wake"
                    BiometricStatus.NONE_ENROLLED -> "No fingerprint enrolled in Android Settings"
                    BiometricStatus.NO_HARDWARE -> "Biometric hardware unavailable"
                    BiometricStatus.HARDWARE_UNAVAILABLE -> "Biometric sensor temporarily unavailable"
                }

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SectionMicroHeader(text = "App Security")
                    InsetGroupedCard(cornerRadius = 20.dp) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { showLockOptions = !showLockOptions }
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            TintedIconContainer(
                                icon = Icons.Outlined.Lock,
                                tint = categories.sky
                            )
                            Spacer(modifier = Modifier.width(14.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "App Lock",
                                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                                    color = palette.textPrimary
                                )
                                Text(
                                    text = if (uiState.lockMode.isEnabled) {
                                        "Locks immediately on exit"
                                    } else {
                                        "Tap to enable PIN or fingerprint"
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = palette.textSecondary
                                )
                            }
                            Surface(
                                shape = RoundedCornerShape(50),
                                color = if (uiState.lockMode.isEnabled) {
                                    palette.primarySoft
                                } else {
                                    palette.elevatedSurface
                                }
                            ) {
                                Text(
                                    text = uiState.lockMode.displayName,
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = if (uiState.lockMode.isEnabled) {
                                        palette.primaryAction
                                    } else {
                                        palette.textSecondary
                                    },
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                )
                            }
                            Spacer(modifier = Modifier.width(4.dp))
                            Icon(
                                imageVector = if (showLockOptions) {
                                    Icons.Outlined.ExpandLess
                                } else {
                                    Icons.Outlined.ExpandMore
                                },
                                contentDescription = if (showLockOptions) {
                                    "Hide lock options"
                                } else {
                                    "Show lock options"
                                },
                                tint = palette.textTertiary,
                                modifier = Modifier.size(20.dp)
                            )
                        }

                        AnimatedVisibility(
                            visible = showLockOptions,
                            enter = expandVertically(
                                tween(MotionSpecs.StandardDuration, easing = MotionSpecs.EmphasizedDecelerate)
                            ) + fadeIn(tween(MotionSpecs.FastDuration)),
                            exit = shrinkVertically(
                                tween(MotionSpecs.FastDuration, easing = MotionSpecs.CrispEasing)
                            ) + fadeOut(tween(MotionSpecs.FastDuration))
                        ) {
                            Column {
                                InsetDivider(startPadding = 68.dp)

                                SettingsSwitchRow(
                                    icon = Icons.Outlined.Pin,
                                    tint = categories.indigo,
                                    title = "PIN Lock",
                                    subtitle = "4-digit offline PIN",
                                    checked = uiState.lockMode.usesPin,
                                    enabled = true,
                                    onCheckedChange = viewModel::onPinToggleRequested
                                )

                                InsetDivider(startPadding = 68.dp)

                                SettingsSwitchRow(
                                    icon = Icons.Outlined.Fingerprint,
                                    tint = categories.lavender,
                                    title = "Fingerprint Lock",
                                    subtitle = bioSubtitle,
                                    checked = uiState.lockMode.usesFingerprint,
                                    enabled = bioAvailable || uiState.lockMode.usesFingerprint,
                                    onCheckedChange = { enable ->
                                        if (enable) {
                                            verifyBiometricToEnable()
                                        } else if (bioAvailable) {
                                            verifyBiometricToDisable()
                                        } else if (uiState.lockMode.usesPin) {
                                            viewModel.onFingerprintDisableViaPinRequested()
                                        } else {
                                            viewModel.showMessage(bioSubtitle)
                                        }
                                    }
                                )

                                AnimatedVisibility(
                                    visible = uiState.lockMode.usesPin,
                                    enter = expandVertically(
                                        tween(MotionSpecs.StandardDuration, easing = MotionSpecs.EmphasizedDecelerate)
                                    ) + fadeIn(tween(MotionSpecs.FastDuration)),
                                    exit = shrinkVertically(
                                        tween(MotionSpecs.FastDuration, easing = MotionSpecs.CrispEasing)
                                    ) + fadeOut(tween(MotionSpecs.FastDuration))
                                ) {
                                    Column {
                                        InsetDivider(startPadding = 68.dp)
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clickable(onClick = viewModel::onChangePinClicked)
                                                .padding(horizontal = 16.dp, vertical = 14.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            TintedIconContainer(
                                                icon = Icons.Outlined.Key,
                                                tint = categories.amber
                                            )
                                            Spacer(modifier = Modifier.width(14.dp))
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = "Change PIN",
                                                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                                                    color = palette.textPrimary
                                                )
                                                Text(
                                                    text = "Verify current PIN and set a new one",
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    color = palette.textSecondary
                                                )
                                            }
                                            Icon(
                                                imageVector = Icons.Outlined.ChevronRight,
                                                contentDescription = null,
                                                tint = palette.textTertiary,
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                    }
                                }

                                AnimatedVisibility(
                                    visible = uiState.lockMode.isEnabled,
                                    enter = expandVertically(
                                        tween(MotionSpecs.StandardDuration, easing = MotionSpecs.EmphasizedDecelerate)
                                    ) + fadeIn(tween(MotionSpecs.FastDuration)),
                                    exit = shrinkVertically(
                                        tween(MotionSpecs.FastDuration, easing = MotionSpecs.CrispEasing)
                                    ) + fadeOut(tween(MotionSpecs.FastDuration))
                                ) {
                                    Column {
                                        InsetDivider(startPadding = 68.dp)
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clickable {
                                                    if (uiState.lockMode.usesPin) {
                                                        viewModel.onRegenerateRecoveryKeyClicked()
                                                    } else {
                                                        verifyBiometricToRegenerateRecoveryKey()
                                                    }
                                                }
                                                .padding(horizontal = 16.dp, vertical = 14.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            TintedIconContainer(
                                                icon = Icons.Outlined.Key,
                                                tint = categories.mint
                                            )
                                            Spacer(modifier = Modifier.width(14.dp))
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = "Regenerate Recovery Key",
                                                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                                                    color = palette.textPrimary
                                                )
                                                Text(
                                                    text = if (uiState.hasRecoveryKey) {
                                                        "Replace your offline 16-character recovery key"
                                                    } else {
                                                        "Create an offline 16-character recovery key"
                                                    },
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    color = palette.textSecondary
                                                )
                                            }
                                            Icon(
                                                imageVector = Icons.Outlined.ChevronRight,
                                                contentDescription = null,
                                                tint = palette.textTertiary,
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        InsetDivider(startPadding = 68.dp)

                        SettingsSwitchRow(
                            icon = Icons.Outlined.ContentPasteOff,
                            tint = categories.peach,
                            title = "Auto-Clear Clipboard",
                            subtitle = "Clear copied PDF text after 45 seconds",
                            checked = uiState.autoClearClipboard,
                            enabled = true,
                            onCheckedChange = viewModel::setAutoClearClipboard
                        )
                    }
                }
            }

            item(key = "about") {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    SectionMicroHeader(text = "About & Privacy")
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(20.dp),
                        color = categories.mint.container,
                        border = BorderStroke(
                            width = 1.dp,
                            color = categories.mint.content.copy(
                                alpha = if (palette.isDark) 0.24f else 0.18f
                            )
                        )
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 16.dp),
                            verticalAlignment = Alignment.CenterVertically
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
                            Spacer(modifier = Modifier.width(14.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "100% Offline on Device",
                                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Bold),
                                    color = palette.textPrimary
                                )
                                Text(
                                    text = "All PDFs, images, and security keys remain local",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = palette.textSecondary
                                )
                            }
                        }
                    }

                    InsetGroupedCard(cornerRadius = 20.dp) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            TintedIconContainer(
                                icon = Icons.Outlined.Info,
                                tint = categories.sky
                            )
                            Spacer(modifier = Modifier.width(14.dp))
                            Text(
                                text = if (versionName.isNotBlank()) "OmniPDF v$versionName" else "OmniPDF",
                                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                                color = palette.textPrimary
                            )
                        }
                        InsetDivider(startPadding = 68.dp)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { showLicensesSheet = true }
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            TintedIconContainer(
                                icon = Icons.Outlined.Description,
                                tint = categories.peach
                            )
                            Spacer(modifier = Modifier.width(14.dp))
                            Text(
                                text = stringResource(R.string.open_source_licenses),
                                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                                color = palette.textPrimary,
                                modifier = Modifier.weight(1f)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Icon(
                                imageVector = Icons.Outlined.ChevronRight,
                                contentDescription = null,
                                tint = palette.textTertiary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        InsetDivider(startPadding = 68.dp)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    if (!UpdateCheckHelper.openUpdateChecker(context, versionName)) {
                                        viewModel.showMessage("No browser app found to check for updates.")
                                    }
                                }
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            TintedIconContainer(
                                icon = Icons.Outlined.SystemUpdate,
                                tint = categories.indigo
                            )
                            Spacer(modifier = Modifier.width(14.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Check for Updates",
                                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                                    color = palette.textPrimary
                                )
                                Text(
                                    text = if (versionName.isNotBlank()) {
                                        "Current version v$versionName • Opens in browser to keep OmniPDF 100% offline"
                                    } else {
                                        "Opens in browser to keep OmniPDF 100% offline"
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = palette.textSecondary
                                )
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            Icon(
                                imageVector = Icons.AutoMirrored.Outlined.OpenInNew,
                                contentDescription = null,
                                tint = palette.textTertiary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
        }
    }

    uiState.pinSheet?.let { sheetState ->
        PinSetupBottomSheet(
            sheetState = sheetState,
            onDigitsEntered = viewModel::submitPinSheetDigits,
            onDismiss = viewModel::dismissPinSheet
        )
    }

    uiState.newlyGeneratedRecoveryKey?.let { generatedKey ->
        RecoveryKeyDisplayDialog(
            recoveryKey = generatedKey,
            isRotation = uiState.isRecoveryKeyRotation,
            onDismiss = viewModel::dismissRecoveryKeyDialog
        )
    }

    if (showFontSheet) {
        AppFontPickerBottomSheet(
            selectedOption = uiState.appFontOption,
            onOptionSelected = { option ->
                viewModel.selectAppFontOption(option)
                showFontSheet = false
            },
            onDismiss = { showFontSheet = false }
        )
    }

    if (showLicensesSheet) {
        OpenSourceLicensesSheet(
            onDismiss = { showLicensesSheet = false }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppFontPickerBottomSheet(
    selectedOption: AppFontOption,
    onOptionSelected: (AppFontOption) -> Unit,
    onDismiss: () -> Unit
) {
    val palette = PdfAllTheme.colors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = palette.surface,
        dragHandle = { BottomSheetDefaults.DragHandle(color = palette.hairline) }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "App Font",
                style = MaterialTheme.typography.titleLarge,
                color = palette.textPrimary
            )
            Spacer(modifier = Modifier.height(4.dp))
            InsetGroupedCard(cornerRadius = 18.dp) {
                AppFontOption.entries.forEachIndexed { index, option ->
                    val isSelected = option == selectedOption
                    val previewFamily = fontFamilyFor(option)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onOptionSelected(option) }
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = option.displayName,
                            style = MaterialTheme.typography.bodyLarge.copy(
                                fontFamily = previewFamily,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                            ),
                            color = palette.textPrimary,
                            modifier = Modifier.weight(1f)
                        )
                        RadioButton(
                            selected = isSelected,
                            onClick = { onOptionSelected(option) },
                            colors = RadioButtonDefaults.colors(
                                selectedColor = palette.primaryAction,
                                unselectedColor = palette.textTertiary
                            )
                        )
                    }
                    if (index < AppFontOption.entries.lastIndex) {
                        InsetDivider(startPadding = 16.dp)
                    }
                }
            }
        }
    }
}

@Composable
private fun TintedIconContainer(
    icon: ImageVector,
    tint: CategoryTint,
    enabled: Boolean = true
) {
    val palette = PdfAllTheme.colors
    Box(
        modifier = Modifier
            .size(38.dp)
            .clip(RoundedCornerShape(11.dp))
            .background(if (enabled) tint.container else palette.elevatedSurface),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (enabled) tint.content else palette.textTertiary,
            modifier = Modifier.size(20.dp)
        )
    }
}

@Composable
private fun SettingsSwitchRow(
    icon: ImageVector,
    tint: CategoryTint,
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    val palette = PdfAllTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        TintedIconContainer(icon = icon, tint = tint, enabled = enabled)
        Spacer(modifier = Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                color = if (enabled) palette.textPrimary else palette.textSecondary
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = palette.textSecondary
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        Switch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = palette.onPrimaryAction,
                checkedTrackColor = palette.primaryAction,
                uncheckedThumbColor = palette.textSecondary,
                uncheckedTrackColor = palette.elevatedSurface,
                uncheckedBorderColor = palette.hairline,
                disabledUncheckedThumbColor = palette.textTertiary,
                disabledUncheckedTrackColor = palette.elevatedSurface
            )
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PinSetupBottomSheet(
    sheetState: PinSheetState,
    onDigitsEntered: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val palette = PdfAllTheme.colors
    val modalState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val haptic = LocalHapticFeedback.current
    var digits by remember(sheetState.step, sheetState.flow) { mutableStateOf("") }
    val shakeOffsetDp = remember { Animatable(0f) }

    LaunchedEffect(sheetState.errorMessage) {
        if (sheetState.errorMessage != null) {
            digits = ""
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            val keyframes = listOf(-14f, 14f, -8f, 8f, 0f)
            val stepMs = MotionSpecs.StandardDuration / keyframes.size
            keyframes.forEach { target ->
                shakeOffsetDp.animateTo(target, animationSpec = tween(stepMs))
            }
        }
    }

    val (title, subtitle) = when (sheetState.step) {
        PinSheetStep.VERIFY_CURRENT -> {
            val subtitleText = when (sheetState.flow) {
                PinSheetFlow.VERIFY_DISABLE_PIN ->
                    "Enter your current 4-digit PIN to disable PIN lock"
                PinSheetFlow.VERIFY_DISABLE_FINGERPRINT ->
                    "Enter your current 4-digit PIN to disable fingerprint lock"
                PinSheetFlow.VERIFY_REGENERATE_RECOVERY_KEY ->
                    "Enter your current 4-digit PIN to generate a new recovery key"
                else ->
                    "Enter your current 4-digit PIN first"
            }
            "Verify Current PIN" to subtitleText
        }

        PinSheetStep.ENTER_NEW -> {
            val titleText = if (sheetState.flow == PinSheetFlow.CHANGE_PIN) {
                "Enter New PIN"
            } else {
                "Create 4-Digit PIN"
            }
            titleText to "Choose a 4-digit PIN to lock OmniPDF"
        }

        PinSheetStep.CONFIRM_NEW -> {
            "Confirm 4-Digit PIN" to "Re-enter your PIN to confirm"
        }
    }

    ModalBottomSheet(
        onDismissRequest = { if (!sheetState.isBusy) onDismiss() },
        sheetState = modalState,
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
                .padding(horizontal = 24.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                color = palette.textPrimary
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = palette.textSecondary,
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(6.dp))

            PinDotsRow(
                enteredCount = digits.length,
                totalDigits = 4,
                isError = sheetState.errorMessage != null,
                modifier = Modifier.graphicsLayer {
                    translationX = shakeOffsetDp.value.dp.toPx()
                }
            )

            Text(
                text = sheetState.errorMessage ?: " ",
                style = MaterialTheme.typography.bodyMedium,
                color = if (sheetState.errorMessage != null) palette.pdfRed else Color.Transparent,
                textAlign = TextAlign.Center
            )

            PinNumberPad(
                showFingerprintShortcut = false,
                onDigitClick = { digit ->
                    if (!sheetState.isBusy && digits.length < 4) {
                        val updated = digits + digit
                        digits = updated
                        if (updated.length == 4) {
                            onDigitsEntered(updated)
                        }
                    }
                },
                onBackspaceClick = {
                    if (!sheetState.isBusy && digits.isNotEmpty()) {
                        digits = digits.dropLast(1)
                    }
                }
            )

            TextButton(
                onClick = onDismiss,
                enabled = !sheetState.isBusy
            ) {
                Text("Cancel", color = palette.textSecondary)
            }
        }
    }
}
