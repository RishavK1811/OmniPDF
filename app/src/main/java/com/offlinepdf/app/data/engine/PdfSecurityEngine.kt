package com.offlinepdf.app.data.engine

import android.net.Uri
import com.offlinepdf.app.data.repository.FileStorageHelper
import com.offlinepdf.app.di.IoDispatcher
import com.offlinepdf.app.domain.model.WorkResult
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.pdmodel.encryption.SecurityProvider
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import java.io.File
import java.security.SecureRandom
import java.security.Security
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Offline PDF security and privacy engine providing AES-256 password encryption,
 * password removal, and Info/XMP metadata stripping.
 */
@Singleton
class PdfSecurityEngine @Inject constructor(
    private val fileStorageHelper: FileStorageHelper,
    @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher
) {

    fun lockPdf(
        pdfUri: Uri,
        userPassword: String,
        ownerPassword: String = "",
        outputFileName: String
    ): Flow<WorkResult<Uri>> = flow {
        if (userPassword.isBlank()) {
            emit(WorkResult.Error("Enter a password to lock this PDF."))
            return@flow
        }

        var tempInputFile: File? = null
        var tempOutputFile: File? = null
        var document: PDDocument? = null

        try {
            currentCoroutineContext().ensureActive()
            emit(WorkResult.Progress(percent = 10, message = "Loading PDF..."))

            tempInputFile = fileStorageHelper.copyUriToTempFile(pdfUri, prefix = "lock_in_")
            if (!tempInputFile.exists() || !tempInputFile.isFile || tempInputFile.length() <= 0L) {
                emit(WorkResult.Error("The selected file is empty or corrupted."))
                return@flow
            }

            document = PDDocument.load(tempInputFile, fileStorageHelper.newPdfBoxMemorySetting())
            if (document.isEncrypted) {
                emit(WorkResult.Error(ALREADY_LOCKED_ERROR))
                return@flow
            }

            currentCoroutineContext().ensureActive()
            emit(WorkResult.Progress(percent = 45, message = "Applying AES-256 encryption..."))

            protectDocumentAes256(
                document = document,
                userPassword = userPassword,
                ownerPassword = ownerPassword,
                accessPermission = AccessPermission()
            )

            currentCoroutineContext().ensureActive()
            emit(WorkResult.Progress(percent = 80, message = "Saving protected PDF..."))

            tempOutputFile = File.createTempFile("lock_out_", ".pdf", tempInputFile.parentFile)
            document.save(tempOutputFile)
            document.close()
            document = null

            val savedUri = fileStorageHelper.savePdfToDownloads(tempOutputFile, outputFileName)
            emit(WorkResult.Success(savedUri))
        } catch (e: CancellationException) {
            throw e
        } catch (e: InvalidPasswordException) {
            emit(WorkResult.Error(ALREADY_LOCKED_ERROR, e))
        } catch (t: Throwable) {
            emit(WorkResult.Error(t.message ?: "Failed to encrypt PDF.", t))
        } finally {
            runCatching { document?.close() }
            tempOutputFile?.delete()
            tempInputFile?.delete()
        }
    }.flowOn(ioDispatcher)

    fun unlockPdf(
        pdfUri: Uri,
        password: String,
        outputFileName: String
    ): Flow<WorkResult<Uri>> = flow {
        var tempInputFile: File? = null
        var tempOutputFile: File? = null
        var document: PDDocument? = null

        try {
            currentCoroutineContext().ensureActive()
            emit(WorkResult.Progress(percent = 10, message = "Verifying password..."))

            tempInputFile = fileStorageHelper.copyUriToTempFile(pdfUri, prefix = "unlock_in_")
            if (!tempInputFile.exists() || !tempInputFile.isFile || tempInputFile.length() <= 0L) {
                emit(WorkResult.Error("The selected file is empty or corrupted."))
                return@flow
            }

            document = PDDocument.load(tempInputFile, password, fileStorageHelper.newPdfBoxMemorySetting())

            currentCoroutineContext().ensureActive()
            emit(WorkResult.Progress(percent = 55, message = "Removing password protection..."))

            document.isAllSecurityToBeRemoved = true

            tempOutputFile = File.createTempFile("unlock_out_", ".pdf", tempInputFile.parentFile)
            document.save(tempOutputFile)
            document.close()
            document = null

            currentCoroutineContext().ensureActive()
            emit(WorkResult.Progress(percent = 85, message = "Saving unlocked PDF..."))

            val savedUri = fileStorageHelper.savePdfToDownloads(tempOutputFile, outputFileName)
            emit(WorkResult.Success(savedUri))
        } catch (e: CancellationException) {
            throw e
        } catch (e: InvalidPasswordException) {
            emit(WorkResult.Error(INCORRECT_PASSWORD_ERROR, e))
        } catch (t: Throwable) {
            emit(WorkResult.Error(t.message ?: "Failed to unlock PDF.", t))
        } finally {
            runCatching { document?.close() }
            tempOutputFile?.delete()
            tempInputFile?.delete()
        }
    }.flowOn(ioDispatcher)

    fun stripMetadata(
        pdfUri: Uri,
        outputFileName: String
    ): Flow<WorkResult<Uri>> = flow {
        var tempInputFile: File? = null
        var tempOutputFile: File? = null
        var document: PDDocument? = null

        try {
            currentCoroutineContext().ensureActive()
            emit(WorkResult.Progress(percent = 15, message = "Loading PDF..."))

            tempInputFile = fileStorageHelper.copyUriToTempFile(pdfUri, prefix = "meta_in_")
            if (!tempInputFile.exists() || !tempInputFile.isFile || tempInputFile.length() <= 0L) {
                emit(WorkResult.Error("The selected file is empty or corrupted."))
                return@flow
            }

            document = PDDocument.load(tempInputFile, fileStorageHelper.newPdfBoxMemorySetting())
            if (document.isEncrypted) {
                emit(WorkResult.Error(LOCKED_PDF_ERROR))
                return@flow
            }

            currentCoroutineContext().ensureActive()
            emit(WorkResult.Progress(percent = 55, message = "Stripping document and XMP metadata..."))

            PdfMetadataEngine.scrubDocumentMetadataInPlace(document)

            tempOutputFile = File.createTempFile("meta_out_", ".pdf", tempInputFile.parentFile)
            document.save(tempOutputFile)
            document.close()
            document = null

            currentCoroutineContext().ensureActive()
            emit(WorkResult.Progress(percent = 85, message = "Saving cleaned PDF..."))

            val savedUri = fileStorageHelper.savePdfToDownloads(tempOutputFile, outputFileName)
            emit(WorkResult.Success(savedUri))
        } catch (e: CancellationException) {
            throw e
        } catch (e: InvalidPasswordException) {
            emit(WorkResult.Error(LOCKED_PDF_ERROR, e))
        } catch (t: Throwable) {
            emit(WorkResult.Error(t.message ?: "Failed to strip PDF metadata.", t))
        } finally {
            runCatching { document?.close() }
            tempOutputFile?.delete()
            tempInputFile?.delete()
        }
    }.flowOn(ioDispatcher)

    /**
     * Decrypts a password-protected [pdfUri] into a temporary file under `cacheDir/work_temp`
     * for in-app viewing without exporting to public storage. Caller owns deleting the returned file.
     */
    suspend fun decryptToTempFile(pdfUri: Uri, password: String): Result<File> = withContext(ioDispatcher) {
        var tempInputFile: File? = null
        var decryptedFile: File? = null
        var document: PDDocument? = null

        try {
            currentCoroutineContext().ensureActive()
            tempInputFile = fileStorageHelper.copyUriToTempFile(pdfUri, prefix = "view_enc_")
            if (!tempInputFile.exists() || !tempInputFile.isFile || tempInputFile.length() <= 0L) {
                return@withContext Result.failure(
                    IllegalArgumentException("The selected file is empty or corrupted.")
                )
            }

            document = PDDocument.load(tempInputFile, password, fileStorageHelper.newPdfBoxMemorySetting())
            document.isAllSecurityToBeRemoved = true

            currentCoroutineContext().ensureActive()
            decryptedFile = File.createTempFile("view_dec_", ".pdf", tempInputFile.parentFile)
            document.save(decryptedFile)
            document.close()
            document = null

            val readyFile = decryptedFile
            decryptedFile = null
            Result.success(readyFile)
        } catch (e: CancellationException) {
            throw e
        } catch (e: InvalidPasswordException) {
            Result.failure(IllegalArgumentException(INCORRECT_PASSWORD_ERROR, e))
        } catch (t: Throwable) {
            Result.failure(t)
        } finally {
            runCatching { document?.close() }
            decryptedFile?.delete()
            tempInputFile?.delete()
        }
    }

    companion object {
        const val AES_256_KEY_LENGTH = 256
        private const val OWNER_PASSWORD_BYTES = 32
        private const val HEX_CHARS = "0123456789abcdef"
        private const val ALREADY_LOCKED_ERROR =
            "This PDF is already password-protected."
        private const val INCORRECT_PASSWORD_ERROR =
            "Incorrect password. Please try again."
        private const val LOCKED_PDF_ERROR =
            "This PDF is password-protected. Unlock it first."

        private val secureRandom = SecureRandom()

        fun ensureBouncyCastleProvider() {
            val provider = SecurityProvider.getProvider()
            check(provider != null && Security.getProvider(provider.name) != null) {
                "BouncyCastle security provider is unavailable for AES-256 encryption."
            }
        }

        fun generateRandomOwnerPassword(): String {
            val bytes = ByteArray(OWNER_PASSWORD_BYTES)
            secureRandom.nextBytes(bytes)
            val chars = CharArray(bytes.size * 2)
            for (i in bytes.indices) {
                val value = bytes[i].toInt() and 0xFF
                chars[i * 2] = HEX_CHARS[value ushr 4]
                chars[i * 2 + 1] = HEX_CHARS[value and 0x0F]
            }
            return String(chars)
        }

        fun copyWritableAccessPermission(source: AccessPermission?): AccessPermission {
            if (source == null || source.isOwnerPermission) return AccessPermission()
            return AccessPermission(source.permissionBytes)
        }

        fun protectDocumentAes256(
            document: PDDocument,
            userPassword: String,
            ownerPassword: String = "",
            accessPermission: AccessPermission = AccessPermission()
        ) {
            ensureBouncyCastleProvider()
            val resolvedOwnerPassword = if (ownerPassword.isBlank() || ownerPassword == userPassword) {
                generateRandomOwnerPassword()
            } else {
                ownerPassword
            }
            val writablePermission = copyWritableAccessPermission(accessPermission)
            document.isAllSecurityToBeRemoved = false
            val policy = StandardProtectionPolicy(
                resolvedOwnerPassword,
                userPassword,
                writablePermission
            ).apply {
                encryptionKeyLength = AES_256_KEY_LENGTH
                isPreferAES = true
            }
            document.protect(policy)
        }
    }
}
