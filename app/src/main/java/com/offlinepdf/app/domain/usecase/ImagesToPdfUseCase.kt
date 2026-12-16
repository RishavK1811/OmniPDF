package com.offlinepdf.app.domain.usecase

import android.net.Uri
import com.offlinepdf.app.domain.model.MarginOption
import com.offlinepdf.app.domain.model.PageSizeOption
import com.offlinepdf.app.domain.model.WorkResult
import com.offlinepdf.app.domain.repository.PdfRepository
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject

class ImagesToPdfUseCase @Inject constructor(
    private val repository: PdfRepository
) {
    operator fun invoke(
        imageUris: List<Uri>,
        pageSize: PageSizeOption = PageSizeOption.A4,
        margin: MarginOption = MarginOption.NONE,
        jpegQuality: Int = 85,
        outputFileName: String
    ): Flow<WorkResult<Uri>> {
        return repository.convertImagesToPdf(
            imageUris = imageUris,
            pageSize = pageSize,
            margin = margin,
            jpegQuality = jpegQuality,
            outputFileName = outputFileName
        )
    }
}
