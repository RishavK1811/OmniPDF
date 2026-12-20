package com.offlinepdf.app.domain.model

import androidx.compose.runtime.Immutable

@Immutable
data class PageConfig(
    val originalPageIndex: Int,
    val rotationDegrees: Int = 0,
    val isDeleted: Boolean = false
) {
    init {
        require(originalPageIndex >= 0) {
            "originalPageIndex must be >= 0, was $originalPageIndex"
        }
        require(rotationDegrees % 90 == 0) {
            "rotationDegrees must be a multiple of 90, was $rotationDegrees"
        }
    }

    val normalizedRotationDegrees: Int
        get() = normalizeRotation(rotationDegrees)

    fun rotatedClockwise(deltaDegrees: Int = 90): PageConfig {
        return copy(rotationDegrees = normalizeRotation(rotationDegrees + deltaDegrees))
    }

    companion object {
        fun normalizeRotation(degrees: Int): Int = ((degrees % 360) + 360) % 360
    }
}
