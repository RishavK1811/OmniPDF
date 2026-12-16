package com.offlinepdf.app.domain.usecase

import android.net.Uri
import com.offlinepdf.app.domain.model.PageConfig
import com.offlinepdf.app.domain.model.WorkResult
import com.offlinepdf.app.domain.repository.PdfRepository
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject

class OrganizePagesUseCase @Inject constructor(
    private val repository: PdfRepository
) {
    operator fun invoke(
        inputUri: Uri,
        pageConfigs: List<PageConfig>,
        outputFileName: String
    ): Flow<WorkResult<Uri>> {
        return repository.organizePages(inputUri, pageConfigs, outputFileName)
    }
}
