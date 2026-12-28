package com.offlinepdf.app.data.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppLockSessionControllerTest {

    @Test
    fun `backgrounding re-locks immediately when App Lock is enabled`() {
        val controller = AppLockSessionController(initialLocked = false)
        assertFalse(controller.isLocked.value)
        assertEquals(0L, controller.lockCycleId.value)

        controller.onBackground(isLockEnabled = true, isChangingConfigurations = false)

        assertTrue(controller.isLocked.value)
        assertEquals(1L, controller.lockCycleId.value)

        // Unlock and background again -> bumps lockCycleId for a fresh biometric prompt cycle.
        controller.unlock()
        assertFalse(controller.isLocked.value)
        controller.onBackground(isLockEnabled = true, isChangingConfigurations = false)
        assertTrue(controller.isLocked.value)
        assertEquals(2L, controller.lockCycleId.value)
    }

    @Test
    fun `configuration change does not re-lock an unlocked session`() {
        val controller = AppLockSessionController(initialLocked = false)

        controller.onBackground(isLockEnabled = true, isChangingConfigurations = true)

        assertFalse(controller.isLocked.value)
        assertEquals(0L, controller.lockCycleId.value)
    }

    @Test
    fun `suppressNextBackgroundLock skips re-lock once and resets automatically`() {
        var nowMs = 1_000L
        val controller = AppLockSessionController(initialLocked = false, clockMs = { nowMs })

        // Suppress for an internal file picker.
        controller.suppressNextBackgroundLock()
        nowMs += 5_000L
        controller.onBackground(isLockEnabled = true, isChangingConfigurations = false)
        assertFalse(controller.isLocked.value)

        // Returning clears suppression; subsequent Home/background press MUST re-lock immediately.
        controller.onForeground()
        controller.onBackground(isLockEnabled = true, isChangingConfigurations = false)
        assertTrue(controller.isLocked.value)
        assertEquals(1L, controller.lockCycleId.value)
    }

    @Test
    fun `expired suppression does not bypass background re-lock`() {
        var nowMs = 10_000L
        val controller = AppLockSessionController(initialLocked = false, clockMs = { nowMs })

        assertEquals(15_000L, AppLockSessionController.DEFAULT_SUPPRESS_EXPIRY_MS)
        controller.suppressNextBackgroundLock()
        nowMs += 15_001L

        controller.onBackground(isLockEnabled = true, isChangingConfigurations = false)
        assertTrue(controller.isLocked.value)
    }

    @Test
    fun `double onBackground 700ms apart does not consume suppression twice`() {
        var nowMs = 1_000L
        val controller = AppLockSessionController(initialLocked = false, clockMs = { nowMs })

        controller.suppressNextBackgroundLock()
        nowMs += 100L
        controller.onBackground(isLockEnabled = true, isChangingConfigurations = false)
        assertFalse(controller.isLocked.value)

        // ProcessLifecycleOwner.onStop() arrives ~700ms after MainActivity.onStop().
        nowMs += 700L
        controller.onBackground(isLockEnabled = true, isChangingConfigurations = false)
        assertFalse(controller.isLocked.value)

        // Returning to foreground resets inBackground; next stop MUST lock immediately.
        controller.onForeground()
        controller.onBackground(isLockEnabled = true, isChangingConfigurations = false)
        assertTrue(controller.isLocked.value)
        assertEquals(1L, controller.lockCycleId.value)
    }

    @Test
    fun `clearSuppression disarms pending suppression immediately`() {
        var nowMs = 5_000L
        val controller = AppLockSessionController(initialLocked = false, clockMs = { nowMs })

        controller.suppressNextBackgroundLock()
        controller.clearSuppression()

        nowMs += 500L
        controller.onBackground(isLockEnabled = true, isChangingConfigurations = false)
        assertTrue(controller.isLocked.value)
        assertEquals(1L, controller.lockCycleId.value)
    }

    @Test
    fun `double onBackground without suppression bumps lockCycleId only once`() {
        val controller = AppLockSessionController(initialLocked = false)

        controller.onBackground(isLockEnabled = true, isChangingConfigurations = false)
        controller.onBackground(isLockEnabled = true, isChangingConfigurations = false)

        assertTrue(controller.isLocked.value)
        assertEquals(1L, controller.lockCycleId.value)
    }

    @Test
    fun `backgrounding never locks when App Lock is disabled`() {
        val controller = AppLockSessionController(initialLocked = false)

        controller.onBackground(isLockEnabled = false, isChangingConfigurations = false)

        assertFalse(controller.isLocked.value)
        assertEquals(0L, controller.lockCycleId.value)
    }
}
