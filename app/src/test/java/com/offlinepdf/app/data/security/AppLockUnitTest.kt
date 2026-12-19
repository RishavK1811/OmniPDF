package com.offlinepdf.app.data.security

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.offlinepdf.app.data.local.AppLockMode
import com.offlinepdf.app.data.local.AppLockPreferences
import com.offlinepdf.app.data.local.PinVerificationResult
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class AppLockUnitTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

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

    @Test
    fun `generated recovery keys use unambiguous 16-char grouped format and differ`() {
        val key1 = AppLockPreferences.generateRecoveryKey()
        val key2 = AppLockPreferences.generateRecoveryKey()
        val pattern = Regex("^[A-HJ-NP-Z2-9]{4}-[A-HJ-NP-Z2-9]{4}-[A-HJ-NP-Z2-9]{4}-[A-HJ-NP-Z2-9]{4}$")

        assertTrue("Unexpected key format: $key1", pattern.matches(key1))
        assertTrue("Unexpected key format: $key2", pattern.matches(key2))
        assertNotEquals(key1, key2)
        assertFalse(key1.any { it == '0' || it == 'O' || it == '1' || it == 'I' })
        assertTrue(AppLockPreferences.isValidRecoveryKeyFormat(key1))
        assertFalse(AppLockPreferences.isValidRecoveryKeyFormat("0000-OOOO-1111-IIII"))
    }

    @Test
    fun `recovery key normalization verification and zero-plaintext storage work cleanly`() = runTest {
        val prefsFile = File(tempFolder.root, "recovery_hash.preferences_pb")
        val ds = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { prefsFile }
        )
        val lockPrefs = AppLockPreferences(ds)
        assertFalse(lockPrefs.hasRecoveryKey())

        val generated = lockPrefs.generateAndStoreRecoveryKey()
        assertTrue(lockPrefs.hasRecoveryKey())

        val plainNoHyphens = generated.replace("-", "")
        assertEquals(
            PinVerificationResult.Success,
            lockPrefs.verifyRecoveryKeyWithStatus(generated.lowercase())
        )
        assertEquals(
            PinVerificationResult.Success,
            lockPrefs.verifyRecoveryKeyWithStatus("  ${plainNoHyphens.lowercase()}  ")
        )
        assertEquals(
            PinVerificationResult.Success,
            lockPrefs.verifyRecoveryKeyWithStatus(generated.replace("-", " - "))
        )

        val wrongKey = if (generated.endsWith("2")) {
            generated.dropLast(1) + "3"
        } else {
            generated.dropLast(1) + "2"
        }
        val wrongResult = lockPrefs.verifyRecoveryKeyWithStatus(wrongKey)
        assertTrue(wrongResult is PinVerificationResult.Incorrect)

        // Plaintext key (with or without hyphens) must never appear inside persisted DataStore file.
        val rawFileText = prefsFile.readBytes().toString(Charsets.ISO_8859_1)
        assertFalse(rawFileText.contains(generated))
        assertFalse(rawFileText.contains(plainNoHyphens))
    }

    @Test
    fun `recovery key verification enforces 30s lockout after 5 wrong attempts`() = runTest {
        var nowMs = 5_000_000L
        val prefsFile = File(tempFolder.root, "recovery_lockout.preferences_pb")
        val ds = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { prefsFile }
        )
        val lockPrefs = AppLockPreferences(ds) { nowMs }
        val validKey = lockPrefs.generateAndStoreRecoveryKey()
        val wrongKey = "AAAA-BBBB-CCCC-DDDD".let { if (it == validKey) "EEEE-FFFF-GGGG-HHHH" else it }

        repeat(4) { idx ->
            val result = lockPrefs.verifyRecoveryKeyWithStatus(wrongKey)
            assertTrue(result is PinVerificationResult.Incorrect)
            assertEquals(idx + 1, (result as PinVerificationResult.Incorrect).failedAttempts)
        }

        val fifth = lockPrefs.verifyRecoveryKeyWithStatus(wrongKey)
        assertTrue(fifth is PinVerificationResult.LockedOut)
        assertEquals(30, (fifth as PinVerificationResult.LockedOut).remainingSeconds)

        // Even the valid key is blocked during cooldown.
        nowMs += 10_000L
        val blockedValid = lockPrefs.verifyRecoveryKeyWithStatus(validKey)
        assertTrue(blockedValid is PinVerificationResult.LockedOut)
        assertEquals(20, (blockedValid as PinVerificationResult.LockedOut).remainingSeconds)

        // After cooldown expires, valid key succeeds.
        nowMs += 20_001L
        assertEquals(PinVerificationResult.Success, lockPrefs.verifyRecoveryKeyWithStatus(validKey))
    }

    @Test
    fun `resetPinPreservingData updates PIN without touching other preferences or files`() = runTest {
        var nowMs = 9_000_000L
        val prefsFile = File(tempFolder.root, "recovery_preserve.preferences_pb")
        val sentinelUserFile = File(tempFolder.root, "saved_signature_sentinel.png").apply {
            writeBytes(byteArrayOf(1, 2, 3, 4))
        }
        val ds = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { prefsFile }
        )
        val lockPrefs = AppLockPreferences(ds) { nowMs }
        lockPrefs.setPin("1234")
        lockPrefs.setLockMode(AppLockMode.BOTH)
        lockPrefs.setAutoClearClipboard(false)
        val recoveryKey = lockPrefs.generateAndStoreRecoveryKey()

        lockPrefs.resetPinPreservingData("7890")

        // Old PIN fails, new PIN passes.
        assertFalse(lockPrefs.verifyPin("1234"))
        assertTrue(lockPrefs.verifyPin("7890"))

        // Unrelated settings, lock mode, recovery key, and files remain intact.
        assertEquals(AppLockMode.BOTH, lockPrefs.lockMode.first())
        assertFalse(lockPrefs.autoClearClipboard.first())
        assertTrue(lockPrefs.hasRecoveryKey())
        assertEquals(PinVerificationResult.Success, lockPrefs.verifyRecoveryKeyWithStatus(recoveryKey))
        assertTrue(sentinelUserFile.exists())
        assertEquals(4L, sentinelUserFile.length())
    }
}
