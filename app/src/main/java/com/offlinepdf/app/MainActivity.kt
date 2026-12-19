package com.offlinepdf.app

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.offlinepdf.app.data.local.ThemePreference
import com.offlinepdf.app.data.local.ThemePreferences
import com.offlinepdf.app.data.security.AppLockManager
import com.offlinepdf.app.ui.components.LocalAppLockManager
import com.offlinepdf.app.ui.lock.AppLockOverlay
import com.offlinepdf.app.ui.lock.RecoveryKeyDisplayDialog
import com.offlinepdf.app.ui.navigation.AppNavHost
import com.offlinepdf.app.ui.theme.MotionSpecs
import com.offlinepdf.app.ui.theme.OfflinePdfTheme
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : FragmentActivity() {

    @Inject
    lateinit var appLockManager: AppLockManager

    @Inject
    lateinit var themePreferences: ThemePreferences

    private val mainViewModel: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            mainViewModel.handleIncomingIntent(intent)
        }
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )
        setContent {
            val isInitialized by appLockManager.isInitialized.collectAsStateWithLifecycle()
            val isLocked by appLockManager.isLocked.collectAsStateWithLifecycle()
            val lockMode by appLockManager.lockMode.collectAsStateWithLifecycle()
            val lockoutUntilMs by appLockManager.lockoutUntilMs.collectAsStateWithLifecycle()
            val hasRecoveryKey by appLockManager.hasRecoveryKey.collectAsStateWithLifecycle()
            val recoveryLockoutUntilMs by appLockManager.recoveryLockoutUntilMs.collectAsStateWithLifecycle()
            val pendingExternalAction by mainViewModel.pendingExternalAction.collectAsStateWithLifecycle()
            val externalImportError by mainViewModel.externalImportError.collectAsStateWithLifecycle()
            val themePreference by themePreferences.themePreference.collectAsStateWithLifecycle(
                initialValue = ThemePreference.SYSTEM
            )
            val systemDark = isSystemInDarkTheme()
            val darkTheme = when (themePreference) {
                ThemePreference.SYSTEM -> systemDark
                ThemePreference.DARK -> true
                ThemePreference.LIGHT -> false
            }

            var hasUnlockedOnce by remember { mutableStateOf(false) }
            var showRotateKeyOffer by remember { mutableStateOf(false) }
            var rotatedRecoveryKey by remember { mutableStateOf<String?>(null) }
            val coroutineScope = rememberCoroutineScope()
            val snackbarHostState = remember { SnackbarHostState() }

            LaunchedEffect(darkTheme) {
                val barStyle = if (darkTheme) {
                    SystemBarStyle.dark(Color.TRANSPARENT)
                } else {
                    SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                }
                enableEdgeToEdge(
                    statusBarStyle = barStyle,
                    navigationBarStyle = barStyle
                )
            }

            LaunchedEffect(isInitialized, isLocked) {
                if (isInitialized && !isLocked) {
                    hasUnlockedOnce = true
                }
            }

            LaunchedEffect(isInitialized, isLocked, externalImportError) {
                val error = externalImportError ?: return@LaunchedEffect
                if (isInitialized && !isLocked) {
                    snackbarHostState.showSnackbar(error)
                    mainViewModel.dismissExternalError()
                }
            }

            LaunchedEffect(lockMode) {
                if (lockMode.isEnabled) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                }
            }

            OfflinePdfTheme(darkTheme = darkTheme) {
                CompositionLocalProvider(LocalAppLockManager provides appLockManager) {
                    Surface(
                        modifier = Modifier.fillMaxSize(),
                        color = MaterialTheme.colorScheme.background
                    ) {
                        if (!isInitialized) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(MaterialTheme.colorScheme.background)
                            )
                        } else {
                            Box(modifier = Modifier.fillMaxSize()) {
                                if (hasUnlockedOnce || !isLocked) {
                                    AppNavHost(
                                        pendingExternalAction = pendingExternalAction,
                                        isAppLocked = isLocked,
                                        onConsumeExternalAction = mainViewModel::consumePendingAction
                                    )
                                }
                                SnackbarHost(
                                    hostState = snackbarHostState,
                                    modifier = Modifier
                                        .align(Alignment.TopCenter)
                                        .statusBarsPadding()
                                        .padding(top = 8.dp)
                                )
                                AnimatedVisibility(
                                    visible = isLocked,
                                    enter = EnterTransition.None,
                                    exit = fadeOut(
                                        animationSpec = tween(
                                            durationMillis = MotionSpecs.FastDuration,
                                            easing = MotionSpecs.CrispEasing
                                        )
                                    ) + scaleOut(
                                        targetScale = 1.04f,
                                        animationSpec = tween(
                                            durationMillis = MotionSpecs.FastDuration,
                                            easing = MotionSpecs.CrispEasing
                                        )
                                    )
                                ) {
                                    AppLockOverlay(
                                        lockMode = lockMode,
                                        lockoutUntilMs = lockoutUntilMs,
                                        onBiometricSuccess = appLockManager::unlock,
                                        onVerifyPin = appLockManager::verifyAndUnlockWithPin,
                                        onVerifyPinStatus = appLockManager::verifyAndUnlockWithPinStatus,
                                        hasRecoveryKey = hasRecoveryKey,
                                        recoveryLockoutUntilMs = recoveryLockoutUntilMs,
                                        onVerifyRecoveryKey = appLockManager::verifyRecoveryKeyWithStatus,
                                        onResetPinPreservingData = appLockManager::resetPinPreservingDataAndUnlock,
                                        onPinRecovered = { recoveredViaKey ->
                                            coroutineScope.launch {
                                                snackbarHostState.showSnackbar(
                                                    "PIN updated — all app data preserved"
                                                )
                                            }
                                            if (recoveredViaKey) {
                                                showRotateKeyOffer = true
                                            }
                                        }
                                    )
                                }

                                if (showRotateKeyOffer && !isLocked) {
                                    AlertDialog(
                                        onDismissRequest = { showRotateKeyOffer = false },
                                        containerColor = MaterialTheme.colorScheme.surface,
                                        title = { Text("Rotate Recovery Key?") },
                                        text = {
                                            Text(
                                                "You just used your offline recovery key. Generate a fresh key now to invalidate the old one?"
                                            )
                                        },
                                        confirmButton = {
                                            TextButton(
                                                onClick = {
                                                    showRotateKeyOffer = false
                                                    coroutineScope.launch {
                                                        rotatedRecoveryKey = appLockManager.generateAndStoreRecoveryKey()
                                                    }
                                                }
                                            ) {
                                                Text("Generate New Key")
                                            }
                                        },
                                        dismissButton = {
                                            TextButton(onClick = { showRotateKeyOffer = false }) {
                                                Text("Keep Current")
                                            }
                                        }
                                    )
                                }

                                rotatedRecoveryKey?.let { freshKey ->
                                    RecoveryKeyDisplayDialog(
                                        recoveryKey = freshKey,
                                        isRotation = true,
                                        onDismiss = { rotatedRecoveryKey = null }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        mainViewModel.handleIncomingIntent(intent)
    }
}
