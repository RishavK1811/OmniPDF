package com.offlinepdf.app.ui.components

import java.util.Locale
import kotlin.math.roundToInt

/**
 * Formats byte counts into readable storage sizes such as `"412 KB"` or `"2.4 MB"`.
 */
fun formatFileSize(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val kb = 1024.0
    val mb = kb * 1024.0
    val gb = mb * 1024.0
    return when {
        bytes < kb -> "$bytes B"
        bytes < mb -> "${(bytes / kb).roundToInt().coerceAtLeast(1)} KB"
        bytes < gb -> String.format(Locale.US, "%.1f MB", bytes / mb)
        else -> String.format(Locale.US, "%.2f GB", bytes / gb)
    }
}
