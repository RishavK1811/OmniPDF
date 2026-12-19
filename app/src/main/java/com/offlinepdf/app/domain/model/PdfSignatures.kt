package com.offlinepdf.app.domain.model

import java.util.UUID

/**
 * Metadata record for a signature image stored privately in internal storage.
 */
data class SavedSignature(
    val id: String,
    val label: String,
    val fileName: String,
    val createdAt: Long,
    val aspectRatio: Float
)

/**
 * Signature placement positioned in normalized `0f..1f` visual page coordinates
 * (origin at visual top-left of the page).
 */
data class PlacedSignature(
    val id: String = UUID.randomUUID().toString(),
    val pageIndex: Int,
    val signatureId: String,
    val normalizedLeft: Float,
    val normalizedTop: Float,
    val normalizedWidth: Float,
    val normalizedHeight: Float
)

/**
 * Immutable undo/redo history container for placed signatures in Sign Mode.
 */
data class SignatureHistoryState(
    val signatures: List<PlacedSignature> = emptyList(),
    private val undoStack: List<List<PlacedSignature>> = emptyList(),
    private val redoStack: List<List<PlacedSignature>> = emptyList()
) {
    val canUndo: Boolean get() = undoStack.isNotEmpty()
    val canRedo: Boolean get() = redoStack.isNotEmpty()

    fun addSignature(signature: PlacedSignature): SignatureHistoryState {
        return SignatureHistoryState(
            signatures = signatures + signature,
            undoStack = (undoStack + listOf(signatures)).takeLast(MAX_HISTORY_STEPS),
            redoStack = emptyList()
        )
    }

    fun updateSignature(updated: PlacedSignature): SignatureHistoryState {
        val index = signatures.indexOfFirst { it.id == updated.id }
        if (index < 0 || signatures[index] == updated) return this
        val nextList = signatures.toMutableList().apply { this[index] = updated }
        return SignatureHistoryState(
            signatures = nextList,
            undoStack = (undoStack + listOf(signatures)).takeLast(MAX_HISTORY_STEPS),
            redoStack = emptyList()
        )
    }

    fun removeById(id: String): SignatureHistoryState {
        val filtered = signatures.filterNot { it.id == id }
        if (filtered.size == signatures.size) return this
        return SignatureHistoryState(
            signatures = filtered,
            undoStack = (undoStack + listOf(signatures)).takeLast(MAX_HISTORY_STEPS),
            redoStack = emptyList()
        )
    }

    fun removeBySignatureVaultId(signatureId: String): SignatureHistoryState {
        val filtered = signatures.filterNot { it.signatureId == signatureId }
        if (filtered.size == signatures.size) return this
        return SignatureHistoryState(
            signatures = filtered,
            undoStack = (undoStack + listOf(signatures)).takeLast(MAX_HISTORY_STEPS),
            redoStack = emptyList()
        )
    }

    fun undo(): SignatureHistoryState {
        if (undoStack.isEmpty()) return this
        val previous = undoStack.last()
        return SignatureHistoryState(
            signatures = previous,
            undoStack = undoStack.dropLast(1),
            redoStack = (redoStack + listOf(signatures)).takeLast(MAX_HISTORY_STEPS)
        )
    }

    fun redo(): SignatureHistoryState {
        if (redoStack.isEmpty()) return this
        val next = redoStack.last()
        return SignatureHistoryState(
            signatures = next,
            undoStack = (undoStack + listOf(signatures)).takeLast(MAX_HISTORY_STEPS),
            redoStack = redoStack.dropLast(1)
        )
    }

    companion object {
        private const val MAX_HISTORY_STEPS = 40
    }
}
