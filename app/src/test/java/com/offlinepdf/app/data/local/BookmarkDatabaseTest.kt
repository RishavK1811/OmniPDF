package com.offlinepdf.app.data.local

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteOpenHelper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BookmarkDatabaseTest {

    private lateinit var context: Context
    private lateinit var inMemoryDb: PdfAllDatabase
    private lateinit var bookmarkDao: BookmarkDao

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        inMemoryDb = Room.inMemoryDatabaseBuilder(context, PdfAllDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        bookmarkDao = inMemoryDb.bookmarkDao()
    }

    @After
    fun tearDown() {
        inMemoryDb.close()
        context.deleteDatabase(MIGRATION_TEST_DB_NAME)
    }

    @Test
    fun `bookmarkDao supports insert rename uniqueness and delete`() = runTest {
        val docA = "content://docs/manual.pdf"
        val docB = "content://docs/other.pdf"

        bookmarkDao.upsertByDocumentAndPage(
            BookmarkEntity(documentKey = docA, pageIndex = 4, label = "Page 5", createdAt = 100L)
        )
        bookmarkDao.upsertByDocumentAndPage(
            BookmarkEntity(documentKey = docA, pageIndex = 1, label = "Intro", createdAt = 200L)
        )
        bookmarkDao.upsertByDocumentAndPage(
            BookmarkEntity(documentKey = docB, pageIndex = 0, label = "Cover", createdAt = 300L)
        )

        // Updating same (documentKey, pageIndex) updates instead of duplicating
        bookmarkDao.upsertByDocumentAndPage(
            BookmarkEntity(documentKey = docA, pageIndex = 4, label = "Summary", createdAt = 400L)
        )

        val listA = bookmarkDao.observeBookmarks(docA).first()
        assertEquals(2, listA.size)
        assertEquals(1, listA[0].pageIndex)
        assertEquals("Intro", listA[0].label)
        assertEquals(4, listA[1].pageIndex)
        assertEquals("Summary", listA[1].label)

        // Rename via updateLabel
        bookmarkDao.updateLabel(listA[0].id, "Chapter 1")
        val renamed = bookmarkDao.findByDocumentAndPage(docA, 1)
        assertEquals("Chapter 1", renamed?.label)

        // Raw duplicate insert violates unique index on (documentKey, pageIndex)
        try {
            inMemoryDb.openHelper.writableDatabase.execSQL(
                "INSERT INTO bookmarks (documentKey, pageIndex, label, createdAt) VALUES ('$docA', 1, 'Dup', 500)"
            )
            fail("Expected SQLiteException for duplicate (documentKey, pageIndex)")
        } catch (_: SQLiteException) {
            // Expected
        }

        // Delete by document and page
        bookmarkDao.deleteByDocumentAndPage(docA, 1)
        assertNull(bookmarkDao.findByDocumentAndPage(docA, 1))
        assertEquals(1, bookmarkDao.observeBookmarks(docA).first().size)

        // Delete by ID
        bookmarkDao.deleteById(listA[1].id)
        assertTrue(bookmarkDao.observeBookmarks(docA).first().isEmpty())
        assertEquals(1, bookmarkDao.observeBookmarks(docB).first().size)
    }

    @Test
    fun `migration 1 to 2 preserves existing recent_files and creates bookmarks table`() = runTest {
        context.deleteDatabase(MIGRATION_TEST_DB_NAME)

        // Create a real v1 database and insert a RecentFileEntity row
        val v1Helper = object : SQLiteOpenHelper(context, MIGRATION_TEST_DB_NAME, null, 1) {
            override fun onCreate(db: SQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `recent_files` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `uriString` TEXT NOT NULL,
                        `name` TEXT NOT NULL,
                        `sizeBytes` INTEGER NOT NULL,
                        `pageCount` INTEGER NOT NULL,
                        `toolUsed` TEXT NOT NULL,
                        `lastAccessedAt` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE UNIQUE INDEX IF NOT EXISTS `index_recent_files_uriString`
                    ON `recent_files` (`uriString`)
                    """.trimIndent()
                )
            }

            override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        }
        v1Helper.writableDatabase.use { db ->
            db.execSQL(
                """
                INSERT INTO recent_files (uriString, name, sizeBytes, pageCount, toolUsed, lastAccessedAt)
                VALUES ('content://docs/important.pdf', 'important.pdf', 4096, 12, 'Viewed', 9999)
                """.trimIndent()
            )
        }
        v1Helper.close()

        // Open with Room v2 + MIGRATION_1_2 (without destructive migration)
        val migratedDb = Room.databaseBuilder(
            context,
            PdfAllDatabase::class.java,
            MIGRATION_TEST_DB_NAME
        )
            .addMigrations(
                PdfAllDatabase.MIGRATION_1_2,
                PdfAllDatabase.MIGRATION_2_3
            )
            .allowMainThreadQueries()
            .build()

        try {
            val recents = migratedDb.recentFileDao().observeRecentFiles(limit = 10).first()
            assertEquals(1, recents.size)
            assertEquals("important.pdf", recents[0].name)
            assertEquals(4096L, recents[0].sizeBytes)
            assertEquals(12, recents[0].pageCount)

            val docKey = "content://docs/important.pdf"
            migratedDb.bookmarkDao().upsertByDocumentAndPage(
                BookmarkEntity(documentKey = docKey, pageIndex = 3, label = "Key Table", createdAt = 12345L)
            )
            val bookmarks = migratedDb.bookmarkDao().observeBookmarks(docKey).first()
            assertEquals(1, bookmarks.size)
            assertEquals(3, bookmarks[0].pageIndex)
            assertEquals("Key Table", bookmarks[0].label)
        } finally {
            migratedDb.close()
        }
    }

    companion object {
        private const val MIGRATION_TEST_DB_NAME = "pdfall_rk_migration_test.db"
    }
}
