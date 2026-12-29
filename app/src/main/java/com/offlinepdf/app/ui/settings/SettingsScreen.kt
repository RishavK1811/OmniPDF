package com.offlinepdf.app.ui.settings

import android.widget.ImageView
import androidx.activity.compose.BackHandler
import androidx.biometric.BiometricPrompt
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.ContentPasteOff
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Fingerprint
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Pin
import androidx.compose.material.icons.outlined.ScreenLockPortrait
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material.icons.outlined.TextFields
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.WifiOff
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.offlinepdf.app.R
import com.offlinepdf.app.data.local.BiometricStatus
import com.offlinepdf.app.data.local.ThemePreference
import com.offlinepdf.app.data.security.BiometricAuthHelper
import com.offlinepdf.app.data.security.UpdateCheckHelper
import com.offlinepdf.app.ui.components.AmoledInlineSearchBar
import com.offlinepdf.app.ui.components.MinimalSettingsItem
import com.offlinepdf.app.ui.components.MinimalSettingsSectionHeader
import com.offlinepdf.app.ui.components.MinimalSettingsSwitchItem
import com.offlinepdf.app.ui.components.formatFileSize
import com.offlinepdf.app.ui.lock.PinDotsRow
import com.offlinepdf.app.ui.lock.PinNumberPad
import com.offlinepdf.app.ui.lock.RecoveryKeyDisplayDialog
import com.offlinepdf.app.ui.theme.AmoledAccent
import com.offlinepdf.app.ui.theme.AmoledAccentPill
import com.offlinepdf.app.ui.theme.AmoledBackground
import com.offlinepdf.app.ui.theme.AmoledBadgeFill
import com.offlinepdf.app.ui.theme.AmoledSheetSurface
import com.offlinepdf.app.ui.theme.AmoledTextPrimary
import com.offlinepdf.app.ui.theme.AmoledTextSecondary
import com.offlinepdf.app.ui.theme.AppFontOption
import com.offlinepdf.app.ui.theme.MotionSpecs
import com.offlinepdf.app.ui.theme.PdfAllTheme
import com.offlinepdf.app.ui.theme.fontFamilyFor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

private enum class SettingsDestination(val title: String) {
    HUB("Settings"),
    GENERAL("General"),
    SECURITY("Security & Privacy"),
    STORAGE("Storage & Cache"),
    ABOUT("About")
}

