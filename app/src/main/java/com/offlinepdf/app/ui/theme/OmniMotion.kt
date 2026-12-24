package com.offlinepdf.app.ui.theme

import android.app.ActivityManager
import android.content.Context
import android.provider.Settings
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.TweenSpec
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset

/**
 * Runtime motion policy resolved once from device RAM tier and system animator scale.
 */
@Immutable
data class MotionPolicy(
    val isLowRamDevice: Boolean = false,
    val animatorDurationScale: Float = 1f
) {
    /** True when the user enabled reduced motion (`ANIMATOR_DURATION_SCALE == 0`). */
    val isReducedMotion: Boolean
        get() = !animatorDurationScale.isFinite() || animatorDurationScale <= 0f

    /** True only when press-scale feedback is appropriate (not low-RAM, not reduced motion). */
    val enablePressScale: Boolean
        get() = !isLowRamDevice && !isReducedMotion

    /** Scales tween duration down slightly on low-RAM devices and collapses to 0 when reduced. */
    fun effectiveDurationMs(baseDurationMs: Int): Int = when {
        isReducedMotion -> 0
        baseDurationMs <= 0 -> 0
        isLowRamDevice -> (baseDurationMs * OmniMotion.LOW_RAM_DURATION_SCALE)
            .toInt()
            .coerceAtLeast(1)
        else -> baseDurationMs
    }

    fun primarySpring(): FiniteAnimationSpec<Float> =
        if (isReducedMotion) snap() else OmniMotion.PrimarySpring

    fun gentleSpring(): FiniteAnimationSpec<Float> =
        if (isReducedMotion) snap() else OmniMotion.GentleSpring

    fun calmFadeSpec(): FiniteAnimationSpec<Float> = when {
        isReducedMotion -> snap()
        !isLowRamDevice -> OmniMotion.CalmFadeTween
        else -> tween(
            durationMillis = effectiveDurationMs(OmniMotion.CALM_FADE_DURATION_MS),
            easing = FastOutSlowInEasing
        )
    }

    fun navGlideFloatSpec(): FiniteAnimationSpec<Float> = when {
        isReducedMotion -> snap()
        !isLowRamDevice -> OmniMotion.NavGlideTween
        else -> tween(
            durationMillis = effectiveDurationMs(OmniMotion.NAV_GLIDE_DURATION_MS),
            easing = OmniMotion.NavGlideEasing
        )
    }

    fun navGlideIntOffsetSpec(): FiniteAnimationSpec<IntOffset> = when {
        isReducedMotion -> snap()
        else -> tween(
            durationMillis = effectiveDurationMs(OmniMotion.NAV_GLIDE_DURATION_MS),
            easing = OmniMotion.NavGlideEasing
        )
    }

    fun viewerRevealFloatSpec(): FiniteAnimationSpec<Float> = when {
        isReducedMotion -> snap()
        !isLowRamDevice -> OmniMotion.ViewerRevealTween
        else -> tween(
            durationMillis = effectiveDurationMs(OmniMotion.VIEWER_REVEAL_DURATION_MS),
            easing = OmniMotion.NavGlideEasing
        )
    }

    fun pageRevealFadeSpec(): FiniteAnimationSpec<Float> = when {
        isReducedMotion -> snap()
        !isLowRamDevice -> OmniMotion.PageRevealTween
        else -> tween(
            durationMillis = effectiveDurationMs(OmniMotion.PAGE_REVEAL_DURATION_MS),
            easing = FastOutSlowInEasing
        )
    }
}

/**
 * Shared zero-overhead, no-bounce motion configuration for OmniPDF (v2.3.0).
 *
 * All specs are pre-allocated constants (zero per-frame allocations), critically damped
 * (`dampingRatio = 1.0f`) to avoid overshoot/bounce, and automatically honor low-RAM and
 * reduced-motion system flags.
 */
object OmniMotion {
    const val NO_BOUNCE_DAMPING: Float = Spring.DampingRatioNoBouncy
    const val PRIMARY_STIFFNESS: Float = 420f
    const val GENTLE_STIFFNESS: Float = 340f
    const val CALM_FADE_DURATION_MS: Int = 180
    const val NAV_GLIDE_DURATION_MS: Int = 240
    const val VIEWER_REVEAL_DURATION_MS: Int = 220
    const val PAGE_REVEAL_DURATION_MS: Int = 160
    const val LOW_RAM_DURATION_SCALE: Float = 0.75f
    const val PRESS_SCALE_TARGET: Float = 0.97f
    const val NAV_SLIDE_FRACTION: Float = 0.11f
    const val VIEWER_REVEAL_INITIAL_SCALE: Float = 0.96f

    val NavGlideEasing: Easing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)

    /** Primary no-bounce spring for immediate touch response and toolbars. */
    val PrimarySpring: SpringSpec<Float> = spring(
        dampingRatio = NO_BOUNCE_DAMPING,
        stiffness = PRIMARY_STIFFNESS
    )

    /** Gentle no-bounce spring for double-tap zoom, bounds settle, and sheets. */
    val GentleSpring: SpringSpec<Float> = spring(
        dampingRatio = NO_BOUNCE_DAMPING,
        stiffness = GENTLE_STIFFNESS
    )

    /** Fast calm fade for subtle chrome and tab crossfades. */
    val CalmFadeTween: TweenSpec<Float> = tween(
        durationMillis = CALM_FADE_DURATION_MS,
        easing = FastOutSlowInEasing
    )

    /** Subtle iOS-like ease-out curve for screen navigation glides. */
    val NavGlideTween: TweenSpec<Float> = tween(
        durationMillis = NAV_GLIDE_DURATION_MS,
        easing = NavGlideEasing
    )

    /** Crisp scale-fade glide for opening the PDF viewer. */
    val ViewerRevealTween: TweenSpec<Float> = tween(
        durationMillis = VIEWER_REVEAL_DURATION_MS,
        easing = NavGlideEasing
    )

    /** Calm crossfade when a rendered PDF page first becomes ready. */
    val PageRevealTween: TweenSpec<Float> = tween(
        durationMillis = PAGE_REVEAL_DURATION_MS,
        easing = FastOutSlowInEasing
    )

    val DefaultPolicy: MotionPolicy = MotionPolicy()

    /**
     * Resolves the runtime [MotionPolicy] from [ActivityManager.isLowRamDevice] and
     * [Settings.Global.ANIMATOR_DURATION_SCALE]. Requires no permissions.
     */
    fun resolvePolicy(context: Context): MotionPolicy {
        val isLowRam = runCatching {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            am?.isLowRamDevice == true
        }.getOrDefault(false)

        val animatorScale = runCatching {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f
            )
        }.getOrDefault(1f)

        return MotionPolicy(
            isLowRamDevice = isLowRam,
            animatorDurationScale = animatorScale
        )
    }
}

/**
 * Remembers and caches [OmniMotion.resolvePolicy] once per [Context] so compositions
 * perform zero per-frame system lookups.
 */
@Composable
fun rememberOmniMotionPolicy(): MotionPolicy {
    val context = LocalContext.current
    return remember(context) {
        OmniMotion.resolvePolicy(context.applicationContext ?: context)
    }
}
