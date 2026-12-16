package com.offlinepdf.app.domain.model

sealed interface SplitMode {
    data class ByPageRange(val rangeExpression: String) : SplitMode
    data object ExtractAllPages : SplitMode
    data class EveryNPages(val chunkSize: Int) : SplitMode
}
