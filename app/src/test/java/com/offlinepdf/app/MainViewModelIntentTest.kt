package com.offlinepdf.app

import android.content.Intent
import android.net.Uri
import com.offlinepdf.app.data.security.ExternalMimeCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class MainViewModelIntentTest {

    @Test
    fun `ACTION_VIEW with pdf builds OpenPdf action`() {
        val uri = Uri.parse("content://com.example.provider/doc.pdf")
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/pdf")
        }

        val parsed = MainViewModel.parseExternalIntent(intent)
        assertNotNull(parsed)
        assertEquals(ExternalMimeCategory.PDF, parsed!!.category)

        val action = MainViewModel.buildExternalAction(parsed.actionType, parsed.category, parsed.uris)
        assertTrue(action is PendingExternalAction.OpenPdf)
        assertEquals(uri, (action as PendingExternalAction.OpenPdf).uri)
    }

    @Test
    fun `ACTION_SEND with image builds ConvertImages action`() {
        val uri = Uri.parse("content://media/external/images/42")
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "image/*"
            putExtra(Intent.EXTRA_STREAM, uri)
        }

        val parsed = MainViewModel.parseExternalIntent(intent)
        assertNotNull(parsed)
        assertEquals(ExternalMimeCategory.IMAGE, parsed!!.category)

        val action = MainViewModel.buildExternalAction(parsed.actionType, parsed.category, parsed.uris)
        assertTrue(action is PendingExternalAction.ConvertImages)
        assertEquals(listOf(uri), (action as PendingExternalAction.ConvertImages).uris)
    }

    @Test
    fun `ACTION_SEND_MULTIPLE with pdfs builds MergePdfs action`() {
        val uri1 = Uri.parse("content://provider/a.pdf")
        val uri2 = Uri.parse("content://provider/b.pdf")
        val intent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "application/pdf"
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, arrayListOf(uri1, uri2))
        }

        val parsed = MainViewModel.parseExternalIntent(intent)
        assertNotNull(parsed)
        val action = MainViewModel.buildExternalAction(parsed!!.actionType, parsed.category, parsed.uris)
        assertTrue(action is PendingExternalAction.MergePdfs)
        assertEquals(listOf(uri1, uri2), (action as PendingExternalAction.MergePdfs).uris)
    }

    @Test
    fun `ACTION_SEND with pdf builds ChoosePdfAction`() {
        val uri = Uri.parse("content://com.example.provider/shared.pdf")
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "application/pdf"
            putExtra(Intent.EXTRA_STREAM, uri)
        }

        val parsed = MainViewModel.parseExternalIntent(intent)
        assertNotNull(parsed)
        assertEquals(ExternalMimeCategory.PDF, parsed!!.category)

        val action = MainViewModel.buildExternalAction(parsed.actionType, parsed.category, parsed.uris)
        assertTrue(action is PendingExternalAction.ChoosePdfAction)
        assertEquals(uri, (action as PendingExternalAction.ChoosePdfAction).uri)
    }

    @Test
    fun `ACTION_MAIN or missing stream returns null`() {
        assertNull(MainViewModel.parseExternalIntent(Intent(Intent.ACTION_MAIN)))
        assertNull(MainViewModel.parseExternalIntent(Intent(Intent.ACTION_SEND).apply { type = "application/pdf" }))
        assertNull(MainViewModel.parseExternalIntent(null))
    }

    @Test
    fun `ACTION_VIEW with history flag or file uri returns null`() {
        val contentUri = Uri.parse("content://com.example.provider/doc.pdf")
        val historyIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(contentUri, "application/pdf")
            addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)
        }
        assertNull(MainViewModel.parseExternalIntent(historyIntent))

        val privateFileIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(Uri.parse("file:///data/data/com.rishav.omnipdf/files/signatures/a.pdf"), "application/pdf")
        }
        assertNull(MainViewModel.parseExternalIntent(privateFileIntent))
    }
}
