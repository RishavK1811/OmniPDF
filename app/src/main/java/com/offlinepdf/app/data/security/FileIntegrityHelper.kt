package com.offlinepdf.app.data.security

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.security.MessageDigest

/**
 * Streaming SHA-256 integrity helper reading input in 8 KB chunks so large PDFs
 * are never loaded completely into memory.
 */
object FileIntegrityHelper {

    private const val CHUNK_SIZE_BYTES = 8 * 1024
    private const val SHA256_HEX_LENGTH = 64
    private val HEX_CHARS = "0123456789abcdef".toCharArray()
    private val HEX_REGEX = Regex("^[0-9a-f]+$")

    /**
     * Streams [inputStream] in 8 KB chunks and returns its lowercase SHA-256 hex digest.
     * Invokes [checkCancellation] on each chunk so callers can cooperate with coroutine cancellation.
     */
    fun computeSha256(
        inputStream: InputStream,
        checkCancellation: (() -> Unit)? = null
    ): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(CHUNK_SIZE_BYTES)
        while (true) {
            checkCancellation?.invoke()
            val bytesRead = inputStream.read(buffer)
            if (bytesRead <= 0) break
            digest.update(buffer, 0, bytesRead)
        }
        return toLowerHex(digest.digest())
    }

    /**
     * Streams a local [file] (e.g., an already-staged `SessionPdfCache` entry) in 8 KB chunks
     * on [Dispatchers.IO] without re-copying from `ContentResolver`.
     */
    suspend fun computeSha256(file: File): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val ctx = currentCoroutineContext()
                FileInputStream(file).use { input ->
                    computeSha256(input) {
                        ctx.ensureActive()
                    }
                }
            }
        }

    /**
     * Opens [uri] via [Context.getContentResolver] and streams its SHA-256 digest on [Dispatchers.IO].
     */
    suspend fun computeSha256(context: Context, uri: Uri): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val stream = context.contentResolver.openInputStream(uri)
                    ?: throw IllegalStateException("Unable to open file for SHA-256 calculation.")
                val ctx = currentCoroutineContext()
                stream.use { input ->
                    computeSha256(input) {
                        ctx.ensureActive()
                    }
                }
            }
        }

    /**
     * Normalizes an expected hash string (removing whitespace, colons, and hyphens; lowercasing)
     * for clean verification against a computed SHA-256 hex digest.
     */
    fun normalizeHash(raw: String): String {
        return raw
            .lowercase()
            .replace(Regex("[\\s:\\-]"), "")
    }

    /**
     * Returns `true` iff [expectedInput] normalizes to a valid 64-character SHA-256 hex string
     * that equals [computedHex] (constant-time comparison).
     */
    fun hashesMatch(computedHex: String, expectedInput: String): Boolean {
        val normComputed = normalizeHash(computedHex)
        val normExpected = normalizeHash(expectedInput)
        if (normComputed.length != SHA256_HEX_LENGTH || normExpected.length != SHA256_HEX_LENGTH) {
            return false
        }
        if (!HEX_REGEX.matches(normComputed) || !HEX_REGEX.matches(normExpected)) {
            return false
        }
        return MessageDigest.isEqual(
            normComputed.toByteArray(Charsets.US_ASCII),
            normExpected.toByteArray(Charsets.US_ASCII)
        )
    }

    private fun toLowerHex(bytes: ByteArray): String {
        val chars = CharArray(bytes.size * 2)
        for (i in bytes.indices) {
            val value = bytes[i].toInt() and 0xFF
            chars[i * 2] = HEX_CHARS[value ushr 4]
            chars[i * 2 + 1] = HEX_CHARS[value and 0x0F]
        }
        return String(chars)
    }
}
