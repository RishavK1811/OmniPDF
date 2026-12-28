package com.offlinepdf.app.data.security

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import androidx.core.content.IntentCompat

enum class AppShortcutTarget {
    SCAN_DOCUMENT,
    KYC_WATERMARK,
    MERGE_PDF
}

sealed interface ExternalLaunchRequest {
    data class Shortcut(val target: AppShortcutTarget) : ExternalLaunchRequest
    data class SharedSinglePdf(val uri: Uri) : ExternalLaunchRequest
    data class SharedMultiplePdfs(val uris: List<Uri>) : ExternalLaunchRequest
    data class SharedImages(val uris: List<Uri>) : ExternalLaunchRequest
}

enum class ExternalMimeCategory {
    PDF,
    IMAGE
}

/**
 * Parses incoming launcher shortcuts and Android Share-Sheet intents safely.
 *
 * Only `content://` URIs are accepted for shared external media so another app cannot
 * trick OmniPDF into opening its own private files, databases, or saved signatures.
 */
object ExternalIntentParser {

    const val ACTION_SHORTCUT_SCAN = "com.offlinepdf.app.action.SHORTCUT_SCAN"
    const val ACTION_SHORTCUT_WATERMARK = "com.offlinepdf.app.action.SHORTCUT_WATERMARK"
    const val ACTION_SHORTCUT_MERGE = "com.offlinepdf.app.action.SHORTCUT_MERGE"
    const val MAX_SHARED_ITEMS = 50

    fun parse(
        intent: Intent?,
        mimeLookup: (Uri) -> String? = { null },
        blockedPackageName: String? = null
    ): ExternalLaunchRequest? {
        if (intent == null || isLaunchedFromHistory(intent)) return null
        val action = intent.action ?: return null

        return when (action) {
            ACTION_SHORTCUT_SCAN -> ExternalLaunchRequest.Shortcut(AppShortcutTarget.SCAN_DOCUMENT)
            ACTION_SHORTCUT_WATERMARK -> ExternalLaunchRequest.Shortcut(AppShortcutTarget.KYC_WATERMARK)
            ACTION_SHORTCUT_MERGE -> ExternalLaunchRequest.Shortcut(AppShortcutTarget.MERGE_PDF)

            Intent.ACTION_SEND -> {
                val uri = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                    ?: extractClipDataUris(intent).firstOrNull()
                    ?: return null
                if (!isAllowedExternalUri(uri, blockedPackageName)) return null
                val category = classifyMime(
                    explicitMime = intent.type,
                    resolvedMime = mimeLookup(uri),
                    uri = uri,
                    defaultIfPdfView = false
                ) ?: return null
                when (category) {
                    ExternalMimeCategory.PDF -> ExternalLaunchRequest.SharedSinglePdf(uri)
                    ExternalMimeCategory.IMAGE -> ExternalLaunchRequest.SharedImages(listOf(uri))
                }
            }

            Intent.ACTION_SEND_MULTIPLE -> {
                val rawUris = IntentCompat.getParcelableArrayListExtra(
                    intent,
                    Intent.EXTRA_STREAM,
                    Uri::class.java
                )?.filterNotNull().orEmpty()
                    .ifEmpty { extractClipDataUris(intent) }
                val safeUris = sanitizeSharedUris(rawUris, blockedPackageName = blockedPackageName)
                if (safeUris.isEmpty()) return null
                val category = classifyMime(
                    explicitMime = intent.type,
                    resolvedMime = mimeLookup(safeUris.first()),
                    uri = safeUris.first(),
                    defaultIfPdfView = false
                ) ?: return null
                when (category) {
                    ExternalMimeCategory.PDF -> ExternalLaunchRequest.SharedMultiplePdfs(safeUris)
                    ExternalMimeCategory.IMAGE -> ExternalLaunchRequest.SharedImages(safeUris)
                }
            }

            else -> null
        }
    }

    fun isLaunchedFromHistory(intent: Intent): Boolean {
        return (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0
    }

    fun isAllowedExternalUri(uri: Uri, blockedPackageName: String? = null): Boolean {
        if (uri.scheme?.equals(ContentResolver.SCHEME_CONTENT, ignoreCase = true) != true) {
            return false
        }
        val blocked = blockedPackageName?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
            ?: return true
        val rawAuthority = uri.authority?.trim()?.lowercase().orEmpty()
        if (rawAuthority.isEmpty()) return false
        val normalizedHost = rawAuthority
            .substringAfterLast('@')
            .substringBefore(':')
        return normalizedHost.isNotEmpty() &&
            normalizedHost != blocked &&
            !normalizedHost.startsWith("$blocked.") &&
            rawAuthority != blocked &&
            !rawAuthority.startsWith("$blocked.")
    }

    fun sanitizeSharedUris(
        rawUris: List<Uri>,
        maxItems: Int = MAX_SHARED_ITEMS,
        blockedPackageName: String? = null
    ): List<Uri> {
        return rawUris
            .asSequence()
            .filter { uri -> isAllowedExternalUri(uri, blockedPackageName) }
            .distinctBy { it.toString() }
            .take(maxItems.coerceAtLeast(1))
            .toList()
    }

    fun classifyMime(
        explicitMime: String?,
        resolvedMime: String?,
        uri: Uri,
        defaultIfPdfView: Boolean
    ): ExternalMimeCategory? {
        val candidates = listOfNotNull(explicitMime, resolvedMime)
            .map { it.trim().lowercase() }
        if (candidates.any { it == "application/pdf" || it.endsWith("/pdf") }) {
            return ExternalMimeCategory.PDF
        }
        if (candidates.any { it.startsWith("image/") }) {
            return ExternalMimeCategory.IMAGE
        }
        val pathLower = (uri.lastPathSegment ?: uri.toString()).lowercase()
        return when {
            pathLower.endsWith(".pdf") -> ExternalMimeCategory.PDF
            pathLower.endsWith(".jpg") || pathLower.endsWith(".jpeg") ||
                pathLower.endsWith(".png") || pathLower.endsWith(".webp") -> ExternalMimeCategory.IMAGE
            defaultIfPdfView && candidates.all { it.isBlank() || it == "*/*" } -> ExternalMimeCategory.PDF
            else -> null
        }
    }

    fun extractClipDataUris(intent: Intent): List<Uri> {
        val clip = intent.clipData ?: return emptyList()
        val count = clip.itemCount.coerceAtMost(MAX_SHARED_ITEMS)
        val uris = ArrayList<Uri>(count)
        for (i in 0 until count) {
            clip.getItemAt(i)?.uri?.let(uris::add)
        }
        return uris
    }
}
