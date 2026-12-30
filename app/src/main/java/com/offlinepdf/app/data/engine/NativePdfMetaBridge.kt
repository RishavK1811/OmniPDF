package com.offlinepdf.app.data.engine

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Isolated JNI holder for pure-Rust PDF metadata (read/write/scrub) and outline extraction
 * in `libomnipdf_core.so`, reusing the existing `lopdf` crate and `NativePdfOpsBridge` cancel flags.
 */
internal object NativePdfMetaBridge {
    const val STATUS_OK: Int = 0
    const val STATUS_CANCELLED: Int = 1
    const val STATUS_FALLBACK: Int = 2
    const val STATUS_ERROR: Int = 3

    const val CANCELLED_STRING = "CANCELLED"
    const val FALLBACK_STRING = "FALLBACK"
    const val ERROR_PREFIX = "ERR:"

    private val loadResult: Boolean by lazy {
        try {
            System.loadLibrary("omnipdf_core")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        }
    }

    fun isAvailable(): Boolean = loadResult

    @JvmStatic
    external fun nativeReadMetadata(inputPath: String): ByteArray?

    @JvmStatic
    external fun nativeWriteMetadata(
        inputPath: String,
        outputPath: String,
        keys: Array<String>,
        values: Array<String>,
        cancelHandle: Long
    ): String?

    @JvmStatic
    external fun nativeScrubMetadata(
        inputPath: String,
        outputPath: String,
        cancelHandle: Long
    ): String?

    @JvmStatic
    external fun nativeReadOutlines(
        inputPath: String,
        maxDepth: Int,
        maxNodes: Int,
        maxVisited: Int
    ): ByteArray?

    internal data class DecodedMetadata(
        val pdfVersion: String,
        val pageCount: Int,
        val hasXmpMetadata: Boolean,
        val title: String?,
        val author: String?,
        val subject: String?,
        val keywords: String?,
        val creator: String?,
        val producer: String?,
        val creationDateRaw: String?,
        val modificationDateRaw: String?,
        val trapped: String?,
        val customFields: Map<String, String>
    )

    internal sealed interface ReadMetadataResponse {
        data class Ok(val data: DecodedMetadata) : ReadMetadataResponse
        data object Fallback : ReadMetadataResponse
        data class Error(val message: String) : ReadMetadataResponse
    }

    internal sealed interface ReadOutlinesResponse {
        data class Ok(val nodes: List<PdfOutlineNode>) : ReadOutlinesResponse
        data object Fallback : ReadOutlinesResponse
        data class Error(val message: String) : ReadOutlinesResponse
    }

    private fun readLpString(buf: ByteBuffer): String? {
        if (buf.remaining() < 4) return null
        val len = buf.int
        if (len < 0 || len > buf.remaining()) return null
        if (len == 0) return ""
        val bytes = ByteArray(len)
        buf.get(bytes)
        return String(bytes, Charsets.UTF_8)
    }

    private fun String.nullIfBlank(): String? = trim().takeIf { it.isNotBlank() }

    internal fun decodeMetadataResponse(raw: ByteArray?): ReadMetadataResponse {
        if (raw == null || raw.isEmpty()) return ReadMetadataResponse.Fallback
        val buf = ByteBuffer.wrap(raw).order(ByteOrder.BIG_ENDIAN)
        return when (buf.get().toInt() and 0xFF) {
            STATUS_OK -> {
                val version = readLpString(buf) ?: return ReadMetadataResponse.Fallback
                if (buf.remaining() < 5) return ReadMetadataResponse.Fallback
                val pageCount = buf.int
                val hasXmp = (buf.get().toInt() and 0xFF) != 0
                val title = readLpString(buf)?.nullIfBlank()
                val author = readLpString(buf)?.nullIfBlank()
                val subject = readLpString(buf)?.nullIfBlank()
                val keywords = readLpString(buf)?.nullIfBlank()
                val creator = readLpString(buf)?.nullIfBlank()
                val producer = readLpString(buf)?.nullIfBlank()
                val creationRaw = readLpString(buf)?.nullIfBlank()
                val modRaw = readLpString(buf)?.nullIfBlank()
                val trapped = readLpString(buf)?.nullIfBlank()
                if (buf.remaining() < 4) return ReadMetadataResponse.Fallback
                val customCount = buf.int
                if (customCount < 0 || customCount > 10_000) return ReadMetadataResponse.Fallback
                val custom = linkedMapOf<String, String>()
                repeat(customCount) {
                    val k = readLpString(buf) ?: return ReadMetadataResponse.Fallback
                    val v = readLpString(buf) ?: return ReadMetadataResponse.Fallback
                    if (k.isNotBlank() && v.isNotBlank()) {
                        custom[k] = v
                    }
                }
                ReadMetadataResponse.Ok(
                    DecodedMetadata(
                        pdfVersion = version,
                        pageCount = pageCount,
                        hasXmpMetadata = hasXmp,
                        title = title,
                        author = author,
                        subject = subject,
                        keywords = keywords,
                        creator = creator,
                        producer = producer,
                        creationDateRaw = creationRaw,
                        modificationDateRaw = modRaw,
                        trapped = trapped,
                        customFields = custom
                    )
                )
            }
            STATUS_FALLBACK -> ReadMetadataResponse.Fallback
            STATUS_ERROR -> ReadMetadataResponse.Error(
                readLpString(buf) ?: "Failed to read PDF metadata."
            )
            else -> ReadMetadataResponse.Fallback
        }
    }

    internal fun decodeOutlinesResponse(raw: ByteArray?): ReadOutlinesResponse {
        if (raw == null || raw.isEmpty()) return ReadOutlinesResponse.Fallback
        val buf = ByteBuffer.wrap(raw).order(ByteOrder.BIG_ENDIAN)
        return when (buf.get().toInt() and 0xFF) {
            STATUS_OK -> {
                if (buf.remaining() < 4) return ReadOutlinesResponse.Fallback
                val count = buf.int
                if (count < 0 || count > 20_000) return ReadOutlinesResponse.Fallback
                val nodes = ArrayList<PdfOutlineNode>(count)
                repeat(count) {
                    val title = readLpString(buf) ?: return ReadOutlinesResponse.Fallback
                    if (buf.remaining() < 8) return ReadOutlinesResponse.Fallback
                    val pageIndex = buf.int
                    val depth = buf.int
                    nodes.add(PdfOutlineNode(title = title, pageIndex = pageIndex, depth = depth))
                }
                ReadOutlinesResponse.Ok(nodes)
            }
            STATUS_FALLBACK -> ReadOutlinesResponse.Fallback
            STATUS_ERROR -> ReadOutlinesResponse.Error(
                readLpString(buf) ?: "Failed to read PDF outlines."
            )
            else -> ReadOutlinesResponse.Fallback
        }
    }
}
