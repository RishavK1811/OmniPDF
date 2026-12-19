package com.offlinepdf.app.domain.repository

import android.net.Uri
import com.offlinepdf.app.domain.model.CompressionLevel
import com.offlinepdf.app.domain.model.CompressionResult
import com.offlinepdf.app.domain.model.ImageOutputFormat
import com.offlinepdf.app.domain.model.MarginOption
import com.offlinepdf.app.domain.model.PageConfig
import com.offlinepdf.app.domain.model.PageNumberConfig
import com.offlinepdf.app.domain.model.PageSizeOption
import com.offlinepdf.app.domain.model.PdfDocumentInfo
import com.offlinepdf.app.domain.model.RenderScale
import com.offlinepdf.app.domain.model.SplitMode
import com.offlinepdf.app.domain.model.WatermarkConfig
import com.offlinepdf.app.domain.model.WorkResult
import kotlinx.coroutines.flow.Flow

interface PdfRepository {
    suspend fun inspectPdf(uri: Uri): Result<PdfDocumentInfo>
    fun mergePdfs(inputUris: List<Uri>, outputFileName: String): Flow<WorkResult<Uri>>
    fun splitPdf(inputUri: Uri, mode: SplitMode, baseOutputName: String): Flow<WorkResult<List<Uri>>>
    fun organizePages(
        inputUri: Uri,
        pageConfigs: List<PageConfig>,
        outputFileName: String
    ): Flow<WorkResult<Uri>>

    fun convertImagesToPdf(
        imageUris: List<Uri>,
        pageSize: PageSizeOption,
        margin: MarginOption,
        jpegQuality: Int,
        outputFileName: String
    ): Flow<WorkResult<Uri>>

    fun convertPdfToImages(
        pdfUri: Uri,
        pageIndices: List<Int>? = null,
        format: ImageOutputFormat,
        scale: RenderScale,
        outputFolderName: String,
        password: String? = null
    ): Flow<WorkResult<List<Uri>>>

    fun compressPdf(
        pdfUri: Uri,
        level: CompressionLevel,
        outputFileName: String
    ): Flow<WorkResult<CompressionResult>>

    fun lockPdf(
        pdfUri: Uri,
        userPassword: String,
        ownerPassword: String = userPassword,
        outputFileName: String
    ): Flow<WorkResult<Uri>>

    fun unlockPdf(
        pdfUri: Uri,
        password: String,
        outputFileName: String
    ): Flow<WorkResult<Uri>>

    fun stripMetadata(
        pdfUri: Uri,
        outputFileName: String
    ): Flow<WorkResult<Uri>>

    fun applyWatermarkAndPageNumbers(
        pdfUri: Uri,
        watermark: WatermarkConfig?,
        pageNumbers: PageNumberConfig?,
        outputFileName: String
    ): Flow<WorkResult<Uri>>
}
