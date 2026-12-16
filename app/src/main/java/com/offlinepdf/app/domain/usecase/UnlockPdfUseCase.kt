package com.offlinepdf.app.domain.usecase

import android.net.Uri
import com.offlinepdf.app.domain.model.WorkResult
import com.offlinepdf.app.domain.repository.PdfRepository
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject

class UnlockPdfUseCase @Inject constructor(
    private val repository: PdfRepository
) {
    operator fun invoke(
        pdfUri: Uri,
        password: String,
        outputFileName: String
    ): Flow<WorkResult<Uri>> {
        return repository.unlockPdf(
            pdfUri = pdfUri,
            password = password,
            outputFileName = outputFileName
        )
    }
}
