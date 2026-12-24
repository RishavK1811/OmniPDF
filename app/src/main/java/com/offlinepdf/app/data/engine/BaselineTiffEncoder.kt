package com.offlinepdf.app.data.engine

import android.graphics.Bitmap
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import kotlin.math.min

/**
 * Zero-dependency, pure-Kotlin Little-Endian (`"II"`, magic `42`) Baseline TIFF 6.0 RGB encoder
 * with lossless PackBits compression (`Compression = 32773`).
 *
 * Streams rows in bounded strips of [ROWS_PER_STRIP] (`64`) using a single reusable row buffer so
 * high-DPI (300 DPI A4) exports never allocate a full-page pixel array in RAM.
 */
object BaselineTiffEncoder {

    const val ROWS_PER_STRIP = 64
    const val COMPRESSION_PACKBITS = 32773
    const val PHOTOMETRIC_RGB = 2
    const val SAMPLES_PER_PIXEL_RGB = 3
    const val PLANAR_CHUNKY = 1
    const val RESOLUTION_UNIT_INCH = 2

    const val TAG_IMAGE_WIDTH = 256
    const val TAG_IMAGE_LENGTH = 257
    const val TAG_BITS_PER_SAMPLE = 258
    const val TAG_COMPRESSION = 259
    const val TAG_PHOTOMETRIC_INTERPRETATION = 262
    const val TAG_STRIP_OFFSETS = 273
    const val TAG_SAMPLES_PER_PIXEL = 277
    const val TAG_ROWS_PER_STRIP = 278
    const val TAG_STRIP_BYTE_COUNTS = 279
    const val TAG_X_RESOLUTION = 282
    const val TAG_Y_RESOLUTION = 283
    const val TAG_PLANAR_CONFIGURATION = 284
    const val TAG_RESOLUTION_UNIT = 296

    private const val TYPE_SHORT = 3
    private const val TYPE_LONG = 4
    private const val TYPE_RATIONAL = 5

    private const val MAX_PACKBITS_CHUNK = 128
    private const val STREAM_COPY_BUFFER = 16 * 1024

    /**
     * Encodes an Android [bitmap] row-by-row into a Baseline TIFF 6.0 RGB PackBits file inside
     * [tempDir], streams it to [outputStream], and deletes the temporary file in `finally`.
     */
    fun encodeBitmap(
        bitmap: Bitmap,
        targetDpi: Int,
        tempDir: File,
        outputStream: OutputStream
    ) {
        val width = bitmap.width
        val height = bitmap.height
        encodeRgb(
            width = width,
            height = height,
            targetDpi = targetDpi,
            tempDir = tempDir,
            outputStream = outputStream,
            readRowArgb = { y, rowBuffer ->
                bitmap.getPixels(rowBuffer, 0, width, 0, y, width, 1)
            }
        )
    }

