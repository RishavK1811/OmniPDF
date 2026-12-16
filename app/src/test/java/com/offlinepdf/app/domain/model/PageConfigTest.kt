package com.offlinepdf.app.domain.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PageConfigTest {

    @Test
    fun `defaults to zero rotation and not deleted`() {
        val config = PageConfig(originalPageIndex = 0)

        assertEquals(0, config.rotationDegrees)
        assertEquals(0, config.normalizedRotationDegrees)
        assertFalse(config.isDeleted)
    }

    @Test
    fun `rotatedClockwise wraps cleanly across 360 degrees`() {
        val rotated = PageConfig(originalPageIndex = 2, rotationDegrees = 270)
            .rotatedClockwise(90)

        assertEquals(0, rotated.rotationDegrees)
        assertTrue(rotated.normalizedRotationDegrees in setOf(0, 90, 180, 270))
    }

    @Test
    fun `normalizedRotationDegrees normalizes negative and full-turn multiples`() {
        assertEquals(270, PageConfig(0, rotationDegrees = -90).normalizedRotationDegrees)
        assertEquals(0, PageConfig(0, rotationDegrees = 360).normalizedRotationDegrees)
        assertEquals(90, PageConfig(0, rotationDegrees = 450).normalizedRotationDegrees)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `rejects negative page index`() {
        PageConfig(originalPageIndex = -1)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `rejects non-90-degree rotation step`() {
        PageConfig(originalPageIndex = 0, rotationDegrees = 45)
    }
}
