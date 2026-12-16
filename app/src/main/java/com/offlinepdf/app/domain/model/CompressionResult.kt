package com.offlinepdf.app.domain.model

import android.net.Uri
import kotlin.math.roundToInt

data class CompressionResult(
    val outputUri: Uri,
    val originalBytes: Long,
    val compressedBytes: Long
) {
    val savedPercent: Int
        get() = calculateSavedPercent(originalBytes, compressedBytes)

    companion object {
        fun calculateSavedPercent(originalBytes: Long, compressedBytes: Long): Int {
            if (originalBytes <= 0L) return 0
            val clampedCompressed = compressedBytes.coerceAtLeast(0L)
            if (clampedCompressed >= originalBytes) return 0
            val savedBytes = originalBytes - clampedCompressed
            return ((savedBytes.toDouble() / originalBytes.toDouble()) * 100.0)
                .roundToInt()
                .coerceIn(0, 100)
        }
    }
}
