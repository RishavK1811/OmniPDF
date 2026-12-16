package com.offlinepdf.app.di

import com.offlinepdf.app.data.repository.PdfRepositoryImpl
import com.offlinepdf.app.data.repository.RecentFilesRepositoryImpl
import com.offlinepdf.app.domain.repository.PdfRepository
import com.offlinepdf.app.domain.repository.RecentFilesRepository
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class RepositoryModule {

    @Binds
    @Singleton
    abstract fun bindPdfRepository(impl: PdfRepositoryImpl): PdfRepository

    @Binds
    @Singleton
    abstract fun bindRecentFilesRepository(impl: RecentFilesRepositoryImpl): RecentFilesRepository
}
