package com.offlinepdf.app.ui.home

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.offlinepdf.app.data.engine.NativePdfRenderEngine
import com.offlinepdf.app.data.performance.DeviceMemoryProfile
import com.offlinepdf.app.data.repository.FileStorageHelper
import com.offlinepdf.app.domain.model.RecentFile
import com.offlinepdf.app.domain.repository.RecentFilesRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HomeViewModelTest {

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var context: Context
    private lateinit var fileStorageHelper: FileStorageHelper
    private lateinit var repository: FakeRecentFilesRepository
    private lateinit var viewModel: HomeViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        context = ApplicationProvider.getApplicationContext()
        fileStorageHelper = FileStorageHelper(context)
        repository = FakeRecentFilesRepository()
        val renderEngine = NativePdfRenderEngine(fileStorageHelper, testDispatcher)
        viewModel = HomeViewModel(
            recentFilesRepository = repository,
            nativePdfRenderEngine = renderEngine,
            fileStorageHelper = fileStorageHelper,
            memoryConfig = DeviceMemoryProfile.LOW_CONFIG,
            context = context,
            ioDispatcher = testDispatcher
        )
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `rapid double tap on recent file emits only one OpenPdfViewer event`() = runTest {
        val pdfFile = File(context.cacheDir, "sample_home_test.pdf").apply {
            writeBytes("%PDF-1.4\n%%EOF\n".toByteArray())
        }
        val uri = Uri.fromFile(pdfFile)
        val recent = RecentFile(
            id = 1L,
            uriString = uri.toString(),
            name = "sample_home_test.pdf",
            sizeBytes = pdfFile.length(),
            pageCount = 1,
            toolUsed = "Viewed",
            lastAccessedAt = 100L
        )
        val collected = mutableListOf<HomeEvent>()
        val job = launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.events.collect { collected.add(it) }
        }

        try {
            viewModel.onRecentFileClicked(recent)
            viewModel.onRecentFileClicked(recent)
            advanceUntilIdle()

            assertEquals(1, collected.size)
            assertTrue(collected.first() is HomeEvent.OpenPdfViewer)
            assertEquals(uri, (collected.first() as HomeEvent.OpenPdfViewer).uri)
        } finally {
            job.cancel()
            pdfFile.delete()
        }
    }

    @Test
    fun `missing recent file emits message without crashing and removes stale entry`() = runTest {
        val missingFile = File(context.cacheDir, "definitely_missing_home_test.pdf")
        if (missingFile.exists()) missingFile.delete()
        val recent = RecentFile(
            id = 42L,
            uriString = Uri.fromFile(missingFile).toString(),
            name = "missing.pdf",
            sizeBytes = 123L,
            pageCount = 1,
            toolUsed = "Viewed",
            lastAccessedAt = 200L
        )
        repository.seed(listOf(recent))

        val collected = mutableListOf<HomeEvent>()
        val job = launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.events.collect { collected.add(it) }
        }

        try {
            viewModel.onRecentFileClicked(recent)
            advanceUntilIdle()

            assertEquals(1, collected.size)
            assertTrue(collected.first() is HomeEvent.ShowMessage)
            assertTrue(repository.deletedIds.contains(42L))
        } finally {
            job.cancel()
        }
    }

    @Test
    fun `clearFailedThumbnailCache clears failures and bumps thumbnailVersion to allow retry`() = runTest {
        val stateJob = launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.uiState.collect {}
        }
        try {
            val missing = RecentFile(
                id = 7L,
                uriString = "content://nonexistent/fail_thumb.pdf",
                name = "fail.pdf",
                sizeBytes = 100L,
                pageCount = 1,
                toolUsed = "Viewed",
                lastAccessedAt = 300L
            )

            viewModel.requestThumbnail(missing)
            advanceUntilIdle()

            val beforeVersion = viewModel.uiState.value.thumbnailVersion
            viewModel.clearFailedThumbnailCache()
            advanceUntilIdle()

            assertTrue(viewModel.uiState.value.thumbnailVersion > beforeVersion)
        } finally {
            stateJob.cancel()
        }
    }

    @Test
    fun `onRecentFileShareClicked rejects missing file and emits message`() = runTest {
        val missingFile = File(context.cacheDir, "missing_share_test.pdf")
        if (missingFile.exists()) missingFile.delete()
        val recent = RecentFile(
            id = 99L,
            uriString = Uri.fromFile(missingFile).toString(),
            name = "missing_share.pdf",
            sizeBytes = 50L,
            pageCount = 1,
            toolUsed = "Viewed",
            lastAccessedAt = 400L
        )
        var readyCalled = false
        val collected = mutableListOf<HomeEvent>()
        val job = launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.events.collect { collected.add(it) }
        }

        try {
            viewModel.onRecentFileShareClicked(recent) { readyCalled = true }
            advanceUntilIdle()

            assertEquals(false, readyCalled)
            assertEquals(1, collected.size)
            assertTrue(collected.first() is HomeEvent.ShowMessage)
            assertTrue(repository.deletedIds.contains(99L))
        } finally {
            job.cancel()
        }
    }

    private class FakeRecentFilesRepository : RecentFilesRepository {
        private val items = MutableStateFlow<List<RecentFile>>(emptyList())
        val deletedIds = mutableListOf<Long>()

        fun seed(list: List<RecentFile>) {
            items.value = list
        }

        override fun observeRecentFiles(limit: Int): Flow<List<RecentFile>> = items.asStateFlow()

        override suspend fun recordFile(
            uri: Uri,
            name: String,
            sizeBytes: Long,
            pageCount: Int,
            toolUsed: String
        ) = Unit

        override suspend fun recordExportedPdf(
            uri: Uri,
            toolUsed: String,
            fallbackName: String?,
            knownSizeBytes: Long?
        ) = Unit

        override suspend fun deleteById(id: Long) {
            deletedIds.add(id)
            items.value = items.value.filterNot { it.id == id }
        }

        override suspend fun clearAll() {
            items.value = emptyList()
        }
    }
}
