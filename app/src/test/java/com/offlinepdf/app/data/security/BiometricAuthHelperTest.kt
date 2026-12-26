package com.offlinepdf.app.data.security

import android.content.ContextWrapper
import android.os.Build
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.fragment.app.FragmentActivity
import androidx.test.core.app.ApplicationProvider
import com.offlinepdf.app.data.local.AppLockMode
import com.offlinepdf.app.data.local.BiometricStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BiometricAuthHelperTest {

    @Test
    fun `allowed biometric mask includes both strong and weak without device credential`() {
        val expected = BIOMETRIC_STRONG or BIOMETRIC_WEAK
        assertEquals(expected, BiometricAuthHelper.ALLOWED_BIOMETRIC_AUTHENTICATORS)
        assertEquals(0, BiometricAuthHelper.ALLOWED_BIOMETRIC_AUTHENTICATORS and DEVICE_CREDENTIAL)
    }

    @Test
    fun `device credential fallback mask includes weak and strong on API 30+`() {
        assertEquals(
            BIOMETRIC_STRONG or BIOMETRIC_WEAK or DEVICE_CREDENTIAL,
            BiometricAuthHelper.deviceCredentialFallbackAuthenticators(Build.VERSION_CODES.R)
        )
        assertEquals(
            DEVICE_CREDENTIAL,
            BiometricAuthHelper.deviceCredentialFallbackAuthenticators(Build.VERSION_CODES.Q)
        )
    }

    @Test
    fun `maps BiometricManager status codes accurately`() {
        assertEquals(
            BiometricStatus.AVAILABLE,
            BiometricAuthHelper.mapCanAuthenticateResult(BiometricManager.BIOMETRIC_SUCCESS)
        )
        assertEquals(
            BiometricStatus.NONE_ENROLLED,
            BiometricAuthHelper.mapCanAuthenticateResult(BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED)
        )
        assertEquals(
            BiometricStatus.NO_HARDWARE,
            BiometricAuthHelper.mapCanAuthenticateResult(BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE)
        )
        assertEquals(
            BiometricStatus.NO_HARDWARE,
            BiometricAuthHelper.mapCanAuthenticateResult(BiometricManager.BIOMETRIC_ERROR_UNSUPPORTED)
        )
        assertEquals(
            BiometricStatus.HARDWARE_UNAVAILABLE,
            BiometricAuthHelper.mapCanAuthenticateResult(BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE)
        )
    }

    @Test
    fun `buildBiometricPromptInfo uses strong or weak authenticators without confirmation or device credential`() {
        val info = BiometricAuthHelper.buildBiometricPromptInfo(
            title = "Unlock OmniPDF",
            subtitle = "Touch sensor or use your PIN",
            negativeButtonText = "Use PIN"
        )
        assertEquals(BIOMETRIC_STRONG or BIOMETRIC_WEAK, info.allowedAuthenticators)
        assertEquals(0, info.allowedAuthenticators and DEVICE_CREDENTIAL)
        assertFalse(info.isConfirmationRequired)
        assertEquals("Use PIN", info.negativeButtonText?.toString())
    }

    @Test
    fun `buildDeviceCredentialPromptInfo omits negative button and disables confirmation`() {
        val info = BiometricAuthHelper.buildDeviceCredentialPromptInfo()
        assertEquals(
            BiometricAuthHelper.deviceCredentialFallbackAuthenticators(),
            info.allowedAuthenticators
        )
        assertFalse(info.isConfirmationRequired)
        assertTrue(info.negativeButtonText.isEmpty())
    }

    @Test
    fun `shouldAutoTriggerPrompt enforces single trigger resumed state and window focus`() {
        assertEquals(150L, BiometricAuthHelper.AUTO_PROMPT_FOCUS_DELAY_MS)
        assertTrue(
            BiometricAuthHelper.shouldAutoTriggerPrompt(
                lockMode = AppLockMode.BOTH,
                hasAutoPrompted = false,
                showPinPad = false,
                isResumed = true,
                isWindowFocused = true
            )
        )
        assertTrue(
            BiometricAuthHelper.shouldAutoTriggerPrompt(
                lockMode = AppLockMode.FINGERPRINT_ONLY,
                hasAutoPrompted = false,
                showPinPad = false,
                isResumed = true,
                isWindowFocused = true
            )
        )
        assertFalse(
            BiometricAuthHelper.shouldAutoTriggerPrompt(
                lockMode = AppLockMode.PIN_ONLY,
                hasAutoPrompted = false,
                showPinPad = false,
                isResumed = true,
                isWindowFocused = true
            )
        )
        assertFalse(
            BiometricAuthHelper.shouldAutoTriggerPrompt(
                lockMode = AppLockMode.BOTH,
                hasAutoPrompted = true,
                showPinPad = false,
                isResumed = true,
                isWindowFocused = true
            )
        )
        assertFalse(
            BiometricAuthHelper.shouldAutoTriggerPrompt(
                lockMode = AppLockMode.BOTH,
                hasAutoPrompted = false,
                showPinPad = true,
                isResumed = true,
                isWindowFocused = true
            )
        )
        assertFalse(
            BiometricAuthHelper.shouldAutoTriggerPrompt(
                lockMode = AppLockMode.BOTH,
                hasAutoPrompted = false,
                showPinPad = false,
                isResumed = false,
                isWindowFocused = true
            )
        )
        assertFalse(
            BiometricAuthHelper.shouldAutoTriggerPrompt(
                lockMode = AppLockMode.BOTH,
                hasAutoPrompted = false,
                showPinPad = false,
                isResumed = true,
                isWindowFocused = false
            )
        )
    }

    @Test
    fun `findFragmentActivity unwraps nested ContextWrapper and returns null for app context`() {
        val appContext = ApplicationProvider.getApplicationContext<android.content.Context>()
        assertNull(BiometricAuthHelper.findFragmentActivity(appContext))

        val activity = Robolectric.buildActivity(FragmentActivity::class.java).create().get()
        val wrapped = ContextWrapper(ContextWrapper(activity))
        assertSame(activity, BiometricAuthHelper.findFragmentActivity(wrapped))
    }
}