    /**
     * Pure-JVM TIFF 6.0 RGB PackBits encoder using a row-streaming callback so full-image
     * pixel arrays are never allocated and encoding can be unit-tested without Robolectric.
     */
    fun encodeRgb(
        width: Int,
        height: Int,
        targetDpi: Int,
        tempDir: File,
        outputStream: OutputStream,
        readRowArgb: (y: Int, rowBuffer: IntArray) -> Unit
    ) {
        require(width > 0 && height > 0) { "TIFF dimensions must be positive." }
        val safeDpi = targetDpi.coerceAtLeast(1)

        if (!tempDir.exists() && !tempDir.mkdirs()) {
            throw IllegalStateException("Unable to create temporary TIFF directory: ${tempDir.absolutePath}")
        }

        val tempFile = File.createTempFile("tiff_out_", ".tif", tempDir)
        try {
            val stripCount = (height + ROWS_PER_STRIP - 1) / ROWS_PER_STRIP
            val stripOffsets = IntArray(stripCount)
            val stripByteCounts = IntArray(stripCount)
            val rowPixels = IntArray(width)
            val maxStripRawBytes = min(ROWS_PER_STRIP, height) * width * SAMPLES_PER_PIXEL_RGB
            val stripRaw = ByteArray(maxStripRawBytes)

            RandomAccessFile(tempFile, "rw").use { raf ->
                // 1. Reserve 8-byte Little-Endian TIFF header ("II", 42, placeholder IFD offset).
                raf.writeByte('I'.code)
                raf.writeByte('I'.code)
                writeUInt16LE(raf, 42)
                writeUInt32LE(raf, 0)

                // 2. Encode and write strips sequentially (64 rows max per strip).
                for (stripIdx in 0 until stripCount) {
                    val startY = stripIdx * ROWS_PER_STRIP
                    val rowsInStrip = min(ROWS_PER_STRIP, height - startY)
                    var rawPos = 0
                    for (dy in 0 until rowsInStrip) {
                        readRowArgb(startY + dy, rowPixels)
                        for (x in 0 until width) {
                            val argb = rowPixels[x]
                            stripRaw[rawPos++] = ((argb ushr 16) and 0xFF).toByte()
                            stripRaw[rawPos++] = ((argb ushr 8) and 0xFF).toByte()
                            stripRaw[rawPos++] = (argb and 0xFF).toByte()
                        }
                    }

                    val compressed = packBitsEncode(stripRaw, rawPos)
                    val offset = raf.filePointer.toInt()
                    raf.write(compressed)
                    stripOffsets[stripIdx] = offset
                    stripByteCounts[stripIdx] = compressed.size
                }

                // 3. Write out-of-line tag values before the IFD (keeps offsets simple & aligned).
                val bitsPerSampleOffset = raf.filePointer.toInt()
                writeUInt16LE(raf, 8)
                writeUInt16LE(raf, 8)
                writeUInt16LE(raf, 8)

                val xResOffset = raf.filePointer.toInt()
                writeUInt32LE(raf, safeDpi)
                writeUInt32LE(raf, 1)

                val yResOffset = raf.filePointer.toInt()
                writeUInt32LE(raf, safeDpi)
                writeUInt32LE(raf, 1)

                val stripOffsetsFieldValue = if (stripCount == 1) {
                    stripOffsets[0]
                } else {
                    val tableOffset = raf.filePointer.toInt()
                    for (off in stripOffsets) writeUInt32LE(raf, off)
                    tableOffset
                }

                val stripByteCountsFieldValue = if (stripCount == 1) {
                    stripByteCounts[0]
                } else {
                    val tableOffset = raf.filePointer.toInt()
                    for (cnt in stripByteCounts) writeUInt32LE(raf, cnt)
                    tableOffset
                }

                // 4. Write IFD entries in strictly ascending numerical tag ID order.
                val ifdOffset = raf.filePointer.toInt()
                writeUInt16LE(raf, 13)
                writeIfdEntry(raf, TAG_IMAGE_WIDTH, TYPE_LONG, 1, width)
                writeIfdEntry(raf, TAG_IMAGE_LENGTH, TYPE_LONG, 1, height)
                writeIfdEntry(raf, TAG_BITS_PER_SAMPLE, TYPE_SHORT, 3, bitsPerSampleOffset)
                writeIfdEntry(raf, TAG_COMPRESSION, TYPE_SHORT, 1, COMPRESSION_PACKBITS)
                writeIfdEntry(raf, TAG_PHOTOMETRIC_INTERPRETATION, TYPE_SHORT, 1, PHOTOMETRIC_RGB)
                writeIfdEntry(raf, TAG_STRIP_OFFSETS, TYPE_LONG, stripCount, stripOffsetsFieldValue)
                writeIfdEntry(raf, TAG_SAMPLES_PER_PIXEL, TYPE_SHORT, 1, SAMPLES_PER_PIXEL_RGB)
                writeIfdEntry(raf, TAG_ROWS_PER_STRIP, TYPE_LONG, 1, ROWS_PER_STRIP)
                writeIfdEntry(raf, TAG_STRIP_BYTE_COUNTS, TYPE_LONG, stripCount, stripByteCountsFieldValue)
                writeIfdEntry(raf, TAG_X_RESOLUTION, TYPE_RATIONAL, 1, xResOffset)
                writeIfdEntry(raf, TAG_Y_RESOLUTION, TYPE_RATIONAL, 1, yResOffset)
                writeIfdEntry(raf, TAG_PLANAR_CONFIGURATION, TYPE_SHORT, 1, PLANAR_CHUNKY)
                writeIfdEntry(raf, TAG_RESOLUTION_UNIT, TYPE_SHORT, 1, RESOLUTION_UNIT_INCH)
                // Next IFD offset = 0 (single-page baseline TIFF).
                writeUInt32LE(raf, 0)

                // 5. Patch header bytes 4..7 with the exact IFD offset.
                raf.seek(4L)
                writeUInt32LE(raf, ifdOffset)
            }

            // 6. Stream completed TIFF file to destination OutputStream.
            BufferedInputStream(FileInputStream(tempFile)).use { input ->
                val buffer = ByteArray(STREAM_COPY_BUFFER)
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    outputStream.write(buffer, 0, read)
                }
                outputStream.flush()
            }
        } finally {
            if (tempFile.exists()) {
                tempFile.delete()
            }
        }
    }

    /**
     * Pure Kotlin TIFF PackBits (RFC / TIFF 6.0 §9) lossless encoder.
     *
     * Encodes runs of up to 128 identical bytes and literal chunks of up to 128 bytes.
     * Never emits the `-128` (`0x80`) no-op control byte.
     */
    fun packBitsEncode(raw: ByteArray, length: Int = raw.size): ByteArray {
        require(length in 0..raw.size) { "length out of range: $length" }
        if (length == 0) return ByteArray(0)

        val out = ByteArrayOutputStream(length)
        var i = 0
        while (i < length) {
            // Measure identical-byte run starting at i (max 128).
            var runLen = 1
            val current = raw[i]
            while (i + runLen < length && runLen < MAX_PACKBITS_CHUNK && raw[i + runLen] == current) {
                runLen++
            }

            if (runLen >= 3) {
                // Replicate run: control byte = -(runLen - 1) = (257 - runLen) in unsigned byte.
                out.write((257 - runLen) and 0xFF)
                out.write(current.toInt() and 0xFF)
                i += runLen
            } else {
                // Literal sequence until a run of >= 3 bytes begins or 128 literals reached.
                val litStart = i
                var litLen = 0
                while (i < length && litLen < MAX_PACKBITS_CHUNK) {
                    if (i + 2 < length && raw[i] == raw[i + 1] && raw[i] == raw[i + 2]) {
                        break
                    }
                    i++
                    litLen++
                }
                if (litLen == 0) {
                    // Safety fallback (unreachable when runLen < 3).
                    litLen = 1
                    i++
                }
                out.write((litLen - 1) and 0xFF)
                out.write(raw, litStart, litLen)
            }
        }
        return out.toByteArray()
    }

    /**
     * Pure Kotlin TIFF PackBits decoder (used by unit tests for exact round-trip verification).
     */
    internal fun packBitsDecode(encoded: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        var i = 0
        while (i < encoded.size) {
            val header = encoded[i++].toInt() // signed -128..127
            when {
                header in 0..127 -> {
                    val count = header + 1
                    require(i + count <= encoded.size) { "Truncated PackBits literal chunk." }
                    out.write(encoded, i, count)
                    i += count
                }

                header in -127..-1 -> {
                    val count = 1 - header
                    require(i < encoded.size) { "Truncated PackBits run byte." }
                    val value = encoded[i++].toInt() and 0xFF
                    repeat(count) { out.write(value) }
                }

                // -128 is a no-op per TIFF 6.0 §9.
                else -> Unit
            }
        }
        return out.toByteArray()
    }

    private fun writeIfdEntry(
        raf: RandomAccessFile,
        tag: Int,
        type: Int,
        count: Int,
        valueOrOffset: Int
    ) {
        writeUInt16LE(raf, tag)
        writeUInt16LE(raf, type)
        writeUInt32LE(raf, count)
        writeUInt32LE(raf, valueOrOffset)
    }

    private fun writeUInt16LE(raf: RandomAccessFile, value: Int) {
        raf.writeByte(value and 0xFF)
        raf.writeByte((value ushr 8) and 0xFF)
    }

    private fun writeUInt32LE(raf: RandomAccessFile, value: Int) {
        raf.writeByte(value and 0xFF)
        raf.writeByte((value ushr 8) and 0xFF)
        raf.writeByte((value ushr 16) and 0xFF)
        raf.writeByte((value ushr 24) and 0xFF)
    }
}
