package com.offlinepdf.app.data.security

import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Pure-JVM session lock controller providing zero-delay background re-locking,
 * single-shot internal picker suppression with monotonic expiry, deduplicated
 * background transitions, and monotonic [lockCycleId] tracking so biometric
 * prompts auto-trigger strictly once per lock cycle.
 */
class AppLockSessionController(
    initialLocked: Boolean = true,
    private val clockMs: () -> Long = SystemClock::elapsedRealtime
) {
    private val _isLocked = MutableStateFlow(initialLocked)
    val isLocked: StateFlow<Boolean> = _isLocked.asStateFlow()

    private val _lockCycleId = MutableStateFlow(if (initialLocked) 1L else 0L)
    val lockCycleId: StateFlow<Long> = _lockCycleId.asStateFlow()

    @Volatile
    private var suppressUntilMs: Long = 0L

    @Volatile
    private var inBackground: Boolean = false

    /**
     * Suppresses the next background lock transition once (for SAF pickers, Camera, Share, Print).
     * Automatically expires after [expiryMs] and clears on the next foreground return.
     */
    fun suppressNextBackgroundLock(expiryMs: Long = DEFAULT_SUPPRESS_EXPIRY_MS) {
        val safeExpiry = expiryMs.coerceAtLeast(0L)
        if (safeExpiry == 0L) {
            suppressUntilMs = 0L
            return
        }
        val now = clockMs()
        suppressUntilMs = if (now > Long.MAX_VALUE - safeExpiry) Long.MAX_VALUE else now + safeExpiry
    }

    /**
     * Immediately disarms any pending picker suppression.
     */
    fun clearSuppression() {
        suppressUntilMs = 0L
    }

    /**
     * Clears any pending picker suppression and resets background tracking on foreground return.
     */
    fun onForeground() {
        suppressUntilMs = 0L
        inBackground = false
    }

    /**
     * Immediately locks when leaving the app if [isLockEnabled] is true, this is not a
     * configuration change, this is the first stop in the current background cycle, and
     * no active picker suppression is pending.
     */
    fun onBackground(
        isLockEnabled: Boolean,
        isChangingConfigurations: Boolean = false
    ) {
        if (!isLockEnabled) {
            suppressUntilMs = 0L
            inBackground = false
            _isLocked.value = false
            return
        }
        if (isChangingConfigurations) {
            return
        }
        if (inBackground) {
            return
        }
        inBackground = true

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
        inBackground = false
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
        const val DEFAULT_SUPPRESS_EXPIRY_MS: Long = 15_000L // 15 seconds
    }
}
