package com.offlinepdf.app.data.local

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RecentFileDatabaseTest {

    private lateinit var database: PdfAllDatabase
    private lateinit var dao: RecentFileDao

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, PdfAllDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dao = database.recentFileDao()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `upsertByUri deduplicates by uriString and orders by lastAccessedAt descending`() = runTest {
        dao.upsertByUri(
            RecentFileEntity(
                uriString = "content://docs/a.pdf",
                name = "a.pdf",
                sizeBytes = 1000L,
                pageCount = 2,
                toolUsed = "Viewed",
                lastAccessedAt = 100L
            )
        )
        dao.upsertByUri(
            RecentFileEntity(
                uriString = "content://docs/b.pdf",
                name = "b.pdf",
                sizeBytes = 2000L,
                pageCount = 5,
                toolUsed = "Merged",
                lastAccessedAt = 200L
            )
        )
        dao.upsertByUri(
            RecentFileEntity(
                uriString = "content://docs/a.pdf",
                name = "a.pdf",
                sizeBytes = 1000L,
                pageCount = 2,
                toolUsed = "Compressed",
                lastAccessedAt = 300L
            )
        )

        val items = dao.observeRecentFiles(limit = 20).first()
        assertEquals(2, items.size)
        assertEquals("content://docs/a.pdf", items[0].uriString)
        assertEquals("Compressed", items[0].toolUsed)
        assertEquals(300L, items[0].lastAccessedAt)
        assertEquals("content://docs/b.pdf", items[1].uriString)

        dao.deleteById(items[0].id)
        val afterDelete = dao.observeRecentFiles().first()
        assertEquals(1, afterDelete.size)
        assertEquals("content://docs/b.pdf", afterDelete[0].uriString)

        dao.clearAll()
        assertTrue(dao.observeRecentFiles().first().isEmpty())
    }
}
