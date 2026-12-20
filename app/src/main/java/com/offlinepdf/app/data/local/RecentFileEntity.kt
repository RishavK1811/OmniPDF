package com.offlinepdf.app.data.local

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.offlinepdf.app.domain.model.RecentFile

@Entity(
    tableName = "recent_files",
    indices = [
        Index(value = ["uriString"], unique = true),
        Index(value = ["lastAccessedAt"])
    ]
)
data class RecentFileEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val uriString: String,
    val name: String,
    val sizeBytes: Long,
    val pageCount: Int,
    val toolUsed: String,
    val lastAccessedAt: Long
) {
    fun toDomain(): RecentFile = RecentFile(
        id = id,
        uriString = uriString,
        name = name,
        sizeBytes = sizeBytes,
        pageCount = pageCount,
        toolUsed = toolUsed,
        lastAccessedAt = lastAccessedAt
    )

    companion object {
        fun fromDomain(file: RecentFile): RecentFileEntity = RecentFileEntity(
            id = file.id,
            uriString = file.uriString,
            name = file.name,
            sizeBytes = file.sizeBytes,
            pageCount = file.pageCount,
            toolUsed = file.toolUsed,
            lastAccessedAt = file.lastAccessedAt
        )
    }
}
