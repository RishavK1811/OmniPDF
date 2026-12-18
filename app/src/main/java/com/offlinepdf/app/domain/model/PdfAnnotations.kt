package com.offlinepdf.app.domain.model

import java.util.UUID

enum class AnnotationTool {
    PEN,
    HIGHLIGHTER,
    TEXT,
    ERASER
}

data class NormalizedPoint(
    val x: Float,
    val y: Float
)

sealed interface PdfAnnotation {
    val id: String
    val pageIndex: Int

    data class StrokeAnnotation(
        override val id: String = UUID.randomUUID().toString(),
        override val pageIndex: Int,
        val points: List<NormalizedPoint>,
        val colorArgb: Int,
        val strokeWidthNormalized: Float,
        val isHighlighter: Boolean,
        val alpha: Float = if (isHighlighter) HIGHLIGHTER_ALPHA else 1.0f
    ) : PdfAnnotation

    data class TextAnnotation(
        override val id: String = UUID.randomUUID().toString(),
        override val pageIndex: Int,
        val xNormalized: Float,
        val yNormalized: Float,
        val text: String,
        val colorArgb: Int,
        val fontSizeSp: Float,
        val fontSizeNormalized: Float
    ) : PdfAnnotation

    companion object {
        const val HIGHLIGHTER_ALPHA = 0.35f
    }
}

/**
 * Pure immutable Undo/Redo history state for in-viewer PDF annotations.
 */
data class AnnotationHistoryState(
    val annotations: List<PdfAnnotation> = emptyList(),
    val undoStack: List<List<PdfAnnotation>> = emptyList(),
    val redoStack: List<List<PdfAnnotation>> = emptyList()
) {
    val canUndo: Boolean get() = undoStack.isNotEmpty()
    val canRedo: Boolean get() = redoStack.isNotEmpty()

    fun commit(nextAnnotations: List<PdfAnnotation>): AnnotationHistoryState {
        val nextUndo = (undoStack + listOf(annotations)).takeLast(MAX_HISTORY_STEPS)
        return AnnotationHistoryState(
            annotations = nextAnnotations,
            undoStack = nextUndo,
            redoStack = emptyList()
        )
    }

    fun addAnnotation(annotation: PdfAnnotation): AnnotationHistoryState {
        return commit(annotations + annotation)
    }

    fun updateAnnotation(updated: PdfAnnotation): AnnotationHistoryState {
        var replaced = false
        val next = annotations.map { existing ->
            if (existing.id == updated.id) {
                replaced = true
                updated
            } else {
                existing
            }
        }
        return if (replaced) commit(next) else this
    }

    fun removeByIds(ids: Set<String>): AnnotationHistoryState {
        if (ids.isEmpty()) return this
        val next = annotations.filterNot { it.id in ids }
        return if (next.size == annotations.size) this else commit(next)
    }

    fun undo(): AnnotationHistoryState {
        if (undoStack.isEmpty()) return this
        val previous = undoStack.last()
        return AnnotationHistoryState(
            annotations = previous,
            undoStack = undoStack.dropLast(1),
            redoStack = (redoStack + listOf(annotations)).takeLast(MAX_HISTORY_STEPS)
        )
    }

    fun redo(): AnnotationHistoryState {
        if (redoStack.isEmpty()) return this
        val next = redoStack.last()
        return AnnotationHistoryState(
            annotations = next,
            undoStack = (undoStack + listOf(annotations)).takeLast(MAX_HISTORY_STEPS),
            redoStack = redoStack.dropLast(1)
        )
    }

    companion object {
        const val MAX_HISTORY_STEPS = 50
    }
}
