package com.offlinepdf.app.domain.repository

import android.net.Uri
import com.offlinepdf.app.domain.model.RecentFile
import kotlinx.coroutines.flow.Flow

interface RecentFilesRepository {
    fun observeRecentFiles(limit: Int = 20): Flow<List<RecentFile>>
    suspend fun recordFile(
        uri: Uri,
        name: String,
        sizeBytes: Long,
        pageCount: Int,
        toolUsed: String
    )
    suspend fun recordExportedPdf(
        uri: Uri,
        toolUsed: String,
        fallbackName: String? = null,
        knownSizeBytes: Long? = null
    )
    suspend fun deleteById(id: Long)
    suspend fun clearAll()
}
