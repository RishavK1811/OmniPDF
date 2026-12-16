package com.offlinepdf.app.domain.model

data class RecentFile(
    val id: Long = 0L,
    val uriString: String,
    val name: String,
    val sizeBytes: Long,
    val pageCount: Int,
    val toolUsed: String,
    val lastAccessedAt: Long
)
