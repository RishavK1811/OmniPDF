package com.offlinepdf.app

import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.core.content.IntentCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.offlinepdf.app.data.engine.ImageToPdfEngine
import com.offlinepdf.app.data.repository.FileStorageHelper
import com.offlinepdf.app.di.IoDispatcher
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject

sealed interface PendingExternalAction {
    data class OpenPdf(val uri: Uri) : PendingExternalAction
    data class MergePdfs(val uris: List<Uri>) : PendingExternalAction
    data class ConvertImages(val uris: List<Uri>) : PendingExternalAction
}

internal enum class ExternalMimeCategory {
    PDF,
    IMAGE
}

internal data class ParsedExternalIntent(
    val actionType: String,
    val category: ExternalMimeCategory,
    val uris: List<Uri>
)

@HiltViewModel
class MainViewModel @Inject constructor(
    private val fileStorageHelper: FileStorageHelper,
    @param:ApplicationContext private val context: Context,
    @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher
) : ViewModel() {

    private val _pendingExternalAction = MutableStateFlow<PendingExternalAction?>(null)
    val pendingExternalAction: StateFlow<PendingExternalAction?> = _pendingExternalAction.asStateFlow()

    private val _externalImportError = MutableStateFlow<String?>(null)
    val externalImportError: StateFlow<String?> = _externalImportError.asStateFlow()

    private var stagingJob: Job? = null

    fun handleIncomingIntent(intent: Intent?) {
        val parsed = parseExternalIntent(intent) { uri ->
            runCatching { context.contentResolver.getType(uri) }.getOrNull()
        } ?: return

        parsed.uris.forEach { uri ->
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
        }

        stagingJob?.cancel()
        stagingJob = viewModelScope.launch {
            try {
                val stagedUris = withContext(ioDispatcher) {
                    val result = mutableListOf<Uri>()
                    for (uri in parsed.uris) {
                        val resolvedMime = runCatching {
                            context.contentResolver.getType(uri)
                        }.getOrNull()?.trim()?.lowercase()

                        if (resolvedMime != null && resolvedMime != "*/*") {
                            val mimeAllowed = when (parsed.category) {
                                ExternalMimeCategory.PDF ->
                                    resolvedMime == "application/pdf" || resolvedMime.endsWith("/pdf")
                                ExternalMimeCategory.IMAGE ->
                                    resolvedMime.startsWith("image/")
                            }
                            if (!mimeAllowed) {
                                throw IllegalArgumentException("Unsupported shared file type: $resolvedMime")
                            }
                        }

                        val stagedUri = fileStorageHelper.stageExternalUri(uri)
                        val stagedFile = stagedUri.path?.let(::File)
                        if (stagedFile == null || !stagedFile.exists()) {
                            throw IllegalArgumentException("The selected file is empty or corrupted.")
                        }

                        when (parsed.category) {
                            ExternalMimeCategory.PDF -> {
                                if (!FileStorageHelper.hasPdfMagicHeader(stagedFile)) {
                                    stagedFile.parentFile?.deleteRecursively()
                                    throw IllegalArgumentException("Invalid PDF signature header (%PDF- missing).")
                                }
                            }

                            ExternalMimeCategory.IMAGE -> {
                                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                                BitmapFactory.decodeFile(stagedFile.absolutePath, opts)
                                val w = opts.outWidth
                                val h = opts.outHeight
                                val validBounds = w in 1..ImageToPdfEngine.MAX_RAW_IMAGE_DIMENSION &&
                                    h in 1..ImageToPdfEngine.MAX_RAW_IMAGE_DIMENSION
                                if (!validBounds) {
                                    stagedFile.parentFile?.deleteRecursively()
                                    throw IllegalArgumentException("Unsupported or oversized image dimensions.")
                                }
                            }
                        }
                        result += stagedUri
                    }
                    result
                }
                if (stagedUris.isEmpty()) {
                    _externalImportError.value = "The selected file is empty or corrupted."
                    return@launch
                }

                _pendingExternalAction.value = buildExternalAction(parsed.actionType, parsed.category, stagedUris)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                _externalImportError.value = t.message ?: "Unable to open the shared file."
            }
        }
    }

    fun consumePendingAction(action: PendingExternalAction) {
        if (_pendingExternalAction.value == action) {
            _pendingExternalAction.value = null
        }
    }

    fun dismissExternalError() {
        _externalImportError.value = null
    }

    companion object {
        internal fun parseExternalIntent(
            intent: Intent?,
            mimeLookup: (Uri) -> String? = { null }
        ): ParsedExternalIntent? {
            if (intent == null) return null
            val action = intent.action ?: return null
            return when (action) {
                Intent.ACTION_VIEW -> {
                    val uri = intent.data ?: extractClipDataUris(intent).firstOrNull() ?: return null
                    val category = classifyMime(
                        explicitMime = intent.type,
                        resolvedMime = mimeLookup(uri),
                        uri = uri,
                        defaultIfPdfView = true
                    ) ?: return null
                    if (category != ExternalMimeCategory.PDF) return null
                    ParsedExternalIntent(
                        actionType = Intent.ACTION_VIEW,
                        category = ExternalMimeCategory.PDF,
                        uris = listOf(uri)
                    )
                }

                Intent.ACTION_SEND -> {
                    val uri = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                        ?: extractClipDataUris(intent).firstOrNull()
                        ?: return null
                    val category = classifyMime(
                        explicitMime = intent.type,
                        resolvedMime = mimeLookup(uri),
                        uri = uri,
                        defaultIfPdfView = false
                    ) ?: return null
                    ParsedExternalIntent(
                        actionType = Intent.ACTION_SEND,
                        category = category,
                        uris = listOf(uri)
                    )
                }

                Intent.ACTION_SEND_MULTIPLE -> {
                    val uris = IntentCompat.getParcelableArrayListExtra(
                        intent,
                        Intent.EXTRA_STREAM,
                        Uri::class.java
                    )?.filterNotNull().orEmpty()
                        .ifEmpty { extractClipDataUris(intent) }
                        .distinct()
                    if (uris.isEmpty()) return null
                    val category = classifyMime(
                        explicitMime = intent.type,
                        resolvedMime = mimeLookup(uris.first()),
                        uri = uris.first(),
                        defaultIfPdfView = false
                    ) ?: return null
                    ParsedExternalIntent(
                        actionType = Intent.ACTION_SEND_MULTIPLE,
                        category = category,
                        uris = uris
                    )
                }

                else -> null
            }
        }

        internal fun buildExternalAction(
            actionType: String,
            category: ExternalMimeCategory,
            stagedUris: List<Uri>
        ): PendingExternalAction? {
            if (stagedUris.isEmpty()) return null
            return when (category) {
                ExternalMimeCategory.PDF -> {
                    if (actionType == Intent.ACTION_SEND_MULTIPLE) {
                        PendingExternalAction.MergePdfs(stagedUris)
                    } else {
                        PendingExternalAction.OpenPdf(stagedUris.first())
                    }
                }

                ExternalMimeCategory.IMAGE -> PendingExternalAction.ConvertImages(stagedUris)
            }
        }

        private fun classifyMime(
            explicitMime: String?,
            resolvedMime: String?,
            uri: Uri,
            defaultIfPdfView: Boolean
        ): ExternalMimeCategory? {
            val candidates = listOfNotNull(explicitMime, resolvedMime)
                .map { it.trim().lowercase() }
            if (candidates.any { it == "application/pdf" || it.endsWith("/pdf") }) {
                return ExternalMimeCategory.PDF
            }
            if (candidates.any { it.startsWith("image/") }) {
                return ExternalMimeCategory.IMAGE
            }
            val pathLower = (uri.lastPathSegment ?: uri.toString()).lowercase()
            return when {
                pathLower.endsWith(".pdf") -> ExternalMimeCategory.PDF
                pathLower.endsWith(".jpg") || pathLower.endsWith(".jpeg") ||
                    pathLower.endsWith(".png") || pathLower.endsWith(".webp") -> ExternalMimeCategory.IMAGE
                defaultIfPdfView && candidates.all { it.isBlank() || it == "*/*" } -> ExternalMimeCategory.PDF
                else -> null
            }
        }

        private fun extractClipDataUris(intent: Intent): List<Uri> {
            val clip = intent.clipData ?: return emptyList()
            val uris = ArrayList<Uri>(clip.itemCount)
            for (i in 0 until clip.itemCount) {
                clip.getItemAt(i)?.uri?.let(uris::add)
            }
            return uris
        }
    }
}
