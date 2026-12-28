package com.offlinepdf.app.data.security

import android.os.SystemClock
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.offlinepdf.app.data.local.AppLockMode
import com.offlinepdf.app.data.local.AppLockPreferences
import com.offlinepdf.app.data.local.PinVerificationResult
import com.offlinepdf.app.di.IoDispatcher
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectIndexed
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Zero-delay app lock controller observing [ProcessLifecycleOwner] foreground/background
 * transitions and supporting single-shot SAF / Share sheet lock suppression.
 */
@Singleton
class AppLockManager internal constructor(
    private val lockModeFlow: Flow<AppLockMode>,
    private val pinVerifier: suspend (String) -> Boolean,
    @IoDispatcher ioDispatcher: CoroutineDispatcher,
    private val pinStatusVerifier: suspend (String) -> PinVerificationResult = { pin ->
        if (pinVerifier(pin)) {
            PinVerificationResult.Success
        } else {
            PinVerificationResult.Incorrect(
                failedAttempts = 1,
                remainingAttemptsBeforeLockout = AppLockPreferences.MAX_FAILED_PIN_ATTEMPTS - 1
            )
        }
    },
    lockoutUntilMsFlow: Flow<Long> = flowOf(0L),
    private val resetAttemptsCallback: suspend () -> Unit = {},
    hasRecoveryKeyFlow: Flow<Boolean> = flowOf(false),
    recoveryLockoutUntilMsFlow: Flow<Long> = flowOf(0L),
    private val recoveryKeyVerifier: suspend (String) -> PinVerificationResult = {
        PinVerificationResult.Incorrect(1, AppLockPreferences.MAX_FAILED_PIN_ATTEMPTS - 1)
    },
    private val resetPinPreservingDataCallback: suspend (String) -> String = {
        AppLockPreferences.generateRecoveryKey()
    },
    private val generateRecoveryKeyCallback: suspend () -> String = {
        AppLockPreferences.generateRecoveryKey()
    },
    isCorruptedFlow: Flow<Boolean> = flowOf(false),
    monotonicClockMs: () -> Long = SystemClock::elapsedRealtime
) : DefaultLifecycleObserver {

    @Inject
    constructor(
        preferences: AppLockPreferences,
        @IoDispatcher ioDispatcher: CoroutineDispatcher
    ) : this(
        lockModeFlow = preferences.lockMode,
        pinVerifier = preferences::verifyPin,
        ioDispatcher = ioDispatcher,
        pinStatusVerifier = preferences::verifyPinWithStatus,
        lockoutUntilMsFlow = preferences.lockoutUntilMs,
        resetAttemptsCallback = preferences::resetFailedPinAttempts,
        hasRecoveryKeyFlow = preferences.hasRecoveryKeyFlow,
        recoveryLockoutUntilMsFlow = preferences.recoveryLockoutUntilMs,
        recoveryKeyVerifier = preferences::verifyRecoveryKeyWithStatus,
        resetPinPreservingDataCallback = preferences::resetPinPreservingData,
        generateRecoveryKeyCallback = preferences::generateAndStoreRecoveryKey,
        isCorruptedFlow = preferences.isStorageCorrupted,
        monotonicClockMs = SystemClock::elapsedRealtime
    )

    private data class InitialLockSnapshot(
        val mode: AppLockMode,
        val lockoutUntilMs: Long,
        val hasRecoveryKey: Boolean,
        val recoveryLockoutUntilMs: Long,
        val isCorrupted: Boolean
    )

    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)

    private val sessionController = AppLockSessionController(
        initialLocked = true,
        clockMs = monotonicClockMs
    )

    private val _isInitialized = MutableStateFlow(false)
    val isInitialized: StateFlow<Boolean> = _isInitialized.asStateFlow()

    val isLocked: StateFlow<Boolean> = sessionController.isLocked
    val lockCycleId: StateFlow<Long> = sessionController.lockCycleId

    private val _lockMode = MutableStateFlow(AppLockMode.NONE)
    val lockMode: StateFlow<AppLockMode> = _lockMode.asStateFlow()

    private val _lockoutUntilMs = MutableStateFlow(0L)
    val lockoutUntilMs: StateFlow<Long> = _lockoutUntilMs.asStateFlow()

    private val _hasRecoveryKey = MutableStateFlow(false)
    val hasRecoveryKey: StateFlow<Boolean> = _hasRecoveryKey.asStateFlow()

    private val _recoveryLockoutUntilMs = MutableStateFlow(0L)
    val recoveryLockoutUntilMs: StateFlow<Long> = _recoveryLockoutUntilMs.asStateFlow()

    private val _isCorrupted = MutableStateFlow(false)
    val isCorrupted: StateFlow<Boolean> = _isCorrupted.asStateFlow()

    init {
        scope.launch {
            combine(
                lockModeFlow,
                lockoutUntilMsFlow,
                hasRecoveryKeyFlow,
                recoveryLockoutUntilMsFlow,
                isCorruptedFlow
            ) { mode, lockoutUntil, hasRecovery, recoveryLockoutUntil, corrupted ->
                InitialLockSnapshot(
                    mode = mode,
                    lockoutUntilMs = lockoutUntil,
                    hasRecoveryKey = hasRecovery,
                    recoveryLockoutUntilMs = recoveryLockoutUntil,
                    isCorrupted = corrupted
                )
            }.collectIndexed { index, snapshot ->
                _lockMode.value = snapshot.mode
                _lockoutUntilMs.value = snapshot.lockoutUntilMs
                _hasRecoveryKey.value = snapshot.hasRecoveryKey
                _recoveryLockoutUntilMs.value = snapshot.recoveryLockoutUntilMs
                _isCorrupted.value = snapshot.isCorrupted
                if (index == 0) {
                    sessionController.setInitialLocked(
                        snapshot.isCorrupted || snapshot.mode != AppLockMode.NONE
                    )
                    _isInitialized.value = true
                } else if (!snapshot.isCorrupted && snapshot.mode == AppLockMode.NONE) {
                    sessionController.unlock()
                }
            }
        }
    }

    /**
     * Attaches to [ProcessLifecycleOwner] so backgrounding triggers immediate locking.
     */
    fun attachToProcessLifecycle() {
        ProcessLifecycleOwner.get().lifecycle.addObserver(this)
    }

    /**
     * Suppresses the immediate lock for one upcoming background transition (e.g., SAF picker or share sheet).
     */
    fun suppressNextLockOnce() {
        sessionController.suppressNextBackgroundLock()
    }

    /**
     * Alias for [suppressNextLockOnce] with automatic 15-second safety expiry.
     */
    fun suppressNextBackgroundLock() {
        sessionController.suppressNextBackgroundLock()
    }

    /**
     * Immediately disarms any pending picker suppression (e.g., on launch failure or callback return).
     */
    fun clearSuppression() {
        sessionController.clearSuppression()
    }

    fun onActivityStart() {
        sessionController.onForeground()
    }

    fun onActivityStop(isChangingConfigurations: Boolean) {
        sessionController.onBackground(
            isLockEnabled = _isCorrupted.value || _lockMode.value != AppLockMode.NONE,
            isChangingConfigurations = isChangingConfigurations
        )
    }

    override fun onStart(owner: LifecycleOwner) {
        sessionController.onForeground()
    }

    override fun onStop(owner: LifecycleOwner) {
        sessionController.onBackground(
            isLockEnabled = _isCorrupted.value || _lockMode.value != AppLockMode.NONE,
            isChangingConfigurations = false
        )
    }

    fun unlock() {
        sessionController.unlock()
        scope.launch {
            runCatching { resetAttemptsCallback() }
        }
    }

    suspend fun verifyAndUnlockWithPin(pin: String): Boolean {
        return verifyAndUnlockWithPinStatus(pin) == PinVerificationResult.Success
    }

    suspend fun verifyAndUnlockWithPinStatus(pin: String): PinVerificationResult {
        val result = pinStatusVerifier(pin)
        if (result == PinVerificationResult.Success) {
            sessionController.unlock()
        }
        return result
    }

    suspend fun verifyRecoveryKeyWithStatus(rawKey: String): PinVerificationResult {
        return recoveryKeyVerifier(rawKey)
    }

    suspend fun resetPinPreservingDataAndUnlock(newPin: String): String {
        val rotatedRecoveryKey = resetPinPreservingDataCallback(newPin)
        sessionController.unlock()
        return rotatedRecoveryKey
    }

    suspend fun generateAndStoreRecoveryKey(): String {
        return generateRecoveryKeyCallback()
    }
}
