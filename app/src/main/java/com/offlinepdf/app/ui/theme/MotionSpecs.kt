package com.offlinepdf.app.ui.theme

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.spring

/**
 * Crisp, restrained animation specs shared across navigation, overlays, and list items.
 */
object MotionSpecs {
    const val FastDuration = 160
    const val StandardDuration = 220

    val CrispEasing: Easing = FastOutSlowInEasing
    val EmphasizedDecelerate: Easing = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1.0f)

    val SnappySpring: SpringSpec<Float> = spring(
        dampingRatio = 1.0f,
        stiffness = 620f
    )

    val PressScaleSpring: SpringSpec<Float> = spring(
        dampingRatio = 1.0f,
        stiffness = 780f
    )

    fun <T> snappySpring(): SpringSpec<T> = spring(
        dampingRatio = 1.0f,
        stiffness = 620f
    )
}
