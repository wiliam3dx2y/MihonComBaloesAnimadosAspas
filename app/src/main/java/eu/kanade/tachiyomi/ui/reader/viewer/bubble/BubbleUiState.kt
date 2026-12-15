package eu.kanade.tachiyomi.ui.reader.viewer.bubble

/** Active tool when editing speech bubbles on the current page. */
enum class BubbleEditTool {
    /** Tap bubbles in the desired reading order (1, 2, 3...). */
    REORDER,

    /** Drag across the page to draw a missing bubble box. */
    ADD,

    /** Select any bubble box to move it or pull its corners/edges to resize it. */
    ADJUST,

    /** Tap any bubble to remove a false detection. */
    DELETE,
}

/** Snapshot of bubble reading and editing state for the active page, consumed by Compose overlays. */
data class BubbleUiState(
    val currentIndex: Int = -1,
    val totalCount: Int = 0,
    val magnifierVisible: Boolean = false,
    val isEditing: Boolean = false,
    val editTool: BubbleEditTool = BubbleEditTool.REORDER,
    val editCanUndo: Boolean = false,
    val editReorderCount: Int = 0,
    val hasCustomEdits: Boolean = false,
    val isDetecting: Boolean = false,
)
