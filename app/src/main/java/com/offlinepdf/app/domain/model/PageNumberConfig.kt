package com.offlinepdf.app.domain.model

data class PageNumberConfig(
    val position: PageNumberPosition = PageNumberPosition.BOTTOM_CENTER,
    val startNumber: Int = 1,
    val includeTotalPages: Boolean = true
) {
    fun formatLabel(pageIndex: Int, totalPages: Int): String {
        return formatLabel(
            pageIndex = pageIndex,
            totalPages = totalPages,
            startNumber = startNumber,
            includeTotalPages = includeTotalPages
        )
    }

    companion object {
        fun formatLabel(
            pageIndex: Int,
            totalPages: Int,
            startNumber: Int,
            includeTotalPages: Boolean
        ): String {
            val number = startNumber + pageIndex.coerceAtLeast(0)
            return if (includeTotalPages) {
                "$number / $totalPages"
            } else {
                "$number"
            }
        }
    }
}
