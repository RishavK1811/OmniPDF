package com.offlinepdf.app.di

import android.content.Context
import androidx.room.Room
import com.offlinepdf.app.data.local.BookmarkDao
import com.offlinepdf.app.data.local.PdfAllDatabase
import com.offlinepdf.app.data.local.RecentFileDao
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {

    @Provides
    @Singleton
    fun providePdfAllDatabase(
        @ApplicationContext context: Context
    ): PdfAllDatabase {
        return Room.databaseBuilder(
            context,
            PdfAllDatabase::class.java,
            "pdfall_rk.db"
        )
            .addMigrations(
                PdfAllDatabase.MIGRATION_1_2,
                PdfAllDatabase.MIGRATION_2_3
            )
            .build()
    }

    @Provides
    fun provideRecentFileDao(database: PdfAllDatabase): RecentFileDao {
        return database.recentFileDao()
    }

    @Provides
    fun provideBookmarkDao(database: PdfAllDatabase): BookmarkDao {
        return database.bookmarkDao()
    }
}
