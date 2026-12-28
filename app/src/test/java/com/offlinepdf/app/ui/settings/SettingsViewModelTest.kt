package com.offlinepdf.app.ui.settings

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import com.offlinepdf.app.data.local.AppLockMode
import com.offlinepdf.app.data.local.AppLockPreferences
import com.offlinepdf.app.data.local.ThemePreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SettingsViewModelTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val mainDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `disabling fingerprint via PIN requires current PIN verification in BOTH mode`() = runTest(mainDispatcher) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val lockDs = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { File(tempFolder.root, "settings_lock.preferences_pb") }
        )
        val themeDs = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { File(tempFolder.root, "settings_theme.preferences_pb") }
        )
        val lockPrefs = AppLockPreferences(
            dataStore = lockDs,
            monotonicClockMs = { 10_000L },
            bootCountProvider = { 1 },
            wallClockMs = { 10_000L },
            cpuDispatcher = mainDispatcher
        )
        val themePrefs = ThemePreferences(themeDs)

        lockPrefs.enablePinWithLockMode("2580")
        lockPrefs.setLockMode(AppLockMode.BOTH)

        val viewModel = SettingsViewModel(lockPrefs, themePrefs, context)
        val collectJob = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.uiState.collect {}
        }
        val initialState = withTimeout(5_000L) {
            viewModel.uiState.first { it.lockMode == AppLockMode.BOTH }
        }
        assertEquals(AppLockMode.BOTH, initialState.lockMode)

        viewModel.onFingerprintDisableViaPinRequested()
        advanceUntilIdle()
        val sheet = viewModel.uiState.value.pinSheet
        assertNotNull(sheet)
        assertEquals(PinSheetFlow.VERIFY_DISABLE_FINGERPRINT, sheet?.flow)
        assertEquals(PinSheetStep.VERIFY_CURRENT, sheet?.step)

        // Wrong PIN keeps BOTH mode enabled and surfaces error.
        viewModel.submitPinSheetDigits("0000")
        val afterWrong = withTimeout(5_000L) {
            viewModel.uiState.first { it.pinSheet?.errorMessage != null }
        }
        assertEquals(AppLockMode.BOTH, lockPrefs.lockMode.first())
        val wrongMsg = afterWrong.pinSheet?.errorMessage.orEmpty()
        assertTrue("Expected incorrect PIN message, got: '$wrongMsg'", wrongMsg.contains("Incorrect"))

        // Correct PIN disables only fingerprint (transitions BOTH -> PIN_ONLY).
        viewModel.submitPinSheetDigits("2580")
        val afterCorrect = withTimeout(5_000L) {
            viewModel.uiState.first { it.pinSheet == null && it.lockMode == AppLockMode.PIN_ONLY }
        }
        assertEquals(AppLockMode.PIN_ONLY, afterCorrect.lockMode)
        assertEquals(AppLockMode.PIN_ONLY, lockPrefs.lockMode.first())
        assertNull(afterCorrect.pinSheet)

        collectJob.cancel()
    }

    @Test
    fun `onFingerprintDisableViaPinRequested is ignored in FINGERPRINT_ONLY mode`() = runTest(mainDispatcher) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val lockDs = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { File(tempFolder.root, "settings_fp_only.preferences_pb") }
        )
        val themeDs = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { File(tempFolder.root, "settings_theme_fp.preferences_pb") }
        )
        val lockPrefs = AppLockPreferences(
            dataStore = lockDs,
            monotonicClockMs = { 10_000L },
            bootCountProvider = { 1 },
            wallClockMs = { 10_000L },
            cpuDispatcher = mainDispatcher
        )
        val themePrefs = ThemePreferences(themeDs)

        lockPrefs.setLockMode(AppLockMode.FINGERPRINT_ONLY)
        val viewModel = SettingsViewModel(lockPrefs, themePrefs, context)
        val collectJob = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.uiState.collect {}
        }
        withTimeout(5_000L) {
            viewModel.uiState.first { it.lockMode == AppLockMode.FINGERPRINT_ONLY }
        }

        viewModel.onFingerprintDisableViaPinRequested()
        assertNull(viewModel.uiState.value.pinSheet)
        assertEquals(AppLockMode.FINGERPRINT_ONLY, lockPrefs.lockMode.first())

        collectJob.cancel()
    }
}
