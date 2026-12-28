package com.offlinepdf.app.data.security

import android.app.KeyguardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.Build
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import com.offlinepdf.app.data.local.AppLockMode
import com.offlinepdf.app.data.local.BiometricStatus
import java.util.Collections
import java.util.IdentityHashMap

/**
 * Shared biometric and device-credential helper supporting both Class 3 (in-display / strong)
 * and Class 2 (side-mounted / capacitive / weak) fingerprint sensors plus API 29+ device lock
 * verification for offline PIN recovery.
 */
object BiometricAuthHelper {

    const val ALLOWED_BIOMETRIC_AUTHENTICATORS: Int = BIOMETRIC_STRONG or BIOMETRIC_WEAK
    const val AUTO_PROMPT_FOCUS_DELAY_MS: Long = 150L

    /**
     * Pure single-trigger guard for auto-launching `BiometricPrompt` on the lock screen.
     * Requires a biometric mode, no prior auto-prompt in the current lock cycle, PIN pad hidden,
     * Lifecycle `RESUMED`, and active window focus (prevents power-button wake cancellation).
     */
    fun shouldAutoTriggerPrompt(
        lockMode: AppLockMode,
        hasAutoPrompted: Boolean,
        showPinPad: Boolean,
        isResumed: Boolean,
        isWindowFocused: Boolean
    ): Boolean {
        val usesBiometric = lockMode == AppLockMode.FINGERPRINT_ONLY || lockMode == AppLockMode.BOTH
        return usesBiometric && !hasAutoPrompted && !showPinPad && isResumed && isWindowFocused
    }

    fun deviceCredentialFallbackAuthenticators(sdkInt: Int = Build.VERSION.SDK_INT): Int {
        return if (sdkInt >= Build.VERSION_CODES.R) {
            BIOMETRIC_STRONG or BIOMETRIC_WEAK or DEVICE_CREDENTIAL
        } else {
            DEVICE_CREDENTIAL
        }
    }

    fun isDeviceScreenLockSet(context: Context): Boolean {
        val keyguardManager = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        return keyguardManager?.isDeviceSecure == true
    }

    fun mapCanAuthenticateResult(result: Int): BiometricStatus {
        return when (result) {
            BiometricManager.BIOMETRIC_SUCCESS -> BiometricStatus.AVAILABLE
            BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED -> BiometricStatus.NONE_ENROLLED
            BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE,
            BiometricManager.BIOMETRIC_ERROR_UNSUPPORTED -> BiometricStatus.NO_HARDWARE
            else -> BiometricStatus.HARDWARE_UNAVAILABLE
        }
    }

    fun getBiometricStatus(context: Context): BiometricStatus {
        val biometricManager = BiometricManager.from(context)
        return mapCanAuthenticateResult(
            biometricManager.canAuthenticate(ALLOWED_BIOMETRIC_AUTHENTICATORS)
        )
    }

    fun canUseDeviceCredential(context: Context): Boolean {
        val manager = BiometricManager.from(context)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            manager.canAuthenticate(deviceCredentialFallbackAuthenticators()) ==
                BiometricManager.BIOMETRIC_SUCCESS
        } else {
            isDeviceScreenLockSet(context)
        }
    }

    fun findFragmentActivity(context: Context): FragmentActivity? {
        var current: Context? = context
        val visited = Collections.newSetFromMap(IdentityHashMap<Context, Boolean>())
        while (current != null && visited.add(current)) {
            if (current is FragmentActivity) return current
            current = (current as? ContextWrapper)?.baseContext
        }
        return null
    }

    fun buildBiometricPromptInfo(
        title: String,
        subtitle: String,
        negativeButtonText: String
    ): BiometricPrompt.PromptInfo {
        return BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setSubtitle(subtitle)
            .setAllowedAuthenticators(ALLOWED_BIOMETRIC_AUTHENTICATORS)
            .setConfirmationRequired(false)
            .setNegativeButtonText(negativeButtonText)
            .build()
    }

    /**
     * Builds a device-credential prompt without calling `setNegativeButtonText` (combining
     * `DEVICE_CREDENTIAL` with a negative button throws `IllegalArgumentException`).
     */
    fun buildDeviceCredentialPromptInfo(
        title: String = "Verify Device Lock",
        subtitle: String = "Confirm your phone PIN, pattern, or biometric to reset your OmniPDF PIN"
    ): BiometricPrompt.PromptInfo {
        return BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setSubtitle(subtitle)
            .setAllowedAuthenticators(deviceCredentialFallbackAuthenticators())
            .setConfirmationRequired(false)
            .build()
    }

    /**
     * Verifies the device owner using phone PIN/pattern/password/biometric safely across API 29+.
     *
     * On API 29 (Android 10), if `BiometricPrompt` cannot handle `DEVICE_CREDENTIAL` directly,
     * falls back via [onLaunchLegacyIntent] with `KeyguardManager.createConfirmDeviceCredentialIntent`.
     */
    fun authenticateWithDeviceCredential(
        activity: FragmentActivity,
        onSuccess: () -> Unit,
        onError: (String) -> Unit,
        onLaunchLegacyIntent: ((Intent) -> Unit)? = null,
        title: String = "Verify Device Lock",
        subtitle: String = "Confirm your phone PIN, pattern, or biometric to reset your OmniPDF PIN"
    ) {
        if (!isDeviceScreenLockSet(activity)) {
            onError("Enable a screen lock in Android Settings to use this option.")
            return
        }

        val canUseBiometricPrompt = BiometricManager.from(activity)
            .canAuthenticate(deviceCredentialFallbackAuthenticators()) ==
            BiometricManager.BIOMETRIC_SUCCESS

        if (!canUseBiometricPrompt && Build.VERSION.SDK_INT == Build.VERSION_CODES.Q) {
            launchLegacyConfirmCredential(activity, title, subtitle, onError, onLaunchLegacyIntent)
            return
        }

        val executor = ContextCompat.getMainExecutor(activity)
        val prompt = BiometricPrompt(
            activity,
            executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    onSuccess()
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    if (errorCode == BiometricPrompt.ERROR_USER_CANCELED ||
                        errorCode == BiometricPrompt.ERROR_CANCELED
                    ) {
                        onError("Verification canceled.")
                    } else {
                        onError(errString.toString())
                    }
                }
            }
        )

        runCatching {
            prompt.authenticate(buildDeviceCredentialPromptInfo(title = title, subtitle = subtitle))
        }.onFailure {
            if (Build.VERSION.SDK_INT == Build.VERSION_CODES.Q) {
                launchLegacyConfirmCredential(activity, title, subtitle, onError, onLaunchLegacyIntent)
            } else {
                onError("Unable to start device lock verification.")
            }
        }
    }

    private fun launchLegacyConfirmCredential(
        activity: FragmentActivity,
        title: String,
        subtitle: String,
        onError: (String) -> Unit,
        onLaunchLegacyIntent: ((Intent) -> Unit)?
    ) {
        val keyguardManager = activity.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        @Suppress("DEPRECATION")
        val confirmIntent = keyguardManager?.createConfirmDeviceCredentialIntent(title, subtitle)
        if (confirmIntent != null && onLaunchLegacyIntent != null) {
            onLaunchLegacyIntent(confirmIntent)
        } else {
            onError("Device lock verification is unavailable on this device.")
        }
    }
}
