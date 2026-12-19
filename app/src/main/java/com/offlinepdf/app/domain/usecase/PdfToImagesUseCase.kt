package com.offlinepdf.app.domain.usecase

import android.net.Uri
import com.offlinepdf.app.domain.model.ImageOutputFormat
import com.offlinepdf.app.domain.model.RenderScale
import com.offlinepdf.app.domain.model.WorkResult
import com.offlinepdf.app.domain.repository.PdfRepository
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject

class PdfToImagesUseCase @Inject constructor(
    private val repository: PdfRepository
) {
    operator fun invoke(
        pdfUri: Uri,
        pageIndices: List<Int>? = null,
        format: ImageOutputFormat = ImageOutputFormat.JPG,
        scale: RenderScale = RenderScale.STANDARD,
        outputFolderName: String,
        password: String? = null
    ): Flow<WorkResult<List<Uri>>> {
        return repository.convertPdfToImages(
            pdfUri = pdfUri,
            pageIndices = pageIndices,
            format = format,
            scale = scale,
            outputFolderName = outputFolderName,
            password = password
        )
    }
}
