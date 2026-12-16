package com.offlinepdf.app.data.local

import androidx.room.Database
import androidx.room.RoomDatabase

@Database(
    entities = [RecentFileEntity::class],
    version = 1,
    exportSchema = false
)
abstract class PdfAllDatabase : RoomDatabase() {
    abstract fun recentFileDao(): RecentFileDao
}
