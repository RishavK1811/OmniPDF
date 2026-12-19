package com.offlinepdf.app.data.repository

import android.net.Uri
import com.offlinepdf.app.data.engine.ImageToPdfEngine
import com.offlinepdf.app.data.engine.NativePdfRenderEngine
import com.offlinepdf.app.data.engine.PdfBoxEngine
import com.offlinepdf.app.data.engine.PdfCompressionEngine
import com.offlinepdf.app.data.engine.PdfOverlayEngine
import com.offlinepdf.app.data.engine.PdfSecurityEngine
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
import com.offlinepdf.app.domain.repository.PdfRepository
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class PdfRepositoryImpl @Inject constructor(
    private val pdfBoxEngine: PdfBoxEngine,
    private val imageToPdfEngine: ImageToPdfEngine,
    private val nativePdfRenderEngine: NativePdfRenderEngine,
    private val pdfCompressionEngine: PdfCompressionEngine,
    private val pdfSecurityEngine: PdfSecurityEngine,
    private val pdfOverlayEngine: PdfOverlayEngine
) : PdfRepository {

    override suspend fun inspectPdf(uri: Uri): Result<PdfDocumentInfo> {
        return pdfBoxEngine.inspectPdf(uri)
    }

    override fun mergePdfs(inputUris: List<Uri>, outputFileName: String): Flow<WorkResult<Uri>> {
        return pdfBoxEngine.mergePdfs(inputUris, outputFileName)
    }

    override fun splitPdf(
        inputUri: Uri,
        mode: SplitMode,
        baseOutputName: String
    ): Flow<WorkResult<List<Uri>>> {
        return pdfBoxEngine.splitPdf(inputUri, mode, baseOutputName)
    }

    override fun organizePages(
        inputUri: Uri,
        pageConfigs: List<PageConfig>,
        outputFileName: String
    ): Flow<WorkResult<Uri>> {
        return pdfBoxEngine.organizePages(inputUri, pageConfigs, outputFileName)
    }

    override fun convertImagesToPdf(
        imageUris: List<Uri>,
        pageSize: PageSizeOption,
        margin: MarginOption,
        jpegQuality: Int,
        outputFileName: String
    ): Flow<WorkResult<Uri>> {
        return imageToPdfEngine.convertImagesToPdf(
            imageUris = imageUris,
            pageSize = pageSize,
            margin = margin,
            jpegQuality = jpegQuality,
            outputFileName = outputFileName
        )
    }

    override fun convertPdfToImages(
        pdfUri: Uri,
        pageIndices: List<Int>?,
        format: ImageOutputFormat,
        scale: RenderScale,
        outputFolderName: String,
        password: String?
    ): Flow<WorkResult<List<Uri>>> {
        return nativePdfRenderEngine.convertPdfToImages(
            pdfUri = pdfUri,
            pageIndices = pageIndices,
            format = format,
            scale = scale,
            outputFolderName = outputFolderName,
            password = password
        )
    }

    override fun compressPdf(
        pdfUri: Uri,
        level: CompressionLevel,
        outputFileName: String
    ): Flow<WorkResult<CompressionResult>> {
        return pdfCompressionEngine.compressPdf(
            pdfUri = pdfUri,
            level = level,
            outputFileName = outputFileName
        )
    }

    override fun lockPdf(
        pdfUri: Uri,
        userPassword: String,
        ownerPassword: String,
        outputFileName: String
    ): Flow<WorkResult<Uri>> {
        return pdfSecurityEngine.lockPdf(
            pdfUri = pdfUri,
            userPassword = userPassword,
            ownerPassword = ownerPassword,
            outputFileName = outputFileName
        )
    }

    override fun unlockPdf(
        pdfUri: Uri,
        password: String,
        outputFileName: String
    ): Flow<WorkResult<Uri>> {
        return pdfSecurityEngine.unlockPdf(
            pdfUri = pdfUri,
            password = password,
            outputFileName = outputFileName
        )
    }

    override fun stripMetadata(
        pdfUri: Uri,
        outputFileName: String
    ): Flow<WorkResult<Uri>> {
        return pdfSecurityEngine.stripMetadata(
            pdfUri = pdfUri,
            outputFileName = outputFileName
        )
    }

    override fun applyWatermarkAndPageNumbers(
        pdfUri: Uri,
        watermark: WatermarkConfig?,
        pageNumbers: PageNumberConfig?,
        outputFileName: String
    ): Flow<WorkResult<Uri>> {
        return pdfOverlayEngine.applyWatermarkAndPageNumbers(
            pdfUri = pdfUri,
            watermark = watermark,
            pageNumbers = pageNumbers,
            outputFileName = outputFileName
        )
    }
}
