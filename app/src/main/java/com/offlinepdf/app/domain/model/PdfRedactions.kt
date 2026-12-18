package com.offlinepdf.app.domain.model

import com.offlinepdf.app.data.engine.NormalizedRect
import java.util.UUID

data class RedactionBox(
    val id: String = UUID.randomUUID().toString(),
    val pageIndex: Int,
    val rect: NormalizedRect
)

/**
 * Pure immutable Undo/Redo history state for pending redaction boxes.
 */
data class RedactionHistoryState(
    val boxes: List<RedactionBox> = emptyList(),
    val undoStack: List<List<RedactionBox>> = emptyList(),
    val redoStack: List<List<RedactionBox>> = emptyList()
) {
    val canUndo: Boolean get() = undoStack.isNotEmpty()
    val canRedo: Boolean get() = redoStack.isNotEmpty()

    fun addBox(box: RedactionBox): RedactionHistoryState {
        return commit(boxes + box)
    }

    fun removeBox(id: String): RedactionHistoryState {
        val next = boxes.filterNot { it.id == id }
        return if (next.size == boxes.size) this else commit(next)
    }

    fun clearPage(pageIndex: Int): RedactionHistoryState {
        val next = boxes.filterNot { it.pageIndex == pageIndex }
        return if (next.size == boxes.size) this else commit(next)
    }

    fun undo(): RedactionHistoryState {
        if (undoStack.isEmpty()) return this
        val prev = undoStack.last()
        return RedactionHistoryState(
            boxes = prev,
            undoStack = undoStack.dropLast(1),
            redoStack = (redoStack + listOf(boxes)).takeLast(MAX_HISTORY_STEPS)
        )
    }

    fun redo(): RedactionHistoryState {
        if (redoStack.isEmpty()) return this
        val next = redoStack.last()
        return RedactionHistoryState(
            boxes = next,
            undoStack = (undoStack + listOf(boxes)).takeLast(MAX_HISTORY_STEPS),
            redoStack = redoStack.dropLast(1)
        )
    }

    private fun commit(nextBoxes: List<RedactionBox>): RedactionHistoryState {
        return RedactionHistoryState(
            boxes = nextBoxes,
            undoStack = (undoStack + listOf(boxes)).takeLast(MAX_HISTORY_STEPS),
            redoStack = emptyList()
        )
    }

    companion object {
        const val MAX_HISTORY_STEPS = 50
    }
}
