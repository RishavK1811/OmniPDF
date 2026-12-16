package com.offlinepdf.app.data.repository

import android.net.Uri
import com.offlinepdf.app.data.engine.PdfBoxEngine
import com.offlinepdf.app.data.local.RecentFileDao
import com.offlinepdf.app.data.local.RecentFileEntity
import com.offlinepdf.app.di.IoDispatcher
import com.offlinepdf.app.domain.model.RecentFile
import com.offlinepdf.app.domain.repository.RecentFilesRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class RecentFilesRepositoryImpl @Inject constructor(
    private val recentFileDao: RecentFileDao,
    private val fileStorageHelper: FileStorageHelper,
    private val pdfBoxEngine: PdfBoxEngine,
    @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher
) : RecentFilesRepository {

    override fun observeRecentFiles(limit: Int): Flow<List<RecentFile>> {
        return recentFileDao.observeRecentFiles(limit).map { entities ->
            entities.map { it.toDomain() }
        }
    }

    override suspend fun recordFile(
        uri: Uri,
        name: String,
        sizeBytes: Long,
        pageCount: Int,
        toolUsed: String
    ) {
        withContext(ioDispatcher) {
            runCatching {
                recentFileDao.upsertByUri(
                    RecentFileEntity(
                        uriString = uri.toString(),
                        name = name.ifBlank { "document.pdf" },
                        sizeBytes = sizeBytes.coerceAtLeast(0L),
                        pageCount = pageCount.coerceAtLeast(0),
                        toolUsed = toolUsed,
                        lastAccessedAt = System.currentTimeMillis()
                    )
                )
            }
        }
    }

    override suspend fun recordExportedPdf(
        uri: Uri,
        toolUsed: String,
        fallbackName: String?,
        knownSizeBytes: Long?
    ) {
        withContext(ioDispatcher) {
            runCatching {
                val metadata = fileStorageHelper.getFileMetadata(uri)
                val inspected = pdfBoxEngine.inspectPdf(uri).getOrNull()
                val resolvedName = inspected?.name?.takeIf { it.isNotBlank() }
                    ?: metadata.displayName.takeIf { it.isNotBlank() }
                    ?: fallbackName
                    ?: "document.pdf"
                val resolvedSize = knownSizeBytes?.takeIf { it > 0L }
                    ?: inspected?.sizeBytes?.takeIf { it > 0L }
                    ?: metadata.sizeBytes
                val resolvedPages = inspected?.pageCount ?: 0

                recentFileDao.upsertByUri(
                    RecentFileEntity(
                        uriString = uri.toString(),
                        name = resolvedName,
                        sizeBytes = resolvedSize.coerceAtLeast(0L),
                        pageCount = resolvedPages.coerceAtLeast(0),
                        toolUsed = toolUsed,
                        lastAccessedAt = System.currentTimeMillis()
                    )
                )
            }
        }
    }

    override suspend fun deleteById(id: Long) {
        withContext(ioDispatcher) {
            recentFileDao.deleteById(id)
        }
    }

    override suspend fun clearAll() {
        withContext(ioDispatcher) {
            recentFileDao.clearAll()
        }
    }
}
