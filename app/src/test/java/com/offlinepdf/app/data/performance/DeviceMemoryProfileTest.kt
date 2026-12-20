package com.offlinepdf.app.data.performance

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DeviceMemoryProfileTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `boundary RAM values map to expected tiers`() {
        val gb = 1_000_000_000L

        assertEquals(
            DeviceRamTier.LOW_4GB,
            DeviceMemoryProfile.resolveMemoryConfig(totalRamBytes = 3 * gb, isLowRamDevice = false).tier
        )
        assertEquals(
            DeviceRamTier.LOW_4GB,
            DeviceMemoryProfile.resolveMemoryConfig(totalRamBytes = 4 * gb, isLowRamDevice = false).tier
        )
        assertEquals(
            DeviceRamTier.LOW_4GB,
            DeviceMemoryProfile.resolveMemoryConfig(totalRamBytes = 4_600_000_000L, isLowRamDevice = false).tier
        )
        assertEquals(
            DeviceRamTier.MID_6GB,
            DeviceMemoryProfile.resolveMemoryConfig(totalRamBytes = 4_600_000_001L, isLowRamDevice = false).tier
        )
        assertEquals(
            DeviceRamTier.MID_6GB,
            DeviceMemoryProfile.resolveMemoryConfig(totalRamBytes = 6 * gb, isLowRamDevice = false).tier
        )
        assertEquals(
            DeviceRamTier.MID_6GB,
            DeviceMemoryProfile.resolveMemoryConfig(totalRamBytes = 6_700_000_000L, isLowRamDevice = false).tier
        )
        assertEquals(
            DeviceRamTier.HIGH_8GB_PLUS,
            DeviceMemoryProfile.resolveMemoryConfig(totalRamBytes = 6_700_000_001L, isLowRamDevice = false).tier
        )
        assertEquals(
            DeviceRamTier.HIGH_8GB_PLUS,
            DeviceMemoryProfile.resolveMemoryConfig(totalRamBytes = 8 * gb, isLowRamDevice = false).tier
        )
        assertEquals(
            DeviceRamTier.HIGH_8GB_PLUS,
            DeviceMemoryProfile.resolveMemoryConfig(totalRamBytes = 12 * gb, isLowRamDevice = false).tier
        )
    }

    @Test
    fun `isLowRamDevice overrides high RAM into LOW_4GB tier`() {
        val resolved8Gb = DeviceMemoryProfile.resolveMemoryConfig(
            totalRamBytes = 8_000_000_000L,
            isLowRamDevice = true
        )
        val resolved12Gb = DeviceMemoryProfile.resolveMemoryConfig(
            totalRamBytes = 12_000_000_000L,
            isLowRamDevice = true
        )

        assertEquals(DeviceRamTier.LOW_4GB, resolved8Gb.tier)
        assertEquals(DeviceMemoryProfile.LOW_CONFIG, resolved8Gb)
        assertEquals(DeviceRamTier.LOW_4GB, resolved12Gb.tier)
        assertEquals(DeviceMemoryProfile.LOW_CONFIG, resolved12Gb)
    }

    @Test
    fun `tier budgets are strictly monotonic and bounded`() {
        val low = DeviceMemoryProfile.LOW_CONFIG
        val mid = DeviceMemoryProfile.MID_CONFIG
        val high = DeviceMemoryProfile.HIGH_CONFIG

        assertEquals(32 * 1024, low.pageCacheBudgetKb)
        assertEquals(56 * 1024, mid.pageCacheBudgetKb)
        assertEquals(96 * 1024, high.pageCacheBudgetKb)

        assertTrue(low.pageCacheBudgetKb < mid.pageCacheBudgetKb)
        assertTrue(mid.pageCacheBudgetKb < high.pageCacheBudgetKb)

        assertTrue(low.maxBaseRenderWidthPx < mid.maxBaseRenderWidthPx)
        assertTrue(mid.maxBaseRenderWidthPx < high.maxBaseRenderWidthPx)

        assertTrue(low.thumbnailMaxWidthPx < mid.thumbnailMaxWidthPx)
        assertTrue(mid.thumbnailMaxWidthPx < high.thumbnailMaxWidthPx)

        assertTrue(low.prefetchRadius <= mid.prefetchRadius)
        assertTrue(mid.prefetchRadius < high.prefetchRadius)

        assertTrue(low.offscreenCancelDistance <= mid.offscreenCancelDistance)
        assertTrue(mid.offscreenCancelDistance < high.offscreenCancelDistance)

        assertTrue(low.sessionCacheMaxBytes < mid.sessionCacheMaxBytes)
        assertTrue(mid.sessionCacheMaxBytes < high.sessionCacheMaxBytes)

        assertTrue(low.sessionCacheMaxEntries <= mid.sessionCacheMaxEntries)
        assertTrue(mid.sessionCacheMaxEntries <= high.sessionCacheMaxEntries)

        assertTrue(low.maxZoomTileDimensionPx < mid.maxZoomTileDimensionPx)
        assertTrue(mid.maxZoomTileDimensionPx < high.maxZoomTileDimensionPx)

        listOf(low, mid, high).forEach { cfg ->
            assertTrue(cfg.pageCacheBudgetKb in (16 * 1024)..(128 * 1024))
            assertTrue(cfg.maxBaseRenderWidthPx in 720..1600)
            assertTrue(cfg.thumbnailMaxWidthPx in 160..512)
            assertTrue(cfg.prefetchRadius in 1..3)
            assertTrue(cfg.offscreenCancelDistance >= cfg.prefetchRadius)
            assertTrue(cfg.sessionCacheMaxEntries in 1..2)
            assertTrue(cfg.sessionCacheMaxBytes in (16L * 1024 * 1024)..(160L * 1024 * 1024))
            assertTrue(cfg.maxZoomTileDimensionPx in 1024..2400)
        }
    }

    @Test
    fun `pdfBox setupMixed budget scales by tier and configures scratch directory`() {
        val scratchDir = File(tempFolder.root, "work_temp/pdfbox_scratch")
        val lowBudget = DeviceMemoryProfile.pdfBoxRamBudgetBytes(DeviceRamTier.LOW_4GB)
        val midBudget = DeviceMemoryProfile.pdfBoxRamBudgetBytes(DeviceRamTier.MID_6GB)
        val highBudget = DeviceMemoryProfile.pdfBoxRamBudgetBytes(DeviceRamTier.HIGH_8GB_PLUS)

        assertEquals(16L * 1024 * 1024, lowBudget)
        assertEquals(24L * 1024 * 1024, midBudget)
        assertEquals(40L * 1024 * 1024, highBudget)
        assertTrue(lowBudget < midBudget)
        assertTrue(midBudget < highBudget)

        val lowSetting = DeviceMemoryProfile.createPdfBoxMemorySetting(
            tier = DeviceRamTier.LOW_4GB,
            scratchDir = scratchDir
        )
        val midSetting = DeviceMemoryProfile.createPdfBoxMemorySetting(
            tier = DeviceRamTier.MID_6GB,
            scratchDir = scratchDir
        )
        val highSetting = DeviceMemoryProfile.createPdfBoxMemorySetting(
            tier = DeviceRamTier.HIGH_8GB_PLUS,
            scratchDir = scratchDir
        )
        val secondHighSetting = DeviceMemoryProfile.createPdfBoxMemorySetting(
            tier = DeviceRamTier.HIGH_8GB_PLUS,
            scratchDir = scratchDir
        )

        assertTrue(scratchDir.exists() && scratchDir.isDirectory)
        assertEquals(lowBudget, lowSetting.maxMainMemoryBytes)
        assertEquals(midBudget, midSetting.maxMainMemoryBytes)
        assertEquals(highBudget, highSetting.maxMainMemoryBytes)
        assertEquals(scratchDir, lowSetting.tempDir)
        assertEquals(scratchDir, midSetting.tempDir)
        assertEquals(scratchDir, highSetting.tempDir)
        assertTrue(lowSetting.useTempFile())
        assertTrue(midSetting.useMainMemory())
        assertNotSame(highSetting, secondHighSetting)
    }
}
