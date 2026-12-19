package com.offlinepdf.app.data.security

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.net.toUri
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/**
 * Helper for Option 2 (zero-internet) update checks. Opens the static GitHub Pages
 * update checker in the user's browser so OmniPDF itself requires zero network permissions.
 */
object UpdateCheckHelper {

    const val UPDATE_CHECK_BASE_URL = "https://rishavk1811.github.io/OmniPDF/update.html"

    private val LEADING_SEMVER_REGEX = Regex("""^(\d+(?:\.\d+)*)""")

    /**
     * Sanitizes [currentVersion] to a numeric version string and appends it as `?v=...`.
     * Returns [UPDATE_CHECK_BASE_URL] without a query string when [currentVersion] is blank
     * or does not start with a valid numeric version.
     */
    fun buildUpdateCheckUrl(currentVersion: String): String {
        val cleaned = currentVersion
            .trim()
            .removePrefix("v")
            .removePrefix("V")
            .trim()
        val match = LEADING_SEMVER_REGEX.find(cleaned)?.groupValues?.get(1) ?: return UPDATE_CHECK_BASE_URL
        val encoded = URLEncoder.encode(match, StandardCharsets.UTF_8.name())
        return "$UPDATE_CHECK_BASE_URL?v=$encoded"
    }

    /**
     * Reads the installed app `versionName` safely from [PackageManager].
     * Returns an empty string if it cannot be resolved.
     */
    fun getInstalledVersionName(context: Context): String {
        return runCatching {
            val packageInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(
                    context.packageName,
                    PackageManager.PackageInfoFlags.of(0L)
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(context.packageName, 0)
            }
            packageInfo.versionName?.trim().orEmpty()
        }.getOrDefault("")
    }

    /**
     * Opens the update checker URL in the user's external browser.
     * Returns `false` if no browser/activity can handle the intent.
     */
    fun openUpdateChecker(context: Context, currentVersion: String): Boolean {
        val url = buildUpdateCheckUrl(currentVersion)
        val intent = Intent(Intent.ACTION_VIEW, url.toUri()).apply {
            if (context !is Activity) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
        return runCatching {
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }
}
