package com.offlinepdf.app.data.engine

import java.nio.ByteBuffer

/**
 * Isolated JNI holder for zero-copy offline document edge detection in `libomnipdf_core.so`.
 *
 * Results are written into a caller-supplied `FloatArray(8)` (`[tlX, tlY, trX, trY, brX, brY, blX, blY]`)
 * to avoid per-frame object allocation on CameraX `ImageAnalysis` streams.
 */
internal object NativeEdgeBridge {
    private val loadResult: Boolean by lazy {
        try {
            System.loadLibrary("omnipdf_core")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        }
    }

    private val androidBitmapLockSupported: Boolean by lazy {
        if (!loadResult) {
            false
        } else {
            try {
                nativeSupportsAndroidBitmapLock()
            } catch (_: UnsatisfiedLinkError) {
                false
            }
        }
    }

    fun isAvailable(): Boolean = loadResult

    fun isAndroidBitmapLockSupported(): Boolean = androidBitmapLockSupported

    @JvmStatic
    external fun nativeSupportsAndroidBitmapLock(): Boolean

    @JvmStatic
    external fun nativeDetectFromDirectYBuffer(
        yBuffer: ByteBuffer,
        position: Int,
        limit: Int,
        width: Int,
        height: Int,
        rowStride: Int,
        pixelStride: Int,
        rotationDegrees: Int,
        maxAnalysisEdge: Int,
        outCorners: FloatArray
    ): Boolean

    @JvmStatic
    external fun nativeDetectFromYPlane(
        yPlane: ByteArray,
        width: Int,
        height: Int,
        rowStride: Int,
        pixelStride: Int,
        rotationDegrees: Int,
        maxAnalysisEdge: Int,
        outCorners: FloatArray
    ): Boolean

    @JvmStatic
    external fun nativeDetectFromAndroidBitmap(
        bitmap: Any,
        maxAnalysisEdge: Int,
        outCorners: FloatArray
    ): Boolean

    @JvmStatic
    external fun nativeDetectFromArgbPixels(
        pixels: IntArray,
        width: Int,
        height: Int,
        maxAnalysisEdge: Int,
        outCorners: FloatArray
    ): Boolean
}
