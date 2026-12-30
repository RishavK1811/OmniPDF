package com.offlinepdf.app.data.security

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.core.graphics.scale
import com.offlinepdf.app.data.engine.NativeBitmapOpsBridge
import com.offlinepdf.app.data.repository.FileStorageHelper
import com.offlinepdf.app.di.IoDispatcher
import com.offlinepdf.app.domain.model.SavedSignature
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Private on-device signature vault storing transparent PNGs under `filesDir/signatures/`
 * alongside a lightweight JSON metadata index (`signatures.json`).
 * Excluded from cloud backup and device transfer.
 */
@Singleton
class SignatureVaultManager internal constructor(
    private val context: Context,
    private val ioDispatcher: CoroutineDispatcher,
    private val indexWriterOverride: ((File, List<SavedSignature>) -> Unit)? = null
) {

    @Inject
    constructor(
        @ApplicationContext context: Context,
        @IoDispatcher ioDispatcher: CoroutineDispatcher
    ) : this(
        context = context,
        ioDispatcher = ioDispatcher,
        indexWriterOverride = null
    )
    private val vaultMutex = Mutex()

    private fun signaturesDir(): File = File(context.filesDir, SIGNATURES_DIR).apply {
        if (!exists() && !mkdirs()) {
            throw IOException("Unable to create signature vault directory.")
        }
    }

    private fun indexFile(dir: File): File = File(dir, INDEX_FILE_NAME)

    suspend fun listSignatures(): List<SavedSignature> = withContext(ioDispatcher) {
        vaultMutex.withLock {
            val dir = File(context.filesDir, SIGNATURES_DIR)
            if (!dir.exists() || !dir.isDirectory) return@withLock emptyList()
            readIndexLocked(dir)
                .filter { entry ->
                    val file = File(dir, entry.fileName)
                    runCatching { FileStorageHelper.assertCanonicalChild(dir, file) }.isSuccess &&
                        file.exists() && file.isFile && file.length() > 0L
                }
                .sortedByDescending { it.createdAt }
        }
    }

    suspend fun saveSignature(label: String, bitmap: Bitmap): Result<SavedSignature> =
        withContext(ioDispatcher) {
            runCatching {
                val cropped = cropTransparentBounds(bitmap, paddingPx = DEFAULT_CROP_PADDING_PX)
                    ?: throw IllegalArgumentException("Draw your signature before saving.")
                val bounded = scaleDownIfNeeded(cropped, MAX_STORED_EDGE_PX)
                val aspectRatio = (bounded.width.toFloat() / bounded.height.toFloat().coerceAtLeast(1f))
                    .coerceIn(0.1f, 10f)

                val id = UUID.randomUUID().toString()
                val fileName = "sig_$id.png"
                val safeLabel = label.trim().ifBlank { DEFAULT_SIGNATURE_LABEL }.take(MAX_LABEL_LENGTH)
                val createdAt = System.currentTimeMillis()

                vaultMutex.withLock {
                    val dir = signaturesDir()
                    val existing = readIndexLocked(dir).toMutableList()
                    if (existing.size >= MAX_SAVED_SIGNATURES) {
                        throw IllegalStateException(
                            "Signature vault is full (max $MAX_SAVED_SIGNATURES saved signatures). Delete an old signature first."
                        )
                    }

                    val targetFile = File(dir, fileName)
                    FileStorageHelper.assertCanonicalChild(dir, targetFile)

                    val tempPng = File(dir, "$fileName.tmp")
                    FileStorageHelper.assertCanonicalChild(dir, tempPng)
                    try {
                        BufferedOutputStream(FileOutputStream(tempPng)).use { out ->
                            check(bounded.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                                "Failed to encode signature image."
                            }
                            out.flush()
                        }
                        if (tempPng.length() > MAX_SIGNATURE_FILE_BYTES) {
                            throw IllegalArgumentException("Signature image exceeds maximum allowed size.")
                        }
                        if (!tempPng.renameTo(targetFile)) {
                            tempPng.copyTo(targetFile, overwrite = true)
                            tempPng.delete()
                        }
                    } catch (t: Throwable) {
                        runCatching { tempPng.delete() }
                        throw t
                    }

                    val saved = SavedSignature(
                        id = id,
                        label = safeLabel,
                        fileName = fileName,
                        createdAt = createdAt,
                        aspectRatio = aspectRatio
                    )
                    existing.add(0, saved)
                    try {
                        if (indexWriterOverride != null) {
                            indexWriterOverride.invoke(dir, existing)
                        } else {
                            writeIndexLocked(dir, existing)
                        }
                    } catch (t: Throwable) {
                        runCatching {
                            FileStorageHelper.assertCanonicalChild(dir, targetFile)
                            targetFile.delete()
                        }
                        throw t
                    }
                    saved
                }
            }
        }

    suspend fun deleteSignature(id: String): Boolean = withContext(ioDispatcher) {
        vaultMutex.withLock {
            val dir = File(context.filesDir, SIGNATURES_DIR)
            if (!dir.exists() || !dir.isDirectory) return@withLock false
            val existing = readIndexLocked(dir)
            val target = existing.firstOrNull { it.id == id } ?: return@withLock false

            val remaining = existing.filterNot { it.id == id }
            writeIndexLocked(dir, remaining)

            val pngFile = File(dir, target.fileName)
            runCatching {
                FileStorageHelper.assertCanonicalChild(dir, pngFile)
                pngFile.delete()
            }
            true
        }
    }

    suspend fun loadSignatureBitmap(
        id: String,
        maxEdgePx: Int = MAX_DECODE_EDGE_PX
    ): Bitmap? = withContext(ioDispatcher) {
        val targetFile = vaultMutex.withLock {
            val dir = File(context.filesDir, SIGNATURES_DIR)
            if (!dir.exists() || !dir.isDirectory) return@withLock null
            val entry = readIndexLocked(dir).firstOrNull { it.id == id } ?: return@withLock null
            val candidate = File(dir, entry.fileName)
            val isSafe = runCatching {
                FileStorageHelper.assertCanonicalChild(dir, candidate)
            }.isSuccess
            if (!isSafe || !candidate.exists() || !candidate.isFile ||
                candidate.length() <= 0L || candidate.length() > MAX_SIGNATURE_FILE_BYTES
            ) {
                null
            } else {
                candidate
            }
        } ?: return@withContext null

        decodeBoundedBitmap(targetFile, maxEdgePx)
    }

    private fun decodeBoundedBitmap(file: File, maxEdgePx: Int): Bitmap? {
        if (!file.exists() || !file.isFile || file.length() <= 0L || file.length() > MAX_SIGNATURE_FILE_BYTES) {
            return null
        }
        return runCatching {
            val boundsOpts = BitmapFactory.Options().apply {
                inJustDecodeBounds = true
            }
            BitmapFactory.decodeFile(file.absolutePath, boundsOpts)
            val rawW = boundsOpts.outWidth
            val rawH = boundsOpts.outHeight
            if (rawW <= 0 || rawH <= 0) return@runCatching null

            var sampleSize = 1
            val longest = maxOf(rawW, rawH)
            while ((longest / sampleSize) > maxEdgePx) {
                sampleSize *= 2
            }

            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize.coerceAtLeast(1)
                inPreferredConfig = Bitmap.Config.ARGB_8888
                inMutable = false
            }
            BitmapFactory.decodeFile(file.absolutePath, decodeOpts)
        }.getOrNull()
    }

    private fun readIndexLocked(dir: File): List<SavedSignature> {
        val file = indexFile(dir)
        if (!file.exists() || !file.isFile || file.length() <= 0L) return emptyList()
        return runCatching {
            val raw = file.readText(Charsets.UTF_8)
            val array = JSONArray(raw)
            val result = ArrayList<SavedSignature>(array.length().coerceAtMost(MAX_SAVED_SIGNATURES))
            val seenIds = mutableSetOf<String>()
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val id = obj.optString(KEY_ID).takeIf { it.isNotBlank() } ?: continue
                if (!seenIds.add(id)) continue
                val fileName = obj.optString(KEY_FILE_NAME).takeIf {
                    it.isNotBlank() && VALID_FILE_NAME_REGEX.matches(it)
                } ?: continue
                val label = obj.optString(KEY_LABEL).ifBlank { DEFAULT_SIGNATURE_LABEL }
                val createdAt = obj.optLong(KEY_CREATED_AT, 0L)
                val aspectRatio = obj.optDouble(KEY_ASPECT_RATIO, 2.5).toFloat().coerceIn(0.1f, 10f)
                result.add(
                    SavedSignature(
                        id = id,
                        label = label,
                        fileName = fileName,
                        createdAt = createdAt,
                        aspectRatio = aspectRatio
                    )
                )
            }
            result
        }.getOrElse {
            backupCorruptIndexLocked(dir, file)
            emptyList()
        }
    }

    private fun backupCorruptIndexLocked(dir: File, corruptFile: File) {
        runCatching {
            val backup = File(dir, "$INDEX_FILE_NAME.corrupt")
            FileStorageHelper.assertCanonicalChild(dir, corruptFile)
            FileStorageHelper.assertCanonicalChild(dir, backup)
            val temp = File(dir, "$INDEX_FILE_NAME.corrupt.tmp")
            FileStorageHelper.assertCanonicalChild(dir, temp)
            corruptFile.copyTo(temp, overwrite = true)
            if (!temp.renameTo(backup)) {
                temp.copyTo(backup, overwrite = true)
                temp.delete()
            }
        }
    }

    private fun writeIndexLocked(dir: File, entries: List<SavedSignature>) {
        val array = JSONArray()
        for (entry in entries) {
            val obj = JSONObject().apply {
                put(KEY_ID, entry.id)
                put(KEY_LABEL, entry.label)
                put(KEY_FILE_NAME, entry.fileName)
                put(KEY_CREATED_AT, entry.createdAt)
                put(KEY_ASPECT_RATIO, entry.aspectRatio.toDouble())
            }
            array.put(obj)
        }
        val target = indexFile(dir)
        val temp = File(dir, "$INDEX_FILE_NAME.tmp")
        FileStorageHelper.assertCanonicalChild(dir, temp)
        temp.writeText(array.toString(), Charsets.UTF_8)
        if (!temp.renameTo(target)) {
            temp.copyTo(target, overwrite = true)
            temp.delete()
        }
    }

    private fun scaleDownIfNeeded(bitmap: Bitmap, maxEdgePx: Int): Bitmap {
        val longest = maxOf(bitmap.width, bitmap.height)
        if (longest <= maxEdgePx || longest <= 0) return bitmap
        val ratio = maxEdgePx.toFloat() / longest.toFloat()
        val targetW = (bitmap.width * ratio).roundToInt().coerceIn(1, maxEdgePx)
        val targetH = (bitmap.height * ratio).roundToInt().coerceIn(1, maxEdgePx)
        return bitmap.scale(targetW, targetH)
    }

    companion object {
        const val MAX_SAVED_SIGNATURES = 20
        const val MAX_SIGNATURE_FILE_BYTES = 5L * 1024L * 1024L
        const val MAX_CROP_PIXELS = 4_000_000L
        private val VALID_FILE_NAME_REGEX = Regex("^sig_[0-9a-fA-F-]+\\.png$")

        private const val SIGNATURES_DIR = "signatures"
        private const val INDEX_FILE_NAME = "signatures.json"
        private const val DEFAULT_SIGNATURE_LABEL = "Signature"
        private const val MAX_LABEL_LENGTH = 48
        private const val DEFAULT_CROP_PADDING_PX = 12
        private const val MAX_STORED_EDGE_PX = 1200
        private const val MAX_DECODE_EDGE_PX = 1024

        private const val KEY_ID = "id"
        private const val KEY_LABEL = "label"
        private const val KEY_FILE_NAME = "fileName"
        private const val KEY_CREATED_AT = "createdAt"
        private const val KEY_ASPECT_RATIO = "aspectRatio"

        @Volatile
        internal var lastAlphaTrimUsedRust: Boolean = false
            private set

        internal fun isRustBackendAvailable(): Boolean = NativeBitmapOpsBridge.isAvailable()

        /**
         * Pure-Kotlin reference implementation scanning packed `ARGB_8888` pixels for
         * `alpha > alphaThreshold`. Retained for `UnsatisfiedLinkError` fallback, parity tests,
         * and benchmarks.
         */
        internal fun findAlphaBoundsKotlin(
            pixels: IntArray,
            width: Int,
            height: Int,
            alphaThreshold: Int = 8
        ): IntArray? {
            if (width <= 0 || height <= 0 || pixels.size != width * height) return null
            if (alphaThreshold >= 255) return null
            if (alphaThreshold < 0) return intArrayOf(0, 0, width - 1, height - 1)

            var minX = width
            var minY = height
            var maxX = -1
            var maxY = -1

            for (y in 0 until height) {
                val rowOffset = y * width
                for (x in 0 until width) {
                    val alpha = (pixels[rowOffset + x] ushr 24) and 0xFF
                    if (alpha > alphaThreshold) {
                        if (x < minX) minX = x
                        if (x > maxX) maxX = x
                        if (y < minY) minY = y
                        if (y > maxY) maxY = y
                    }
                }
            }

            return if (maxX < minX || maxY < minY) {
                null
            } else {
                intArrayOf(minX, minY, maxX, maxY)
            }
        }

        internal fun findAlphaBoundsKotlin(
            bitmap: Bitmap,
            alphaThreshold: Int = 8
        ): IntArray? {
            if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) return null
            val width = bitmap.width
            val height = bitmap.height
            val pixels = IntArray(width * height)
            bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
            return findAlphaBoundsKotlin(pixels, width, height, alphaThreshold)
        }

        private fun findAlphaBounds(
            bitmap: Bitmap,
            alphaThreshold: Int
        ): IntArray? {
            val width = bitmap.width
            val height = bitmap.height
            if (bitmap.isRecycled || width <= 0 || height <= 0) return null
            if (alphaThreshold >= 255) return null
            if (alphaThreshold < 0) return intArrayOf(0, 0, width - 1, height - 1)

            lastAlphaTrimUsedRust = false
            if (NativeBitmapOpsBridge.isAvailable()) {
                val out = IntArray(4)
                try {
                    if (bitmap.config == Bitmap.Config.ARGB_8888 && NativeBitmapOpsBridge.isAndroidBitmapLockSupported()) {
                        val found = NativeBitmapOpsBridge.nativeFindAlphaBoundsAndroidBitmap(
                            bitmap = bitmap,
                            alphaThreshold = alphaThreshold,
                            outBounds = out
                        )
                        lastAlphaTrimUsedRust = true
                        return if (found) out else null
                    }

                    val pixels = IntArray(width * height)
                    bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
                    val found = NativeBitmapOpsBridge.nativeFindAlphaBoundsArgb(
                        pixels = pixels,
                        width = width,
                        height = height,
                        alphaThreshold = alphaThreshold,
                        outBounds = out
                    )
                    lastAlphaTrimUsedRust = true
                    return if (found) out else null
                } catch (_: UnsatisfiedLinkError) {
                    lastAlphaTrimUsedRust = false
                    // Fall through to Kotlin reference below.
                }
            }

            return findAlphaBoundsKotlin(bitmap, alphaThreshold)
        }

        /**
         * Tightly crops transparent padding around non-transparent strokes in [bitmap],
         * adding [paddingPx] around the detected ink bounding box (clamped to image bounds).
         * Bounds input pixel count to [MAX_CROP_PIXELS] before allocating fallback `IntArray`
         * and uses zero-copy `AndroidBitmap_lockPixels` via Rust on Android `ARGB_8888`.
         * Returns `null` if the bitmap is empty, recycled, or entirely transparent.
         */
        fun cropTransparentBounds(
            bitmap: Bitmap,
            paddingPx: Int = DEFAULT_CROP_PADDING_PX,
            alphaThreshold: Int = 8,
            maxPixels: Long = MAX_CROP_PIXELS
        ): Bitmap? {
            if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0 || maxPixels <= 0L) return null

            val totalPixels = bitmap.width.toLong() * bitmap.height.toLong()
            val workingBitmap = if (totalPixels > maxPixels) {
                val scale = sqrt(maxPixels.toDouble() / totalPixels.toDouble())
                var targetW = (bitmap.width * scale).toInt().coerceAtLeast(1)
                var targetH = (bitmap.height * scale).toInt().coerceAtLeast(1)
                while (targetW.toLong() * targetH.toLong() > maxPixels && (targetW > 1 || targetH > 1)) {
                    if (targetW >= targetH && targetW > 1) targetW-- else if (targetH > 1) targetH--
                }
                bitmap.scale(targetW, targetH)
            } else {
                bitmap
            }

            val width = workingBitmap.width
            val height = workingBitmap.height
            if (width <= 0 || height <= 0) return null

            val bounds = findAlphaBounds(workingBitmap, alphaThreshold) ?: return null
            val minX = bounds[0]
            val minY = bounds[1]
            val maxX = bounds[2]
            val maxY = bounds[3]

            val pad = paddingPx.coerceAtLeast(0)
            val left = (minX - pad).coerceAtLeast(0)
            val top = (minY - pad).coerceAtLeast(0)
            val right = (maxX + pad).coerceAtMost(width - 1)
            val bottom = (maxY + pad).coerceAtMost(height - 1)
            val cropW = (right - left + 1).coerceAtLeast(1)
            val cropH = (bottom - top + 1).coerceAtLeast(1)

            return Bitmap.createBitmap(workingBitmap, left, top, cropW, cropH)
        }
    }
}
