package com.offlinepdf.app.benchmark

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.core.graphics.createBitmap
import com.offlinepdf.app.data.engine.BaselineTiffEncoder
import com.offlinepdf.app.data.engine.DocumentEdgeDetector
import com.offlinepdf.app.data.engine.NativeBitmapOpsBridge
import com.offlinepdf.app.data.engine.NativePdfMetaBridge
import com.offlinepdf.app.data.engine.NativePdfOpsBridge
import com.offlinepdf.app.data.engine.PdfBoxEngine
import com.offlinepdf.app.data.engine.PdfMetadataEngine
import com.offlinepdf.app.data.engine.PdfOutlineEngine
import com.offlinepdf.app.data.engine.docx.DocxParser
import com.offlinepdf.app.data.repository.FileStorageHelper
import com.offlinepdf.app.data.security.SignatureVaultManager
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDDocumentInformation
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDMetadata
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageFitDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import uniffi.omnipdf_core.packbitsEncode as rustPackbitsEncode
import uniffi.omnipdf_core.rustEngineVersion
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.nio.file.Files
import java.util.Locale
import java.util.Random
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RustVsKotlinBenchmarkTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Before
    fun gateBenchmark() {
        assumeTrue(
            "Skipping benchmark (set OMNIPDF_RUN_BENCHMARKS=true to run)",
            System.getenv("OMNIPDF_RUN_BENCHMARKS") == "true"
        )
        val releaseSo = sequenceOf(
            File("rust/target/release/libomnipdf_core.so"),
            File("../rust/target/release/libomnipdf_core.so")
        ).firstOrNull { it.isFile }
        assertNotNull(
            "Expected release host library rust/target/release/libomnipdf_core.so (cwd=${File(".").absolutePath})",
            releaseSo
        )
        assertTrue("Expected non-empty release .so", releaseSo!!.length() > 0L)
        assertTrue("BaselineTiffEncoder Rust backend unavailable", BaselineTiffEncoder.isRustBackendAvailable())
        assertTrue("DocxParser Rust backend unavailable", DocxParser.isRustBackendAvailable())
        assertTrue("DocumentEdgeDetector Rust backend unavailable", DocumentEdgeDetector.isRustBackendAvailable())
        assertTrue("SignatureVaultManager Rust backend unavailable", SignatureVaultManager.isRustBackendAvailable())
        assertTrue("PdfBoxEngine Rust pdf_ops backend unavailable", PdfBoxEngine.isRustBackendAvailable())
        assertTrue("PdfMetadataEngine Rust backend unavailable", PdfMetadataEngine.isRustBackendAvailable())
        assertTrue("PdfOutlineEngine Rust backend unavailable", PdfOutlineEngine.isRustBackendAvailable())
    }

    private data class Stats(
        val medianMs: Double,
        val minMs: Double,
        val maxMs: Double,
        val heapDeltaKb: Long
    )

    private class CountingOutputStream : OutputStream() {
        var bytesWritten = 0L
        override fun write(b: Int) {
            bytesWritten++
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            bytesWritten += len
        }
    }

    private fun measureRuns(
        warmupRuns: Int = 3,
        measuredRuns: Int = 7,
        innerLoops: Int = 1,
        block: () -> Unit
    ): Stats {
        repeat(warmupRuns) {
            repeat(innerLoops) { block() }
        }
        val runtime = Runtime.getRuntime()
        System.gc()
        Thread.sleep(20)
        val memBefore = runtime.totalMemory() - runtime.freeMemory()

        val samplesMs = DoubleArray(measuredRuns)
        for (i in 0 until measuredRuns) {
            val startNs = System.nanoTime()
            repeat(innerLoops) { block() }
            val elapsedNs = System.nanoTime() - startNs
            samplesMs[i] = (elapsedNs / 1_000_000.0) / innerLoops.toDouble()
        }

        System.gc()
        Thread.sleep(20)
        val memAfter = runtime.totalMemory() - runtime.freeMemory()
        val sorted = samplesMs.sorted()
        val mid = sorted.size / 2
        val median = if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2.0
        return Stats(
            medianMs = median,
            minMs = sorted.first(),
            maxMs = sorted.last(),
            heapDeltaKb = (memAfter - memBefore) / 1024L
        )
    }

    private fun fmtStats(s: Stats): String =
        String.format(Locale.US, "%.3f (%.3f–%.3f)", s.medianMs, s.minMs, s.maxMs)

    private fun fmtSpeedup(kotlinMs: Double, rustMs: Double): String =
        if (rustMs > 0.0) String.format(Locale.US, "%.2fx", kotlinMs / rustMs) else "∞"

    private fun reportRow(
        workload: String,
        kotlinStats: Stats?,
        rustStats: Stats,
        parity: String,
        notes: String
    ) {
        val ktCol = kotlinStats?.let { fmtStats(it) } ?: "N/A"
        val spCol = kotlinStats?.let { fmtSpeedup(it.medianMs, rustStats.medianMs) } ?: "N/A"
        val heapNote = if (kotlinStats != null) {
            "Δheap kt=${kotlinStats.heapDeltaKb}KB / rs=${rustStats.heapDeltaKb}KB (approx)"
        } else {
            "Δheap rs=${rustStats.heapDeltaKb}KB (approx)"
        }
        println(
            "BENCH_ROW | $workload | $ktCol | ${fmtStats(rustStats)} | $spCol | $parity | $heapNote; $notes"
        )
    }

    @Test
    fun benchmark_01_uniffiCallOverhead() {
        val calls = 10_000
        repeat(2_000) {
            val v = rustEngineVersion()
            assertTrue(v.startsWith("omnipdf-core/"))
        }
        val samplesUs = DoubleArray(7)
        for (i in samplesUs.indices) {
            val startNs = System.nanoTime()
            repeat(calls) {
                rustEngineVersion()
            }
            val elapsedNs = System.nanoTime() - startNs
            samplesUs[i] = (elapsedNs / 1_000.0) / calls.toDouble()
        }
        val sorted = samplesUs.sorted()
        println(
            String.format(
                Locale.US,
                "BENCH_OVERHEAD | rustEngineVersion() x %d | median=%.3f µs/call (min=%.3f, max=%.3f)",
                calls,
                sorted[sorted.size / 2],
                sorted.first(),
                sorted.last()
            )
        )
    }

    @Test
    fun benchmark_02_baselineTiffEncoderAndPackBits() {
        // 1. Pure PackBits micro-benchmark on mixed 1 MB buffer
        val rng = Random(12345L)
        val raw1Mb = ByteArray(1024 * 1024)
        var pos = 0
        while (pos < raw1Mb.size) {
            val blockLen = minOf(512, raw1Mb.size - pos)
            if ((pos / 512) % 2 == 0) {
                // Replicate-heavy white/dark run
                val fill = if ((pos / 1024) % 2 == 0) 0xFF.toByte() else 0x10.toByte()
                raw1Mb.fill(fill, pos, pos + blockLen)
            } else {
                // Literal-heavy entropy
                for (j in 0 until blockLen) {
                    raw1Mb[pos + j] = rng.nextInt(256).toByte()
                }
            }
            pos += blockLen
        }

        val ktPackOut = BaselineTiffEncoder.packBitsEncode(raw1Mb, raw1Mb.size)
        val rsPackOut = rustPackbitsEncode(raw1Mb)
        assertArrayEquals("PackBits 1 MB parity mismatch", ktPackOut, rsPackOut)

        val ktPackStats = measureRuns(warmupRuns = 4, measuredRuns = 9) {
            BaselineTiffEncoder.packBitsEncode(raw1Mb, raw1Mb.size)
        }
        val rsPackStats = measureRuns(warmupRuns = 4, measuredRuns = 9) {
            rustPackbitsEncode(raw1Mb)
        }
        reportRow(
            workload = "PackBits (1 MB mixed buffer)",
            kotlinStats = ktPackStats,
            rustStats = rsPackStats,
            parity = "PASS (exact)",
            notes = "out=${rsPackOut.size}B"
        )

        // 2. Full BaselineTiffEncoder streaming TIFF write at A4 150 DPI & 300 DPI (odd widths)
        val tiffSizes = listOf(
            Triple("A4 150 DPI", 1241, 1754),
            Triple("A4 300 DPI", 2481, 3508)
        )
        for ((label, width, height) in tiffSizes) {
            val tempDir = tempFolder.newFolder("tiff_bench_${width}x$height")
            // Pre-generate deterministic row pattern (mixed white bg, text-like dark bands, noisy/gradient patch)
            fun fillRow(y: Int, row: IntArray) {
                val inTextBand = (y % 48) in 8..16
                val inNoisyPatch = y in (height / 3)..(height * 2 / 3)
                for (x in 0 until width) {
                    row[x] = when {
                        inNoisyPatch && x in (width / 4)..(width * 3 / 4) -> {
                            val r = (x * 13 + y * 29) and 0xFF
                            val g = (x * 7 + y * 17) and 0xFF
                            val b = (x * 31 + y * 3) and 0xFF
                            (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                        }
                        inTextBand && (x % 14) in 0..8 -> 0xFF1E293B.toInt()
                        else -> 0xFFFFFFFF.toInt()
                    }
                }
            }

            // Parity check on exact same output bytes using a smaller representative check or full byte count + hash
            val ktHashOut = java.security.MessageDigest.getInstance("SHA-256")
            val rsHashOut = java.security.MessageDigest.getInstance("SHA-256")
            var ktLen = 0L
            var rsLen = 0L
            BaselineTiffEncoder.encodeKotlinReference(
                width, height, if (width > 2000) 300 else 150, tempDir,
                object : OutputStream() {
                    override fun write(b: Int) { ktHashOut.update(b.toByte()); ktLen++ }
                    override fun write(b: ByteArray, off: Int, len: Int) { ktHashOut.update(b, off, len); ktLen += len }
                },
                ::fillRow
            )
            BaselineTiffEncoder.encodeRgb(
                width, height, if (width > 2000) 300 else 150, tempDir,
                object : OutputStream() {
                    override fun write(b: Int) { rsHashOut.update(b.toByte()); rsLen++ }
                    override fun write(b: ByteArray, off: Int, len: Int) { rsHashOut.update(b, off, len); rsLen += len }
                },
                ::fillRow
            )
            assertTrue("Expected Rust backend active for $label TIFF", BaselineTiffEncoder.lastEncodeUsedRust)
            assertEquals("TIFF length mismatch for $label", ktLen, rsLen)
            assertArrayEquals("TIFF SHA-256 mismatch for $label", ktHashOut.digest(), rsHashOut.digest())

            val dpi = if (width > 2000) 300 else 150
            val runs = if (width > 2000) 7 else 9
            val ktStats = measureRuns(warmupRuns = 3, measuredRuns = runs) {
                BaselineTiffEncoder.encodeKotlinReference(width, height, dpi, tempDir, CountingOutputStream(), ::fillRow)
            }
            val rsStats = measureRuns(warmupRuns = 3, measuredRuns = runs) {
                BaselineTiffEncoder.encodeRgb(width, height, dpi, tempDir, CountingOutputStream(), ::fillRow)
                assertTrue(BaselineTiffEncoder.lastEncodeUsedRust)
            }
            reportRow(
                workload = "BaselineTiffEncoder ($label, ${width}x$height)",
                kotlinStats = ktStats,
                rustStats = rsStats,
                parity = "PASS (SHA-256)",
                notes = "out=${rsLen / 1024}KB"
            )
        }
    }

    // Note: PdfMarginCropEngine stays on pure Kotlin (~1.48 ms); DocumentScanProcessor runs on
    // native Skia C++ SIMD (ColorMatrixColorFilter); Android BaselineTiffEncoder.encodeBitmap uses
    // zero-copy AndroidBitmap_lockPixels (libjnigraphics) at runtime on device.

    @Test
    fun benchmark_05_docxParser() {
        val docxBytes = buildRealisticDocxBytes()
        val parser = DocxParser()

        val ktDoc = parser.parseKotlinReference(ByteArrayInputStream(docxBytes))
        val rsDoc = parser.parse(ByteArrayInputStream(docxBytes))
        assertTrue("Expected Rust backend active for DocxParser", DocxParser.lastParseUsedRust)
        assertEquals("DOCX block count mismatch", ktDoc.blocks.size, rsDoc.blocks.size)
        assertEquals("DOCX blocks mismatch", ktDoc.blocks, rsDoc.blocks)
        assertEquals("DOCX media keys mismatch", ktDoc.mediaBytes.keys, rsDoc.mediaBytes.keys)
        for ((k, v) in ktDoc.mediaBytes) {
            assertArrayEquals("Media bytes mismatch for $k", v, rsDoc.mediaBytes[k])
        }

        // 1. Apples-to-apples parse(InputStream) (includes Rust temp staging + media readback)
        val ktStats = measureRuns(warmupRuns = 3, measuredRuns = 9) {
            parser.parseKotlinReference(ByteArrayInputStream(docxBytes))
        }
        val rsStreamStats = measureRuns(warmupRuns = 3, measuredRuns = 9) {
            parser.parse(ByteArrayInputStream(docxBytes))
            assertTrue(DocxParser.lastParseUsedRust)
        }
        reportRow(
            workload = "DocxParser.parse(Stream) (180p, 10tbl, 3png)",
            kotlinStats = ktStats,
            rustStats = rsStreamStats,
            parity = "PASS (exact)",
            notes = "zip=${docxBytes.size / 1024}KB; incl. staging+readback"
        )

        // 2. Production DocxToPdfEngine path: parseFileWithMediaFiles(File, mediaDir) (no JVM mediaBytes copy)
        val stagedFile = Files.createTempFile("bench_docx_", ".docx").toFile()
        stagedFile.writeBytes(docxBytes)
        try {
            val rsFileStats = measureRuns(warmupRuns = 3, measuredRuns = 9) {
                val mediaDir = Files.createTempDirectory("bench_docx_media_").toFile()
                try {
                    val res = parser.parseFileWithMediaFiles(stagedFile, mediaDir)
                    assertTrue(DocxParser.lastParseUsedRust)
                    assertEquals(3, res.extractedMediaFiles.size)
                } finally {
                    mediaDir.deleteRecursively()
                }
            }
            reportRow(
                workload = "DocxParser.parseFileWithMediaFiles (prod path)",
                kotlinStats = ktStats,
                rustStats = rsFileStats,
                parity = "PASS (exact)",
                notes = "no temp .docx staging or JVM mediaBytes copy"
            )
        } finally {
            stagedFile.delete()
        }
    }

    @Test
    fun benchmark_06_documentEdgeDetector() {
        // 1. Live CameraX-sized DirectByteBuffer Y-plane (1280x720, maxAnalysisEdge=320)
        val liveW = 1280
        val liveH = 720
        val liveBuf = java.nio.ByteBuffer.allocateDirect(liveW * liveH)
        for (y in 0 until liveH) {
            val inPageY = y in 90..630
            for (x in 0 until liveW) {
                val inPage = inPageY && x in 260..1020
                val inText = inPage && (y % 42) in 8..16 && x in 320..960
                val lum = when {
                    inText -> 36
                    inPage -> 242
                    else -> 28 + ((x + y) and 7)
                }
                liveBuf.put(lum.toByte())
            }
        }
        liveBuf.flip()

        val ktLive = DocumentEdgeDetector.detectDocumentCornersFromYBufferKotlin(
            liveBuf, liveW, liveH, liveW, 1, rotationDegrees = 90, maxAnalysisEdge = 320
        )
        val rsLive = DocumentEdgeDetector.detectDocumentCornersFromYBuffer(
            liveBuf, liveW, liveH, liveW, 1, rotationDegrees = 90, maxAnalysisEdge = 320
        )
        assertTrue("Expected Rust backend active for live Y-plane", DocumentEdgeDetector.lastDetectUsedRust)
        assertNotNull(ktLive)
        assertNotNull(rsLive)
        fun assertClose(a: com.offlinepdf.app.data.engine.ScanCorners, b: com.offlinepdf.app.data.engine.ScanCorners, label: String) {
            listOf(
                a.topLeft to b.topLeft,
                a.topRight to b.topRight,
                a.bottomRight to b.bottomRight,
                a.bottomLeft to b.bottomLeft
            ).forEachIndexed { idx, (p1, p2) ->
                val dx = kotlin.math.abs(p1.x - p2.x)
                val dy = kotlin.math.abs(p1.y - p2.y)
                assertTrue("$label corner $idx mismatch: $p1 vs $p2", dx <= 0.01f && dy <= 0.01f)
            }
        }
        assertClose(ktLive!!, rsLive!!, "liveYBuf")

        val ktLiveStats = measureRuns(warmupRuns = 2, measuredRuns = 7, innerLoops = 200) {
            DocumentEdgeDetector.detectDocumentCornersFromYBufferKotlin(
                liveBuf, liveW, liveH, liveW, 1, rotationDegrees = 90, maxAnalysisEdge = 320
            )
        }
        val rsLiveStats = measureRuns(warmupRuns = 2, measuredRuns = 7, innerLoops = 200) {
            DocumentEdgeDetector.detectDocumentCornersFromYBuffer(
                liveBuf, liveW, liveH, liveW, 1, rotationDegrees = 90, maxAnalysisEdge = 320
            )
        }
        assertTrue(DocumentEdgeDetector.lastDetectUsedRust)
        reportRow(
            workload = "EdgeDetector YBuffer (1280x720 -> 320, rot90)",
            kotlinStats = ktLiveStats,
            rustStats = rsLiveStats,
            parity = "PASS (<=0.01f)",
            notes = "200 loops/sample; zero-copy DirectByteBuffer"
        )

        // 2. Capture-sized Bitmap frame (1920x1080, maxAnalysisEdge=480)
        val capW = 1920
        val capH = 1080
        val capBmp = createBitmap(capW, capH)
        try {
            Canvas(capBmp).apply {
                drawColor(Color.rgb(30, 32, 36))
                drawRect(360f, 140f, 1560f, 940f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(245, 245, 242) })
                val textPaint = Paint().apply { color = Color.rgb(42, 42, 46) }
                for (i in 0 until 10) {
                    val y = 220f + i * 64f
                    drawRect(440f, y, 1480f, y + 14f, textPaint)
                }
            }
            val ktCap = DocumentEdgeDetector.detectDocumentCornersKotlin(capBmp, maxAnalysisEdge = 480)
            val rsCap = DocumentEdgeDetector.detectDocumentCorners(capBmp, maxAnalysisEdge = 480)
            assertTrue("Expected Rust backend active for capture bitmap", DocumentEdgeDetector.lastDetectUsedRust)
            assertNotNull(ktCap)
            assertNotNull(rsCap)
            assertClose(ktCap!!, rsCap!!, "captureBmp")

            val ktCapStats = measureRuns(warmupRuns = 2, measuredRuns = 7, innerLoops = 50) {
                DocumentEdgeDetector.detectDocumentCornersKotlin(capBmp, maxAnalysisEdge = 480)
            }
            val rsCapStats = measureRuns(warmupRuns = 2, measuredRuns = 7, innerLoops = 50) {
                DocumentEdgeDetector.detectDocumentCorners(capBmp, maxAnalysisEdge = 480)
            }
            assertTrue(DocumentEdgeDetector.lastDetectUsedRust)
            reportRow(
                workload = "EdgeDetector Bitmap (1920x1080 -> 480)",
                kotlinStats = ktCapStats,
                rustStats = rsCapStats,
                parity = "PASS (<=0.01f)",
                notes = "50 loops/sample; host ARGB (Android uses lockPixels)"
            )
        } finally {
            capBmp.recycle()
        }
    }

    @Test
    fun benchmark_07_signatureAlphaBounds() {
        val w = 2048
        val h = 1024
        val pixels = IntArray(w * h)
        // Draw realistic centered multi-stroke signature (~60% x ~45% box)
        for (x in 420..1620) {
            val y1 = (512.0 + 180.0 * kotlin.math.sin(x * 0.015)).toInt()
            val y2 = (512.0 + 140.0 * kotlin.math.cos(x * 0.022)).toInt()
            for (dy in -3..3) {
                val ry1 = (y1 + dy).coerceIn(0, h - 1)
                val ry2 = (y2 + dy).coerceIn(0, h - 1)
                pixels[ry1 * w + x] = Color.argb(255, 16, 24, 40)
                pixels[ry2 * w + x] = Color.argb(220, 16, 24, 40)
            }
        }

        val outBounds = IntArray(4)
        val ktExpected = SignatureVaultManager.findAlphaBoundsKotlin(pixels, w, h, 8)
        val rsFound = NativeBitmapOpsBridge.nativeFindAlphaBoundsArgb(pixels, w, h, 8, outBounds)
        assertNotNull(ktExpected)
        assertTrue(rsFound)
        assertArrayEquals("Alpha bounds parity mismatch", ktExpected, outBounds)

        val ktStats = measureRuns(warmupRuns = 2, measuredRuns = 7, innerLoops = 100) {
            SignatureVaultManager.findAlphaBoundsKotlin(pixels, w, h, 8)
        }
        val rsStats = measureRuns(warmupRuns = 2, measuredRuns = 7, innerLoops = 100) {
            NativeBitmapOpsBridge.nativeFindAlphaBoundsArgb(pixels, w, h, 8, outBounds)
        }
        reportRow(
            workload = "SignatureAlphaBounds (2048x1024 IntArray)",
            kotlinStats = ktStats,
            rustStats = rsStats,
            parity = "PASS (exact)",
            notes = "100 loops/sample; host ARGB copy (Android lockPixels avoids ~8MB IntArray)"
        )
    }

    @Test
    fun benchmark_08_pdfOpsLargePdfs() {
        PDFBoxResourceLoader.init(androidx.test.core.app.ApplicationProvider.getApplicationContext())
        val dir = tempFolder.newFolder("pdf_ops_bench")

        fun makeLargePdf(name: String, pageCount: Int, prefix: String, payloadBytes: Int): File {
            val file = File(dir, name)
            PDDocument().use { doc ->
                for (i in 0 until pageCount) {
                    val page = PDPage(PDRectangle.A4)
                    doc.addPage(page)
                    PDPageContentStream(doc, page).use { cs ->
                        cs.beginText()
                        cs.setFont(PDType1Font.HELVETICA, 11f)
                        cs.newLineAtOffset(36f, 780f)
                        cs.showText("$prefix Page ${i + 1} - OmniPDF structural benchmark payload")
                        cs.endText()
                    }
                    val form = PDFormXObject(doc)
                    form.bBox = PDRectangle(0f, 0f, 100f, 100f)
                    form.stream.createOutputStream().use { out ->
                        out.write(ByteArray(payloadBytes) { ((it * 19 + i * 31) and 0xFF).toByte() })
                    }
                    page.resources.put(COSName.getPDFName("XO$i"), form)
                }
                doc.save(file)
            }
            return file
        }

        val mergeA = makeLargePdf("merge_a_50.pdf", 50, "DocA", payloadBytes = 12_000)
        val mergeB = makeLargePdf("merge_b_50.pdf", 50, "DocB", payloadBytes = 12_000)
        val doc80 = makeLargePdf("doc_80.pdf", 80, "LargeDoc", payloadBytes = 12_000)

        val mergeKtOut = File(dir, "merge_kt.pdf")
        val mergeRsOut = File(dir, "merge_rs.pdf")
        PdfBoxEngine.mergeFilesPdfBoxReference(listOf(mergeA, mergeB), mergeKtOut)
        val mergeStatus = NativePdfOpsBridge.nativeMergePdfs(
            arrayOf(mergeA.absolutePath, mergeB.absolutePath),
            mergeRsOut.absolutePath,
            0L
        )
        assertEquals(null, mergeStatus)
        PDDocument.load(mergeKtOut, MemoryUsageSetting.setupTempFileOnly()).use { ktDoc ->
            PDDocument.load(mergeRsOut, MemoryUsageSetting.setupTempFileOnly()).use { rsDoc ->
                assertEquals(ktDoc.numberOfPages, rsDoc.numberOfPages)
                val s = PDFTextStripper().apply { startPage = 51; endPage = 51 }
                assertEquals(s.getText(ktDoc).trim(), s.getText(rsDoc).trim())
            }
        }
        val ktMergeStats = measureRuns(warmupRuns = 2, measuredRuns = 5) {
            PdfBoxEngine.mergeFilesPdfBoxReference(listOf(mergeA, mergeB), mergeKtOut)
        }
        val rsMergeStats = measureRuns(warmupRuns = 2, measuredRuns = 5) {
            assertEquals(
                null,
                NativePdfOpsBridge.nativeMergePdfs(
                    arrayOf(mergeA.absolutePath, mergeB.absolutePath),
                    mergeRsOut.absolutePath,
                    0L
                )
            )
        }
        reportRow(
            workload = "PdfOps Merge (2 x 50 pages)",
            kotlinStats = ktMergeStats,
            rustStats = rsMergeStats,
            parity = "PASS (100p + text)",
            notes = "in=${(mergeA.length() + mergeB.length()) / 1024}KB out=${mergeRsOut.length() / 1024}KB"
        )

        // Split/Delete: 80 -> 20 pages
        val keep20 = IntArray(20) { it * 4 }
        val noRot20 = IntArray(20) { 0 }
        val splitKtOut = File(dir, "split20_kt.pdf")
        val splitRsOut = File(dir, "split20_rs.pdf")
        PdfBoxEngine.organizeFilePdfBox(doc80, splitKtOut, keep20, noRot20)
        assertEquals(
            null,
            NativePdfOpsBridge.nativeOrganizePages(doc80.absolutePath, splitRsOut.absolutePath, keep20, noRot20, 0L)
        )
        PDDocument.load(splitRsOut, MemoryUsageSetting.setupTempFileOnly()).use { rsDoc ->
            assertEquals(20, rsDoc.numberOfPages)
        }
        assertTrue("Expected pruning shrink", splitRsOut.length() < doc80.length() / 2)
        val ktSplitStats = measureRuns(warmupRuns = 2, measuredRuns = 5) {
            PdfBoxEngine.organizeFilePdfBox(doc80, splitKtOut, keep20, noRot20)
        }
        val rsSplitStats = measureRuns(warmupRuns = 2, measuredRuns = 5) {
            assertEquals(
                null,
                NativePdfOpsBridge.nativeOrganizePages(doc80.absolutePath, splitRsOut.absolutePath, keep20, noRot20, 0L)
            )
        }
        reportRow(
            workload = "PdfOps Split/Delete (80 -> 20 pages)",
            kotlinStats = ktSplitStats,
            rustStats = rsSplitStats,
            parity = "PASS (20p + pruned)",
            notes = "in=${doc80.length() / 1024}KB out=${splitRsOut.length() / 1024}KB (kt=${splitKtOut.length() / 1024}KB)"
        )

        // Rotate: 80 pages
        val all80 = IntArray(80) { it }
        val rot80 = IntArray(80) { 90 }
        val rotKtOut = File(dir, "rot80_kt.pdf")
        val rotRsOut = File(dir, "rot80_rs.pdf")
        PdfBoxEngine.organizeFilePdfBox(doc80, rotKtOut, all80, rot80)
        assertEquals(
            null,
            NativePdfOpsBridge.nativeOrganizePages(doc80.absolutePath, rotRsOut.absolutePath, all80, rot80, 0L)
        )
        PDDocument.load(rotRsOut, MemoryUsageSetting.setupTempFileOnly()).use { rsDoc ->
            assertEquals(80, rsDoc.numberOfPages)
            assertEquals(90, rsDoc.getPage(0).rotation)
            assertEquals(90, rsDoc.getPage(79).rotation)
        }
        val ktRotStats = measureRuns(warmupRuns = 2, measuredRuns = 5) {
            PdfBoxEngine.organizeFilePdfBox(doc80, rotKtOut, all80, rot80)
        }
        val rsRotStats = measureRuns(warmupRuns = 2, measuredRuns = 5) {
            assertEquals(
                null,
                NativePdfOpsBridge.nativeOrganizePages(doc80.absolutePath, rotRsOut.absolutePath, all80, rot80, 0L)
            )
        }
        reportRow(
            workload = "PdfOps Rotate (80 pages)",
            kotlinStats = ktRotStats,
            rustStats = rsRotStats,
            parity = "PASS (80p rot90)",
            notes = "out=${rotRsOut.length() / 1024}KB"
        )
    }

    @Test
    fun benchmark_09_pdfMetadataAndOutline() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        PDFBoxResourceLoader.init(context)
        val fileStorageHelper = FileStorageHelper(context)
        val metadataEngine = PdfMetadataEngine(fileStorageHelper)
        val dir = tempFolder.newFolder("pdf_meta_outline_bench")
        val pdfFile = File(dir, "doc_100_meta_toc.pdf")
        val xmpBytes = "<x:xmpmeta xmlns:x=\"adobe:ns:meta/\">BENCHMARK_XMP</x:xmpmeta>".toByteArray()

        PDDocument().use { doc ->
            val pages = ArrayList<PDPage>(100)
            for (i in 0 until 100) {
                val page = PDPage(PDRectangle.A4)
                doc.addPage(page)
                pages.add(page)
                PDPageContentStream(doc, page).use { cs ->
                    cs.beginText()
                    cs.setFont(PDType1Font.HELVETICA, 11f)
                    cs.newLineAtOffset(36f, 780f)
                    cs.showText("Page ${i + 1} OmniPDF metadata & outline benchmark")
                    cs.endText()
                }
                val form = PDFormXObject(doc)
                form.bBox = PDRectangle(0f, 0f, 100f, 100f)
                form.stream.createOutputStream().use { out ->
                    out.write(ByteArray(12_000) { ((it * 13 + i * 29) and 0xFF).toByte() })
                }
                page.resources.put(COSName.getPDFName("XM$i"), form)
            }
            doc.documentInformation = PDDocumentInformation().apply {
                title = "OmniPDF रिपोर्ट 100"
                author = "ऋषभ कुमार"
                subject = "Benchmark"
                keywords = "rust, pdf, metadata"
                creator = "OmniCreator"
                producer = "OmniProducer"
                setCustomMetadataValue("BenchKey", "VAL-100")
            }
            doc.documentCatalog.metadata = PDMetadata(doc, ByteArrayInputStream(xmpBytes))

            // 50-node 3-level bookmark tree (10 chapters x 2 sections x 1-2 subsections)
            val outline = PDDocumentOutline()
            doc.documentCatalog.documentOutline = outline
            var nodeCount = 0
            for (ch in 0 until 10) {
                val chItem = PDOutlineItem().apply {
                    title = "Chapter ${ch + 1} — अध्याय"
                    destination = PDPageFitDestination().apply { page = pages[ch * 10] }
                }
                nodeCount++
                for (sec in 0 until 2) {
                    val secItem = PDOutlineItem().apply {
                        title = "Section ${ch + 1}.${sec + 1}"
                        destination = PDPageFitDestination().apply { page = pages[ch * 10 + sec * 4 + 1] }
                    }
                    nodeCount++
                    val subItem = PDOutlineItem().apply {
                        title = "Sub ${ch + 1}.${sec + 1}.1"
                        destination = PDPageFitDestination().apply { page = pages[ch * 10 + sec * 4 + 2] }
                    }
                    nodeCount++
                    secItem.addLast(subItem)
                    chItem.addLast(secItem)
                }
                outline.addLast(chItem)
            }
            assertEquals(50, nodeCount)
            doc.save(pdfFile)
        }

        // 1. Metadata Read
        val ktMeta = runBlocking {
            metadataEngine.inspectMetadataPdfBox(pdfFile, pdfFile.name, pdfFile.length())
        } as com.offlinepdf.app.data.engine.MetadataInspectResult.Success
        val rsMeta = NativePdfMetaBridge.decodeMetadataResponse(
            NativePdfMetaBridge.nativeReadMetadata(pdfFile.absolutePath)
        ) as NativePdfMetaBridge.ReadMetadataResponse.Ok
        assertEquals(ktMeta.report.title, rsMeta.data.title)
        assertEquals(ktMeta.report.author, rsMeta.data.author)
        assertEquals(ktMeta.report.customFields, rsMeta.data.customFields)
        assertEquals(ktMeta.report.pageCount, rsMeta.data.pageCount)
        assertEquals(ktMeta.report.hasXmpMetadata, rsMeta.data.hasXmpMetadata)

        val ktMetaStats = measureRuns(warmupRuns = 2, measuredRuns = 5) {
            runBlocking { metadataEngine.inspectMetadataPdfBox(pdfFile, pdfFile.name, pdfFile.length()) }
        }
        val rsMetaStats = measureRuns(warmupRuns = 2, measuredRuns = 5) {
            val res = NativePdfMetaBridge.decodeMetadataResponse(
                NativePdfMetaBridge.nativeReadMetadata(pdfFile.absolutePath)
            )
            assertTrue(res is NativePdfMetaBridge.ReadMetadataResponse.Ok)
        }
        reportRow(
            workload = "PdfMetadata Read (100 pages)",
            kotlinStats = ktMetaStats,
            rustStats = rsMetaStats,
            parity = "PASS (exact)",
            notes = "in=${pdfFile.length() / 1024}KB"
        )

        // 2. Metadata Scrub
        val scrubKtOut = File(dir, "scrub_kt.pdf")
        val scrubRsOut = File(dir, "scrub_rs.pdf")
        PdfMetadataEngine.scrubMetadataPdfBox(pdfFile, scrubKtOut)
        assertEquals(null, NativePdfMetaBridge.nativeScrubMetadata(pdfFile.absolutePath, scrubRsOut.absolutePath, 0L))
        PDDocument.load(scrubRsOut, MemoryUsageSetting.setupTempFileOnly()).use { doc ->
            assertEquals(100, doc.numberOfPages)
            assertTrue(doc.documentInformation.metadataKeys.isEmpty())
            assertTrue(doc.documentCatalog.metadata == null)
        }
        val ktScrubStats = measureRuns(warmupRuns = 2, measuredRuns = 5) {
            PdfMetadataEngine.scrubMetadataPdfBox(pdfFile, scrubKtOut)
        }
        val rsScrubStats = measureRuns(warmupRuns = 2, measuredRuns = 5) {
            assertEquals(null, NativePdfMetaBridge.nativeScrubMetadata(pdfFile.absolutePath, scrubRsOut.absolutePath, 0L))
        }
        reportRow(
            workload = "PdfMetadata Scrub (100 pages)",
            kotlinStats = ktScrubStats,
            rustStats = rsScrubStats,
            parity = "PASS (clean + 100p)",
            notes = "out=${scrubRsOut.length() / 1024}KB (kt=${scrubKtOut.length() / 1024}KB)"
        )

        // 3. Outline Read (100 pages, 50 bookmarks)
        val ktNodes = runBlocking { PdfOutlineEngine.readOutlinesPdfBox(pdfFile) }
        val rsNodes = (NativePdfMetaBridge.decodeOutlinesResponse(
            NativePdfMetaBridge.nativeReadOutlines(
                pdfFile.absolutePath,
                PdfOutlineEngine.MAX_OUTLINE_DEPTH,
                PdfOutlineEngine.MAX_OUTLINE_NODES,
                PdfOutlineEngine.MAX_VISITED_NODES
            )
        ) as NativePdfMetaBridge.ReadOutlinesResponse.Ok).nodes
        assertEquals(50, rsNodes.size)
        assertEquals(ktNodes, rsNodes)

        val ktOutStats = measureRuns(warmupRuns = 2, measuredRuns = 5) {
            runBlocking { PdfOutlineEngine.readOutlinesPdfBox(pdfFile) }
        }
        val rsOutStats = measureRuns(warmupRuns = 2, measuredRuns = 5) {
            val res = NativePdfMetaBridge.decodeOutlinesResponse(
                NativePdfMetaBridge.nativeReadOutlines(
                    pdfFile.absolutePath,
                    PdfOutlineEngine.MAX_OUTLINE_DEPTH,
                    PdfOutlineEngine.MAX_OUTLINE_NODES,
                    PdfOutlineEngine.MAX_VISITED_NODES
                )
            )
            assertTrue(res is NativePdfMetaBridge.ReadOutlinesResponse.Ok)
        }
        reportRow(
            workload = "PdfOutline Read (100 pages, 50 bookmarks)",
            kotlinStats = ktOutStats,
            rustStats = rsOutStats,
            parity = "PASS (exact 50)",
            notes = "in=${pdfFile.length() / 1024}KB"
        )
    }

    private fun buildRealisticDocxBytes(): ByteArray {
        val stylesXml = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <w:styles xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
              <w:style w:type="paragraph" w:styleId="Title"><w:name w:val="Title"/><w:rPr><w:b/><w:sz w:val="36"/></w:rPr></w:style>
              <w:style w:type="paragraph" w:styleId="Heading1"><w:name w:val="heading 1"/><w:rPr><w:b/><w:sz w:val="28"/></w:rPr></w:style>
              <w:style w:type="paragraph" w:styleId="Heading2"><w:name w:val="heading 2"/><w:rPr><w:b/><w:sz w:val="24"/></w:rPr></w:style>
            </w:styles>
        """.trimIndent()

        val numberingXml = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <w:numbering xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
              <w:abstractNum w:abstractNumId="1"><w:lvl w:ilvl="0"><w:numFmt w:val="bullet"/></w:lvl></w:abstractNum>
              <w:abstractNum w:abstractNumId="2"><w:lvl w:ilvl="0"><w:numFmt w:val="decimal"/></w:lvl></w:abstractNum>
              <w:num w:numId="1"><w:abstractNumId w:val="1"/></w:num>
              <w:num w:numId="2"><w:abstractNumId w:val="2"/></w:num>
            </w:numbering>
        """.trimIndent()

        val relsXml = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
              <Relationship Id="rId1" Type="image" Target="media/img1.png"/>
              <Relationship Id="rId2" Type="image" Target="media/img2.png"/>
              <Relationship Id="rId3" Type="image" Target="media/img3.png"/>
            </Relationships>
        """.trimIndent()

        val body = StringBuilder(128 * 1024)
        body.append(
            """<w:p><w:pPr><w:pStyle w:val="Title"/><w:jc w:val="center"/></w:pPr><w:r><w:t>OmniPDF Benchmark रिपोर्ट 2026</w:t></w:r></w:p>"""
        )

        for (i in 1..180) {
            if (i % 18 == 1) {
                body.append(
                    """<w:p><w:pPr><w:pStyle w:val="Heading1"/></w:pPr><w:r><w:t>Section $i: समीक्षा एवं विश्लेषण</w:t></w:r></w:p>"""
                )
            } else if (i % 6 == 0) {
                val numId = if ((i / 6) % 2 == 0) "1" else "2"
                body.append(
                    """<w:p><w:pPr><w:numPr><w:ilvl w:val="0"/><w:numId w:val="$numId"/></w:numPr></w:pPr><w:r><w:rPr><w:b/></w:rPr><w:t>Point $i: </w:t></w:r><w:r><w:t>Offline processing with ₹${i * 15} savings and नमस्ते Unicode shaping check.</w:t></w:r></w:p>"""
                )
            } else {
                body.append(
                    """<w:p><w:pPr><w:spacing w:before="40" w:after="80"/></w:pPr><w:r><w:rPr><w:b/></w:rPr><w:t>Paragraph $i </w:t></w:r><w:r><w:rPr><w:i/></w:rPr><w:t>italic clause — </w:t></w:r><w:r><w:rPr><w:u w:val="single"/><w:color w:val="0F172A"/></w:rPr><w:t>The quick brown fox jumps over the lazy dog while preserving हिंदी पाठ और ₹1,250 totals cleanly.</w:t></w:r></w:p>"""
                )
            }

            if (i % 18 == 0) {
                val tblIdx = i / 18
                body.append("<w:tbl>")
                for (r in 1..5) {
                    body.append("<w:tr>")
                    for (c in 1..4) {
                        body.append(
                            """<w:tc><w:p><w:r><w:t>T${tblIdx}-R${r}C${c} ₹${tblIdx * r * c}</w:t></w:r></w:p></w:tc>"""
                        )
                    }
                    body.append("</w:tr>")
                }
                body.append("</w:tbl>")
            }

            if (i == 60 || i == 120 || i == 180) {
                val relId = "rId${i / 60}"
                body.append(
                    """<w:p><w:r><w:drawing><wp:inline><wp:extent cx="2540000" cy="1905000"/><wp:docPr id="${i / 60}" name="Img${i / 60}"/><a:graphic><a:graphicData><pic:pic xmlns:pic="http://schemas.openxmlformats.org/drawingml/2006/picture"><pic:blipFill><a:blip r:embed="$relId"/></pic:blipFill></pic:pic></a:graphicData></a:graphic></wp:inline></w:drawing></w:r></w:p>"""
                )
            }
        }

        val docXml = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"
                        xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
                        xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"
                        xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
              <w:body>$body</w:body>
            </w:document>
        """.trimIndent()

        fun makePng(w: Int, h: Int, color: Int): ByteArray {
            val bmp = createBitmap(w, h)
            try {
                Canvas(bmp).apply {
                    drawColor(color)
                    drawRect(10f, 10f, w - 10f, h - 10f, Paint().apply { this.color = Color.WHITE })
                }
                return ByteArrayOutputStream().use { out ->
                    bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
                    out.toByteArray()
                }
            } finally {
                bmp.recycle()
            }
        }

        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zip ->
            listOf(
                "word/styles.xml" to stylesXml.toByteArray(Charsets.UTF_8),
                "word/numbering.xml" to numberingXml.toByteArray(Charsets.UTF_8),
                "word/_rels/document.xml.rels" to relsXml.toByteArray(Charsets.UTF_8),
                "word/document.xml" to docXml.toByteArray(Charsets.UTF_8),
                "word/media/img1.png" to makePng(320, 240, Color.rgb(14, 165, 233)),
                "word/media/img2.png" to makePng(400, 300, Color.rgb(16, 185, 129)),
                "word/media/img3.png" to makePng(280, 280, Color.rgb(245, 158, 11))
            ).forEach { (name, bytes) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return baos.toByteArray()
    }
}
