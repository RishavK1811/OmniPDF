package com.offlinepdf.app.domain.model

import android.net.Uri
import androidx.compose.runtime.Immutable

@Immutable
data class PdfDocumentInfo(
    val uri: Uri,
    val name: String,
    val sizeBytes: Long,
    val pageCount: Int,
    val isEncrypted: Boolean
)
