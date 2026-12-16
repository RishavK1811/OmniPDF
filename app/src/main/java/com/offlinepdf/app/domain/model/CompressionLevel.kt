package com.offlinepdf.app.domain.model

enum class CompressionLevel(
    val maxImageDimension: Int,
    val jpegQuality: Int
) {
    LOW(1800, 82),
    MEDIUM(1280, 65),
    HIGH(900, 45)
}
