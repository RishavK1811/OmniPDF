package com.offlinepdf.app.data.engine.docx

import android.content.Context
import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import com.offlinepdf.app.data.repository.FileStorageHelper
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DocxToPdfEngineTest {

    @Test
    fun `computeInSampleSize scales tall images by height not only width`() {
        val sampleSize = DocxToPdfEngine.computeInSampleSize(
            rawWidth = 500,
            rawHeight = 10_000,
            maxEdge = DocxSecurityLimits.MAX_IMAGE_DECODE_WIDTH_PX
        )
        assertEquals(8, sampleSize)

        val wideSampleSize = DocxToPdfEngine.computeInSampleSize(
            rawWidth = 10_000,
            rawHeight = 500,
            maxEdge = DocxSecurityLimits.MAX_IMAGE_DECODE_WIDTH_PX
        )
        assertEquals(8, wideSampleSize)
    }

    @Test
    fun `decodeSampledBitmap downscales tall PNG to max edge and rejects oversized dimensions`() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val engine = DocxToPdfEngine(
            context = context,
            fileStorageHelper = FileStorageHelper(context),
            ioDispatcher = StandardTestDispatcher()
        )

        val tallBitmap = Bitmap.createBitmap(100, 2600, Bitmap.Config.ARGB_8888)
        val tallPngBytes = ByteArrayOutputStream().use { out ->
            tallBitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            tallBitmap.recycle()
            out.toByteArray()
        }

        val decoded = engine.decodeSampledBitmap(tallPngBytes)
        assertNotNull(decoded)
        try {
            assertTrue(
                "Expected height <= ${DocxSecurityLimits.MAX_IMAGE_DECODE_WIDTH_PX}, got ${decoded!!.height}",
                decoded.height <= DocxSecurityLimits.MAX_IMAGE_DECODE_WIDTH_PX
            )
            assertTrue(decoded.width in 1..DocxSecurityLimits.MAX_IMAGE_DECODE_WIDTH_PX)
        } finally {
            decoded?.recycle()
        }

        // Minimal PNG header claiming 20,000 x 20,000 pixels must be rejected before decode
        val bombPng = byteArrayOf(
            0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
            0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
            0x00, 0x00, 0x4E, 0x20, // width = 20000
            0x00, 0x00, 0x4E, 0x20, // height = 20000
            0x08, 0x02, 0x00, 0x00, 0x00,
            0x00, 0x00, 0x00, 0x00
        )
        assertNull(engine.decodeSampledBitmap(bombPng))
    }
}