private data class SettingsSearchEntry(
    val id: String,
    val title: String,
    val subtitle: String,
    val categoryLabel: String,
    val icon: ImageVector,
    val destination: SettingsDestination,
    val keywords: String,
    val action: () -> Unit
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    onBack: (() -> Unit)? = null,
    bottomBarPadding: PaddingValues = PaddingValues(0.dp),
    viewModel: SettingsViewModel = hiltViewModel()
) {
    val palette = PdfAllTheme.colors
    val isDark = palette.isDark
    val bgColor = if (isDark) AmoledBackground else palette.background
    val primaryText = if (isDark) AmoledTextPrimary else palette.textPrimary
    val secondaryText = if (isDark) AmoledTextSecondary else palette.textSecondary
    val accent = if (isDark) AmoledAccent else palette.primaryAction
    val accentPill = if (isDark) AmoledAccentPill else palette.primarySoft

    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    var destination by remember { mutableStateOf(SettingsDestination.HUB) }
    var searchQuery by remember { mutableStateOf("") }
    var showFontSheet by remember { mutableStateOf(false) }
    var showLicensesSheet by remember { mutableStateOf(false) }
    var activePrompt by remember { mutableStateOf<BiometricPrompt?>(null) }
    var tempCacheBytes by remember { mutableLongStateOf(0L) }

    val context = LocalContext.current
    val activity = remember(context) { BiometricAuthHelper.findFragmentActivity(context) }
    val snackbarHostState = remember { SnackbarHostState() }
    val versionName = remember(context) { UpdateCheckHelper.getInstalledVersionName(context) }

    LaunchedEffect(destination) {
        if (destination == SettingsDestination.HUB || destination == SettingsDestination.STORAGE) {
            tempCacheBytes = withContext(Dispatchers.IO) {
                computeTempDirBytes(File(context.cacheDir, "work_temp"))
            }
        }
    }

    BackHandler(enabled = destination != SettingsDestination.HUB) {
        destination = SettingsDestination.HUB
    }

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

    val bioAvailable = uiState.biometricStatus == BiometricStatus.AVAILABLE
    val bioSubtitle = when (uiState.biometricStatus) {
        BiometricStatus.AVAILABLE -> "Instant touch unlock on wake"
        BiometricStatus.NONE_ENROLLED -> "No fingerprint enrolled in Android Settings"
        BiometricStatus.NO_HARDWARE -> "Biometric hardware unavailable"
        BiometricStatus.HARDWARE_UNAVAILABLE -> "Biometric sensor temporarily unavailable"
    }
    val formattedTempSize = remember(tempCacheBytes) { formatFileSize(tempCacheBytes) }
    val licensesLabel = stringResource(R.string.open_source_licenses)

    val searchEntries = remember(
        uiState.themePreference,
        uiState.appFontOption,
        uiState.keepScreenOn,
        uiState.horizontalPageMode,
        uiState.lockMode,
        uiState.autoClearClipboard,
        uiState.hasRecoveryKey,
        bioSubtitle,
        formattedTempSize,
        versionName,
        licensesLabel
    ) {
        buildList {
            add(
                SettingsSearchEntry(
                    id = "theme",
                    title = "Theme",
                    subtitle = uiState.themePreference.label,
                    categoryLabel = "General",
                    icon = Icons.Outlined.DarkMode,
                    destination = SettingsDestination.GENERAL,
                    keywords = "appearance dark light system amoled color mode",
                    action = { destination = SettingsDestination.GENERAL }
                )
            )
            add(
                SettingsSearchEntry(
                    id = "font",
                    title = "App Font",
                    subtitle = uiState.appFontOption.displayName,
                    categoryLabel = "General",
                    icon = Icons.Outlined.TextFields,
                    destination = SettingsDestination.GENERAL,
                    keywords = "typeface text inter jakarta dm sans typography",
                    action = { showFontSheet = true }
                )
            )
            add(
                SettingsSearchEntry(
                    id = "horizontal_mode",
                    title = "Horizontal Page Mode",
                    subtitle = if (uiState.horizontalPageMode) "Swipe left/right in viewer" else "Vertical continuous scroll",
                    categoryLabel = "General",
                    icon = Icons.AutoMirrored.Outlined.MenuBook,
                    destination = SettingsDestination.GENERAL,
                    keywords = "reader viewer swipe page scroll horizontal vertical",
                    action = { destination = SettingsDestination.GENERAL }
                )
            )
            add(
                SettingsSearchEntry(
                    id = "keep_screen_on",
                    title = "Keep Screen On",
                    subtitle = "Prevent display sleep while reading PDFs",
                    categoryLabel = "General",
                    icon = Icons.Outlined.ScreenLockPortrait,
                    destination = SettingsDestination.GENERAL,
                    keywords = "awake sleep timeout display screen reader",
                    action = { destination = SettingsDestination.GENERAL }
                )
            )
            add(
                SettingsSearchEntry(
                    id = "app_lock",
                    title = "App Lock",
                    subtitle = uiState.lockMode.displayName,
                    categoryLabel = "Security & Privacy",
                    icon = Icons.Outlined.Lock,
                    destination = SettingsDestination.SECURITY,
                    keywords = "security lock privacy pin biometric exit",
                    action = { destination = SettingsDestination.SECURITY }
                )
            )
            add(
                SettingsSearchEntry(
                    id = "pin_lock",
                    title = "PIN Lock",
                    subtitle = "4-digit offline PIN",
                    categoryLabel = "Security & Privacy",
                    icon = Icons.Outlined.Pin,
                    destination = SettingsDestination.SECURITY,
                    keywords = "passcode password code 4 digit",
                    action = { destination = SettingsDestination.SECURITY }
                )
            )
            add(
                SettingsSearchEntry(
                    id = "fingerprint_lock",
                    title = "Fingerprint Lock",
                    subtitle = bioSubtitle,
                    categoryLabel = "Security & Privacy",
                    icon = Icons.Outlined.Fingerprint,
                    destination = SettingsDestination.SECURITY,
                    keywords = "biometric touch unlock sensor",
                    action = { destination = SettingsDestination.SECURITY }
                )
            )
            if (uiState.lockMode.usesPin) {
                add(
                    SettingsSearchEntry(
                        id = "change_pin",
                        title = "Change PIN",
                        subtitle = "Verify current PIN and set a new one",
                        categoryLabel = "Security & Privacy",
                        icon = Icons.Outlined.Key,
                        destination = SettingsDestination.SECURITY,
                        keywords = "update reset pin code",
                        action = {
                            destination = SettingsDestination.SECURITY
                            viewModel.onChangePinClicked()
                        }
                    )
                )
            }
            if (uiState.lockMode.isEnabled) {
                add(
                    SettingsSearchEntry(
                        id = "recovery_key",
                        title = "Regenerate Recovery Key",
                        subtitle = if (uiState.hasRecoveryKey) {
                            "Replace your offline 16-character recovery key"
                        } else {
                            "Create an offline 16-character recovery key"
                        },
                        categoryLabel = "Security & Privacy",
                        icon = Icons.Outlined.Key,
                        destination = SettingsDestination.SECURITY,
                        keywords = "backup recovery reset forgot key",
                        action = { destination = SettingsDestination.SECURITY }
                    )
                )
            }
            add(
                SettingsSearchEntry(
                    id = "clipboard",
                    title = "Auto-Clear Clipboard",
                    subtitle = "Clear copied PDF text after 45 seconds",
                    categoryLabel = "Security & Privacy",
                    icon = Icons.Outlined.ContentPasteOff,
                    destination = SettingsDestination.SECURITY,
                    keywords = "copy paste privacy clear clipboard",
                    action = { destination = SettingsDestination.SECURITY }
                )
            )
            add(
                SettingsSearchEntry(
                    id = "temp_storage",
                    title = "Temporary Work Files",
                    subtitle = "Current usage: $formattedTempSize",
                    categoryLabel = "Storage & Cache",
                    icon = Icons.Outlined.Storage,
                    destination = SettingsDestination.STORAGE,
                    keywords = "cache disk space clean zero retention storage",
                    action = { destination = SettingsDestination.STORAGE }
                )
            )
            add(
                SettingsSearchEntry(
                    id = "export_dir",
                    title = "Export Destination",
                    subtitle = "Downloads/OmniPDF via Android MediaStore",
                    categoryLabel = "Storage & Cache",
                    icon = Icons.Outlined.FolderOpen,
                    destination = SettingsDestination.STORAGE,
                    keywords = "save folder downloads mediastore output path",
                    action = { destination = SettingsDestination.STORAGE }
                )
            )
            add(
                SettingsSearchEntry(
                    id = "offline_network",
                    title = "Internet Permission",
                    subtitle = "Not requested — zero network access",
                    categoryLabel = "Storage & Cache",
                    icon = Icons.Outlined.WifiOff,
                    destination = SettingsDestination.STORAGE,
                    keywords = "offline network internet privacy permissions",
                    action = { destination = SettingsDestination.STORAGE }
                )
            )
            add(
                SettingsSearchEntry(
                    id = "version",
                    title = "Version",
                    subtitle = if (versionName.isNotBlank()) "OmniPDF v$versionName" else "OmniPDF",
                    categoryLabel = "About",
                    icon = Icons.Outlined.Info,
                    destination = SettingsDestination.ABOUT,
                    keywords = "app version build release rust",
                    action = { destination = SettingsDestination.ABOUT }
                )
            )
            add(
                SettingsSearchEntry(
                    id = "licenses",
                    title = licensesLabel,
                    subtitle = "Offline third-party license notices",
                    categoryLabel = "About",
                    icon = Icons.Outlined.Description,
                    destination = SettingsDestination.ABOUT,
                    keywords = "open source oss mit apache pdfbox bouncycastle",
                    action = { showLicensesSheet = true }
                )
            )
            add(
                SettingsSearchEntry(
                    id = "updates",
                    title = "Check for Updates",
                    subtitle = "Opens in browser to keep OmniPDF offline",
                    categoryLabel = "About",
                    icon = Icons.Outlined.SystemUpdate,
                    destination = SettingsDestination.ABOUT,
                    keywords = "update upgrade new version release",
                    action = {
                        if (!UpdateCheckHelper.openUpdateChecker(context, versionName)) {
                            viewModel.showMessage("No browser app found to check for updates.")
                        }
                    }
                )
            )
        }
    }

    val filteredSearchEntries = remember(searchQuery, searchEntries) {
        val q = searchQuery.trim().lowercase()
        if (q.isEmpty()) {
            emptyList()
        } else {
            searchEntries.filter { entry ->
                entry.title.lowercase().contains(q) ||
                    entry.subtitle.lowercase().contains(q) ||
                    entry.categoryLabel.lowercase().contains(q) ||
                    entry.keywords.lowercase().contains(q)
            }
        }
    }

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .padding(bottom = bottomBarPadding.calculateBottomPadding()),
        containerColor = bgColor,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) }
    ) { innerPadding ->
        AnimatedContent(
            targetState = destination,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            transitionSpec = {
                val forward = targetState != SettingsDestination.HUB
                if (forward) {
                    (slideInHorizontally(tween(MotionSpecs.StandardDuration)) { it / 5 } + fadeIn(tween(MotionSpecs.FastDuration))) togetherWith
                        (slideOutHorizontally(tween(MotionSpecs.FastDuration)) { -it / 8 } + fadeOut(tween(MotionSpecs.FastDuration)))
                } else {
                    (slideInHorizontally(tween(MotionSpecs.StandardDuration)) { -it / 5 } + fadeIn(tween(MotionSpecs.FastDuration))) togetherWith
                        (slideOutHorizontally(tween(MotionSpecs.FastDuration)) { it / 8 } + fadeOut(tween(MotionSpecs.FastDuration)))
                }
            },
            label = "settings_nav"
        ) { activeDestination ->
            when (activeDestination) {
                SettingsDestination.HUB -> {
                    SettingsHubContent(
                        versionName = versionName,
                        searchQuery = searchQuery,
                        onSearchQueryChange = { searchQuery = it },
                        searchResults = filteredSearchEntries,
                        lockModeLabel = uiState.lockMode.displayName,
                        lockEnabled = uiState.lockMode.isEnabled,
                        themeLabel = uiState.themePreference.label,
                        fontName = uiState.appFontOption.displayName,
                        formattedTempSize = formattedTempSize,
                        onBack = onBack,
                        onOpenDestination = { destination = it }
                    )
                }

                SettingsDestination.GENERAL -> {
                    SettingsSubPageShell(
                        title = activeDestination.title,
                        onBack = { destination = SettingsDestination.HUB }
                    ) {
                        item(key = "header_appearance") {
                            MinimalSettingsSectionHeader("Appearance")
                        }
                        items(ThemePreference.entries, key = { "theme_${it.name}" }) { pref ->
                            val selected = uiState.themePreference == pref
                            MinimalSettingsItem(
                                icon = Icons.Outlined.DarkMode,
                                title = pref.label,
                                subtitle = when (pref) {
                                    ThemePreference.SYSTEM -> "Follow Android display setting"
                                    ThemePreference.DARK -> "Pure AMOLED #000000 dark surface"
                                    ThemePreference.LIGHT -> "Crisp airy light surface"
                                },
                                iconTint = if (selected) accent else secondaryText,
                                trailing = {
                                    if (selected) {
                                        Box(
                                            modifier = Modifier
                                                .size(28.dp)
                                                .clip(CircleShape)
                                                .background(accentPill),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(
                                                imageVector = Icons.Outlined.Check,
                                                contentDescription = "Selected",
                                                tint = accent,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                    }
                                },
                                onClick = { viewModel.selectThemePreference(pref) }
                            )
                        }
                        item(key = "app_font") {
                            MinimalSettingsItem(
                                icon = Icons.Outlined.TextFields,
                                title = "App Font",
                                subtitle = uiState.appFontOption.displayName,
                                onClick = { showFontSheet = true }
                            )
                        }
                        item(key = "header_reader") {
                            MinimalSettingsSectionHeader("Reader")
                        }
                        item(key = "horizontal_page_mode") {
                            MinimalSettingsSwitchItem(
                                icon = Icons.AutoMirrored.Outlined.MenuBook,
                                title = "Horizontal Page Mode",
                                subtitle = if (uiState.horizontalPageMode) {
                                    "Swipe left and right between pages"
                                } else {
                                    "Scroll vertically through pages"
                                },
                                checked = uiState.horizontalPageMode,
                                onCheckedChange = viewModel::setHorizontalPageMode
                            )
                        }
                        item(key = "keep_screen_on") {
                            MinimalSettingsSwitchItem(
                                icon = Icons.Outlined.ScreenLockPortrait,
                                title = "Keep Screen On",
                                subtitle = "Prevent display timeout while reading PDFs",
                                checked = uiState.keepScreenOn,
                                onCheckedChange = viewModel::setKeepScreenOn
                            )
                        }
                    }
                }

                SettingsDestination.SECURITY -> {
                    SettingsSubPageShell(
                        title = activeDestination.title,
                        onBack = { destination = SettingsDestination.HUB }
                    ) {
                        item(key = "header_lock") {
                            MinimalSettingsSectionHeader("App Lock")
                        }
                        item(key = "lock_status") {
                            MinimalSettingsItem(
                                icon = Icons.Outlined.Lock,
                                title = "Protection Status",
                                subtitle = if (uiState.lockMode.isEnabled) {
                                    "Locks immediately on exit"
                                } else {
                                    "Enable PIN or fingerprint below"
                                },
                                trailing = {
                                    Surface(
                                        shape = RoundedCornerShape(999.dp),
                                        color = if (uiState.lockMode.isEnabled) {
                                            accentPill
                                        } else if (isDark) {
                                            AmoledBadgeFill
                                        } else {
                                            palette.elevatedSurface
                                        }
                                    ) {
                                        Text(
                                            text = uiState.lockMode.displayName,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = if (uiState.lockMode.isEnabled) accent else secondaryText,
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                        )
                                    }
                                }
                            )
                        }
                        item(key = "pin_lock") {
                            MinimalSettingsSwitchItem(
                                icon = Icons.Outlined.Pin,
                                title = "PIN Lock",
                                subtitle = "4-digit offline PIN",
                                checked = uiState.lockMode.usesPin,
                                onCheckedChange = viewModel::onPinToggleRequested
                            )
                        }
                        item(key = "fingerprint_lock") {
                            MinimalSettingsSwitchItem(
                                icon = Icons.Outlined.Fingerprint,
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
                        }
                        if (uiState.lockMode.usesPin) {
                            item(key = "change_pin") {
                                AnimatedVisibility(
                                    visible = uiState.lockMode.usesPin,
                                    enter = expandVertically(
                                        tween(MotionSpecs.StandardDuration, easing = MotionSpecs.EmphasizedDecelerate)
                                    ) + fadeIn(tween(MotionSpecs.FastDuration)),
                                    exit = shrinkVertically(
                                        tween(MotionSpecs.FastDuration, easing = MotionSpecs.CrispEasing)
                                    ) + fadeOut(tween(MotionSpecs.FastDuration))
                                ) {
                                    MinimalSettingsItem(
                                        icon = Icons.Outlined.Key,
                                        title = "Change PIN",
                                        subtitle = "Verify current PIN and set a new one",
                                        onClick = viewModel::onChangePinClicked
                                    )
                                }
                            }
                        }
                        if (uiState.lockMode.isEnabled) {
                            item(key = "regen_recovery") {
                                MinimalSettingsItem(
                                    icon = Icons.Outlined.Key,
                                    title = "Regenerate Recovery Key",
                                    subtitle = if (uiState.hasRecoveryKey) {
                                        "Replace your offline 16-character recovery key"
                                    } else {
                                        "Create an offline 16-character recovery key"
                                    },
                                    onClick = {
                                        if (uiState.lockMode.usesPin) {
                                            viewModel.onRegenerateRecoveryKeyClicked()
                                        } else {
                                            verifyBiometricToRegenerateRecoveryKey()
                                        }
                                    }
                                )
                            }
                        }
                        item(key = "header_privacy") {
                            MinimalSettingsSectionHeader("Privacy")
                        }
                        item(key = "auto_clear_clipboard") {
                            MinimalSettingsSwitchItem(
                                icon = Icons.Outlined.ContentPasteOff,
                                title = "Auto-Clear Clipboard",
                                subtitle = "Clear copied PDF text after 45 seconds",
                                checked = uiState.autoClearClipboard,
                                onCheckedChange = viewModel::setAutoClearClipboard
                            )
                        }
                        item(key = "offline_guarantee") {
                            MinimalSettingsItem(
                                icon = Icons.Outlined.Shield,
                                title = "100% Offline on Device",
                                subtitle = "All PDFs, images, and security keys remain strictly local"
                            )
                        }
                    }
                }

                SettingsDestination.STORAGE -> {
                    SettingsSubPageShell(
                        title = activeDestination.title,
                        onBack = { destination = SettingsDestination.HUB }
                    ) {
                        item(key = "header_local") {
                            MinimalSettingsSectionHeader("Storage")
                        }
                        item(key = "temp_files") {
                            MinimalSettingsItem(
                                icon = Icons.Outlined.Storage,
                                title = "Temporary Work Files",
                                subtitle = "Current session cache in work_temp",
                                trailing = {
                                    Surface(
                                        shape = RoundedCornerShape(999.dp),
                                        color = if (isDark) AmoledBadgeFill else palette.elevatedSurface
                                    ) {
                                        Text(
                                            text = formattedTempSize,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = primaryText,
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                        )
                                    }
                                }
                            )
                        }
                        item(key = "zero_retention") {
                            MinimalSettingsItem(
                                icon = Icons.Outlined.Shield,
                                title = "Zero-Retention Policy",
                                subtitle = "Scratch files and intermediate bitmaps are deleted automatically after each operation"
                            )
                        }
                        item(key = "export_dest") {
                            MinimalSettingsItem(
                                icon = Icons.Outlined.FolderOpen,
                                title = "Export Destination",
                                subtitle = "Downloads/OmniPDF via Android MediaStore"
                            )
                        }
                        item(key = "header_network") {
                            MinimalSettingsSectionHeader("Network")
                        }
                        item(key = "no_internet") {
                            MinimalSettingsItem(
                                icon = Icons.Outlined.WifiOff,
                                title = "Internet Permission",
                                subtitle = "Not requested — OmniPDF cannot upload files or contact external servers"
                            )
                        }
                    }
                }

                SettingsDestination.ABOUT -> {
                    SettingsSubPageShell(
                        title = activeDestination.title,
                        onBack = { destination = SettingsDestination.HUB }
                    ) {
                        item(key = "header_app") {
                            MinimalSettingsSectionHeader("Application")
                        }
                        item(key = "version") {
                            MinimalSettingsItem(
                                icon = Icons.Outlined.Info,
                                title = if (versionName.isNotBlank()) "OmniPDF v$versionName" else "OmniPDF",
                                subtitle = "Offline-first Android PDF workspace"
                            )
                        }
                        item(key = "native_core") {
                            MinimalSettingsItem(
                                icon = Icons.Outlined.Memory,
                                title = "Offline Rust Core",
                                subtitle = "Native TIFF 6.0 encoder & hardened DOCX parser (16 KB aligned)"
                            )
                        }
                        item(key = "licenses") {
                            MinimalSettingsItem(
                                icon = Icons.Outlined.Description,
                                title = licensesLabel,
                                subtitle = "View offline notices for bundled libraries and fonts",
                                onClick = { showLicensesSheet = true }
                            )
                        }
                        item(key = "updates") {
                            MinimalSettingsItem(
                                icon = Icons.Outlined.SystemUpdate,
                                title = "Check for Updates",
                                subtitle = if (versionName.isNotBlank()) {
                                    "Current v$versionName • Opens in browser to keep OmniPDF 100% offline"
                                } else {
                                    "Opens in browser to keep OmniPDF 100% offline"
                                },
                                trailing = {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Outlined.OpenInNew,
                                        contentDescription = null,
                                        tint = secondaryText,
                                        modifier = Modifier.size(18.dp)
                                    )
                                },
                                onClick = {
                                    if (!UpdateCheckHelper.openUpdateChecker(context, versionName)) {
                                        viewModel.showMessage("No browser app found to check for updates.")
                                    }
                                }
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

@Composable
private fun SettingsHubContent(
    versionName: String,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    searchResults: List<SettingsSearchEntry>,
    lockModeLabel: String,
    lockEnabled: Boolean,
    themeLabel: String,
    fontName: String,
    formattedTempSize: String,
    onBack: (() -> Unit)?,
    onOpenDestination: (SettingsDestination) -> Unit
) {
    val palette = PdfAllTheme.colors
    val isDark = palette.isDark
    val primaryText = if (isDark) AmoledTextPrimary else palette.textPrimary
    val secondaryText = if (isDark) AmoledTextSecondary else palette.textSecondary
    val isSearching = searchQuery.trim().isNotEmpty()

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding(),
        contentPadding = PaddingValues(top = 12.dp, bottom = 28.dp)
    ) {
        // Compact brand header: circular app icon + "OmniPDF" + muted "Settings" subtitle
        item(key = "hub_header") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (onBack != null) {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier
                            .padding(end = 4.dp)
                            .size(48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "Back",
                            tint = primaryText
                        )
                    }
                }
                AndroidView(
                    factory = { ctx ->
                        ImageView(ctx).apply {
                            setImageResource(R.mipmap.ic_launcher_round)
                            scaleType = ImageView.ScaleType.CENTER_CROP
                        }
                    },
                    modifier = Modifier
                        .size(42.dp)
                        .clip(CircleShape)
                )
                Spacer(modifier = Modifier.width(14.dp))
                Column {
                    Text(
                        text = "OmniPDF",
                        fontSize = 22.sp,
                        lineHeight = 26.sp,
                        fontWeight = FontWeight.Bold,
                        color = primaryText
                    )
                    Text(
                        text = "Settings",
                        fontSize = 13.sp,
                        lineHeight = 16.sp,
                        fontWeight = FontWeight.Normal,
                        color = secondaryText
                    )
                }
            }
        }

        // Inline borderless Search... bar directly on #000000
        item(key = "hub_search") {
            AmoledInlineSearchBar(
                query = searchQuery,
                onQueryChange = onSearchQueryChange,
                placeholder = "Search..."
            )
        }

        if (isSearching) {
            if (searchResults.isEmpty()) {
                item(key = "search_empty") {
                    Text(
                        text = "No settings match \"$searchQuery\".",
                        fontSize = 14.sp,
                        color = secondaryText,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 24.dp, vertical = 32.dp)
                    )
                }
            } else {
                item(key = "search_header") {
                    MinimalSettingsSectionHeader("Matches")
                }
                items(searchResults, key = { it.id }) { entry ->
                    MinimalSettingsItem(
                        icon = entry.icon,
                        title = entry.title,
                        subtitle = "${entry.categoryLabel}  •  ${entry.subtitle}",
                        onClick = entry.action
                    )
                }
            }
        } else {
            item(key = "cat_spacer") {
                Spacer(modifier = Modifier.height(6.dp))
            }
            item(key = "cat_general") {
                MinimalSettingsItem(
                    icon = Icons.Outlined.Tune,
                    title = "General",
                    subtitle = "$themeLabel theme, $fontName, reader options",
                    titleFontWeight = FontWeight.SemiBold,
                    onClick = { onOpenDestination(SettingsDestination.GENERAL) }
                )
            }
            item(key = "cat_security") {
                MinimalSettingsItem(
                    icon = Icons.Outlined.Shield,
                    title = "Security & Privacy",
                    subtitle = if (lockEnabled) {
                        "App Lock: $lockModeLabel • Clipboard auto-clear"
                    } else {
                        "PIN, fingerprint, recovery key & clipboard"
                    },
                    titleFontWeight = FontWeight.SemiBold,
                    onClick = { onOpenDestination(SettingsDestination.SECURITY) }
                )
            }
            item(key = "cat_storage") {
                MinimalSettingsItem(
                    icon = Icons.Outlined.Storage,
                    title = "Storage & Cache",
                    subtitle = "Local only • Temp cache: $formattedTempSize",
                    titleFontWeight = FontWeight.SemiBold,
                    onClick = { onOpenDestination(SettingsDestination.STORAGE) }
                )
            }
            item(key = "cat_about") {
                MinimalSettingsItem(
                    icon = Icons.Outlined.Info,
                    title = "About",
                    subtitle = "Version, open-source licenses & updates",
                    titleFontWeight = FontWeight.SemiBold,
                    onClick = { onOpenDestination(SettingsDestination.ABOUT) }
                )
            }
        }

        // Compact bottom metadata footer
        item(key = "hub_footer") {
            val ver = if (versionName.isNotBlank()) "v$versionName" else "OmniPDF"
            Text(
                text = "$ver  •  Offline Rust Core  •  Zero Internet",
                fontSize = 12.sp,
                color = secondaryText.copy(alpha = 0.78f),
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 36.dp, bottom = 8.dp, start = 20.dp, end = 20.dp)
            )
        }
    }
}

@Composable
private fun SettingsSubPageShell(
    title: String,
    onBack: () -> Unit,
    content: androidx.compose.foundation.lazy.LazyListScope.() -> Unit
) {
    val palette = PdfAllTheme.colors
    val primaryText = if (palette.isDark) AmoledTextPrimary else palette.textPrimary

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier.size(48.dp)
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "Back",
                    tint = primaryText
                )
            }
            Spacer(modifier = Modifier.width(4.dp))
            Text(
                text = title,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                color = primaryText
            )
        }
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 32.dp),
            content = content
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
    val isDark = palette.isDark
    val sheetBg = if (isDark) AmoledSheetSurface else palette.surface
    val primaryText = if (isDark) AmoledTextPrimary else palette.textPrimary
    val secondaryText = if (isDark) AmoledTextSecondary else palette.textSecondary
    val accent = if (isDark) AmoledAccent else palette.primaryAction
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = sheetBg,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        dragHandle = { BottomSheetDefaults.DragHandle(color = secondaryText.copy(alpha = 0.4f)) }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(bottom = 24.dp)
        ) {
            Text(
                text = "App Font",
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                color = primaryText,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
            )
            AppFontOption.entries.forEach { option ->
                val isSelected = option == selectedOption
                val previewFamily = fontFamilyFor(option)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onOptionSelected(option) }
                        .padding(horizontal = 20.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = option.displayName,
                        fontSize = 16.sp,
                        fontFamily = previewFamily,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                        color = primaryText,
                        modifier = Modifier.weight(1f)
                    )
                    RadioButton(
                        selected = isSelected,
                        onClick = { onOptionSelected(option) },
                        colors = RadioButtonDefaults.colors(
                            selectedColor = accent,
                            unselectedColor = secondaryText
                        )
                    )
                }
            }
        }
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
    val isDark = palette.isDark
    val sheetBg = if (isDark) AmoledSheetSurface else palette.surface
    val primaryText = if (isDark) AmoledTextPrimary else palette.textPrimary
    val secondaryText = if (isDark) AmoledTextSecondary else palette.textSecondary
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
        containerColor = sheetBg,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        dragHandle = {
            BottomSheetDefaults.DragHandle(color = secondaryText.copy(alpha = 0.4f))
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
                color = primaryText
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = secondaryText,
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
                Text("Cancel", color = secondaryText)
            }
        }
    }
}

private fun computeTempDirBytes(dir: File): Long {
    if (!dir.exists()) return 0L
    return runCatching {
        dir.walkTopDown()
            .filter { it.isFile }
            .sumOf { it.length() }
    }.getOrDefault(0L)
}
