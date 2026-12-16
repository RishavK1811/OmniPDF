package com.offlinepdf.app.domain.model

data class WatermarkConfig(
    val text: String,
    val opacity: Float = 0.25f,
    val fontSize: Float = 44f,
    val colorArgb: Int = 0xFF94A3B8.toInt(),
    val position: WatermarkPosition = WatermarkPosition.DIAGONAL_CENTER
) {
    val clampedOpacity: Float
        get() = clampOpacity(opacity)

    val clampedFontSize: Float
        get() = clampFontSize(fontSize)

    companion object {
        const val MIN_OPACITY = 0.05f
        const val MAX_OPACITY = 0.9f
        const val MIN_FONT_SIZE = 8f
        const val MAX_FONT_SIZE = 144f

        fun clampOpacity(value: Float): Float = value.coerceIn(MIN_OPACITY, MAX_OPACITY)
        fun clampFontSize(value: Float): Float = value.coerceIn(MIN_FONT_SIZE, MAX_FONT_SIZE)
    }
}
