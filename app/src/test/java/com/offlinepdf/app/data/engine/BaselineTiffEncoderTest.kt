package com.offlinepdf.app.data.engine

import com.offlinepdf.app.domain.model.ImageOutputFormat
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import uniffi.omnipdf_core.packbitsEncode as rustPackbitsEncode
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Random

class BaselineTiffEncoderTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `packBits round-trips white runs, mixed edges, alternating bytes, and long sequences`() {
        val cases = listOf(
            // Long all-white run (> 128 bytes)
            ByteArray(350) { 0xFF.toByte() },
            // Long literal sequence (> 128 bytes, non-repeating)
            ByteArray(260) { i -> (i % 127).toByte() },
            // Alternating bytes
            ByteArray(200) { i -> if (i % 2 == 0) 0xAA.toByte() else 0x55.toByte() },
            // Mixed text/edges with embedded runs and literals
            byteArrayOf(
                0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(),
                0x10, 0x20, 0x30,
                0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
                0x42, 0x43, 0x42, 0x43,
                0xFF.toByte(), 0xFF.toByte()
            )
        )

        for (raw in cases) {
            val encoded = BaselineTiffEncoder.packBitsEncode(raw, raw.size)
            // Never emit the -128 (0x80) no-op control byte.
            var idx = 0
            while (idx < encoded.size) {
                val ctrl = encoded[idx++].toInt()
                assertTrue("PackBits must never emit -128", ctrl != -128)
                idx += if (ctrl >= 0) ctrl + 1 else 1
            }
            val decoded = BaselineTiffEncoder.packBitsDecode(encoded)
            assertArrayEquals(raw, decoded)
        }

