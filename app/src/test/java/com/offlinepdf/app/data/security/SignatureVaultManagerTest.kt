package com.offlinepdf.app.data.security

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SignatureVaultManagerTest {

    private lateinit var isolatedRoot: File
    private lateinit var isolatedFilesDir: File
    private lateinit var isolatedContext: Context
    private lateinit var manager: SignatureVaultManager

    @Before
    fun setUp() {
        val baseContext = ApplicationProvider.getApplicationContext<Context>()
        isolatedRoot = File(baseContext.filesDir, "sig_vault_test_${System.nanoTime()}").apply {
            mkdirs()
        }
        isolatedFilesDir = File(isolatedRoot, "files").apply { mkdirs() }
        isolatedContext = object : ContextWrapper(baseContext) {
            override fun getFilesDir(): File = isolatedFilesDir
        }
        manager = SignatureVaultManager(isolatedContext, Dispatchers.IO)
    }

    @After
    fun tearDown() {
        isolatedRoot.deleteRecursively()
    }

    private fun createInkBitmap(width: Int = 200, height: Int = 100): Bitmap {
        val pixels = IntArray(width * height)
        val yStart = (height * 0.3f).toInt()
        val yEnd = (height * 0.7f).toInt()
        val xStart = (width * 0.2f).toInt()
        val xEnd = (width * 0.8f).toInt()
        for (y in yStart until yEnd) {
            val row = y * width
            for (x in xStart until xEnd) {
                pixels[row + x] = Color.BLACK
            }
        }
        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
    }

    @Test
    fun `enforces max 20 saved signatures cap`() = runTest {
        val bmp = createInkBitmap()
        repeat(SignatureVaultManager.MAX_SAVED_SIGNATURES) { idx ->
            val res = manager.saveSignature("Sig $idx", bmp)
            assertTrue("Expected save #$idx to succeed", res.isSuccess)
        }
        assertEquals(SignatureVaultManager.MAX_SAVED_SIGNATURES, manager.listSignatures().size)

        val overflow = manager.saveSignature("Sig overflow", bmp)
        assertTrue(overflow.isFailure)
        assertTrue(overflow.exceptionOrNull() is IllegalStateException)
        assertEquals(SignatureVaultManager.MAX_SAVED_SIGNATURES, manager.listSignatures().size)
    }

    @Test
    fun `cropTransparentBounds safely scales down bitmaps exceeding pixel ceiling`() {
        // 300 x 300 = 90_000 pixels > custom 10_000 maxPixels cap.
        val bmp = createInkBitmap(width = 300, height = 300)
        val cropped = SignatureVaultManager.cropTransparentBounds(
            bitmap = bmp,
            paddingPx = 4,
            maxPixels = 10_000L
        )
        assertNotNull(cropped)
        assertTrue(cropped!!.width.toLong() * cropped.height.toLong() <= 10_000L)
    }

    @Test
    fun `readIndex filters invalid fileNames deduplicates ids and backs up corrupt json`() = runTest {
        val sigDir = File(isolatedFilesDir, "signatures").apply { mkdirs() }
        val validId = UUID.randomUUID().toString()
        val validFileName = "sig_$validId.png"
        File(sigDir, validFileName).writeBytes(byteArrayOf(1, 2, 3, 4))
        File(sigDir, "evil.png").writeBytes(byteArrayOf(1, 2, 3, 4))

        val mixedArray = JSONArray().apply {
            put(
                JSONObject().apply {
                    put("id", validId)
                    put("label", "Valid")
                    put("fileName", validFileName)
                    put("createdAt", 100L)
                    put("aspectRatio", 2.0)
                }
            )
            // Duplicate id -> must be ignored.
            put(
                JSONObject().apply {
                    put("id", validId)
                    put("label", "Duplicate")
                    put("fileName", validFileName)
                    put("createdAt", 200L)
                    put("aspectRatio", 2.0)
                }
            )
            // Path traversal / non-matching regex -> must be rejected.
            put(
                JSONObject().apply {
                    put("id", "bad1")
                    put("label", "Traversal")
                    put("fileName", "../secret.png")
                    put("createdAt", 300L)
                    put("aspectRatio", 2.0)
                }
            )
            put(
                JSONObject().apply {
                    put("id", "bad2")
                    put("label", "WrongName")
                    put("fileName", "evil.png")
                    put("createdAt", 400L)
                    put("aspectRatio", 2.0)
                }
            )
        }
        val indexFile = File(sigDir, "signatures.json")
        indexFile.writeText(mixedArray.toString())

        val listed = manager.listSignatures()
        assertEquals(1, listed.size)
        assertEquals(validId, listed.first().id)

        // Corrupt JSON -> backup must be preserved at signatures.json.corrupt.
        val corruptText = "{not valid json!!!"
        indexFile.writeText(corruptText)
        assertTrue(manager.listSignatures().isEmpty())
        val backupFile = File(sigDir, "signatures.json.corrupt")
        assertTrue(backupFile.exists())
        assertEquals(corruptText, backupFile.readText())
    }

    @Test
    fun `saveSignature deletes PNG if index write fails`() = runTest {
        var indexWriteAttempted = false
        val failingManager = SignatureVaultManager(
            context = isolatedContext,
            ioDispatcher = Dispatchers.IO,
            indexWriterOverride = { _, _ ->
                indexWriteAttempted = true
                throw IOException("simulated disk full")
            }
        )

        val result = failingManager.saveSignature("Will Fail", createInkBitmap())
        assertTrue(result.isFailure)
        assertTrue("Expected index write to be attempted after PNG save", indexWriteAttempted)

        val sigDir = File(isolatedFilesDir, "signatures")
        val remainingPngs = sigDir.listFiles()
            ?.filter { it.name.endsWith(".png") }
            .orEmpty()
        assertTrue("Expected orphan PNG to be deleted on index write failure, found $remainingPngs", remainingPngs.isEmpty())
    }

    @Test
    fun `rust alpha bounds scanner matches Kotlin reference across strokes, corners, empty, threshold, and recycled inputs`() {
        val useDirectBridge = SignatureVaultManager.isRustBackendAvailable()
        val sysBridgeClass = if (!useDirectBridge) {
            runCatching {
                ClassLoader.getSystemClassLoader()
                    .loadClass("com.offlinepdf.app.data.engine.NativeBitmapOpsBridge")
            }.getOrNull()
        } else {
            null
        }
        assertTrue(
            "Expected Rust bitmap-ops backend available on host JVM",
            useDirectBridge || sysBridgeClass != null
        )

        fun rustBounds(pixels: IntArray, w: Int, h: Int, threshold: Int): IntArray? {
            if (threshold >= 255) return null
            if (threshold < 0) return intArrayOf(0, 0, w - 1, h - 1)
            val out = IntArray(4)
            val found = if (useDirectBridge) {
                val bmp = Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
                try {
                    val method = Class.forName("com.offlinepdf.app.data.engine.NativeBitmapOpsBridge")
                        .getMethod(
                            "nativeFindAlphaBoundsArgb",
                            IntArray::class.java,
                            Int::class.javaPrimitiveType,
                            Int::class.javaPrimitiveType,
                            Int::class.javaPrimitiveType,
                            IntArray::class.java
                        )
                    method.invoke(null, pixels, w, h, threshold, out) as Boolean
                } finally {
                    bmp.recycle()
                }
            } else {
                val method = sysBridgeClass!!.getMethod(
                    "nativeFindAlphaBoundsArgb",
                    IntArray::class.java,
                    Int::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType,
                    IntArray::class.java
                )
                method.invoke(null, pixels, w, h, threshold, out) as Boolean
            }
            return if (found) out else null
        }

        // 1. Multi-stroke signature canvas
        val w = 240
        val h = 120
        val multi = IntArray(w * h)
        for (x in 30..90) multi[25 * w + x] = Color.argb(255, 10, 20, 30)
        for (x in 75..200) multi[88 * w + x] = Color.argb(180, 0, 0, 0)
        assertArrayEquals(
            SignatureVaultManager.findAlphaBoundsKotlin(multi, w, h, 8),
            rustBounds(multi, w, h, 8)
        )

        // 2. Single-pixel corner strokes (0,0) and (w-1, h-1)
        val corners = IntArray(w * h)
        corners[0] = Color.argb(9, 0, 0, 0)
        corners[(h - 1) * w + (w - 1)] = Color.argb(255, 0, 0, 0)
        assertArrayEquals(
            intArrayOf(0, 0, w - 1, h - 1),
            rustBounds(corners, w, h, 8)
        )
        assertArrayEquals(
            SignatureVaultManager.findAlphaBoundsKotlin(corners, w, h, 8),
            rustBounds(corners, w, h, 8)
        )

        // 3. Fully transparent canvas -> both return null
        val empty = IntArray(w * h)
        assertNull(SignatureVaultManager.findAlphaBoundsKotlin(empty, w, h, 8))
        assertNull(rustBounds(empty, w, h, 8))

        // 4. Threshold boundary (alpha == 8 excluded, alpha == 9 included)
        val boundary = IntArray(w * h)
        boundary[10 * w + 10] = Color.argb(8, 0, 0, 0)
        assertNull(SignatureVaultManager.findAlphaBoundsKotlin(boundary, w, h, 8))
        assertNull(rustBounds(boundary, w, h, 8))
        boundary[50 * w + 100] = Color.argb(9, 0, 0, 0)
        assertArrayEquals(
            SignatureVaultManager.findAlphaBoundsKotlin(boundary, w, h, 8),
            rustBounds(boundary, w, h, 8)
        )

        // 5. Recycled bitmap returns null safely without throwing
        val recycled = createInkBitmap(40, 20)
        recycled.recycle()
        assertNull(SignatureVaultManager.cropTransparentBounds(recycled))
        assertNull(SignatureVaultManager.findAlphaBoundsKotlin(recycled))

        // 6. Direct Bitmap crop path matches Kotlin bounds when bridge loaded in this sandbox
        val inkBmp = createInkBitmap(200, 100)
        val cropped = SignatureVaultManager.cropTransparentBounds(inkBmp, paddingPx = 0, alphaThreshold = 8)
        assertNotNull(cropped)
        if (useDirectBridge) {
            assertTrue("Expected Rust alpha trim backend to run", SignatureVaultManager.lastAlphaTrimUsedRust)
        }
        val ktBounds = SignatureVaultManager.findAlphaBoundsKotlin(inkBmp, 8)!!
        assertEquals(ktBounds[2] - ktBounds[0] + 1, cropped!!.width)
        assertEquals(ktBounds[3] - ktBounds[1] + 1, cropped.height)
    }
}
