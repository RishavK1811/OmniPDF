package com.offlinepdf.app.ui.settings

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.offlinepdf.app.data.local.AppLockMode
import com.offlinepdf.app.data.local.AppLockPreferences
import com.offlinepdf.app.data.local.BiometricStatus
import com.offlinepdf.app.data.local.PinVerificationResult
import com.offlinepdf.app.data.local.ThemePreference
import com.offlinepdf.app.data.local.ThemePreferences
import com.offlinepdf.app.ui.theme.AppFontOption
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

enum class PinSheetFlow {
    CREATE_PIN,
    VERIFY_DISABLE_PIN,
    VERIFY_DISABLE_FINGERPRINT,
    CHANGE_PIN,
    VERIFY_REGENERATE_RECOVERY_KEY
}

enum class PinSheetStep {
    VERIFY_CURRENT,
    ENTER_NEW,
    CONFIRM_NEW
}

data class PinSheetState(
    val flow: PinSheetFlow,
    val step: PinSheetStep,
    val firstPin: String = "",
    val errorMessage: String? = null,
    val isBusy: Boolean = false
)

data class SettingsUiState(
    val lockMode: AppLockMode = AppLockMode.NONE,
    val hasPinConfigured: Boolean = false,
    val hasRecoveryKey: Boolean = false,
    val biometricStatus: BiometricStatus = BiometricStatus.NO_HARDWARE,
    val pinSheet: PinSheetState? = null,
    val newlyGeneratedRecoveryKey: String? = null,
    val isRecoveryKeyRotation: Boolean = false,
    val themePreference: ThemePreference = ThemePreference.SYSTEM,
    val appFontOption: AppFontOption = AppFontOption.PLUS_JAKARTA_SANS,
    val keepScreenOn: Boolean = false,
    val horizontalPageMode: Boolean = false,
    val autoClearClipboard: Boolean = true
)

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val appLockPreferences: AppLockPreferences,
    private val themePreferences: ThemePreferences,
    @param:ApplicationContext private val context: Context
) : ViewModel() {

    private val biometricStatus = MutableStateFlow(appLockPreferences.isBiometricAvailable(context))
    private val pinSheet = MutableStateFlow<PinSheetState?>(null)
    private val recoveryKeyDialog = MutableStateFlow<Pair<String, Boolean>?>(null)

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    val uiState: StateFlow<SettingsUiState> = combine(
        combine(
            appLockPreferences.lockMode,
            appLockPreferences.hasPinConfigured,
            appLockPreferences.hasRecoveryKeyFlow,
            appLockPreferences.autoClearClipboard
        ) { mode, hasPin, hasRecovery, autoClearClipboard ->
            listOf(mode, hasPin, hasRecovery, autoClearClipboard)
        },
        biometricStatus,
        pinSheet,
        recoveryKeyDialog,
        combine(
            themePreferences.themePreference,
            themePreferences.appFontOption,
            themePreferences.keepScreenOn,
            themePreferences.horizontalPageMode
        ) { theme, fontOption, keepScreenOn, horizontalPageMode ->
            listOf(theme, fontOption, keepScreenOn, horizontalPageMode)
        }
    ) { lockTuple, bio, sheet, recoveryDialog, appearance ->
        SettingsUiState(
            lockMode = lockTuple[0] as AppLockMode,
            hasPinConfigured = lockTuple[1] as Boolean,
            hasRecoveryKey = lockTuple[2] as Boolean,
            biometricStatus = bio,
            pinSheet = sheet,
            newlyGeneratedRecoveryKey = recoveryDialog?.first,
            isRecoveryKeyRotation = recoveryDialog?.second ?: false,
            themePreference = appearance[0] as ThemePreference,
            appFontOption = appearance[1] as AppFontOption,
            keepScreenOn = appearance[2] as Boolean,
            horizontalPageMode = appearance[3] as Boolean,
            autoClearClipboard = lockTuple[3] as Boolean
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = SettingsUiState(biometricStatus = biometricStatus.value)
    )

    fun refreshBiometricStatus() {
        biometricStatus.value = appLockPreferences.isBiometricAvailable(context)
    }

    fun selectThemePreference(preference: ThemePreference) {
        viewModelScope.launch {
            themePreferences.setThemePreference(preference)
        }
    }

    fun selectAppFontOption(option: AppFontOption) {
        viewModelScope.launch {
            themePreferences.setAppFontOption(option)
        }
    }

    fun setKeepScreenOn(enabled: Boolean) {
        viewModelScope.launch {
            themePreferences.setKeepScreenOn(enabled)
        }
    }

    fun setHorizontalPageMode(enabled: Boolean) {
        viewModelScope.launch {
            themePreferences.setHorizontalPageMode(enabled)
        }
    }

    fun setAutoClearClipboard(enabled: Boolean) {
        viewModelScope.launch {
            appLockPreferences.setAutoClearClipboard(enabled)
        }
    }

    fun showMessage(message: String) {
        _messages.tryEmit(message)
    }

    fun onPinToggleRequested(enable: Boolean) {
        val currentMode = uiState.value.lockMode
        if (enable) {
            if (currentMode.usesPin) return
            pinSheet.value = PinSheetState(
                flow = PinSheetFlow.CREATE_PIN,
                step = PinSheetStep.ENTER_NEW
            )
        } else {
            if (!currentMode.usesPin) return
            pinSheet.value = PinSheetState(
                flow = PinSheetFlow.VERIFY_DISABLE_PIN,
                step = PinSheetStep.VERIFY_CURRENT
            )
        }
    }

    fun onChangePinClicked() {
        if (!uiState.value.lockMode.usesPin) return
        pinSheet.value = PinSheetState(
            flow = PinSheetFlow.CHANGE_PIN,
            step = PinSheetStep.VERIFY_CURRENT
        )
    }

    fun onFingerprintDisableViaPinRequested() {
        val currentMode = uiState.value.lockMode
        if (!currentMode.usesFingerprint || !currentMode.usesPin) return
        pinSheet.value = PinSheetState(
            flow = PinSheetFlow.VERIFY_DISABLE_FINGERPRINT,
            step = PinSheetStep.VERIFY_CURRENT
        )
    }

    fun onRegenerateRecoveryKeyClicked() {
        if (!uiState.value.lockMode.usesPin) return
        pinSheet.value = PinSheetState(
            flow = PinSheetFlow.VERIFY_REGENERATE_RECOVERY_KEY,
            step = PinSheetStep.VERIFY_CURRENT
        )
    }

    fun onBiometricVerifiedRegenerateRecoveryKey() {
        viewModelScope.launch {
            val freshKey = appLockPreferences.generateAndStoreRecoveryKey()
            recoveryKeyDialog.value = freshKey to true
        }
    }

    fun dismissRecoveryKeyDialog() {
        recoveryKeyDialog.value = null
    }

    fun dismissPinSheet() {
        pinSheet.value = null
    }

    fun submitPinSheetDigits(digits: String) {
        val sheet = pinSheet.value ?: return
        if (sheet.isBusy || digits.length != 4) return

        viewModelScope.launch {
            when (sheet.step) {
                PinSheetStep.VERIFY_CURRENT -> {
                    pinSheet.update { it?.copy(isBusy = true, errorMessage = null) }
                    when (val result = appLockPreferences.verifyPinWithStatus(digits)) {
                        is PinVerificationResult.Incorrect -> {
                            pinSheet.update {
                                val hint = if (result.remainingAttemptsBeforeLockout in 1..2) {
                                    "Incorrect PIN (${result.remainingAttemptsBeforeLockout} left)"
                                } else {
                                    "Incorrect PIN"
                                }
                                it?.copy(isBusy = false, errorMessage = hint)
                            }
                            return@launch
                        }

                        is PinVerificationResult.LockedOut -> {
                            pinSheet.update {
                                it?.copy(
                                    isBusy = false,
                                    errorMessage = "Too many attempts. Wait ${result.remainingSeconds}s"
                                )
                            }
                            return@launch
                        }

                        PinVerificationResult.Success -> Unit
                    }

                    when (sheet.flow) {
                        PinSheetFlow.VERIFY_DISABLE_PIN -> {
                            appLockPreferences.clearPin()
                            pinSheet.value = null
                            _messages.tryEmit("PIN lock disabled")
                        }

                        PinSheetFlow.VERIFY_DISABLE_FINGERPRINT -> {
                            val nextMode = AppLockPreferences.resolveModeAfterFingerprintToggle(
                                currentMode = uiState.value.lockMode,
                                enableFingerprint = false
                            )
                            appLockPreferences.setLockMode(nextMode)
                            pinSheet.value = null
                            _messages.tryEmit("Fingerprint lock disabled")
                        }

                        PinSheetFlow.CHANGE_PIN -> {
                            pinSheet.value = sheet.copy(
                                step = PinSheetStep.ENTER_NEW,
                                firstPin = "",
                                errorMessage = null,
                                isBusy = false
                            )
                        }

                        PinSheetFlow.VERIFY_REGENERATE_RECOVERY_KEY -> {
                            val freshKey = appLockPreferences.generateAndStoreRecoveryKey()
                            pinSheet.value = null
                            recoveryKeyDialog.value = freshKey to uiState.value.hasRecoveryKey
                        }

                        PinSheetFlow.CREATE_PIN -> Unit
                    }
                }

                PinSheetStep.ENTER_NEW -> {
                    pinSheet.value = sheet.copy(
                        step = PinSheetStep.CONFIRM_NEW,
                        firstPin = digits,
                        errorMessage = null,
                        isBusy = false
                    )
                }

                PinSheetStep.CONFIRM_NEW -> {
                    if (digits != sheet.firstPin) {
                        pinSheet.value = sheet.copy(
                            step = PinSheetStep.ENTER_NEW,
                            firstPin = "",
                            errorMessage = "PINs did not match. Try again.",
                            isBusy = false
                        )
                        return@launch
                    }

                    pinSheet.update { it?.copy(isBusy = true, errorMessage = null) }
                    if (sheet.flow == PinSheetFlow.CREATE_PIN) {
                        appLockPreferences.enablePinWithLockMode(digits)
                        val shouldGenerateKey = !appLockPreferences.hasRecoveryKey()
                        val generatedKey = if (shouldGenerateKey) {
                            appLockPreferences.generateAndStoreRecoveryKey()
                        } else {
                            null
                        }
                        pinSheet.value = null
                        if (generatedKey != null) {
                            recoveryKeyDialog.value = generatedKey to false
                        }
                        _messages.tryEmit("PIN lock enabled")
                    } else {
                        appLockPreferences.setPin(digits)
                        pinSheet.value = null
                        _messages.tryEmit("PIN updated")
                    }
                }
            }
        }
    }

    fun onFingerprintConfirmedEnable() {
        viewModelScope.launch {
            val current = uiState.value.lockMode
            val nextMode = if (current.usesPin) {
                AppLockMode.BOTH
            } else {
                AppLockMode.FINGERPRINT_ONLY
            }
            appLockPreferences.setLockMode(nextMode)
            _messages.tryEmit("Fingerprint lock enabled")
        }
    }

    fun disableFingerprintLock() {
        viewModelScope.launch {
            val current = uiState.value.lockMode
            val nextMode = if (current.usesPin) {
                AppLockMode.PIN_ONLY
            } else {
                AppLockMode.NONE
            }
            appLockPreferences.setLockMode(nextMode)
            _messages.tryEmit("Fingerprint lock disabled")
        }
    }
}