        // All-white 350 bytes should compress drastically via PackBits.
        val white = ByteArray(350) { 0xFF.toByte() }
        val whiteEncoded = BaselineTiffEncoder.packBitsEncode(white, white.size)
        assertTrue(whiteEncoded.size < 16)
    }

    @Test
    fun `encoded TIFF has valid LE header, ascending IFD tags, exact metadata, and bounded strips`() {
        val width = 80
        val height = 140 // Forces 3 strips (64 + 64 + 12 rows)
        val dpi = 300
        val tempDir = tempFolder.newFolder("tiff_tmp")
        val baos = ByteArrayOutputStream()

        BaselineTiffEncoder.encodeRgb(
            width = width,
            height = height,
            targetDpi = dpi,
            tempDir = tempDir,
            outputStream = baos,
            readRowArgb = { y, row ->
                for (x in 0 until width) {
                    row[x] = if ((x + y) % 5 == 0) 0xFF102030.toInt() else 0xFFFFFFFF.toInt()
                }
            }
        )

        // Temp file must be deleted cleanly immediately after streaming.
        assertTrue(tempDir.listFiles().isNullOrEmpty())

        val bytes = baos.toByteArray()
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)

        // Header: 'I', 'I', 42, ifdOffset
        assertEquals('I'.code.toByte(), bytes[0])
        assertEquals('I'.code.toByte(), bytes[1])
        assertEquals(42, buf.getShort(2).toInt() and 0xFFFF)
        val ifdOffset = buf.getInt(4)
        assertTrue(ifdOffset > 8 && ifdOffset < bytes.size)

        // IFD entries
        val entryCount = buf.getShort(ifdOffset).toInt() and 0xFFFF
        assertEquals(13, entryCount)

        val tags = mutableListOf<Int>()
        val tagValues = mutableMapOf<Int, Triple<Int, Int, Int>>() // tag -> (type, count, valOrOffset)
        var pos = ifdOffset + 2
        for (i in 0 until entryCount) {
            val tag = buf.getShort(pos).toInt() and 0xFFFF
            val type = buf.getShort(pos + 2).toInt() and 0xFFFF
            val count = buf.getInt(pos + 4)
            val valOrOffset = buf.getInt(pos + 8)
            tags += tag
            tagValues[tag] = Triple(type, count, valOrOffset)
            pos += 12
        }

        // Next IFD offset must be 0.
        assertEquals(0, buf.getInt(pos))

        // Strictly ascending numerical tag ID order.
        val expectedTags = listOf(256, 257, 258, 259, 262, 273, 277, 278, 279, 282, 283, 284, 296)
        assertEquals(expectedTags, tags)

        // Exact metadata assertions.
        assertEquals(width, tagValues[256]!!.third)
        assertEquals(height, tagValues[257]!!.third)
        assertEquals(3, tagValues[258]!!.second)
        assertEquals(32773, tagValues[259]!!.third) // PackBits
        assertEquals(2, tagValues[262]!!.third) // RGB
        assertEquals(3, tagValues[277]!!.third) // SamplesPerPixel
        assertEquals(64, tagValues[278]!!.third) // RowsPerStrip
        assertEquals(1, tagValues[284]!!.third) // Chunky
        assertEquals(2, tagValues[296]!!.third) // Inch

        // BitsPerSample = [8, 8, 8]
        val bpsOff = tagValues[258]!!.third
        assertEquals(8, buf.getShort(bpsOff).toInt() and 0xFFFF)
        assertEquals(8, buf.getShort(bpsOff + 2).toInt() and 0xFFFF)
        assertEquals(8, buf.getShort(bpsOff + 4).toInt() and 0xFFFF)

        // XResolution / YResolution = 300 / 1
        val xResOff = tagValues[282]!!.third
        assertEquals(dpi, buf.getInt(xResOff))
        assertEquals(1, buf.getInt(xResOff + 4))
        val yResOff = tagValues[283]!!.third
        assertEquals(dpi, buf.getInt(yResOff))
        assertEquals(1, buf.getInt(yResOff + 4))

        // All 3 strip offsets and byte counts must stay strictly within file bounds.
        val stripCount = tagValues[273]!!.second
        assertEquals(3, stripCount)
        assertEquals(stripCount, tagValues[279]!!.second)
        val offsetsTable = tagValues[273]!!.third
        val countsTable = tagValues[279]!!.third
        for (s in 0 until stripCount) {
            val sOff = buf.getInt(offsetsTable + s * 4)
            val sLen = buf.getInt(countsTable + s * 4)
            assertTrue(sOff >= 8)
            assertTrue(sLen > 0)
            assertTrue(sOff + sLen <= bytes.size)
        }
    }

    @Test
    fun `format metadata maps JPG PNG and TIFF to exact extensions and MIME types`() {
        assertEquals("jpg", ImageOutputFormat.JPG.extension)
        assertEquals("image/jpeg", ImageOutputFormat.JPG.mimeType)
        assertEquals("png", ImageOutputFormat.PNG.extension)
        assertEquals("image/png", ImageOutputFormat.PNG.mimeType)
        assertEquals("tif", ImageOutputFormat.TIFF.extension)
        assertEquals("image/tiff", ImageOutputFormat.TIFF.mimeType)
    }

    @Test
    fun `odd-length PackBits strip still aligns value tables and IFD on even byte offsets`() {
        val width = 3
        val height = 65 // 2 strips -> strip 1 (64 rows), strip 2 (1 row)
        val tempDir = tempFolder.newFolder("tiff_align_tmp")
        val baos = ByteArrayOutputStream()

        // Construct deterministic alternating pixels producing odd-length compressed strip bytes
        BaselineTiffEncoder.encodeRgb(
            width = width,
            height = height,
            targetDpi = 150,
            tempDir = tempDir,
            outputStream = baos,
            readRowArgb = { y, row ->
                for (x in 0 until width) {
                    val v = (x * 73 + y * 19) and 0xFF
                    row[x] = (0xFF shl 24) or (v shl 16) or (((v + 37) and 0xFF) shl 8) or ((v + 91) and 0xFF)
                }
            }
        )

        val bytes = baos.toByteArray()
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val ifdOffset = buf.getInt(4).toLong() and 0xFFFF_FFFFL
        assertEquals("IFD offset must be even", 0L, ifdOffset % 2L)

        val entryCount = buf.getShort(ifdOffset.toInt()).toInt() and 0xFFFF
        val offsets = mutableMapOf<Int, Pair<Int, Long>>() // tag -> (count, valueOrOffset)
        var pos = ifdOffset.toInt() + 2
        repeat(entryCount) {
            val tag = buf.getShort(pos).toInt() and 0xFFFF
            val count = buf.getInt(pos + 4)
            val valOrOff = buf.getInt(pos + 8).toLong() and 0xFFFF_FFFFL
            offsets[tag] = count to valOrOff
            pos += 12
        }

        // All out-of-line tables must be even-aligned per TIFF 6.0
        for (tag in listOf(
            BaselineTiffEncoder.TAG_BITS_PER_SAMPLE,
            BaselineTiffEncoder.TAG_STRIP_OFFSETS,
            BaselineTiffEncoder.TAG_STRIP_BYTE_COUNTS,
            BaselineTiffEncoder.TAG_X_RESOLUTION,
            BaselineTiffEncoder.TAG_Y_RESOLUTION
        )) {
            val off = offsets[tag]!!.second
            assertEquals("Tag $tag table offset ($off) must be even", 0L, off % 2L)
        }

        // Verify strips round-trip back to exact RGB bytes
        val stripCount = offsets[BaselineTiffEncoder.TAG_STRIP_OFFSETS]!!.first
        val offTable = offsets[BaselineTiffEncoder.TAG_STRIP_OFFSETS]!!.second.toInt()
        val cntTable = offsets[BaselineTiffEncoder.TAG_STRIP_BYTE_COUNTS]!!.second.toInt()
        var decodedBytes = 0
        for (s in 0 until stripCount) {
            val sOff = buf.getInt(offTable + s * 4)
            val sLen = buf.getInt(cntTable + s * 4)
            val decoded = BaselineTiffEncoder.packBitsDecode(bytes.copyOfRange(sOff, sOff + sLen))
            decodedBytes += decoded.size
        }
        assertEquals(width * height * 3, decodedBytes)
    }

    private fun assertRustMatchesKotlinReference(
        label: String,
        width: Int,
        height: Int,
        dpi: Int,
        pixelAt: (x: Int, y: Int) -> Int
    ): ByteArray {
        assertTrue("Rust backend must be active for parity test", BaselineTiffEncoder.isRustBackendAvailable())
        assertTrue(
            "AndroidBitmap_lockPixels must report false on host JVM",
            !NativeTiffBridge.nativeSupportsAndroidBitmapLock()
        )

        val rustTemp = tempFolder.newFolder("rust_$label")
        val kotlinTemp = tempFolder.newFolder("kotlin_$label")
        val rustOut = ByteArrayOutputStream()
        val kotlinOut = ByteArrayOutputStream()

        BaselineTiffEncoder.encodeRgb(
            width = width,
            height = height,
            targetDpi = dpi,
            tempDir = rustTemp,
            outputStream = rustOut,
            readRowArgb = { y, row ->
                for (x in 0 until width) row[x] = pixelAt(x, y)
            }
        )
        assertTrue("Expected encodeRgb($label) to use Rust backend", BaselineTiffEncoder.lastEncodeUsedRust)
        assertTrue("Rust temp directory must be empty after encode", rustTemp.listFiles().isNullOrEmpty())

        BaselineTiffEncoder.encodeKotlinReference(
            width = width,
            height = height,
            targetDpi = dpi,
            tempDir = kotlinTemp,
            outputStream = kotlinOut,
            readRowArgb = { y, row ->
                for (x in 0 until width) row[x] = pixelAt(x, y)
            }
        )
        assertTrue("Kotlin temp directory must be empty after encode", kotlinTemp.listFiles().isNullOrEmpty())

        val rustBytes = rustOut.toByteArray()
        val kotlinBytes = kotlinOut.toByteArray()
        assertArrayEquals("TIFF bytes mismatch for $label", kotlinBytes, rustBytes)
        return rustBytes
    }

    @Test
    fun `rust backend is active and matches kotlin PackBits byte-for-byte`() {
        assertTrue(BaselineTiffEncoder.isRustBackendAvailable())
        val rng = Random(20261229L)
        val cases = listOf(
            ByteArray(0),
            ByteArray(350) { 0xFF.toByte() },
            ByteArray(128) { 0x7A.toByte() },
            ByteArray(129) { 0x7A.toByte() },
            ByteArray(128) { i -> i.toByte() },
            ByteArray(129) { i -> i.toByte() },
            ByteArray(513) { rng.nextInt(256).toByte() },
            ByteArray(200) { i -> if (i % 2 == 0) 0xAA.toByte() else 0x55.toByte() },
            byteArrayOf(
                0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(),
                0x10, 0x20, 0x30,
                0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
                0x42, 0x43, 0x42, 0x43,
                0xFF.toByte(), 0xFF.toByte()
            )
        )
        for (raw in cases) {
            val expected = BaselineTiffEncoder.packBitsEncode(raw, raw.size)
            val actual = rustPackbitsEncode(raw)
            assertArrayEquals(expected, actual)
        }
    }

    @Test
    fun `rust TIFF matches kotlin reference bit-for-bit across solid, random, mixed, odd, and 1x1 cases`() {
        // 1. Solid color bitmap (max PackBits replicate runs)
        assertRustMatchesKotlinReference("solid", width = 64, height = 70, dpi = 300) { _, _ ->
            0xFFABCDEF.toInt()
        }

        // 2. Pseudo-random / high-entropy bitmap (max PackBits literal runs)
        val rng = Random(42L)
        val randW = 47
        val randH = 68
        val randPixels = IntArray(randW * randH) { 0xFF000000.toInt() or rng.nextInt(0x0100_0000) }
        assertRustMatchesKotlinReference("random", width = randW, height = randH, dpi = 200) { x, y ->
            randPixels[y * randW + x]
        }

        // 3. Mixed repeating + literal rows across multiple strips (3 strips: 64 + 64 + 12)
        assertRustMatchesKotlinReference("mixed", width = 80, height = 140, dpi = 300) { x, y ->
            if (y % 4 == 0) {
                0xFFFFFFFF.toInt()
            } else {
                val r = (x * 31 + y * 7) and 0xFF
                val g = (x * 13 + y * 29) and 0xFF
                val b = (x * 5 + y * 17) and 0xFF
                (0x80 shl 24) or (r shl 16) or (g shl 8) or b
            }
        }

        // 4. Odd-width / odd-height bitmap triggering odd-length PackBits strips + verify even alignment
        val oddBytes = assertRustMatchesKotlinReference("odd_align", width = 3, height = 65, dpi = 150) { x, y ->
            val v = (x * 73 + y * 19) and 0xFF
            (0xFF shl 24) or (v shl 16) or (((v + 37) and 0xFF) shl 8) or ((v + 91) and 0xFF)
        }
        val oddBuf = ByteBuffer.wrap(oddBytes).order(ByteOrder.LITTLE_ENDIAN)
        val oddIfdOffset = oddBuf.getInt(4).toLong() and 0xFFFF_FFFFL
        assertEquals("IFD offset must be even", 0L, oddIfdOffset % 2L)
        val oddEntryCount = oddBuf.getShort(oddIfdOffset.toInt()).toInt() and 0xFFFF
        var oddPos = oddIfdOffset.toInt() + 2
        repeat(oddEntryCount) {
            val tag = oddBuf.getShort(oddPos).toInt() and 0xFFFF
            val valOrOff = oddBuf.getInt(oddPos + 8).toLong() and 0xFFFF_FFFFL
            if (tag in setOf(
                    BaselineTiffEncoder.TAG_BITS_PER_SAMPLE,
                    BaselineTiffEncoder.TAG_STRIP_OFFSETS,
                    BaselineTiffEncoder.TAG_STRIP_BYTE_COUNTS,
                    BaselineTiffEncoder.TAG_X_RESOLUTION,
                    BaselineTiffEncoder.TAG_Y_RESOLUTION
                )
            ) {
                assertEquals("Tag $tag table offset must be even", 0L, valOrOff % 2L)
            }
            oddPos += 12
        }

        // 5. Minimal 1x1 bitmap across different DPI values (150 and 300)
        assertRustMatchesKotlinReference("1x1_150", width = 1, height = 1, dpi = 150) { _, _ ->
            0xFF123456.toInt()
        }
        assertRustMatchesKotlinReference("1x1_300", width = 1, height = 1, dpi = 300) { _, _ ->
            0xFF123456.toInt()
        }
    }
}
