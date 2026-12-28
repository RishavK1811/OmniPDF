package com.offlinepdf.app.data.local

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface RecentFileDao {

    @Query("SELECT * FROM recent_files ORDER BY lastAccessedAt DESC LIMIT :limit")
    fun observeRecentFiles(limit: Int = 20): Flow<List<RecentFileEntity>>

    @Query("SELECT * FROM recent_files WHERE uriString = :uriString LIMIT 1")
    suspend fun findByUri(uriString: String): RecentFileEntity?

    @Upsert
    suspend fun upsert(file: RecentFileEntity)

    @Transaction
    suspend fun upsertByUri(file: RecentFileEntity) {
        val existing = findByUri(file.uriString)
        upsert(if (existing != null) file.copy(id = existing.id) else file)
        trimToLatest(MAX_RECENT_FILES)
    }

    @Query(
        "DELETE FROM recent_files WHERE id NOT IN " +
            "(SELECT id FROM recent_files ORDER BY lastAccessedAt DESC, id DESC LIMIT :keepCount)"
    )
    suspend fun trimToLatest(keepCount: Int = MAX_RECENT_FILES)

    @Query("DELETE FROM recent_files WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM recent_files")
    suspend fun clearAll()

    companion object {
        const val MAX_RECENT_FILES = 200
    }
}
