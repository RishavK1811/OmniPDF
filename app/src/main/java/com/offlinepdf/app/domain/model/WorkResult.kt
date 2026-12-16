package com.offlinepdf.app.domain.model

sealed interface WorkResult<out T> {
    data class Progress(val percent: Int, val message: String) : WorkResult<Nothing>
    data class Success<T>(val data: T) : WorkResult<T>
    data class Error(val message: String, val throwable: Throwable? = null) : WorkResult<Nothing>
}
