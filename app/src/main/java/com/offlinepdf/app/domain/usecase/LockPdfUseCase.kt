package com.offlinepdf.app.domain.usecase

import android.net.Uri
import com.offlinepdf.app.domain.model.WorkResult
import com.offlinepdf.app.domain.repository.PdfRepository
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject

class LockPdfUseCase @Inject constructor(
    private val repository: PdfRepository
) {
    operator fun invoke(
        pdfUri: Uri,
        userPassword: String,
        ownerPassword: String = userPassword,
        outputFileName: String
    ): Flow<WorkResult<Uri>> {
        return repository.lockPdf(
            pdfUri = pdfUri,
            userPassword = userPassword,
            ownerPassword = ownerPassword,
            outputFileName = outputFileName
        )
    }
}
