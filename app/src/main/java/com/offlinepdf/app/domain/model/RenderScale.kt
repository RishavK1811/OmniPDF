package com.offlinepdf.app.domain.model

enum class RenderScale(
    val multiplier: Float,
    val label: String
) {
    STANDARD(1.5f, "Standard"),
    HIGH_HD(2.5f, "High HD")
}
