package com.offlinepdf.app.data.local

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface BookmarkDao {

    @Query("SELECT * FROM bookmarks WHERE documentKey = :documentKey ORDER BY pageIndex ASC")
    fun observeBookmarks(documentKey: String): Flow<List<BookmarkEntity>>

    @Query("SELECT * FROM bookmarks WHERE documentKey = :documentKey AND pageIndex = :pageIndex LIMIT 1")
    suspend fun findByDocumentAndPage(documentKey: String, pageIndex: Int): BookmarkEntity?

    @Upsert
    suspend fun upsert(bookmark: BookmarkEntity)

    @Transaction
    suspend fun upsertByDocumentAndPage(bookmark: BookmarkEntity) {
        val existing = findByDocumentAndPage(bookmark.documentKey, bookmark.pageIndex)
        upsert(if (existing != null) bookmark.copy(id = existing.id) else bookmark)
    }

    @Query("UPDATE bookmarks SET label = :label WHERE id = :id")
    suspend fun updateLabel(id: Long, label: String)

    @Query("DELETE FROM bookmarks WHERE documentKey = :documentKey AND pageIndex = :pageIndex")
    suspend fun deleteByDocumentAndPage(documentKey: String, pageIndex: Int)

    @Query("DELETE FROM bookmarks WHERE id = :id")
    suspend fun deleteById(id: Long)
}
