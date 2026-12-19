package com.offlinepdf.app.domain.usecase

import android.net.Uri
import com.offlinepdf.app.domain.model.CompressionLevel
import com.offlinepdf.app.domain.model.CompressionResult
import com.offlinepdf.app.domain.model.ImageOutputFormat
import com.offlinepdf.app.domain.model.MarginOption
import com.offlinepdf.app.domain.model.PageConfig
import com.offlinepdf.app.domain.model.PageNumberConfig
import com.offlinepdf.app.domain.model.PageNumberPosition
import com.offlinepdf.app.domain.model.PageSizeOption
import com.offlinepdf.app.domain.model.PdfDocumentInfo
import com.offlinepdf.app.domain.model.RenderScale
import com.offlinepdf.app.domain.model.SplitMode
import com.offlinepdf.app.domain.model.WatermarkConfig
import com.offlinepdf.app.domain.model.WatermarkPosition
import com.offlinepdf.app.domain.model.WorkResult
import com.offlinepdf.app.domain.repository.PdfRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PdfUseCasesTest {

    @Test
    fun `use cases delegate arguments and return values to repository`() = runTest {
        val fakeUri1 = Uri.parse("content://test/doc1.pdf")
        val fakeUri2 = Uri.parse("content://test/doc2.pdf")
        val fakeImgUri = Uri.parse("content://test/photo.jpg")
        val expectedInfo = PdfDocumentInfo(
            uri = fakeUri1,
            name = "sample.pdf",
            sizeBytes = 1024L,
            pageCount = 4,
            isEncrypted = false
        )
        val expectedCompression = CompressionResult(
            outputUri = fakeUri1,
            originalBytes = 2000L,
            compressedBytes = 800L
        )
        val fakeRepo = RecordingPdfRepository(expectedInfo, fakeUri1, expectedCompression)

        val inspectResult = InspectPdfUseCase(fakeRepo)(fakeUri1)
        val mergeResults = MergePdfUseCase(fakeRepo)(listOf(fakeUri1, fakeUri2), "merged.pdf").toList()
        val splitResults = SplitPdfUseCase(fakeRepo)(fakeUri1, SplitMode.ExtractAllPages, "split").toList()
        val organizeConfigs = listOf(PageConfig(0, rotationDegrees = 90))
        val organizeResults = OrganizePagesUseCase(fakeRepo)(fakeUri1, organizeConfigs, "org.pdf").toList()
        val imagesToPdfResults = ImagesToPdfUseCase(fakeRepo)(
            imageUris = listOf(fakeImgUri),
            pageSize = PageSizeOption.LETTER,
            margin = MarginOption.MEDIUM,
            jpegQuality = 88,
            outputFileName = "photos.pdf"
        ).toList()
        val pdfToImagesResults = PdfToImagesUseCase(fakeRepo)(
            pdfUri = fakeUri1,
            pageIndices = listOf(0, 2),
            format = ImageOutputFormat.PNG,
            scale = RenderScale.HIGH_HD,
            outputFolderName = "Exported"
        ).toList()
        val compressResults = CompressPdfUseCase(fakeRepo)(
            pdfUri = fakeUri1,
            level = CompressionLevel.HIGH,
            outputFileName = "compressed.pdf"
        ).toList()
        val lockResults = LockPdfUseCase(fakeRepo)(
            pdfUri = fakeUri1,
            userPassword = "user123",
            ownerPassword = "owner123",
            outputFileName = "locked.pdf"
        ).toList()
        val unlockResults = UnlockPdfUseCase(fakeRepo)(
            pdfUri = fakeUri1,
            password = "user123",
            outputFileName = "unlocked.pdf"
        ).toList()
        val stripResults = StripMetadataUseCase(fakeRepo)(
            pdfUri = fakeUri1,
            outputFileName = "clean.pdf"
        ).toList()
        val watermarkConfig = WatermarkConfig("CONFIDENTIAL", position = WatermarkPosition.TOP_HEADER)
        val pageNumberConfig = PageNumberConfig(position = PageNumberPosition.BOTTOM_RIGHT, startNumber = 3)
        val overlayResults = WatermarkAndPageNumbersUseCase(fakeRepo)(
            pdfUri = fakeUri1,
            watermark = watermarkConfig,
            pageNumbers = pageNumberConfig,
            outputFileName = "stamped.pdf"
        ).toList()

        assertEquals(Result.success(expectedInfo), inspectResult)
        assertSame(fakeUri1, fakeRepo.inspectedUri)
        assertEquals(listOf(WorkResult.Success(fakeUri1)), mergeResults)
        assertEquals("merged.pdf", fakeRepo.mergeOutputName)
        assertEquals(listOf(WorkResult.Success(listOf(fakeUri1))), splitResults)
        assertEquals(SplitMode.ExtractAllPages, fakeRepo.splitMode)
        assertEquals(listOf(WorkResult.Success(fakeUri1)), organizeResults)
        assertEquals(organizeConfigs, fakeRepo.organizeConfigs)

        assertEquals(listOf(WorkResult.Success(fakeUri1)), imagesToPdfResults)
        assertEquals(PageSizeOption.LETTER, fakeRepo.capturedPageSize)
        assertEquals(MarginOption.MEDIUM, fakeRepo.capturedMargin)
        assertEquals(88, fakeRepo.capturedJpegQuality)

        assertEquals(listOf(WorkResult.Success(listOf(fakeUri1))), pdfToImagesResults)
        assertEquals(listOf(0, 2), fakeRepo.capturedPageIndices)
        assertEquals(ImageOutputFormat.PNG, fakeRepo.capturedFormat)
        assertEquals(RenderScale.HIGH_HD, fakeRepo.capturedScale)
        assertEquals("Exported", fakeRepo.capturedOutputFolderName)

        assertEquals(listOf(WorkResult.Success(expectedCompression)), compressResults)
        assertEquals(CompressionLevel.HIGH, fakeRepo.capturedCompressionLevel)
        assertEquals("compressed.pdf", fakeRepo.capturedCompressOutputName)
        assertEquals(60, expectedCompression.savedPercent)

        assertEquals(listOf(WorkResult.Success(fakeUri1)), lockResults)
        assertEquals("user123", fakeRepo.capturedLockUserPassword)
        assertEquals("owner123", fakeRepo.capturedLockOwnerPassword)

        assertEquals(listOf(WorkResult.Success(fakeUri1)), unlockResults)
        assertEquals("user123", fakeRepo.capturedUnlockPassword)

        assertEquals(listOf(WorkResult.Success(fakeUri1)), stripResults)
        assertEquals("clean.pdf", fakeRepo.capturedStripOutputName)

        assertEquals(listOf(WorkResult.Success(fakeUri1)), overlayResults)
        assertEquals(watermarkConfig, fakeRepo.capturedWatermark)
        assertEquals(pageNumberConfig, fakeRepo.capturedPageNumbers)
    }

    private class RecordingPdfRepository(
        private val info: PdfDocumentInfo,
        private val resultUri: Uri,
        private val compressionResult: CompressionResult
    ) : PdfRepository {
        var inspectedUri: Uri? = null
        var mergeOutputName: String? = null
        var splitMode: SplitMode? = null
        var organizeConfigs: List<PageConfig>? = null
        var capturedPageSize: PageSizeOption? = null
        var capturedMargin: MarginOption? = null
        var capturedJpegQuality: Int? = null
        var capturedPageIndices: List<Int>? = null
        var capturedFormat: ImageOutputFormat? = null
        var capturedScale: RenderScale? = null
        var capturedOutputFolderName: String? = null
        var capturedCompressionLevel: CompressionLevel? = null
        var capturedCompressOutputName: String? = null
        var capturedLockUserPassword: String? = null
        var capturedLockOwnerPassword: String? = null
        var capturedUnlockPassword: String? = null
        var capturedStripOutputName: String? = null
        var capturedWatermark: WatermarkConfig? = null
        var capturedPageNumbers: PageNumberConfig? = null

        override suspend fun inspectPdf(uri: Uri): Result<PdfDocumentInfo> {
            inspectedUri = uri
            return Result.success(info)
        }

        override fun mergePdfs(inputUris: List<Uri>, outputFileName: String): Flow<WorkResult<Uri>> {
            mergeOutputName = outputFileName
            return flowOf(WorkResult.Success(resultUri))
        }

        override fun splitPdf(
            inputUri: Uri,
            mode: SplitMode,
            baseOutputName: String
        ): Flow<WorkResult<List<Uri>>> {
            splitMode = mode
            return flowOf(WorkResult.Success(listOf(resultUri)))
        }

        override fun organizePages(
            inputUri: Uri,
            pageConfigs: List<PageConfig>,
            outputFileName: String
        ): Flow<WorkResult<Uri>> {
            organizeConfigs = pageConfigs
            return flowOf(WorkResult.Success(resultUri))
        }

        override fun convertImagesToPdf(
            imageUris: List<Uri>,
            pageSize: PageSizeOption,
            margin: MarginOption,
            jpegQuality: Int,
            outputFileName: String
        ): Flow<WorkResult<Uri>> {
            capturedPageSize = pageSize
            capturedMargin = margin
            capturedJpegQuality = jpegQuality
            return flowOf(WorkResult.Success(resultUri))
        }

        override fun convertPdfToImages(
            pdfUri: Uri,
            pageIndices: List<Int>?,
            format: ImageOutputFormat,
            scale: RenderScale,
            outputFolderName: String,
            password: String?
        ): Flow<WorkResult<List<Uri>>> {
            capturedPageIndices = pageIndices
            capturedFormat = format
            capturedScale = scale
            capturedOutputFolderName = outputFolderName
            return flowOf(WorkResult.Success(listOf(resultUri)))
        }

        override fun compressPdf(
            pdfUri: Uri,
            level: CompressionLevel,
            outputFileName: String
        ): Flow<WorkResult<CompressionResult>> {
            capturedCompressionLevel = level
            capturedCompressOutputName = outputFileName
            return flowOf(WorkResult.Success(compressionResult))
        }

        override fun lockPdf(
            pdfUri: Uri,
            userPassword: String,
            ownerPassword: String,
            outputFileName: String
        ): Flow<WorkResult<Uri>> {
            capturedLockUserPassword = userPassword
            capturedLockOwnerPassword = ownerPassword
            return flowOf(WorkResult.Success(resultUri))
        }

        override fun unlockPdf(
            pdfUri: Uri,
            password: String,
            outputFileName: String
        ): Flow<WorkResult<Uri>> {
            capturedUnlockPassword = password
            return flowOf(WorkResult.Success(resultUri))
        }

        override fun stripMetadata(pdfUri: Uri, outputFileName: String): Flow<WorkResult<Uri>> {
            capturedStripOutputName = outputFileName
            return flowOf(WorkResult.Success(resultUri))
        }

        override fun applyWatermarkAndPageNumbers(
            pdfUri: Uri,
            watermark: WatermarkConfig?,
            pageNumbers: PageNumberConfig?,
            outputFileName: String
        ): Flow<WorkResult<Uri>> {
            capturedWatermark = watermark
            capturedPageNumbers = pageNumbers
            return flowOf(WorkResult.Success(resultUri))
        }
    }
}
