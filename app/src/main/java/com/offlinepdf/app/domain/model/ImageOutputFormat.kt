package com.offlinepdf.app.domain.model

enum class ImageOutputFormat(
    val extension: String,
    val mimeType: String
) {
    JPG("jpg", "image/jpeg"),
    PNG("png", "image/png")
}
