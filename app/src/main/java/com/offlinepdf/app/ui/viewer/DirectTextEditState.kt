package com.offlinepdf.app.ui.viewer

import android.net.Uri
import androidx.compose.runtime.Immutable
import com.offlinepdf.app.data.engine.EditableTextSpan
import com.offlinepdf.app.data.engine.PageEditabilityStatus
import java.io.File

/**
 * UI state for an active direct PDF text editing session.
 */
@Immutable
data class DirectTextEditUiState(
    val isActive: Boolean = false,
    val sourceUri: Uri? = null,
    val sourceDisplayName: String = "Document.pdf",
    val workingPdfFile: File? = null,
    val currentPage: Int = 0,
    val pageCount: Int = 0,
    val isAnalyzing: Boolean = false,
    val isApplyingEdit: Boolean = false,
    val isSaving: Boolean = false,
    val pageStatus: PageEditabilityStatus? = null,
    val pageReason: String? = null,
    val spans: List<EditableTextSpan> = emptyList(),
    val selectedSpanId: String? = null,
    val showEditSheet: Boolean = false,
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    val undoDepth: Int = 0,
    val redoDepth: Int = 0,
    val hasUnsavedChanges: Boolean = false,
    val editCount: Int = 0,
    val showDiscardDialog: Boolean = false,
    val workingRenderVersion: Long = 0L,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
    val savedDocumentUri: Uri? = null,
    val savedDocumentName: String? = null
)

/**
 * One-shot events emitted by [DirectTextEditViewModel].
 *
 * No event payload ever contains PDF document text or user-entered replacement text.
 */
sealed interface DirectTextEditEvent {
    data object FontFallbackNotice : DirectTextEditEvent
    data class SavedCopy(val uri: Uri, val fileName: String) : DirectTextEditEvent
    data class Error(val message: String) : DirectTextEditEvent
    data class PageUpdated(val pageIndex: Int, val renderVersion: Long, val workingFile: File) : DirectTextEditEvent
    data object ExitedEditMode : DirectTextEditEvent
}
