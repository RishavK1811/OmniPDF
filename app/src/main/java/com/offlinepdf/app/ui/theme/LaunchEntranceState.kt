package com.offlinepdf.app.ui.theme

import androidx.compose.runtime.Immutable
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Resolved parameters for the one-shot Home entrance animation.
 */
@Immutable
data class HomeEntrancePlan(
    val shouldAnimate: Boolean,
    val durationMs: Int,
    val initialAlpha: Float,
    val initialScale: Float,
    val initialTranslationYDp: Float
) {
    companion object {
        val Immediate = HomeEntrancePlan(
            shouldAnimate = false,
            durationMs = 0,
            initialAlpha = 1f,
            initialScale = 1f,
            initialTranslationYDp = 0f
        )
    }
}

/**
 * Lightweight process-scoped gate guaranteeing the Home entrance animation plays strictly once
 * per cold app start — never re-triggering on configuration change, dark-mode toggle, tab switch,
 * or returning from the PDF Viewer.
 */
class LaunchEntranceController {
    private val homeEntranceConsumed = AtomicBoolean(false)

    /**
     * Consumes the one-shot cold-start Home entrance flag and returns the resolved
     * [HomeEntrancePlan] for [policy]. Subsequent calls always return [HomeEntrancePlan.Immediate].
     */
    fun consumeHomeEntrance(policy: MotionPolicy): HomeEntrancePlan {
        if (!homeEntranceConsumed.compareAndSet(false, true)) {
            return HomeEntrancePlan.Immediate
        }
        return resolveHomeEntrancePlan(policy)
    }

    /** Returns `true` if the cold-start Home entrance has already been consumed. */
    fun hasConsumedHomeEntrance(): Boolean = homeEntranceConsumed.get()

    companion object {
        const val DEFAULT_HOME_DURATION_MS: Int = 240
        const val LOW_RAM_HOME_DURATION_MS: Int = 160
        const val DEFAULT_INITIAL_ALPHA: Float = 0f
        const val DEFAULT_INITIAL_SCALE: Float = 0.97f
        const val DEFAULT_INITIAL_TRANSLATION_Y_DP: Float = 12f

        /** Shared process-scoped instance used by the live app. */
        val ProcessShared: LaunchEntranceController = LaunchEntranceController()

        /**
         * Pure resolver mapping [MotionPolicy] to the appropriate [HomeEntrancePlan].
         */
        fun resolveHomeEntrancePlan(policy: MotionPolicy): HomeEntrancePlan = when {
            policy.isReducedMotion -> HomeEntrancePlan.Immediate
            policy.isLowRamDevice -> HomeEntrancePlan(
                shouldAnimate = true,
                durationMs = LOW_RAM_HOME_DURATION_MS,
                initialAlpha = DEFAULT_INITIAL_ALPHA,
                initialScale = 1f,
                initialTranslationYDp = 0f
            )
            else -> HomeEntrancePlan(
                shouldAnimate = true,
                durationMs = DEFAULT_HOME_DURATION_MS,
                initialAlpha = DEFAULT_INITIAL_ALPHA,
                initialScale = DEFAULT_INITIAL_SCALE,
                initialTranslationYDp = DEFAULT_INITIAL_TRANSLATION_Y_DP
            )
        }
    }
}
