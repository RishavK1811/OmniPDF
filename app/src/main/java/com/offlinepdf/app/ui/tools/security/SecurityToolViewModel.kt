package com.offlinepdf.app.ui.tools.security

import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.offlinepdf.app.domain.model.PdfDocumentInfo
import com.offlinepdf.app.domain.model.WorkResult
import com.offlinepdf.app.domain.repository.RecentFilesRepository
import com.offlinepdf.app.domain.usecase.InspectPdfUseCase
import com.offlinepdf.app.domain.usecase.LockPdfUseCase
import com.offlinepdf.app.domain.usecase.StripMetadataUseCase
import com.offlinepdf.app.domain.usecase.UnlockPdfUseCase
import com.offlinepdf.app.ui.navigation.AppRoutes
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

enum class SecurityToolMode(val title: String) {
    LOCK("Lock PDF"),
    UNLOCK("Unlock PDF"),
    CLEAN_METADATA("Clean Metadata");

    companion object {
        fun fromArg(raw: String?): SecurityToolMode {
            return entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: LOCK
        }
    }
}

enum class PasswordStrength(val label: String, val fraction: Float) {
    EMPTY("", 0f),
    WEAK("Weak", 0.33f),
    MEDIUM("Medium", 0.66f),
    STRONG("Strong", 1f)
}

data class SecurityToolUiState(
    val mode: SecurityToolMode = SecurityToolMode.LOCK,
    val selectedFile: PdfDocumentInfo? = null,
    val password: String = "",
    val confirmPassword: String = "",
    val outputFileName: String = "protected_document.pdf",
    val isInspecting: Boolean = false,
    val progressPercent: Int? = null,
    val progressMessage: String = "",
    val errorMessage: String? = null,
    val successOutputUri: Uri? = null,
    val successSummary: String = ""
)

