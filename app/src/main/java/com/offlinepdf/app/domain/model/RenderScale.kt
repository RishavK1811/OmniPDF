package com.offlinepdf.app.domain.model

enum class RenderScale(
    val multiplier: Float,
    val label: String,
    val targetDpi: Int,
    val jpegQuality: Int,
    val clarityHint: String
) {
    LOW(120f / 72f, "Low", targetDpi = 120, jpegQuality = 75, clarityHint = "120 DPI"),
    STANDARD(200f / 72f, "Medium", targetDpi = 200, jpegQuality = 86, clarityHint = "200 DPI"),
    HIGH_HD(300f / 72f, "High", targetDpi = 300, jpegQuality = 95, clarityHint = "300 DPI HD")
}
