package com.offlinepdf.app.di

import android.content.Context
import com.offlinepdf.app.OfflinePdfApp
import com.offlinepdf.app.data.performance.MemoryTuningConfig
import com.offlinepdf.app.data.repository.FileStorageHelper
import com.offlinepdf.app.data.repository.SessionPdfCache
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import javax.inject.Qualifier
import javax.inject.Singleton

@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class IoDispatcher

@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    @Provides
    @IoDispatcher
    fun provideIoDispatcher(): CoroutineDispatcher = Dispatchers.IO

    @Provides
    @Singleton
    fun provideFileStorageHelper(
        @ApplicationContext context: Context
    ): FileStorageHelper = FileStorageHelper(context)

    @Provides
    @Singleton
    fun provideMemoryTuningConfig(
        @ApplicationContext context: Context
    ): MemoryTuningConfig = OfflinePdfApp.getOrDetectMemoryConfig(context)

    @Provides
    @Singleton
    fun provideSessionPdfCache(
        @ApplicationContext context: Context,
        fileStorageHelper: FileStorageHelper,
        memoryTuningConfig: MemoryTuningConfig
    ): SessionPdfCache = SessionPdfCache(context, fileStorageHelper, memoryTuningConfig)
}
