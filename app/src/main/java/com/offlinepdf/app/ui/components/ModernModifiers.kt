package com.offlinepdf.app.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import com.offlinepdf.app.ui.theme.OmniMotion
import com.offlinepdf.app.ui.theme.rememberOmniMotionPolicy

/**
 * Lightweight GPU-only press-scale modifier (`1.0f -> 0.97f` inside `graphicsLayer`).
 * Automatically becomes a no-op on low-RAM devices or when reduced motion is enabled.
 */
fun Modifier.subtlePressScale(
    interactionSource: MutableInteractionSource,
    enabled: Boolean = true,
    pressedScale: Float = OmniMotion.PRESS_SCALE_TARGET
): Modifier = composed {
    val motionPolicy = rememberOmniMotionPolicy()
    if (!motionPolicy.enablePressScale) {
        return@composed this
    }
    val isPressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (enabled && isPressed) pressedScale else 1f,
        animationSpec = motionPolicy.primarySpring(),
        label = "subtle_press_scale"
    )
    this.graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

/**
 * Tactile no-bounce press scale + subtle haptic feedback that cooperates with scroll containers.
 * Skips scale animation automatically on low-RAM devices or when reduced motion is enabled.
 */
fun Modifier.bounceClick(
    enabled: Boolean = true,
    pressedScale: Float = OmniMotion.PRESS_SCALE_TARGET,
    onClick: () -> Unit
): Modifier = composed {
    val interactionSource = remember { MutableInteractionSource() }
    val haptic = LocalHapticFeedback.current

    this
        .subtlePressScale(
            interactionSource = interactionSource,
            enabled = enabled,
            pressedScale = pressedScale
        )
        .clickable(
            interactionSource = interactionSource,
            indication = null,
            enabled = enabled
        ) {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            onClick()
        }
}
