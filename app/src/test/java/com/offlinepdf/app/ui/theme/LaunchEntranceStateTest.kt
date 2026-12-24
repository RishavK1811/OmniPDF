package com.offlinepdf.app.ui.theme

import androidx.compose.animation.core.SnapSpec
import androidx.compose.animation.core.TweenSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LaunchEntranceStateTest {

    @Test
    fun `home entrance triggers strictly once per cold start and does not replay`() {
        val controller = LaunchEntranceController()
        val defaultPolicy = MotionPolicy(isLowRamDevice = false, animatorDurationScale = 1f)

        assertFalse(controller.hasConsumedHomeEntrance())

        val first = controller.consumeHomeEntrance(defaultPolicy)
        assertTrue(first.shouldAnimate)
        assertEquals(240, first.durationMs)
        assertEquals(0f, first.initialAlpha, 1e-6f)
        assertEquals(0.97f, first.initialScale, 1e-6f)
        assertEquals(12f, first.initialTranslationYDp, 1e-6f)
        assertTrue(controller.hasConsumedHomeEntrance())

        // Simulating config change, dark-mode toggle, or returning from PDF Viewer.
        val second = controller.consumeHomeEntrance(defaultPolicy)
        assertFalse(second.shouldAnimate)
        assertEquals(0, second.durationMs)
        assertEquals(1f, second.initialAlpha, 1e-6f)
        assertEquals(1f, second.initialScale, 1e-6f)
        assertEquals(0f, second.initialTranslationYDp, 1e-6f)
        assertEquals(HomeEntrancePlan.Immediate, second)
    }

    @Test
    fun `low-RAM policy uses crisp 160ms fade-only entrance without scale or translation`() {
        val controller = LaunchEntranceController()
        val lowRamPolicy = MotionPolicy(isLowRamDevice = true, animatorDurationScale = 1f)

        val plan = controller.consumeHomeEntrance(lowRamPolicy)
        assertTrue(plan.shouldAnimate)
        assertEquals(160, plan.durationMs)
        assertEquals(0f, plan.initialAlpha, 1e-6f)
        assertEquals(1f, plan.initialScale, 1e-6f)
        assertEquals(0f, plan.initialTranslationYDp, 1e-6f)

        // Still one-shot on subsequent calls.
        assertEquals(HomeEntrancePlan.Immediate, controller.consumeHomeEntrance(lowRamPolicy))
    }

    @Test
    fun `reduced-motion policy snaps immediately to final state and consumes flag`() {
        val controller = LaunchEntranceController()
        val reducedPolicy = MotionPolicy(isLowRamDevice = false, animatorDurationScale = 0f)

        val plan = controller.consumeHomeEntrance(reducedPolicy)
        assertFalse(plan.shouldAnimate)
        assertEquals(0, plan.durationMs)
        assertEquals(1f, plan.initialAlpha, 1e-6f)
        assertEquals(1f, plan.initialScale, 1e-6f)
        assertEquals(0f, plan.initialTranslationYDp, 1e-6f)
        assertTrue(controller.hasConsumedHomeEntrance())

        // Even if the user later turns animations back on, it must not replay mid-session.
        val laterEnabled = MotionPolicy(isLowRamDevice = false, animatorDurationScale = 1f)
        assertEquals(HomeEntrancePlan.Immediate, controller.consumeHomeEntrance(laterEnabled))
    }

    @Test
    fun `viewer and page reveal specs honor default, low-RAM, and reduced-motion policies`() {
        val defaultPolicy = MotionPolicy(isLowRamDevice = false, animatorDurationScale = 1f)
        val lowRamPolicy = MotionPolicy(isLowRamDevice = true, animatorDurationScale = 1f)
        val reducedPolicy = MotionPolicy(isLowRamDevice = false, animatorDurationScale = 0f)

        assertEquals(0.96f, OmniMotion.VIEWER_REVEAL_INITIAL_SCALE, 1e-6f)
        assertEquals(220, OmniMotion.ViewerRevealTween.durationMillis)
        assertEquals(160, OmniMotion.PageRevealTween.durationMillis)

        assertTrue(defaultPolicy.viewerRevealFloatSpec() is TweenSpec)
        assertTrue(defaultPolicy.pageRevealFadeSpec() is TweenSpec)

        val lowRamViewer = lowRamPolicy.viewerRevealFloatSpec() as TweenSpec
        val lowRamPage = lowRamPolicy.pageRevealFadeSpec() as TweenSpec
        assertEquals(165, lowRamViewer.durationMillis)
        assertEquals(120, lowRamPage.durationMillis)

        assertTrue(reducedPolicy.viewerRevealFloatSpec() is SnapSpec)
        assertTrue(reducedPolicy.pageRevealFadeSpec() is SnapSpec)
    }
}
