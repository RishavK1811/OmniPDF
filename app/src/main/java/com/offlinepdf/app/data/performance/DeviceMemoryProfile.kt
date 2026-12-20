package com.offlinepdf.app.data.performance

import android.app.ActivityManager
import android.content.Context
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import java.io.File

enum class DeviceRamTier {
    LOW_4GB,
    MID_6GB,
    HIGH_8GB_PLUS
}

data class MemoryTuningConfig(
    val tier: DeviceRamTier,
    val pageCacheBudgetKb: Int,
    val maxBaseRenderWidthPx: Int,
    val thumbnailMaxWidthPx: Int,
    val prefetchRadius: Int,
    val offscreenCancelDistance: Int,
    val sessionCacheMaxBytes: Long,
    val sessionCacheMaxEntries: Int,
    val maxZoomTileDimensionPx: Int
)

/**
 * Pure runtime RAM-tier detector and tuning table for 4GB, 6GB, and 8GB+ Android devices.
 *
 * Uses [ActivityManager.MemoryInfo.totalMem] and [ActivityManager.isLowRamDevice] strictly
 * offline with zero permissions. Falls back safely to [DeviceRamTier.MID_6GB] if system
 * memory info is unavailable.
 */
object DeviceMemoryProfile {

    const val LOW_RAM_THRESHOLD_BYTES = 4_600_000_000L
    const val MID_RAM_THRESHOLD_BYTES = 6_700_000_000L
    const val PDFBOX_LOW_RAM_BYTES = 16L * 1024L * 1024L
    const val PDFBOX_MID_RAM_BYTES = 24L * 1024L * 1024L
    const val PDFBOX_HIGH_RAM_BYTES = 40L * 1024L * 1024L
    const val PDFBOX_SCRATCH_DIR = "pdfbox_scratch"

    val LOW_CONFIG = MemoryTuningConfig(
        tier = DeviceRamTier.LOW_4GB,
        pageCacheBudgetKb = 32 * 1024,
        maxBaseRenderWidthPx = 1080,
        thumbnailMaxWidthPx = 280,
        prefetchRadius = 1,
        offscreenCancelDistance = 2,
        sessionCacheMaxBytes = 40L * 1024L * 1024L,
        sessionCacheMaxEntries = 1,
        maxZoomTileDimensionPx = 1536
    )

    val MID_CONFIG = MemoryTuningConfig(
        tier = DeviceRamTier.MID_6GB,
        pageCacheBudgetKb = 56 * 1024,
        maxBaseRenderWidthPx = 1280,
        thumbnailMaxWidthPx = 340,
        prefetchRadius = 1,
        offscreenCancelDistance = 2,
        sessionCacheMaxBytes = 80L * 1024L * 1024L,
        sessionCacheMaxEntries = 2,
        maxZoomTileDimensionPx = 1920
    )

    val HIGH_CONFIG = MemoryTuningConfig(
        tier = DeviceRamTier.HIGH_8GB_PLUS,
        pageCacheBudgetKb = 96 * 1024,
        maxBaseRenderWidthPx = 1440,
        thumbnailMaxWidthPx = 400,
        prefetchRadius = 2,
        offscreenCancelDistance = 3,
        sessionCacheMaxBytes = 120L * 1024L * 1024L,
        sessionCacheMaxEntries = 2,
        maxZoomTileDimensionPx = 2304
    )

    val DEFAULT_CONFIG: MemoryTuningConfig = MID_CONFIG

    /**
     * Pure deterministic tier resolver for [totalRamBytes] and [isLowRamDevice].
     */
    fun resolveMemoryConfig(
        totalRamBytes: Long,
        isLowRamDevice: Boolean
    ): MemoryTuningConfig = when {
        isLowRamDevice || totalRamBytes <= LOW_RAM_THRESHOLD_BYTES -> LOW_CONFIG
        totalRamBytes <= MID_RAM_THRESHOLD_BYTES -> MID_CONFIG
        else -> HIGH_CONFIG
    }

    /**
     * Pure deterministic per-document PDFBox RAM budget before spilling buffers to disk.
     */
    fun pdfBoxRamBudgetBytes(tier: DeviceRamTier): Long = when (tier) {
        DeviceRamTier.LOW_4GB -> PDFBOX_LOW_RAM_BYTES
        DeviceRamTier.MID_6GB -> PDFBOX_MID_RAM_BYTES
        DeviceRamTier.HIGH_8GB_PLUS -> PDFBOX_HIGH_RAM_BYTES
    }

    /**
     * Creates a fresh [MemoryUsageSetting] configured with `setupMixed` RAM capping for [tier]
     * and an optional disk-spill [scratchDir]. Always call once per `PDDocument.load(...)`.
     */
    fun createPdfBoxMemorySetting(
        tier: DeviceRamTier,
        scratchDir: File? = null
    ): MemoryUsageSetting {
        val setting = MemoryUsageSetting.setupMixed(pdfBoxRamBudgetBytes(tier))
        if (scratchDir != null) {
            if (!scratchDir.exists()) {
                scratchDir.mkdirs()
            }
            if (scratchDir.exists() && scratchDir.isDirectory) {
                setting.setTempDir(scratchDir)
            }
        }
        return setting
    }

    /**
     * Reads device RAM once via [ActivityManager], defaulting to [MID_CONFIG] if unavailable.
     */
    fun detect(context: Context): MemoryTuningConfig = runCatching {
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            ?: return@runCatching DEFAULT_CONFIG
        val info = ActivityManager.MemoryInfo()
        activityManager.getMemoryInfo(info)
        val isLowRam = activityManager.isLowRamDevice
        if (info.totalMem <= 0L && !isLowRam) {
            DEFAULT_CONFIG
        } else {
            resolveMemoryConfig(totalRamBytes = info.totalMem, isLowRamDevice = isLowRam)
        }
    }.getOrDefault(DEFAULT_CONFIG)
}
