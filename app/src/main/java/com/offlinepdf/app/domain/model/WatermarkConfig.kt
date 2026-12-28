package com.offlinepdf.app.domain.model

data class WatermarkConfig(
    val text: String,
    val opacity: Float = 0.25f,
    val fontSize: Float = 44f,
    val colorArgb: Int = 0xFF94A3B8.toInt(),
    val position: WatermarkPosition = WatermarkPosition.DIAGONAL_CENTER,
    val angleDegrees: Float = DEFAULT_ANGLE_DEGREES,
    val pageRangeExpression: String = ""
) {
    val clampedOpacity: Float
        get() = clampOpacity(opacity)

    val clampedFontSize: Float
        get() = clampFontSize(fontSize)

    val clampedAngleDegrees: Float
        get() = clampAngleDegrees(angleDegrees)

    companion object {
        const val MIN_OPACITY = 0.05f
        const val MAX_OPACITY = 0.9f
        const val MIN_FONT_SIZE = 8f
        const val MAX_FONT_SIZE = 144f
        const val MIN_ANGLE_DEGREES = -60f
        const val MAX_ANGLE_DEGREES = 60f
        const val DEFAULT_ANGLE_DEGREES = -45f

        fun clampOpacity(value: Float): Float =
            if (value.isFinite()) value.coerceIn(MIN_OPACITY, MAX_OPACITY) else 0.25f

        fun clampFontSize(value: Float): Float =
            if (value.isFinite()) value.coerceIn(MIN_FONT_SIZE, MAX_FONT_SIZE) else 44f

        fun clampAngleDegrees(value: Float): Float =
            if (value.isFinite()) value.coerceIn(MIN_ANGLE_DEGREES, MAX_ANGLE_DEGREES) else DEFAULT_ANGLE_DEGREES
    }
}
