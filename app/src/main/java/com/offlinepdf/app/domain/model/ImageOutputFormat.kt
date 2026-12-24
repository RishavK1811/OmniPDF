package com.offlinepdf.app.domain.model

enum class ImageOutputFormat(
    val extension: String,
    val mimeType: String,
    val label: String,
    val description: String
) {
    JPG(
        extension = "jpg",
        mimeType = "image/jpeg",
        label = "JPG",
        description = "Smallest size"
    ),
    PNG(
        extension = "png",
        mimeType = "image/png",
        label = "PNG",
        description = "Lossless sharp text"
    ),
    TIFF(
        extension = "tif",
        mimeType = "image/tiff",
        label = "TIFF",
        description = "Archival & print lossless"
    )
}

typealias PdfImageExportFormat = ImageOutputFormat
