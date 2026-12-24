package com.offlinepdf.app.ui.theme

import androidx.compose.animation.core.SnapSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.TweenSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OmniMotionTest {

    @Test
    fun `shared springs are strictly no-bounce with expected stiffness`() {
        assertEquals(Spring.DampingRatioNoBouncy, OmniMotion.PrimarySpring.dampingRatio, 1e-6f)
        assertEquals(1.0f, OmniMotion.PrimarySpring.dampingRatio, 1e-6f)
        assertEquals(420f, OmniMotion.PrimarySpring.stiffness, 1e-6f)

        assertEquals(Spring.DampingRatioNoBouncy, OmniMotion.GentleSpring.dampingRatio, 1e-6f)
        assertEquals(1.0f, OmniMotion.GentleSpring.dampingRatio, 1e-6f)
        assertEquals(340f, OmniMotion.GentleSpring.stiffness, 1e-6f)
    }

    @Test
    fun `shared tween constants and press and nav ratios match calm zero-jitter budget`() {
        assertEquals(180, OmniMotion.CalmFadeTween.durationMillis)
        assertEquals(240, OmniMotion.NavGlideTween.durationMillis)
        assertEquals(0.97f, OmniMotion.PRESS_SCALE_TARGET, 1e-6f)
        assertTrue(OmniMotion.NAV_SLIDE_FRACTION in 0.10f..0.12f)
    }

    @Test
    fun `default motion policy enables press scale and preserves base durations`() {
        val policy = MotionPolicy(isLowRamDevice = false, animatorDurationScale = 1f)
        assertFalse(policy.isReducedMotion)
        assertTrue(policy.enablePressScale)
        assertEquals(180, policy.effectiveDurationMs(180))
        assertEquals(240, policy.effectiveDurationMs(240))
        assertTrue(policy.primarySpring() is SpringSpec)
        assertTrue(policy.gentleSpring() is SpringSpec)
        assertTrue(policy.calmFadeSpec() is TweenSpec)
        assertTrue(policy.navGlideFloatSpec() is TweenSpec)
    }

    @Test
    fun `low-RAM policy disables press scale and shortens tween durations`() {
        val policy = MotionPolicy(isLowRamDevice = true, animatorDurationScale = 1f)
        assertFalse(policy.isReducedMotion)
        assertFalse(policy.enablePressScale)
        assertTrue(policy.effectiveDurationMs(180) < 180)
        assertEquals(135, policy.effectiveDurationMs(180))
        assertEquals(180, policy.effectiveDurationMs(240))
        assertTrue(policy.primarySpring() is SpringSpec)
    }

    @Test
    fun `reduced-motion policy snaps immediately and disables press scale`() {
        val zeroScale = MotionPolicy(isLowRamDevice = false, animatorDurationScale = 0f)
        assertTrue(zeroScale.isReducedMotion)
        assertFalse(zeroScale.enablePressScale)
        assertEquals(0, zeroScale.effectiveDurationMs(180))
        assertEquals(0, zeroScale.effectiveDurationMs(240))
        assertTrue(zeroScale.primarySpring() is SnapSpec)
        assertTrue(zeroScale.gentleSpring() is SnapSpec)
        assertTrue(zeroScale.calmFadeSpec() is SnapSpec)
        assertTrue(zeroScale.navGlideFloatSpec() is SnapSpec)
        assertTrue(zeroScale.navGlideIntOffsetSpec() is SnapSpec)

        val nanScale = MotionPolicy(isLowRamDevice = false, animatorDurationScale = Float.NaN)
        assertTrue(nanScale.isReducedMotion)
        assertFalse(nanScale.enablePressScale)
    }
}
