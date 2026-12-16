package com.offlinepdf.app.domain.usecase

import android.net.Uri
import com.offlinepdf.app.domain.model.PageNumberConfig
import com.offlinepdf.app.domain.model.WatermarkConfig
import com.offlinepdf.app.domain.model.WorkResult
import com.offlinepdf.app.domain.repository.PdfRepository
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject

class WatermarkAndPageNumbersUseCase @Inject constructor(
    private val repository: PdfRepository
) {
    operator fun invoke(
        pdfUri: Uri,
        watermark: WatermarkConfig?,
        pageNumbers: PageNumberConfig?,
        outputFileName: String
    ): Flow<WorkResult<Uri>> {
        return repository.applyWatermarkAndPageNumbers(
            pdfUri = pdfUri,
            watermark = watermark,
            pageNumbers = pageNumbers,
            outputFileName = outputFileName
        )
    }
}
