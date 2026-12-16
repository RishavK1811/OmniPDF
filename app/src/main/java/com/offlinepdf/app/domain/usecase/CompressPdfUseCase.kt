package com.offlinepdf.app.domain.usecase

import android.net.Uri
import com.offlinepdf.app.domain.model.CompressionLevel
import com.offlinepdf.app.domain.model.CompressionResult
import com.offlinepdf.app.domain.model.WorkResult
import com.offlinepdf.app.domain.repository.PdfRepository
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject

class CompressPdfUseCase @Inject constructor(
    private val repository: PdfRepository
) {
    operator fun invoke(
        pdfUri: Uri,
        level: CompressionLevel = CompressionLevel.MEDIUM,
        outputFileName: String
    ): Flow<WorkResult<CompressionResult>> {
        return repository.compressPdf(
            pdfUri = pdfUri,
            level = level,
            outputFileName = outputFileName
        )
    }
}
