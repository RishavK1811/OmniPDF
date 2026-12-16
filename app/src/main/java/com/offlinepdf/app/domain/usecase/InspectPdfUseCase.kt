package com.offlinepdf.app.domain.usecase

import android.net.Uri
import com.offlinepdf.app.domain.model.PdfDocumentInfo
import com.offlinepdf.app.domain.repository.PdfRepository
import javax.inject.Inject

class InspectPdfUseCase @Inject constructor(
    private val repository: PdfRepository
) {
    suspend operator fun invoke(uri: Uri): Result<PdfDocumentInfo> {
        return repository.inspectPdf(uri)
    }
}
