package com.offlinepdf.app.data.security

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Pure-JVM session lock controller providing zero-delay background re-locking,
 * single-shot internal picker suppression with automatic expiry, and monotonic
 * [lockCycleId] tracking so biometric prompts auto-trigger strictly once per lock cycle.
 */
class AppLockSessionController(
    initialLocked: Boolean = true,
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    private val _isLocked = MutableStateFlow(initialLocked)
    val isLocked: StateFlow<Boolean> = _isLocked.asStateFlow()

    private val _lockCycleId = MutableStateFlow(if (initialLocked) 1L else 0L)
    val lockCycleId: StateFlow<Long> = _lockCycleId.asStateFlow()

    @Volatile
    private var suppressUntilMs: Long = 0L

    /**
     * Suppresses the next background lock transition once (for SAF pickers, Camera, Share, Print).
     * Automatically expires after [expiryMs] and clears on the next foreground return.
     */
    fun suppressNextBackgroundLock(expiryMs: Long = DEFAULT_SUPPRESS_EXPIRY_MS) {
        val safeExpiry = expiryMs.coerceAtLeast(0L)
        suppressUntilMs = if (safeExpiry == 0L) 0L else clockMs() + safeExpiry
    }

    /**
     * Clears any pending picker suppression whenever the activity returns to the foreground.
     */
    fun onForeground() {
        suppressUntilMs = 0L
    }

    /**
     * Immediately locks when leaving the app if [isLockEnabled] is true, this is not a
     * configuration change, and no active picker suppression is pending.
     */
    fun onBackground(
        isLockEnabled: Boolean,
        isChangingConfigurations: Boolean = false
    ) {
        if (!isLockEnabled) {
            suppressUntilMs = 0L
            _isLocked.value = false
            return
        }
        if (isChangingConfigurations) {
            return
        }

        val until = suppressUntilMs
        if (until > 0L) {
            suppressUntilMs = 0L
            if (clockMs() < until) {
                return
            }
        }

        lockNow()
    }

    /**
     * Unlocks the current session cleanly.
     */
    fun unlock() {
        _isLocked.value = false
    }

    /**
     * Locks immediately and bumps [lockCycleId] so UI knows a fresh lock cycle began.
     */
    fun lockNow() {
        val wasLocked = _isLocked.value
        _isLocked.value = true
        if (!wasLocked) {
            _lockCycleId.value = _lockCycleId.value + 1L
        }
    }

    /**
     * Synchronizes lock state for initialization or lock-mode disablement.
     */
    fun setInitialLocked(locked: Boolean) {
        if (locked) {
            lockNow()
        } else {
            _isLocked.value = false
        }
    }

    companion object {
        const val DEFAULT_SUPPRESS_EXPIRY_MS: Long = 2L * 60L * 1000L // 2 minutes
    }
}
