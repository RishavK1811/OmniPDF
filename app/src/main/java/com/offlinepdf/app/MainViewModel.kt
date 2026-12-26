package com.offlinepdf.app

import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.offlinepdf.app.data.engine.ImageToPdfEngine
import com.offlinepdf.app.data.repository.FileStorageHelper
import com.offlinepdf.app.data.security.AppShortcutTarget
import com.offlinepdf.app.data.security.ExternalIntentParser
import com.offlinepdf.app.data.security.ExternalLaunchRequest
import com.offlinepdf.app.data.security.ExternalMimeCategory
import com.offlinepdf.app.di.IoDispatcher
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject

sealed interface PendingExternalAction {
    data class OpenPdf(val uri: Uri) : PendingExternalAction
    data class ChoosePdfAction(val uri: Uri) : PendingExternalAction
    data class OpenShortcut(val target: AppShortcutTarget) : PendingExternalAction
    data class MergePdfs(val uris: List<Uri>) : PendingExternalAction
    data class ConvertImages(val uris: List<Uri>) : PendingExternalAction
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
        if (intent == null || ExternalIntentParser.isLaunchedFromHistory(intent)) return
        val mimeLookup: (Uri) -> String? = { uri ->
            runCatching { context.contentResolver.getType(uri) }.getOrNull()
        }

        val launchRequest = ExternalIntentParser.parse(intent, mimeLookup)
        if (launchRequest is ExternalLaunchRequest.Shortcut) {
            stagingJob?.cancel()
            stagingJob = null
            _pendingExternalAction.value = PendingExternalAction.OpenShortcut(launchRequest.target)
            return
        }

        val parsed = when (launchRequest) {
            is ExternalLaunchRequest.SharedSinglePdf -> ParsedExternalIntent(
                actionType = Intent.ACTION_SEND,
                category = ExternalMimeCategory.PDF,
                uris = listOf(launchRequest.uri)
            )

            is ExternalLaunchRequest.SharedMultiplePdfs -> ParsedExternalIntent(
                actionType = Intent.ACTION_SEND_MULTIPLE,
                category = ExternalMimeCategory.PDF,
                uris = launchRequest.uris
            )

            is ExternalLaunchRequest.SharedImages -> ParsedExternalIntent(
                actionType = intent.action ?: Intent.ACTION_SEND,
                category = ExternalMimeCategory.IMAGE,
                uris = launchRequest.uris
            )

            is ExternalLaunchRequest.Shortcut -> return
            null -> parseExternalIntent(intent, mimeLookup) ?: return
        }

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
            val batchStagedUris = mutableListOf<Uri>()
            var handedOff = false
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
                        batchStagedUris += stagedUri
                        val stagedFile = stagedUri.path?.let(::File)
                        if (stagedFile == null || !stagedFile.exists()) {
                            fileStorageHelper.releaseExternalInboxUri(stagedUri)
                            batchStagedUris.remove(stagedUri)
                            throw IllegalArgumentException("The selected file is empty or corrupted.")
                        }

                        when (parsed.category) {
                            ExternalMimeCategory.PDF -> {
                                if (!FileStorageHelper.hasPdfMagicHeader(stagedFile)) {
                                    fileStorageHelper.releaseExternalInboxUri(stagedUri)
                                    batchStagedUris.remove(stagedUri)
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
                                    fileStorageHelper.releaseExternalInboxUri(stagedUri)
                                    batchStagedUris.remove(stagedUri)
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

                val pendingAction = buildExternalAction(parsed.actionType, parsed.category, stagedUris)
                if (pendingAction != null) {
                    handedOff = true
                    _pendingExternalAction.value = pendingAction
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                _externalImportError.value = t.message ?: "Unable to open the shared file."
            } finally {
                if (!handedOff && batchStagedUris.isNotEmpty()) {
                    val toRelease = batchStagedUris.toList()
                    batchStagedUris.clear()
                    withContext(NonCancellable + ioDispatcher) {
                        toRelease.forEach { fileStorageHelper.releaseExternalInboxUri(it) }
                    }
                }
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
            if (intent == null || ExternalIntentParser.isLaunchedFromHistory(intent)) return null
            val action = intent.action ?: return null
            if (action == Intent.ACTION_VIEW) {
                val uri = intent.data
                    ?: ExternalIntentParser.extractClipDataUris(intent).firstOrNull()
                    ?: return null
                if (!ExternalIntentParser.isAllowedExternalUri(uri)) return null
                val category = ExternalIntentParser.classifyMime(
                    explicitMime = intent.type,
                    resolvedMime = mimeLookup(uri),
                    uri = uri,
                    defaultIfPdfView = true
                ) ?: return null
                if (category != ExternalMimeCategory.PDF) return null
                return ParsedExternalIntent(
                    actionType = Intent.ACTION_VIEW,
                    category = ExternalMimeCategory.PDF,
                    uris = listOf(uri)
                )
            }

            return when (val request = ExternalIntentParser.parse(intent, mimeLookup)) {
                is ExternalLaunchRequest.SharedSinglePdf -> ParsedExternalIntent(
                    actionType = Intent.ACTION_SEND,
                    category = ExternalMimeCategory.PDF,
                    uris = listOf(request.uri)
                )

                is ExternalLaunchRequest.SharedMultiplePdfs -> ParsedExternalIntent(
                    actionType = Intent.ACTION_SEND_MULTIPLE,
                    category = ExternalMimeCategory.PDF,
                    uris = request.uris
                )

                is ExternalLaunchRequest.SharedImages -> ParsedExternalIntent(
                    actionType = action,
                    category = ExternalMimeCategory.IMAGE,
                    uris = request.uris
                )

                is ExternalLaunchRequest.Shortcut, null -> null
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
                    when (actionType) {
                        Intent.ACTION_SEND_MULTIPLE -> PendingExternalAction.MergePdfs(stagedUris)
                        Intent.ACTION_SEND -> PendingExternalAction.ChoosePdfAction(stagedUris.first())
                        else -> PendingExternalAction.OpenPdf(stagedUris.first())
                    }
                }

                ExternalMimeCategory.IMAGE -> PendingExternalAction.ConvertImages(stagedUris)
            }
        }
    }
}
