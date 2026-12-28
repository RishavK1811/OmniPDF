package com.offlinepdf.app.data.security

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import androidx.core.net.toUri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class ExternalIntentParserTest {

    @Test
    fun `parses all three static launcher shortcuts`() {
        val scan = ExternalIntentParser.parse(Intent(ExternalIntentParser.ACTION_SHORTCUT_SCAN))
        assertEquals(
            ExternalLaunchRequest.Shortcut(AppShortcutTarget.SCAN_DOCUMENT),
            scan
        )

        val watermark = ExternalIntentParser.parse(Intent(ExternalIntentParser.ACTION_SHORTCUT_WATERMARK))
        assertEquals(
            ExternalLaunchRequest.Shortcut(AppShortcutTarget.KYC_WATERMARK),
            watermark
        )

        val merge = ExternalIntentParser.parse(Intent(ExternalIntentParser.ACTION_SHORTCUT_MERGE))
        assertEquals(
            ExternalLaunchRequest.Shortcut(AppShortcutTarget.MERGE_PDF),
            merge
        )
    }

    @Test
    fun `ACTION_SEND parses single pdf and single image`() {
        val pdfUri = "content://com.whatsapp.provider.media/item/123.pdf".toUri()
        val pdfIntent = Intent(Intent.ACTION_SEND).apply {
            type = "application/pdf"
            putExtra(Intent.EXTRA_STREAM, pdfUri)
        }
        assertEquals(
            ExternalLaunchRequest.SharedSinglePdf(pdfUri),
            ExternalIntentParser.parse(pdfIntent)
        )

        val imgUri = "content://media/external/images/media/99".toUri()
        val imgIntent = Intent(Intent.ACTION_SEND).apply {
            type = "image/jpeg"
            putExtra(Intent.EXTRA_STREAM, imgUri)
        }
        assertEquals(
            ExternalLaunchRequest.SharedImages(listOf(imgUri)),
            ExternalIntentParser.parse(imgIntent)
        )
    }

    @Test
    fun `ACTION_SEND_MULTIPLE parses multiple pdfs and images with dedup and cap`() {
        val pdf1 = "content://provider/a.pdf".toUri()
        val pdf2 = "content://provider/b.pdf".toUri()
        val multiPdfIntent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "application/pdf"
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, arrayListOf(pdf1, pdf2, pdf1))
        }
        assertEquals(
            ExternalLaunchRequest.SharedMultiplePdfs(listOf(pdf1, pdf2)),
            ExternalIntentParser.parse(multiPdfIntent)
        )

        val manyImages = ArrayList<Uri>(65).apply {
            repeat(65) { idx ->
                add("content://media/external/images/media/$idx".toUri())
            }
        }
        val multiImgIntent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "image/*"
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, manyImages)
        }
        val parsed = ExternalIntentParser.parse(multiImgIntent)
        assertTrue(parsed is ExternalLaunchRequest.SharedImages)
        assertEquals(
            ExternalIntentParser.MAX_SHARED_ITEMS,
            (parsed as ExternalLaunchRequest.SharedImages).uris.size
        )
    }

    @Test
    fun `rejects private file uris and non-content schemes`() {
        val blockedUris = listOf(
            "file:///data/data/com.rishav.omnipdf/files/signatures/signatures.json",
            "file:///data/user/0/com.rishav.omnipdf/databases/recent_files.db",
            "file:///sdcard/Download/secret.pdf",
            "https://example.com/evil.pdf",
            "http://example.com/evil.pdf",
            "javascript:alert(1)"
        )
        for (raw in blockedUris) {
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "application/pdf"
                putExtra(Intent.EXTRA_STREAM, raw.toUri())
            }
            assertNull("Expected rejection for $raw", ExternalIntentParser.parse(intent))
        }

        val validContent = "content://provider/safe.pdf".toUri()
        val privateFile = "file:///data/data/com.rishav.omnipdf/files/signatures/sig.png".toUri()
        val mixedIntent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "application/pdf"
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, arrayListOf(privateFile, validContent))
        }
        assertEquals(
            ExternalLaunchRequest.SharedMultiplePdfs(listOf(validContent)),
            ExternalIntentParser.parse(mixedIntent)
        )
    }

    @Test
    fun `FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY returns null for shortcuts and shares`() {
        val shortcutIntent = Intent(ExternalIntentParser.ACTION_SHORTCUT_SCAN).apply {
            addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)
        }
        assertNull(ExternalIntentParser.parse(shortcutIntent))

        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "application/pdf"
            putExtra(Intent.EXTRA_STREAM, "content://provider/doc.pdf".toUri())
            addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)
        }
        assertNull(ExternalIntentParser.parse(shareIntent))
    }

    @Test
    fun `falls back to clipData when EXTRA_STREAM is absent`() {
        val uri = "content://provider/from_clip.pdf".toUri()
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "application/pdf"
            clipData = ClipData.newRawUri("pdf", uri)
        }
        assertEquals(
            ExternalLaunchRequest.SharedSinglePdf(uri),
            ExternalIntentParser.parse(intent)
        )
    }

    @Test
    fun `blocks self-package content authorities case-insensitively while allowing external providers`() {
        val pkg = "com.rishav.omnipdf"
        val blocked = listOf(
            "content://com.rishav.omnipdf/files/secret.pdf",
            "content://com.rishav.omnipdf.fileprovider/shared/a.pdf",
            "content://COM.RISHAV.OMNIPDF.FILEPROVIDER/shared/a.pdf",
            "content://user@com.rishav.omnipdf/a.pdf",
            "content://com.rishav.omnipdf:8080/a.pdf"
        )
        for (raw in blocked) {
            val uri = raw.toUri()
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "application/pdf"
                putExtra(Intent.EXTRA_STREAM, uri)
            }
            assertNull(
                "Expected self-authority rejection for $raw",
                ExternalIntentParser.parse(intent, blockedPackageName = pkg)
            )
        }

        val allowed = listOf(
            "content://com.example.provider/doc.pdf",
            "content://com.rishav.omnipdfother/doc.pdf"
        )
        for (raw in allowed) {
            val uri = raw.toUri()
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "application/pdf"
                putExtra(Intent.EXTRA_STREAM, uri)
            }
            assertEquals(
                ExternalLaunchRequest.SharedSinglePdf(uri),
                ExternalIntentParser.parse(intent, blockedPackageName = pkg)
            )
        }
    }
}
