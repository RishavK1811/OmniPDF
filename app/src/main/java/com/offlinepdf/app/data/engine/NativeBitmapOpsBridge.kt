package com.offlinepdf.app.data.engine

/**
 * Isolated JNI holder for zero-copy bitmap alpha bounding-box scans in `libomnipdf_core.so`.
 *
 * Writes inclusive `[minX, minY, maxX, maxY]` bounds into a caller-supplied `IntArray(4)`.
 */
internal object NativeBitmapOpsBridge {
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
                nativeIsAndroidBitmapLockSupported()
            } catch (_: UnsatisfiedLinkError) {
                false
            }
        }
    }

    fun isAvailable(): Boolean = loadResult

    fun isAndroidBitmapLockSupported(): Boolean = androidBitmapLockSupported

    @JvmStatic
    external fun nativeIsAndroidBitmapLockSupported(): Boolean

    @JvmStatic
    external fun nativeFindAlphaBoundsAndroidBitmap(
        bitmap: Any,
        alphaThreshold: Int,
        outBounds: IntArray
    ): Boolean

    @JvmStatic
    external fun nativeFindAlphaBoundsArgb(
        pixels: IntArray,
        width: Int,
        height: Int,
        alphaThreshold: Int,
        outBounds: IntArray
    ): Boolean
}