@HiltViewModel
class SecurityToolViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val inspectPdfUseCase: InspectPdfUseCase,
    private val lockPdfUseCase: LockPdfUseCase,
    private val unlockPdfUseCase: UnlockPdfUseCase,
    private val stripMetadataUseCase: StripMetadataUseCase,
    private val recentFilesRepository: RecentFilesRepository
) : ViewModel() {

    private val initialMode = SecurityToolMode.fromArg(
        savedStateHandle.get<String>(AppRoutes.SECURITY_ARG_MODE)
    )

    private val _uiState = MutableStateFlow(SecurityToolUiState(mode = initialMode))
    val uiState: StateFlow<SecurityToolUiState> = _uiState.asStateFlow()

    private var inspectJob: Job? = null
    private var activeWorkJob: Job? = null
    private var inspectRequestId: Long = 0L
    private var pendingInspectUri: Uri? = null

    fun selectPdf(uri: Uri) {
        inspectJob?.cancel()
        activeWorkJob?.cancel()
        activeWorkJob = null
        val requestId = ++inspectRequestId
        pendingInspectUri = uri
        _uiState.update {
            it.copy(
                selectedFile = null,
                password = "",
                confirmPassword = "",
                isInspecting = true,
                progressPercent = null,
                progressMessage = "",
                errorMessage = null
            )
        }
        inspectJob = viewModelScope.launch {
            inspectPdfUseCase(uri).fold(
                onSuccess = { info ->
                    if (requestId != inspectRequestId || pendingInspectUri != uri) return@fold
                    val mode = _uiState.value.mode
                    val validationError = when (mode) {
                        SecurityToolMode.LOCK -> if (info.isEncrypted) {
                            "This PDF is already password-protected."
                        } else {
                            null
                        }

                        SecurityToolMode.UNLOCK -> if (!info.isEncrypted) {
                            "This PDF is not password-protected."
                        } else {
                            null
                        }

                        SecurityToolMode.CLEAN_METADATA -> if (info.isEncrypted) {
                            "This PDF is password-protected. Unlock it first."
                        } else {
                            null
                        }
                    }

                    if (validationError != null) {
                        _uiState.update {
                            it.copy(
                                isInspecting = false,
                                errorMessage = validationError
                            )
                        }
                        return@fold
                    }

                    val baseName = info.name
                        .removeSuffix(".pdf")
                        .removeSuffix(".PDF")
                        .ifBlank { "document" }
                    val suffix = when (mode) {
                        SecurityToolMode.LOCK -> "_locked.pdf"
                        SecurityToolMode.UNLOCK -> "_unlocked.pdf"
                        SecurityToolMode.CLEAN_METADATA -> "_cleaned.pdf"
                    }

                    _uiState.update {
                        it.copy(
                            selectedFile = info,
                            outputFileName = "$baseName$suffix",
                            isInspecting = false,
                            errorMessage = null
                        )
                    }
                },
                onFailure = { error ->
                    if (requestId != inspectRequestId || pendingInspectUri != uri) return@fold
                    _uiState.update {
                        it.copy(
                            isInspecting = false,
                            errorMessage = error.message ?: "Failed to inspect selected PDF."
                        )
                    }
                }
            )
        }
    }

    fun clearFile() {
        inspectJob?.cancel()
        inspectJob = null
        activeWorkJob?.cancel()
        activeWorkJob = null
        inspectRequestId++
        pendingInspectUri = null
        _uiState.update {
            it.copy(
                selectedFile = null,
                password = "",
                confirmPassword = "",
                isInspecting = false,
                progressPercent = null,
                progressMessage = "",
                errorMessage = null
            )
        }
    }

    fun updatePassword(value: String) {
        _uiState.update { it.copy(password = value, errorMessage = null) }
    }

    fun updateConfirmPassword(value: String) {
        _uiState.update { it.copy(confirmPassword = value, errorMessage = null) }
    }

    fun updateOutputFileName(value: String) {
        _uiState.update { it.copy(outputFileName = value) }
    }

    fun dismissError() {
        _uiState.update { it.copy(errorMessage = null) }
    }

    fun dismissSuccess() {
        _uiState.update {
            it.copy(
                password = "",
                confirmPassword = "",
                successOutputUri = null,
                successSummary = ""
            )
        }
    }

    fun executeAction() {
        val state = _uiState.value
        val file = state.selectedFile ?: return
        val outputName = state.outputFileName.trim().ifBlank { "output_document.pdf" }

        when (state.mode) {
            SecurityToolMode.LOCK -> {
                if (state.password.isBlank()) {
                    _uiState.update { it.copy(errorMessage = "Enter a password to lock this PDF.") }
                    return
                }
                if (state.password != state.confirmPassword) {
                    _uiState.update { it.copy(errorMessage = "Passwords do not match.") }
                    return
                }
            }

            SecurityToolMode.UNLOCK -> {
                if (state.password.isEmpty()) {
                    _uiState.update { it.copy(errorMessage = "Enter the PDF password.") }
                    return
                }
            }

            SecurityToolMode.CLEAN_METADATA -> Unit
        }

        val flow = when (state.mode) {
            SecurityToolMode.LOCK -> lockPdfUseCase(
                pdfUri = file.uri,
                userPassword = state.password,
                ownerPassword = "",
                outputFileName = outputName
            )

            SecurityToolMode.UNLOCK -> unlockPdfUseCase(
                pdfUri = file.uri,
                password = state.password,
                outputFileName = outputName
            )

            SecurityToolMode.CLEAN_METADATA -> stripMetadataUseCase(
                pdfUri = file.uri,
                outputFileName = outputName
            )
        }

        val toolTag = when (state.mode) {
            SecurityToolMode.LOCK -> "Locked"
            SecurityToolMode.UNLOCK -> "Unlocked"
            SecurityToolMode.CLEAN_METADATA -> "Cleaned"
        }

        val summaryText = when (state.mode) {
            SecurityToolMode.LOCK -> "Protected with AES-256 encryption ($outputName)."
            SecurityToolMode.UNLOCK -> "Removed password protection ($outputName)."
            SecurityToolMode.CLEAN_METADATA -> "Removed Info & XMP metadata ($outputName)."
        }

        activeWorkJob?.cancel()
        activeWorkJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    errorMessage = null,
                    progressPercent = 0,
                    progressMessage = "Processing..."
                )
            }
            try {
                flow.collect { result ->
                    when (result) {
                        is WorkResult.Progress -> {
                            _uiState.update {
                                it.copy(
                                    progressPercent = result.percent,
                                    progressMessage = result.message
                                )
                            }
                        }

                        is WorkResult.Success -> {
                            recentFilesRepository.recordExportedPdf(
                                uri = result.data,
                                toolUsed = toolTag,
                                fallbackName = outputName
                            )
                            _uiState.update {
                                it.copy(
                                    password = "",
                                    confirmPassword = "",
                                    progressPercent = null,
                                    progressMessage = "",
                                    successOutputUri = result.data,
                                    successSummary = summaryText
                                )
                            }
                        }

                        is WorkResult.Error -> {
                            _uiState.update {
                                it.copy(
                                    progressPercent = null,
                                    progressMessage = "",
                                    errorMessage = result.message
                                )
                            }
                        }
                    }
                }
            } catch (e: CancellationException) {
                _uiState.update { it.copy(progressPercent = null, progressMessage = "") }
                throw e
            }
        }
    }

    fun cancelWork() {
        activeWorkJob?.cancel()
        activeWorkJob = null
        _uiState.update { it.copy(progressPercent = null, progressMessage = "") }
    }

    override fun onCleared() {
        inspectJob?.cancel()
        inspectJob = null
        activeWorkJob?.cancel()
        activeWorkJob = null
        inspectRequestId++
        pendingInspectUri = null
        _uiState.update { it.copy(password = "", confirmPassword = "") }
        super.onCleared()
    }

    companion object {
        fun evaluatePasswordStrength(password: String): PasswordStrength {
            if (password.isEmpty()) return PasswordStrength.EMPTY
            var score = 0
            if (password.length >= 6) score++
            if (password.length >= 10) score++
            if (password.any { it.isUpperCase() } && password.any { it.isLowerCase() }) score++
            if (password.any { it.isDigit() } || password.any { !it.isLetterOrDigit() }) score++
            return when {
                score <= 1 -> PasswordStrength.WEAK
                score <= 2 -> PasswordStrength.MEDIUM
                else -> PasswordStrength.STRONG
            }
        }
    }
}
