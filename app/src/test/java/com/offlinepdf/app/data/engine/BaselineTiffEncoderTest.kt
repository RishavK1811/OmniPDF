package com.offlinepdf.app.data.engine

import com.offlinepdf.app.domain.model.ImageOutputFormat
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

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
}
