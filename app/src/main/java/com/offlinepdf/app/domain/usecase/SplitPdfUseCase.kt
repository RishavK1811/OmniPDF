package com.offlinepdf.app.domain.usecase

import android.net.Uri
import com.offlinepdf.app.domain.model.SplitMode
import com.offlinepdf.app.domain.model.WorkResult
import com.offlinepdf.app.domain.repository.PdfRepository
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject

class SplitPdfUseCase @Inject constructor(
    private val repository: PdfRepository
) {
    operator fun invoke(
        inputUri: Uri,
        mode: SplitMode,
        baseOutputName: String
    ): Flow<WorkResult<List<Uri>>> {
        return repository.splitPdf(inputUri, mode, baseOutputName)
    }
}
