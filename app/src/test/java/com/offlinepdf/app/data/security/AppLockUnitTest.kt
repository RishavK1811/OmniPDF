package com.offlinepdf.app.data.security

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.offlinepdf.app.data.local.AppLockMode
import com.offlinepdf.app.data.local.AppLockPreferences
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AppLockUnitTest {

    private class DummyLifecycleOwner : LifecycleOwner {
        private val registry = LifecycleRegistry.createUnsafe(this)
        override val lifecycle: Lifecycle
            get() = registry
    }

    @Test
    fun `salted PBKDF2 PIN hashing verifies correct PIN and rejects wrong PIN`() {
        val (hash1, salt1) = AppLockPreferences.createSaltedPinHash("4829")
        val (hash2, salt2) = AppLockPreferences.createSaltedPinHash("4829")

        assertNotEquals(salt1, salt2)
        assertNotEquals(hash1, hash2)

        assertTrue(AppLockPreferences.verifySaltedPinHash("4829", hash1, salt1))
        assertTrue(AppLockPreferences.verifySaltedPinHash("4829", hash2, salt2))
        assertFalse(AppLockPreferences.verifySaltedPinHash("4828", hash1, salt1))
        assertFalse(AppLockPreferences.verifySaltedPinHash("0000", hash1, salt1))
        assertFalse(AppLockPreferences.verifySaltedPinHash("123", hash1, salt1))
        assertFalse(AppLockPreferences.verifySaltedPinHash("4829", "invalid_b64!", salt1))
    }

    @Test
    fun `PIN format validation accepts only 4 or 6 digits`() {
        assertTrue(AppLockPreferences.isValidPinFormat("1234"))
        assertTrue(AppLockPreferences.isValidPinFormat("123456"))
        assertFalse(AppLockPreferences.isValidPinFormat(""))
        assertFalse(AppLockPreferences.isValidPinFormat("123"))
        assertFalse(AppLockPreferences.isValidPinFormat("12345"))
        assertFalse(AppLockPreferences.isValidPinFormat("12a4"))
    }

    @Test
    fun `AppLockMode toggle transitions cover NONE PIN_ONLY FINGERPRINT_ONLY and BOTH`() {
        assertEquals(
            AppLockMode.PIN_ONLY,
            AppLockPreferences.resolveModeAfterPinToggle(AppLockMode.NONE, enablePin = true)
        )
        assertEquals(
            AppLockMode.BOTH,
            AppLockPreferences.resolveModeAfterPinToggle(AppLockMode.FINGERPRINT_ONLY, enablePin = true)
        )
        assertEquals(
            AppLockMode.NONE,
            AppLockPreferences.resolveModeAfterPinToggle(AppLockMode.PIN_ONLY, enablePin = false)
        )
        assertEquals(
            AppLockMode.FINGERPRINT_ONLY,
            AppLockPreferences.resolveModeAfterPinToggle(AppLockMode.BOTH, enablePin = false)
        )

        assertEquals(
            AppLockMode.FINGERPRINT_ONLY,
            AppLockPreferences.resolveModeAfterFingerprintToggle(AppLockMode.NONE, enableFingerprint = true)
        )
        assertEquals(
            AppLockMode.BOTH,
            AppLockPreferences.resolveModeAfterFingerprintToggle(AppLockMode.PIN_ONLY, enableFingerprint = true)
        )
        assertEquals(
            AppLockMode.NONE,
            AppLockPreferences.resolveModeAfterFingerprintToggle(AppLockMode.FINGERPRINT_ONLY, enableFingerprint = false)
        )
        assertEquals(
            AppLockMode.PIN_ONLY,
            AppLockPreferences.resolveModeAfterFingerprintToggle(AppLockMode.BOTH, enableFingerprint = false)
        )
    }

    @Test
    fun `AppLockManager locks on cold start and immediately onStop while respecting suppressNextLockOnce`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val modeFlow = MutableStateFlow(AppLockMode.PIN_ONLY)
        val owner = DummyLifecycleOwner()

        val manager = AppLockManager(
            lockModeFlow = modeFlow,
            pinVerifier = { it == "2580" },
            ioDispatcher = dispatcher
        )

        advanceUntilIdle()
        assertTrue(manager.isInitialized.value)
        assertTrue(manager.isLocked.value)

        // Wrong PIN stays locked
        assertFalse(manager.verifyAndUnlockWithPin("1111"))
        assertTrue(manager.isLocked.value)

        // Correct PIN unlocks immediately
        assertTrue(manager.verifyAndUnlockWithPin("2580"))
        assertFalse(manager.isLocked.value)

        // Suppress once -> onStop should NOT lock
        manager.suppressNextLockOnce()
        manager.onStop(owner)
        assertFalse(manager.isLocked.value)

        // Returning (onStart) resets suppression; next onStop locks immediately with zero delay
        manager.onStart(owner)
        manager.onStop(owner)
        assertTrue(manager.isLocked.value)

        // Switching mode to NONE unlocks automatically
        modeFlow.value = AppLockMode.NONE
        advanceUntilIdle()
        assertFalse(manager.isLocked.value)
    }

    @Test
    fun `AppLockManager starts unlocked when lockMode is NONE and suppresses cancelled picker cleanly`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val modeFlow = MutableStateFlow(AppLockMode.NONE)
        val owner = DummyLifecycleOwner()

        val manager = AppLockManager(
            lockModeFlow = modeFlow,
            pinVerifier = { false },
            ioDispatcher = dispatcher
        )

        advanceUntilIdle()
        assertTrue(manager.isInitialized.value)
        assertFalse(manager.isLocked.value)

        // Enable lock mode while inside app
        modeFlow.value = AppLockMode.BOTH
        advanceUntilIdle()
        assertFalse(manager.isLocked.value)

        // Suppress called, then onStart (cancelled picker before backgrounding) -> next onStop STILL locks
        manager.suppressNextLockOnce()
        manager.onStart(owner)
        manager.onStop(owner)
        assertTrue(manager.isLocked.value)
    }
}
