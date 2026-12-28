package com.offlinepdf.app

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.offlinepdf.app.data.repository.FileStorageHelper
import com.offlinepdf.app.data.security.ExternalMimeCategory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MainViewModelIntentTest {

    private val mainDispatcher = StandardTestDispatcher()
    private lateinit var baseContext: Context
    private lateinit var isolatedRoot: File
    private lateinit var isolatedCache: File
    private lateinit var isolatedContext: Context
    private lateinit var storageHelper: FileStorageHelper
    private lateinit var provider: FakeIntentSafProvider

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
        baseContext = ApplicationProvider.getApplicationContext()
        isolatedRoot = File(baseContext.filesDir, "intent_vm_test_${System.nanoTime()}").apply {
            mkdirs()
        }
        isolatedCache = File(isolatedRoot, "cache").apply { mkdirs() }
        val isolatedExtCache = File(isolatedRoot, "ext_cache").apply { mkdirs() }
        val isolatedCodeCache = File(isolatedRoot, "code_cache").apply { mkdirs() }
        isolatedContext = object : ContextWrapper(baseContext) {
            override fun getCacheDir(): File = isolatedCache
            override fun getExternalCacheDir(): File = isolatedExtCache
            override fun getCodeCacheDir(): File = isolatedCodeCache
        }
        storageHelper = FileStorageHelper(isolatedContext)
        provider = Robolectric.buildContentProvider(FakeIntentSafProvider::class.java)
            .create(ProviderInfo().apply { authority = FakeIntentSafProvider.AUTHORITY })
            .get()
        provider.backingDir = File(isolatedRoot, "provider").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        isolatedRoot.deleteRecursively()
        Dispatchers.resetMain()
    }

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

        val selfAuthorityIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(Uri.parse("content://com.rishav.omnipdf.fileprovider/doc.pdf"), "application/pdf")
        }
        assertNull(MainViewModel.parseExternalIntent(selfAuthorityIntent, blockedPackageName = "com.rishav.omnipdf"))
    }

    @Test
    fun `byte limits and error mapping never reflect raw mime or exception text`() {
        assertEquals(150L * 1024L * 1024L, MainViewModel.MAX_INCOMING_PDF_BYTES)
        assertEquals(50L * 1024L * 1024L, MainViewModel.MAX_INCOMING_IMAGE_BYTES)
        assertEquals(300L * 1024L * 1024L, MainViewModel.MAX_INCOMING_BATCH_BYTES)
        assertEquals(
            MainViewModel.MAX_INCOMING_PDF_BYTES,
            MainViewModel.perFileByteLimit(ExternalMimeCategory.PDF)
        )
        assertEquals(
            MainViewModel.MAX_INCOMING_IMAGE_BYTES,
            MainViewModel.perFileByteLimit(ExternalMimeCategory.IMAGE)
        )

        assertEquals(
            MainViewModel.ERROR_UNSUPPORTED_TYPE,
            MainViewModel.mapImportErrorMessage(UnsupportedShareTypeException())
        )
        assertEquals(
            MainViewModel.ERROR_FILE_TOO_LARGE,
            MainViewModel.mapImportErrorMessage(FileStorageHelper.FileTooLargeException("/secret/path"))
        )
        assertEquals(
            MainViewModel.ERROR_INVALID_FILE,
            MainViewModel.mapImportErrorMessage(InvalidShareFileException())
        )
        assertEquals(
            MainViewModel.ERROR_FALLBACK,
            MainViewModel.mapImportErrorMessage(IOException("sensitive provider detail"))
        )
    }

    @Test
    fun `non-PDF header is rejected before staging and crafted MIME is not echoed`() = runTest(mainDispatcher) {
        val fakePdfUri = provider.register(
            id = "fake_html.pdf",
            displayName = "fake.pdf",
            mimeType = "application/pdf",
            bytes = "<html><script>alert(1)</script></html>".toByteArray()
        )
        val vm = MainViewModel(storageHelper, isolatedContext, mainDispatcher)

        vm.handleIncomingIntent(
            Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(fakePdfUri, "application/pdf")
            }
        )
        mainDispatcher.scheduler.advanceUntilIdle()
        val err = vm.externalImportError.value
        assertEquals(MainViewModel.ERROR_INVALID_FILE, err)
        val inboxDir = File(isolatedCache, "external_inbox")
        assertTrue(
            "Expected no staged file written for invalid PDF header",
            !inboxDir.exists() || inboxDir.listFiles().isNullOrEmpty()
        )

        vm.dismissExternalError()
        val evilMimeUri = provider.register(
            id = "evil_mime.pdf",
            displayName = "evil.pdf",
            mimeType = "text/html<script>evil</script>",
            bytes = "%PDF-1.7\nhello".toByteArray()
        )
        vm.handleIncomingIntent(
            Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(evilMimeUri, "application/pdf")
            }
        )
        mainDispatcher.scheduler.advanceUntilIdle()
        val mimeErr = vm.externalImportError.value
        assertEquals(MainViewModel.ERROR_UNSUPPORTED_TYPE, mimeErr)
        assertFalse(mimeErr!!.contains("<script>"))
    }

    @Test
    fun `overwriting pending action and clearing ViewModel release external_inbox files`() = runTest(mainDispatcher) {
        val uri1 = provider.register(
            id = "first.pdf",
            displayName = "first.pdf",
            mimeType = "application/pdf",
            bytes = "%PDF-1.7\nfirst".toByteArray()
        )
        val uri2 = provider.register(
            id = "second.pdf",
            displayName = "second.pdf",
            mimeType = "application/pdf",
            bytes = "%PDF-1.7\nsecond".toByteArray()
        )

        val store = ViewModelStore()
        val vm = MainViewModel(storageHelper, isolatedContext, mainDispatcher)
        store.put("main", vm)

        vm.handleIncomingIntent(Intent(Intent.ACTION_SEND).apply {
            type = "application/pdf"
            putExtra(Intent.EXTRA_STREAM, uri1)
        })
        val firstAction = withTimeout(5_000L) {
            vm.pendingExternalAction.first { it is PendingExternalAction.ChoosePdfAction }
        } as PendingExternalAction.ChoosePdfAction
        val firstFile = File(firstAction.uri.path!!)
        assertTrue(firstFile.exists())

        // Second intent overwrites unconsumed firstAction -> firstFile must be released and deleted.
        vm.handleIncomingIntent(Intent(Intent.ACTION_SEND).apply {
            type = "application/pdf"
            putExtra(Intent.EXTRA_STREAM, uri2)
        })
        val secondAction = withTimeout(5_000L) {
            vm.pendingExternalAction.first {
                it is PendingExternalAction.ChoosePdfAction && it.uri != firstAction.uri
            }
        } as PendingExternalAction.ChoosePdfAction
        mainDispatcher.scheduler.advanceUntilIdle()
        val secondFile = File(secondAction.uri.path!!)
        assertFalse(firstFile.exists())
        assertTrue(secondFile.exists())

        // Clearing the ViewModelStore invokes onCleared() -> releases remaining unconsumed file.
        store.clear()
        mainDispatcher.scheduler.advanceUntilIdle()
        assertNull(vm.pendingExternalAction.value)
        assertFalse(secondFile.exists())
    }

    class FakeIntentSafProvider : ContentProvider() {
        companion object {
            const val AUTHORITY = "com.offlinepdf.test.intent.saf"
        }

        lateinit var backingDir: File
        private data class Entry(val displayName: String, val mimeType: String, val file: File)
        private val entries = mutableMapOf<String, Entry>()

        fun register(id: String, displayName: String, mimeType: String, bytes: ByteArray): Uri {
            val file = File(backingDir, id).apply { writeBytes(bytes) }
            entries[id] = Entry(displayName, mimeType, file)
            return Uri.parse("content://$AUTHORITY/$id")
        }

        override fun onCreate(): Boolean = true

        override fun getType(uri: Uri): String? = entries[uri.lastPathSegment]?.mimeType

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?
        ): Cursor? {
            val entry = entries[uri.lastPathSegment] ?: return null
            return MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)).apply {
                addRow(arrayOf<Any?>(entry.displayName, entry.file.length()))
            }
        }

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            val entry = entries[uri.lastPathSegment] ?: throw IOException("Not found: $uri")
            return ParcelFileDescriptor.open(entry.file, ParcelFileDescriptor.MODE_READ_ONLY)
        }

        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
    }
}
