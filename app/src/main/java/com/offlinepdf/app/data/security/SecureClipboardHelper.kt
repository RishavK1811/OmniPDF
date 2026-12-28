package com.offlinepdf.app.data.security

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.PersistableBundle
import com.offlinepdf.app.data.local.AppLockPreferences
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Privacy-hardened clipboard helper for PDF text copy operations.
 * Marks copied clips as sensitive on Android 13+ and optionally auto-clears the clipboard
 * after 45 seconds if and only if the primary clip still matches the in-memory SHA-256 hash.
 */
@Singleton
class SecureClipboardHelper internal constructor(
    private val clipboardManager: ClipboardManager,
    private val isAutoClearEnabled: suspend () -> Boolean,
    private val appScope: CoroutineScope,
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
    private val clearDelayMs: Long = AUTO_CLEAR_DELAY_MS
) {

    @Inject
    constructor(
        @ApplicationContext context: Context,
        appLockPreferences: AppLockPreferences
    ) : this(
        clipboardManager = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager,
        isAutoClearEnabled = { appLockPreferences.autoClearClipboard.first() },
        appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
        mainDispatcher = Dispatchers.Main.immediate,
        clearDelayMs = AUTO_CLEAR_DELAY_MS
    )

    private var scheduledClearJob: Job? = null

    /**
     * Copies [text] to the system clipboard with sensitive-content metadata on API 33+,
     * and schedules an automatic hash-verified clear after 45 seconds when enabled
     * (or unconditionally when [forceAutoClear] is `true`).
     *
     * Returns `true` if auto-clear was scheduled, `false` otherwise.
     */
    suspend fun copyText(
        text: String,
        label: String = DEFAULT_CLIP_LABEL,
        forceAutoClear: Boolean = false
    ): Boolean {
        if (text.isEmpty()) return false

        val clip = ClipData.newPlainText(label, text)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            clip.description.extras = PersistableBundle().apply {
                putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
            }
        }

        withContext(mainDispatcher) {
            clipboardManager.setPrimaryClip(clip)
        }

        val expectedHash = sha256Bytes(text)
        scheduledClearJob?.cancel()

        val shouldAutoClear = if (forceAutoClear) {
            true
        } else {
            runCatching { isAutoClearEnabled() }.getOrDefault(true)
        }
        if (!shouldAutoClear) {
            return false
        }

        scheduledClearJob = appScope.launch {
            delay(clearDelayMs)
            withContext(mainDispatcher) {
                clearIfHashMatches(expectedHash)
            }
        }
        return true
    }

    /**
     * Alias for [copyText] tailored for sensitive secrets (e.g., offline recovery keys).
     */
    suspend fun copySensitiveText(
        text: String,
        label: String = DEFAULT_CLIP_LABEL,
        forceAutoClear: Boolean = false
    ): Boolean = copyText(
        text = text,
        label = label,
        forceAutoClear = forceAutoClear
    )

    /**
     * Clears the system primary clip only if the current clipboard text's in-memory SHA-256 hash
     * matches [expectedHash], ensuring newer user-copied content is never erased.
     */
    internal fun clearIfHashMatches(expectedHash: ByteArray): Boolean {
        val currentText = runCatching {
            val clip = clipboardManager.primaryClip
            if (clip != null && clip.itemCount > 0) {
                clip.getItemAt(0)?.text?.toString()
            } else {
                null
            }
        }.getOrNull() ?: return false

        val currentHash = sha256Bytes(currentText)
        if (!MessageDigest.isEqual(currentHash, expectedHash)) {
            return false
        }

        runCatching { clipboardManager.clearPrimaryClip() }
        return true
    }

    companion object {
        const val AUTO_CLEAR_DELAY_MS = 45_000L
        private const val DEFAULT_CLIP_LABEL = "OmniPDF Text"

        internal fun sha256Bytes(text: String): ByteArray {
            return MessageDigest.getInstance("SHA-256")
                .digest(text.toByteArray(Charsets.UTF_8))
        }
    }
}
