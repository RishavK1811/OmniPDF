package com.offlinepdf.app.data.engine

/**
 * Isolated JNI holder for pure-Rust structural PDF operations (`lopdf`) in `libomnipdf_core.so`.
 *
 * String return contract matching `NativeTiffBridge`:
 * - `null`: operation succeeded (`OK`)
 * - `"CANCELLED"`: user cancelled mid-operation (do NOT fall back to PDFBox)
 * - `"FALLBACK"`: encrypted, AcroForm, signed, or unsupported PDF quirk (fall back to PDFBox)
 * - `"ERR:<message>"`: validation, safety-limit, corrupt PDF, or I/O error
 */
internal object NativePdfOpsBridge {
    const val STATUS_CANCELLED = "CANCELLED"
    const val STATUS_FALLBACK = "FALLBACK"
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
    external fun nativeCreateCancelFlag(): Long

    @JvmStatic
    external fun nativeCancel(handle: Long)

    @JvmStatic
    external fun nativeDestroyCancelFlag(handle: Long)

    /**
     * Returns page count (`> 0`) for a supported unencrypted PDF, `-1` for fallback, or `-2` for error.
     */
    @JvmStatic
    external fun nativeGetPageCount(inputPath: String): Int

    @JvmStatic
    external fun nativeMergePdfs(
        inputPaths: Array<String>,
        outputPath: String,
        cancelHandle: Long
    ): String?

    @JvmStatic
    external fun nativeOrganizePages(
        inputPath: String,
        outputPath: String,
        pageIndices: IntArray,
        rotationDeltas: IntArray,
        cancelHandle: Long
    ): String?

    @JvmStatic
    external fun nativeSplitPdfChunks(
        inputPath: String,
        outputPaths: Array<String>,
        flatPageIndices: IntArray,
        chunkLengths: IntArray,
        cancelHandle: Long
    ): String?
}
