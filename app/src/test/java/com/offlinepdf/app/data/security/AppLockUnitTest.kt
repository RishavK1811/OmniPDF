package com.offlinepdf.app.data.security

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.offlinepdf.app.data.local.AppLockMode
import com.offlinepdf.app.data.local.AppLockPreferences
import com.offlinepdf.app.data.local.PinVerificationResult
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext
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

        val nowMs = 1_000L
        val manager = AppLockManager(
            lockModeFlow = modeFlow,
            pinVerifier = { it == "2580" },
            ioDispatcher = dispatcher,
            monotonicClockMs = { nowMs }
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

        val nowMs = 1_000L
        val manager = AppLockManager(
            lockModeFlow = modeFlow,
            pinVerifier = { false },
            ioDispatcher = dispatcher,
            monotonicClockMs = { nowMs }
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
        val lockPrefs = AppLockPreferences(
            dataStore = ds,
            monotonicClockMs = { 1_000L },
            bootCountProvider = { 1 },
            wallClockMs = { 1_000L }
        )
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
        val lockPrefs = AppLockPreferences(
            dataStore = ds,
            monotonicClockMs = { nowMs },
            bootCountProvider = { 1 },
            wallClockMs = { nowMs }
        )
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
        val lockPrefs = AppLockPreferences(
            dataStore = ds,
            monotonicClockMs = { nowMs },
            bootCountProvider = { 1 },
            wallClockMs = { nowMs }
        )
        lockPrefs.setPin("1234")
        lockPrefs.setLockMode(AppLockMode.BOTH)
        lockPrefs.setAutoClearClipboard(false)
        val recoveryKey = lockPrefs.generateAndStoreRecoveryKey()

        val rotatedKey = lockPrefs.resetPinPreservingData("7890")

        // Old PIN fails, new PIN passes.
        assertFalse(lockPrefs.verifyPin("1234"))
        assertTrue(lockPrefs.verifyPin("7890"))

        // Consumed recovery key is immediately invalidated; newly rotated key succeeds.
        assertNotEquals(recoveryKey, rotatedKey)
        assertTrue(lockPrefs.verifyRecoveryKeyWithStatus(recoveryKey) is PinVerificationResult.Incorrect)
        assertEquals(PinVerificationResult.Success, lockPrefs.verifyRecoveryKeyWithStatus(rotatedKey))

        // Unrelated settings, lock mode, recovery key existence, and files remain intact.
        assertEquals(AppLockMode.BOTH, lockPrefs.lockMode.first())
        assertFalse(lockPrefs.autoClearClipboard.first())
        assertTrue(lockPrefs.hasRecoveryKey())
        assertTrue(sentinelUserFile.exists())
        assertEquals(4L, sentinelUserFile.length())
    }

    @Test
    fun `concurrent verifyPinWithStatus calls are serialized by mutex`() = runTest {
        val nowElapsed = 10_000L
        val prefsFile = File(tempFolder.root, "concurrent_pin.preferences_pb")
        val ds = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { prefsFile }
        )
        val lockPrefs = AppLockPreferences(
            dataStore = ds,
            monotonicClockMs = { nowElapsed },
            bootCountProvider = { 1 },
            wallClockMs = { 1_000_000L },
            cpuDispatcher = Dispatchers.Default
        )
        lockPrefs.setPin("2580")

        val results = (1..8).map {
            async(Dispatchers.Default) { lockPrefs.verifyPinWithStatus("0000") }
        }.awaitAll()

        val incorrectAttempts = results
            .filterIsInstance<PinVerificationResult.Incorrect>()
            .map { it.failedAttempts }
            .sorted()
        val lockedOuts = results.filterIsInstance<PinVerificationResult.LockedOut>()

        assertEquals(listOf(1, 2, 3, 4), incorrectAttempts)
        assertEquals(4, lockedOuts.size)
    }

    @Test
    fun `PBKDF2 hashing and verification dispatch onto cpuDispatcher`() = runTest {
        val dispatchCount = AtomicInteger(0)
        val trackingDispatcher = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                dispatchCount.incrementAndGet()
                block.run()
            }
        }
        val prefsFile = File(tempFolder.root, "cpu_dispatch.preferences_pb")
        val ds = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { prefsFile }
        )
        val lockPrefs = AppLockPreferences(
            dataStore = ds,
            monotonicClockMs = { 10_000L },
            bootCountProvider = { 1 },
            wallClockMs = { 10_000L },
            cpuDispatcher = trackingDispatcher
        )

        lockPrefs.setPin("4321")
        assertTrue(dispatchCount.get() >= 1)
        val afterSetPin = dispatchCount.get()

        assertEquals(PinVerificationResult.Success, lockPrefs.verifyPinWithStatus("4321"))
        assertTrue(dispatchCount.get() > afterSetPin)
        val afterVerifyPin = dispatchCount.get()

        val recoveryKey = lockPrefs.generateAndStoreRecoveryKey()
        assertTrue(dispatchCount.get() > afterVerifyPin)
        val afterGenRecovery = dispatchCount.get()

        assertEquals(PinVerificationResult.Success, lockPrefs.verifyRecoveryKeyWithStatus(recoveryKey))
        assertTrue(dispatchCount.get() > afterGenRecovery)
        val afterVerifyRecovery = dispatchCount.get()

        lockPrefs.resetPinPreservingData("8765")
        assertTrue(dispatchCount.get() > afterVerifyRecovery)
    }

    @Test
    fun `monotonic lockout ignores wall clock skew clamps tampered values and reanchors on reboot`() = runTest {
        var elapsedMs = 20_000L
        var wallMs = 1_700_000_000_000L
        var bootCount = 7
        val prefsFile = File(tempFolder.root, "monotonic_lockout.preferences_pb")
        val ds = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { prefsFile }
        )
        val lockPrefs = AppLockPreferences(
            dataStore = ds,
            monotonicClockMs = { elapsedMs },
            bootCountProvider = { bootCount },
            wallClockMs = { wallMs }
        )
        lockPrefs.setPin("2580")

        repeat(5) {
            lockPrefs.verifyPinWithStatus("0000")
        }

        // Jump wall clock forward by 10 years -> MUST still be locked out for 30s.
        wallMs += 10L * 365L * 24L * 60L * 60L * 1000L
        val afterForwardJump = lockPrefs.verifyPinWithStatus("2580")
        assertTrue(afterForwardJump is PinVerificationResult.LockedOut)
        assertEquals(30, (afterForwardJump as PinVerificationResult.LockedOut).remainingSeconds)

        // Jump wall clock backward by 20 years & advance monotonic clock by 30.001s -> MUST unlock.
        wallMs -= 20L * 365L * 24L * 60L * 60L * 1000L
        elapsedMs += 30_001L
        assertEquals(PinVerificationResult.Success, lockPrefs.verifyPinWithStatus("2580"))

        // Trigger a fresh lockout, then simulate reboot (elapsed resets, bootCount increments).
        repeat(5) {
            lockPrefs.verifyPinWithStatus("0000")
        }
        bootCount = 8
        elapsedMs = 2_000L
        val afterReboot = lockPrefs.verifyPinWithStatus("2580")
        assertTrue(afterReboot is PinVerificationResult.LockedOut)
        assertEquals(30, (afterReboot as PinVerificationResult.LockedOut).remainingSeconds)

        // After 30.001s in the new boot, lockout expires cleanly (not stuck forever).
        elapsedMs += 30_001L
        assertEquals(PinVerificationResult.Success, lockPrefs.verifyPinWithStatus("2580"))

        // Tampered far-future elapsed timestamp MUST clamp to max progressive duration (240s).
        ds.edit { editable ->
            editable[longPreferencesKey("pin_lockout_until_elapsed_ms")] = Long.MAX_VALUE
            editable[intPreferencesKey("pin_lockout_boot_count")] = bootCount
            editable[longPreferencesKey("pin_lockout_duration_ms")] = Long.MAX_VALUE
        }
        val clamped = lockPrefs.verifyPinWithStatus("2580")
        assertTrue(clamped is PinVerificationResult.LockedOut)
        assertEquals(
            (AppLockPreferences.MAX_LOCKOUT_DURATION_MS / 1000L).toInt(),
            (clamped as PinVerificationResult.LockedOut).remainingSeconds
        )
    }

    @Test
    fun `corrupted app lock DataStore fails closed instead of disabling lock`() = runTest {
        val corruptedStore = object : DataStore<Preferences> {
            override val data: Flow<Preferences> = flow {
                throw CorruptionException("corrupt protobuf")
            }

            override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
                return transform(emptyPreferences())
            }
        }
        val lockPrefs = AppLockPreferences(
            dataStore = corruptedStore,
            monotonicClockMs = { 1_000L },
            bootCountProvider = { 1 },
            wallClockMs = { 1_000L }
        )

        assertTrue(lockPrefs.isStorageCorrupted.first())
        assertEquals(AppLockMode.PIN_ONLY, lockPrefs.lockMode.first())

        val dispatcher = StandardTestDispatcher(testScheduler)
        val manager = AppLockManager(
            lockModeFlow = lockPrefs.lockMode,
            pinVerifier = { false },
            ioDispatcher = dispatcher,
            isCorruptedFlow = lockPrefs.isStorageCorrupted,
            monotonicClockMs = { 1_000L }
        )
        advanceUntilIdle()
        assertTrue(manager.isInitialized.value)
        assertTrue(manager.isCorrupted.value)
        assertTrue(manager.isLocked.value)
    }

    @Test
    fun `AppLockManager waits for all initial flows before marking initialized`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val modeFlow = MutableSharedFlow<AppLockMode>(replay = 1)
        val lockoutFlow = MutableSharedFlow<Long>(replay = 1)
        val recoveryFlow = MutableSharedFlow<Boolean>(replay = 1)
        val recoveryLockoutFlow = MutableSharedFlow<Long>(replay = 1)

        val manager = AppLockManager(
            lockModeFlow = modeFlow,
            pinVerifier = { false },
            ioDispatcher = dispatcher,
            lockoutUntilMsFlow = lockoutFlow,
            hasRecoveryKeyFlow = recoveryFlow,
            recoveryLockoutUntilMsFlow = recoveryLockoutFlow,
            monotonicClockMs = { 1_000L }
        )

        modeFlow.emit(AppLockMode.PIN_ONLY)
        advanceUntilIdle()
        assertFalse(manager.isInitialized.value)

        lockoutFlow.emit(50_000L)
        recoveryFlow.emit(true)
        advanceUntilIdle()
        assertFalse(manager.isInitialized.value)

        recoveryLockoutFlow.emit(60_000L)
        advanceUntilIdle()
        assertTrue(manager.isInitialized.value)
        assertTrue(manager.isLocked.value)
        assertEquals(50_000L, manager.lockoutUntilMs.value)
        assertTrue(manager.hasRecoveryKey.value)
        assertEquals(60_000L, manager.recoveryLockoutUntilMs.value)
    }

    @Test
    fun `enablePinWithLockMode writes atomically and clearPin wipes stale PIN keys`() = runTest {
        val prefsFile = File(tempFolder.root, "atomic_pin.preferences_pb")
        val ds = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { prefsFile }
        )
        val lockPrefs = AppLockPreferences(
            dataStore = ds,
            monotonicClockMs = { 10_000L },
            bootCountProvider = { 1 },
            wallClockMs = { 10_000L }
        )

        val mode1 = lockPrefs.enablePinWithLockMode("2580")
        assertEquals(AppLockMode.PIN_ONLY, mode1)
        assertEquals(AppLockMode.PIN_ONLY, lockPrefs.lockMode.first())
        assertTrue(lockPrefs.hasPinConfigured.first())
        assertEquals(PinVerificationResult.Success, lockPrefs.verifyPinWithStatus("2580"))

        // When fingerprint is active, disabling PIN transitions to FINGERPRINT_ONLY and clears stale PIN keys.
        lockPrefs.setLockMode(AppLockMode.BOTH)
        lockPrefs.clearPin()

        val rawPrefs = ds.data.first()
        assertEquals(AppLockMode.FINGERPRINT_ONLY, lockPrefs.lockMode.first())
        assertFalse(lockPrefs.hasPinConfigured.first())
        assertFalse(rawPrefs.contains(stringPreferencesKey("pin_hash")))
        assertFalse(rawPrefs.contains(stringPreferencesKey("pin_salt")))
        assertFalse(rawPrefs.contains(intPreferencesKey("pin_iterations")))
        assertFalse(rawPrefs.contains(intPreferencesKey("failed_pin_attempts")))
        assertFalse(rawPrefs.contains(longPreferencesKey("pin_lockout_until_elapsed_ms")))
        assertFalse(rawPrefs.contains(intPreferencesKey("pin_lockout_boot_count")))
        assertFalse(rawPrefs.contains(longPreferencesKey("pin_lockout_duration_ms")))
    }
}
