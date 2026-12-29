package com.offlinepdf.app.data.engine

import android.graphics.Bitmap
import java.nio.ByteBuffer

/**
 * Isolated JNI holder for zero-copy TIFF 6.0 encoding in `libomnipdf_core.so`.
 *
 * On Android, `nativeEncodeAndroidBitmap` locks `ARGB_8888` pixels in-place via
 * `AndroidBitmap_lockPixels` (`libjnigraphics`). On host JVM tests (or for alpha/non-`ARGB_8888`
 * bitmaps), `BaselineTiffEncoder` streams strips through a single reusable `DirectByteBuffer`.
 */
internal object NativeTiffBridge {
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
    external fun nativeSupportsAndroidBitmapLock(): Boolean

    @JvmStatic
    external fun nativeEncodeAndroidBitmap(
        outputPath: String,
        bitmap: Bitmap,
        dpi: Int,
        rowsPerStrip: Int
    ): String?

    @JvmStatic
    external fun nativeOpenStream(
        outputPath: String,
        width: Int,
        height: Int,
        dpi: Int,
        rowsPerStrip: Int
    ): Long

    @JvmStatic
    external fun nativeWriteStripArgbDirect(
        handle: Long,
        argbDirectBuffer: ByteBuffer,
        byteLength: Int,
        width: Int,
        stripRows: Int
    ): String?

    @JvmStatic
    external fun nativeFinishStream(handle: Long): String?

    @JvmStatic
    external fun nativeAbortStream(handle: Long)
}
