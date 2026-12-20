package com.offlinepdf.app.data.local

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PdfAllDatabaseMigrationTest {

    @Test
    fun `migration 2 to 3 adds lastAccessedAt index without losing recent files`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "migration_2_3_test.db"
        context.deleteDatabase(dbName)
        val dbFile = context.getDatabasePath(dbName)
        dbFile.parentFile?.mkdirs()

        // Create a realistic v2 SQLite database with existing history row (without lastAccessedAt index).
        SQLiteDatabase.openOrCreateDatabase(dbFile, null).use { rawDb ->
            rawDb.execSQL(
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
            rawDb.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS `index_recent_files_uriString` ON `recent_files` (`uriString`)"
            )
            rawDb.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `bookmarks` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `documentKey` TEXT NOT NULL,
                    `pageIndex` INTEGER NOT NULL,
                    `label` TEXT NOT NULL,
                    `createdAt` INTEGER NOT NULL
                )
                """.trimIndent()
            )
            rawDb.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS `index_bookmarks_documentKey_pageIndex` ON `bookmarks` (`documentKey`, `pageIndex`)"
            )
            rawDb.execSQL(
                """
                INSERT INTO `recent_files` (`uriString`, `name`, `sizeBytes`, `pageCount`, `toolUsed`, `lastAccessedAt`)
                VALUES ('content://test/keep.pdf', 'keep.pdf', 12345, 3, 'Viewed', 1700000000000)
                """.trimIndent()
            )
            rawDb.version = 2
        }

        val migratedDb = Room.databaseBuilder(context, PdfAllDatabase::class.java, dbName)
            .addMigrations(PdfAllDatabase.MIGRATION_1_2, PdfAllDatabase.MIGRATION_2_3)
            .allowMainThreadQueries()
            .build()

        try {
            val rows = migratedDb.recentFileDao().observeRecentFiles(limit = 10).first()
            assertEquals(1, rows.size)
            assertEquals("keep.pdf", rows.first().name)
            assertEquals(1_700_000_000_000L, rows.first().lastAccessedAt)

            val indexNames = mutableSetOf<String>()
            migratedDb.openHelper.writableDatabase
                .query("PRAGMA index_list(`recent_files`)")
                .use { cursor ->
                    val nameIdx = cursor.getColumnIndexOrThrow("name")
                    while (cursor.moveToNext()) {
                        indexNames += cursor.getString(nameIdx)
                    }
                }
            assertTrue(
                "Expected index_recent_files_lastAccessedAt in $indexNames",
                "index_recent_files_lastAccessedAt" in indexNames
            )
            assertTrue(
                "Expected index_recent_files_uriString in $indexNames",
                "index_recent_files_uriString" in indexNames
            )
        } finally {
            migratedDb.close()
            context.deleteDatabase(dbName)
        }
    }
}
