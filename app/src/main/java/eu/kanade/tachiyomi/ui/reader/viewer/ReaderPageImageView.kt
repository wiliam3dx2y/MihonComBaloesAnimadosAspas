package eu.kanade.tachiyomi.ui.reader.viewer

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.drawable.Animatable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.annotation.AttrRes
import androidx.annotation.CallSuper
import androidx.annotation.StyleRes
import androidx.appcompat.widget.AppCompatImageView
import androidx.core.os.postDelayed
import androidx.core.view.isVisible
import coil3.asDrawable
import coil3.dispose
import coil3.imageLoader
import coil3.request.CachePolicy
import coil3.request.Disposable
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.size.Precision
import coil3.size.ViewSizeResolver
import com.davemorrissey.labs.subscaleview.ImageSource
import com.davemorrissey.labs.subscaleview.SubsamplingScaleImageView
import com.davemorrissey.labs.subscaleview.SubsamplingScaleImageView.EASE_IN_OUT_QUAD
import com.davemorrissey.labs.subscaleview.SubsamplingScaleImageView.EASE_OUT_QUAD
import com.davemorrissey.labs.subscaleview.SubsamplingScaleImageView.SCALE_TYPE_CENTER_INSIDE
import com.github.chrisbanes.photoview.PhotoView
import eu.kanade.tachiyomi.data.coil.ImageDecoder
import eu.kanade.tachiyomi.data.coil.cropBorders
import eu.kanade.tachiyomi.data.coil.webtoonStrips
import eu.kanade.tachiyomi.ui.reader.viewer.bubble.BubbleBox
import eu.kanade.tachiyomi.ui.reader.viewer.bubble.BubbleDetectionCache
import eu.kanade.tachiyomi.ui.reader.viewer.bubble.BubbleDetector
import eu.kanade.tachiyomi.ui.reader.viewer.bubble.BubbleEditStore
import eu.kanade.tachiyomi.ui.reader.viewer.bubble.BubbleEditTool
import eu.kanade.tachiyomi.ui.reader.viewer.bubble.BubbleLayout
import eu.kanade.tachiyomi.ui.reader.viewer.bubble.BubbleMagnifierView
import eu.kanade.tachiyomi.ui.reader.viewer.bubble.BubbleOverlayView
import eu.kanade.tachiyomi.ui.reader.viewer.bubble.BubbleUiState
import eu.kanade.tachiyomi.ui.reader.viewer.webtoon.WebtoonStripImageView
import eu.kanade.tachiyomi.util.system.animatorDurationScale
import eu.kanade.tachiyomi.util.view.isVisibleOnScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import logcat.LogPriority
import okio.BufferedSource
import tachiyomi.core.common.util.system.logcat
import kotlin.math.abs

/**
 * A wrapper view for showing page image.
 *
 * Animated image will be drawn by [PhotoView] while [SubsamplingScaleImageView] will take non-animated image.
 *
 * @param isWebtoon if true, [WebtoonStripImageView] will be used instead of [SubsamplingScaleImageView]
 * and [AppCompatImageView] will be used instead of [PhotoView]
 */
open class ReaderPageImageView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    @AttrRes defStyleAttrs: Int = 0,
    @StyleRes defStyleRes: Int = 0,
    private val isWebtoon: Boolean = false,
) : FrameLayout(context, attrs, defStyleAttrs, defStyleRes) {

    private var pageView: View? = null
    private val curlTmpTl = PointF()
    private val curlTmpBr = PointF()

    /**
     * Populates [out] with the on-screen display bounds of the page image inside this view,
     * clamped to `[0..width, 0..height]`. Returns false when the page is not ready yet.
     */
    fun getPageDisplayRect(out: RectF): Boolean {
        val view = pageView as? SubsamplingScaleImageView ?: return false
        if (!view.isReady || view.sWidth <= 0 || view.sHeight <= 0 || width <= 0 || height <= 0) return false
        val tl = view.sourceToViewCoord(0f, 0f, curlTmpTl) ?: return false
        val br = view.sourceToViewCoord(view.sWidth.toFloat(), view.sHeight.toFloat(), curlTmpBr) ?: return false
        val l = minOf(tl.x, br.x).coerceIn(0f, width.toFloat())
        val t = minOf(tl.y, br.y).coerceIn(0f, height.toFloat())
        val r = maxOf(tl.x, br.x).coerceIn(0f, width.toFloat())
        val b = maxOf(tl.y, br.y).coerceIn(0f, height.toFloat())
        if (r - l < 16f || b - t < 16f) return false
        out.set(l, t, r, b)
        return true
    }

    /**
     * The reader's grayscale and inverted colours for the page image alone, so the transition and error views
     * keep theirs - see [LocalPageColorFilter].
     */
    var pageColorFilter: ColorFilter? = null
        set(value) {
            if (field == value) return
            field = value
            applyPageColorFilter()
        }

    private fun applyPageColorFilter() {
        val filter = pageColorFilter
        when (val view = pageView) {
            is ImageView -> view.colorFilter = filter
            is WebtoonStripImageView -> view.colorFilter = filter
            // Drawn with its own paints: a layer takes the filter instead, as wide as the screen it fills.
            is SubsamplingScaleImageView -> view.setLayerType(
                if (filter == null) LAYER_TYPE_NONE else LAYER_TYPE_HARDWARE,
                filter?.let { Paint().apply { colorFilter = it } },
            )
        }
    }

    private var stripRequest: Disposable? = null

    /** Whether to keep what bubble reading needs of each image; set before the image is. */
    var bubbleReading = false

    /** Whether bubbles are read from the right, which is how manga is; set before the image is. */
    var bubbleRightToLeft = false

    /** Identifies the chapter and page so manual bubble edits can be saved and reloaded. */
    var bubbleChapterId: Long = -1L
    var bubblePageKey: String? = null

    /** Supplies the configured bubble zoom multiplier when auto-selecting a bubble on page entry. */
    var bubbleZoomProvider: (() -> Float)? = null

    /** Supplies whether the bubble magnifier should clip to the bubble shape on page entry. */
    var bubbleFitShapeProvider: (() -> Boolean)? = null

    /** Supplies whether the user manually hid/paused the magnifier across pages. */
    var bubbleMagnifierPausedProvider: (() -> Boolean)? = null

    /** Notifies the viewer when the user explicitly pauses or resumes the magnifier. */
    var onBubbleMagnifierPausedChanged: ((Boolean) -> Unit)? = null

    /** Whether the numbered boxes overlay is shown in reading mode (without entering edit mode). */
    var showBubbleNumbers: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            syncBubbleOverlay()
        }

    /** Whether tapping directly on a bubble opens the magnifier on it even when numbers are hidden. */
    var tapBubbleToZoom: Boolean = false

    /** Called whenever this page's bubble selection, visibility, or editing state changes. */
    var onBubbleStateChanged: (() -> Unit)? = null

    private var bubbleOverlay: BubbleOverlayView? = null

    private var bubbleMagnifier: BubbleMagnifierView? = null

    private var bubbleIndex = NO_BUBBLE

    /** The bubbles of the page in reading order, once found or loaded from saved edits. */
    private var bubbles: List<BubbleBox>? = null

    /** The original automatic detections for this page, kept so the user can restore them. */
    private var detectedBubbles: List<BubbleBox>? = null

    /** Raw image bytes kept while this holder is alive so auto-detection can be re-run on reset. */
    private var pageImageBytes: ByteArray? = null

    private var hasCustomBubbleEdits = false

    private var isDetectingBubbles = false

    private var isEditingBubbles = false
    private var editTool = BubbleEditTool.REORDER
    private var editDraft: MutableList<BubbleBox> = mutableListOf()
    private var editReorderSelection: MutableList<Int> = mutableListOf()
    private var editSelectedIndex = NO_BUBBLE
    private val editUndoStack: ArrayDeque<EditSnapshot> = ArrayDeque()
    private var wasMagnifierVisibleBeforeEdit = false

    private val bubbleScope = MainScope()

    private var detectionJob: Job? = null

    private var showJob: Job? = null

    private var prefetchJob: Job? = null

    private var isPageActive = false

    private var pendingInitialBubble: InitialBubble? = null

    private var waitingForLayout = false

    private var doubleTapTargetScale = 0f

    private var config: Config? = null

    var onImageLoaded: (() -> Unit)? = null
    var onImageLoadError: ((Throwable?) -> Unit)? = null
    var onScaleChanged: ((newScale: Float) -> Unit)? = null
    var onViewClicked: (() -> Unit)? = null

    /**
     * For automatic background. Will be set as background color when [onImageLoaded] is called.
     */
    var pageBackground: Drawable? = null

    @CallSuper
    open fun onImageLoaded() {
        onImageLoaded?.invoke()
        background = pageBackground
        syncBubbleOverlay()
        tryShowPendingInitialBubble()
    }

    @CallSuper
    open fun onImageLoadError(error: Throwable?) {
        onImageLoadError?.invoke(error)
    }

    @CallSuper
    open fun onScaleChanged(newScale: Float) {
        dismissMagnifier()
        bubbleOverlay?.refresh()
        onScaleChanged?.invoke(newScale)
    }

    @CallSuper
    open fun onViewClicked() {
        onViewClicked?.invoke()
    }

    /** Zooms by [factor], keeping the image point at [x], [y] of this view in place. */
    fun zoomBy(factor: Float, x: Float, y: Float) {
        when (val view = pageView) {
            is SubsamplingScaleImageView -> {
                if (!view.isReady) return
                val newScale = (view.scale * factor).coerceIn(view.minScale, view.maxScale)
                // The image point under x, y has to stay there, so the new centre is that point less the offset
                // from the view's centre to x, y, in image pixels at the new scale
                val focus = view.viewToSourceCoord(x, y) ?: return
                view.setScaleAndCenter(
                    newScale,
                    PointF(
                        focus.x - (x - view.width / 2f) / newScale,
                        focus.y - (y - view.height / 2f) / newScale,
                    ),
                )
                onScaleChanged(newScale)
            }
            is PhotoView -> {
                val newScale = (view.scale * factor).coerceIn(view.minimumScale, view.maximumScale)
                view.setScale(newScale, x, y, false)
                onScaleChanged(view.scale)
            }
        }
    }

    /**
     * Magnifies the bubble [step] places after the one shown, or before it for a negative [step], [zoom] times
     * larger, and returns true. With none that way, the magnifier is hidden and this returns false. See
     * [BubbleMagnifierView.show] for [fitShape].
     */
    fun moveBubble(step: Int, zoom: Float, fitShape: Boolean): Boolean {
        if (isEditingBubbles) return true
        val view = pageView as? SubsamplingScaleImageView ?: return false
        val magnifier = bubbleMagnifier ?: return false
        val bubbles = bubbles ?: return false
        if (!view.isReady) return false

        pendingInitialBubble = null
        val next = bubbleIndex + step
        if (next !in bubbles.indices) {
            hideBubble()
            return false
        }
        bubbleIndex = next
        onBubbleMagnifierPausedChanged?.invoke(false)
        syncBubbleOverlay()
        showBubble(view, magnifier, bubbles[next], zoom, fitShape)
        notifyBubbleStateChanged()
        return true
    }

    /** Jumps directly to bubble [index] (0-based) on this page and magnifies it. */
    fun selectBubble(index: Int, zoom: Float, fitShape: Boolean): Boolean {
        if (isEditingBubbles) return false
        val view = pageView as? SubsamplingScaleImageView ?: return false
        val magnifier = bubbleMagnifier ?: return false
        val list = bubbles ?: return false
        if (!view.isReady || index !in list.indices) return false

        pendingInitialBubble = null
        bubbleIndex = index
        onBubbleMagnifierPausedChanged?.invoke(false)
        syncBubbleOverlay()
        showBubble(view, magnifier, list[index], zoom, fitShape)
        notifyBubbleStateChanged()
        return true
    }

    /**
     * When the numbered boxes overlay is visible or direct tap-to-zoom is enabled (outside edit mode):
     * - tapping the currently magnified bubble shrinks it back to normal;
     * - tapping any other bubble (or a hidden bubble) selects and magnifies it.
     */
    fun selectBubbleAt(viewX: Float, viewY: Float, zoom: Float, fitShape: Boolean): Boolean {
        if (!bubbleReading || isEditingBubbles) return false
        if (!showBubbleNumbers && !tapBubbleToZoom) return false
        val magnifier = bubbleMagnifier
        val magnifierActive = magnifier?.isShowing == true || showJob?.isActive == true

        // Tapping directly on the currently magnified bubble smoothly zooms it back out to normal
        if (magnifierActive && magnifier?.containsActiveBubble(viewX, viewY) == true) {
            showJob?.cancel()
            prefetchJob?.cancel()
            magnifier.hide(animate = true)
            notifyBubbleStateChanged()
            return true
        }

        val hit = bubbleOverlay?.findBubbleAt(viewX, viewY, includeBadges = showBubbleNumbers) ?: -1
        if (hit < 0) return false
        if (hit == bubbleIndex && magnifierActive) {
            showJob?.cancel()
            prefetchJob?.cancel()
            magnifier?.hide(animate = true)
            notifyBubbleStateChanged()
            return true
        }
        return selectBubble(hit, zoom, fitShape)
    }

    /** Smoothly resizes the currently visible magnified bubble in place when the user taps - / + zoom controls. */
    fun refreshMagnifierZoom(zoom: Float, fitShape: Boolean) {
        if (isEditingBubbles) return
        val view = pageView as? SubsamplingScaleImageView ?: return
        val magnifier = bubbleMagnifier ?: return
        if (!view.isReady || !magnifier.isShowing) return
        val bubble = bubbles?.getOrNull(bubbleIndex) ?: return
        showBubble(view, magnifier, bubble, zoom, fitShape, animateFromCurrent = true)
    }

    /**
     * Hides the magnified bubble, keeping it chosen, or shows it again, and returns true. Returns false when no
     * bubble is chosen.
     */
    fun toggleBubble(zoom: Float, fitShape: Boolean): Boolean {
        if (isEditingBubbles) return false
        val view = pageView as? SubsamplingScaleImageView ?: return false
        val magnifier = bubbleMagnifier ?: return false
        val list = bubbles ?: return false
        if (list.isEmpty()) return false

        val index = if (bubbleIndex in list.indices) bubbleIndex else 0
        val bubble = list[index]

        if (magnifier.isShowing || showJob?.isActive == true) {
            showJob?.cancel()
            magnifier.hide(animate = true)
            onBubbleMagnifierPausedChanged?.invoke(true)
            notifyBubbleStateChanged()
        } else {
            bubbleIndex = index
            onBubbleMagnifierPausedChanged?.invoke(false)
            syncBubbleOverlay()
            showBubble(view, magnifier, bubble, zoom, fitShape)
            notifyBubbleStateChanged()
        }
        return true
    }

    /** Updates reading direction (manga R->L vs comic L->R) and immediately re-sorts detected bubbles. */
    fun updateBubbleRightToLeft(rightToLeft: Boolean, zoom: Float, fitShape: Boolean) {
        if (bubbleRightToLeft == rightToLeft) return
        bubbleRightToLeft = rightToLeft

        val view = pageView as? SubsamplingScaleImageView
        val pageHeight = view?.sHeight?.takeIf { it > 0 } ?: 1000
        detectedBubbles = detectedBubbles?.let { BubbleLayout.sortReadingOrder(it, rightToLeft, pageHeight) }

        if (!hasCustomBubbleEdits) {
            val current = bubbles ?: return
            val resorted = BubbleLayout.sortReadingOrder(current, rightToLeft, pageHeight)
            bubbles = resorted
            if (isPageActive && !isEditingBubbles) {
                val magnifier = bubbleMagnifier
                if (resorted.isNotEmpty() && view != null && magnifier != null && view.isReady) {
                    bubbleIndex = 0
                    syncBubbleOverlay()
                    if (bubbleMagnifierPausedProvider?.invoke() != true) {
                        showBubble(view, magnifier, resorted[0], zoom, fitShape)
                    } else {
                        magnifier.hide()
                    }
                } else {
                    bubbleIndex = NO_BUBBLE
                    magnifier?.hide()
                    syncBubbleOverlay()
                }
            } else {
                syncBubbleOverlay()
            }
            notifyBubbleStateChanged()
        }
    }

    /** Hides the magnified bubble visually while keeping the selected bubble index. */
    private fun dismissMagnifier() {
        val wasVisible = bubbleMagnifier?.isShowing == true || showJob?.isActive == true
        showJob?.cancel()
        bubbleMagnifier?.hide(animate = false)
        if (wasVisible) {
            notifyBubbleStateChanged()
        }
    }

    fun hideBubble() {
        isPageActive = false
        pendingInitialBubble = null
        if (isEditingBubbles) {
            isEditingBubbles = false
            editDraft.clear()
            editReorderSelection.clear()
            editSelectedIndex = NO_BUBBLE
            editUndoStack.clear()
        }
        showJob?.cancel()
        prefetchJob?.cancel()
        bubbleIndex = NO_BUBBLE
        bubbleMagnifier?.hide(animate = false)
        bubbleMagnifier?.clearCache()
        syncBubbleOverlay()
        notifyBubbleStateChanged()
    }

    fun bubbleUiState(): BubbleUiState {
        val list = if (isEditingBubbles) editDraft else (bubbles ?: emptyList())
        return BubbleUiState(
            currentIndex = if (bubbleIndex in list.indices) bubbleIndex else -1,
            totalCount = list.size,
            magnifierVisible = !isEditingBubbles && (bubbleMagnifier?.isShowing == true || showJob?.isActive == true),
            isEditing = isEditingBubbles,
            editTool = editTool,
            editCanUndo = editUndoStack.isNotEmpty(),
            editReorderCount = editReorderSelection.size,
            hasCustomEdits = hasCustomBubbleEdits,
            isDetecting = isDetectingBubbles,
        )
    }

    fun startBubbleEditing(): Boolean {
        if (!bubbleReading || isDetectingBubbles) return false
        val view = pageView as? SubsamplingScaleImageView ?: return false
        if (!view.isReady) return false

        wasMagnifierVisibleBeforeEdit = bubbleMagnifier?.isShowing == true || showJob?.isActive == true
        showJob?.cancel()
        bubbleMagnifier?.hide(animate = false)

        isEditingBubbles = true
        editTool = BubbleEditTool.REORDER
        editDraft = (bubbles ?: emptyList()).toMutableList()
        editReorderSelection = mutableListOf()
        editSelectedIndex = NO_BUBBLE
        editUndoStack.clear()
        syncBubbleOverlay()
        notifyBubbleStateChanged()
        return true
    }

    fun setBubbleEditTool(tool: BubbleEditTool) {
        if (!isEditingBubbles || editTool == tool) return
        if (editTool == BubbleEditTool.REORDER && editReorderSelection.isNotEmpty()) {
            pushUndoSnapshot()
            editDraft = applyReorder(editDraft, editReorderSelection).toMutableList()
            editReorderSelection.clear()
        }
        if (tool != BubbleEditTool.ADJUST && tool != BubbleEditTool.ADD) {
            editSelectedIndex = NO_BUBBLE
        } else if (tool == BubbleEditTool.ADJUST && editSelectedIndex !in editDraft.indices) {
            editSelectedIndex = if (bubbleIndex in editDraft.indices) bubbleIndex else editDraft.lastIndex
        }
        editTool = tool
        syncBubbleOverlay()
        notifyBubbleStateChanged()
    }

    fun undoBubbleEdit() {
        if (!isEditingBubbles || editUndoStack.isEmpty()) return
        val snap = editUndoStack.removeLast()
        editDraft = snap.boxes.toMutableList()
        editReorderSelection = snap.reorder.toMutableList()
        if (editSelectedIndex !in editDraft.indices) {
            editSelectedIndex = NO_BUBBLE
        }
        syncBubbleOverlay()
        notifyBubbleStateChanged()
    }

    fun resetBubblesToAuto() {
        if (!isEditingBubbles) return
        val cachedAuto = detectedBubbles
        if (cachedAuto != null) {
            pushUndoSnapshot()
            editDraft = cachedAuto.toMutableList()
            editReorderSelection.clear()
            editSelectedIndex = NO_BUBBLE
            syncBubbleOverlay()
            notifyBubbleStateChanged()
            return
        }
        val bytes = pageImageBytes ?: return
        isDetectingBubbles = true
        notifyBubbleStateChanged()
        bubbleScope.launch {
            val auto = try {
                withContext(Dispatchers.Default) {
                    BubbleDetector.detect(context, bytes, bubbleRightToLeft)
                }
            } catch (e: Throwable) {
                logcat(LogPriority.ERROR, e)
                emptyList()
            }
            val chapterId = bubbleChapterId
            val pageKey = bubblePageKey
            if (chapterId > 0L && pageKey != null) {
                BubbleDetectionCache.save(context, chapterId, pageKey, auto)
            }
            detectedBubbles = auto
            isDetectingBubbles = false
            if (isEditingBubbles) {
                pushUndoSnapshot()
                editDraft = auto.toMutableList()
                editReorderSelection.clear()
                editSelectedIndex = NO_BUBBLE
            }
            syncBubbleOverlay()
            notifyBubbleStateChanged()
        }
    }

    fun saveBubbleEdits(zoom: Float, fitShape: Boolean) {
        if (!isEditingBubbles) return
        val finalBoxes = applyReorder(editDraft, editReorderSelection)
        bubbles = finalBoxes
        isEditingBubbles = false
        editDraft.clear()
        editReorderSelection.clear()
        editSelectedIndex = NO_BUBBLE
        editUndoStack.clear()

        val matchesAuto = detectedBubbles != null && finalBoxes == detectedBubbles
        hasCustomBubbleEdits = !matchesAuto

        val chapterId = bubbleChapterId
        val pageKey = bubblePageKey
        if (chapterId > 0L && pageKey != null) {
            bubbleScope.launch {
                if (matchesAuto) {
                    BubbleEditStore.clear(context, chapterId, pageKey)
                } else {
                    BubbleEditStore.save(context, chapterId, pageKey, finalBoxes)
                }
            }
        }

        val view = pageView as? SubsamplingScaleImageView
        val magnifier = bubbleMagnifier
        magnifier?.clearCache()
        if (finalBoxes.isNotEmpty() && view != null && magnifier != null && view.isReady) {
            bubbleIndex = 0
            syncBubbleOverlay()
            if (bubbleMagnifierPausedProvider?.invoke() != true) {
                showBubble(view, magnifier, finalBoxes[0], zoom, fitShape)
            } else {
                magnifier.hide()
            }
        } else {
            bubbleIndex = NO_BUBBLE
            magnifier?.hide()
            syncBubbleOverlay()
        }
        notifyBubbleStateChanged()
    }

    fun cancelBubbleEditing(zoom: Float, fitShape: Boolean) {
        if (!isEditingBubbles) return
        isEditingBubbles = false
        editDraft.clear()
        editReorderSelection.clear()
        editSelectedIndex = NO_BUBBLE
        editUndoStack.clear()
        syncBubbleOverlay()

        val view = pageView as? SubsamplingScaleImageView
        val magnifier = bubbleMagnifier
        val bubble = bubbles?.getOrNull(bubbleIndex)
        if (wasMagnifierVisibleBeforeEdit && view != null && magnifier != null && bubble != null && view.isReady) {
            showBubble(view, magnifier, bubble, zoom, fitShape)
        }
        notifyBubbleStateChanged()
    }

    private fun handleEditTapBubble(index: Int) {
        if (!isEditingBubbles || index !in editDraft.indices) return
        when (editTool) {
            BubbleEditTool.REORDER -> {
                pushUndoSnapshot()
                val existingPos = editReorderSelection.indexOf(index)
                if (existingPos >= 0) {
                    editReorderSelection.removeAt(existingPos)
                } else {
                    editReorderSelection.add(index)
                }
            }
            BubbleEditTool.DELETE -> {
                pushUndoSnapshot()
                editDraft.removeAt(index)
                editReorderSelection.clear()
                editSelectedIndex = NO_BUBBLE
            }
            BubbleEditTool.ADD, BubbleEditTool.ADJUST -> return
        }
        syncBubbleOverlay()
        notifyBubbleStateChanged()
    }

    private fun handleEditAddBubble(box: BubbleBox) {
        if (!isEditingBubbles || editTool != BubbleEditTool.ADD) return
        pushUndoSnapshot()
        editDraft.add(box)
        // Automatically select the newly drawn box so its resize/move handles are ready right away
        editSelectedIndex = editDraft.lastIndex
        syncBubbleOverlay()
        notifyBubbleStateChanged()
    }

    private fun handleEditSelectBubble(index: Int) {
        if (!isEditingBubbles) return
        val next = if (index in editDraft.indices) index else NO_BUBBLE
        if (editSelectedIndex != next) {
            editSelectedIndex = next
            syncBubbleOverlay()
        }
    }

    private fun handleEditBeginAdjust(index: Int) {
        if (!isEditingBubbles || index !in editDraft.indices) return
        pushUndoSnapshot()
        notifyBubbleStateChanged()
    }

    private fun handleEditAdjustBubble(index: Int, box: BubbleBox) {
        if (!isEditingBubbles || index !in editDraft.indices) return
        editDraft[index] = box
        syncBubbleOverlay()
    }

    private fun pushUndoSnapshot() {
        editUndoStack.addLast(EditSnapshot(editDraft.toList(), editReorderSelection.toList()))
    }

    private fun applyReorder(boxes: List<BubbleBox>, order: List<Int>): List<BubbleBox> {
        if (order.isEmpty()) return boxes.toList()
        val picked = order.filter { it in boxes.indices }
        val pickedSet = picked.toHashSet()
        val result = ArrayList<BubbleBox>(boxes.size)
        for (idx in picked) {
            result.add(boxes[idx])
        }
        for (i in boxes.indices) {
            if (i !in pickedSet) {
                result.add(boxes[i])
            }
        }
        return result
    }

    private fun syncBubbleOverlay() {
        val overlay = bubbleOverlay ?: return
        val view = pageView as? SubsamplingScaleImageView
        val visible = bubbleReading && view != null && (isEditingBubbles || showBubbleNumbers)
        val displayBoxes = if (isEditingBubbles) editDraft else (bubbles ?: emptyList())
        overlay.update(
            pageView = view,
            boxes = displayBoxes,
            selectedIndex = bubbleIndex,
            visible = visible,
            isEditing = isEditingBubbles,
            editTool = editTool,
            reorderSelection = editReorderSelection,
            editSelectedIndex = editSelectedIndex,
        )
    }

    private fun notifyBubbleStateChanged() {
        onBubbleStateChanged?.invoke()
    }

    fun consumeDeferredDoubleTap(): Boolean {
        return (pageView as? BubbleAwareScaleImageView)?.consumeDeferredDoubleTap() == true
    }

    /** Runs the same zoom animation as a double tap on [SubsamplingScaleImageView], focused at [x], [y]. */
    fun doubleTapZoom(x: Float, y: Float) {
        val view = pageView as? SubsamplingScaleImageView ?: return
        if (!view.isReady) return
        val sCenter = view.viewToSourceCoord(x, y) ?: return
        val doubleTapScale = minOf(
            view.maxScale,
            doubleTapTargetScale.takeIf { it > 0f } ?: (view.minScale * 2f),
        )
        val zoomIn = view.scale <= doubleTapScale * 0.9f || view.scale == view.minScale
        val targetScale = if (zoomIn) doubleTapScale else view.minScale
        val duration = (config?.zoomDuration ?: 500).getSystemScaledDuration().toLong()
        view.animateScaleAndCenter(targetScale, sCenter)
            ?.withDuration(duration)
            ?.withEasing(EASE_IN_OUT_QUAD)
            ?.withInterruptible(false)
            ?.start()
    }

    private fun shouldDeferDoubleTap(): Boolean {
        return bubbleReading && !isEditingBubbles && bubbles?.getOrNull(bubbleIndex) != null
    }

    private fun tryShowPendingInitialBubble() {
        val target = pendingInitialBubble ?: return
        if (!isPageActive || !bubbleReading || isEditingBubbles) {
            pendingInitialBubble = null
            return
        }
        val view = pageView as? SubsamplingScaleImageView ?: return
        val magnifier = bubbleMagnifier ?: return
        val list = bubbles ?: return
        if (!view.isReady) return

        if (view.width == 0 || view.height == 0 || magnifier.width == 0 || magnifier.height == 0) {
            if (!waitingForLayout) {
                waitingForLayout = true
                post {
                    waitingForLayout = false
                    tryShowPendingInitialBubble()
                }
            }
            return
        }

        pendingInitialBubble = null
        if (list.isEmpty()) {
            bubbleIndex = NO_BUBBLE
            magnifier.hide()
            syncBubbleOverlay()
            notifyBubbleStateChanged()
            return
        }

        val index = when (target) {
            InitialBubble.FIRST -> 0
            InitialBubble.LAST -> list.lastIndex
        }
        bubbleIndex = index
        syncBubbleOverlay()
        if (bubbleMagnifierPausedProvider?.invoke() != true) {
            val zoom = bubbleZoomProvider?.invoke() ?: DEFAULT_BUBBLE_ZOOM
            val fitShape = bubbleFitShapeProvider?.invoke() ?: true
            showBubble(view, magnifier, list[index], zoom, fitShape)
        } else {
            magnifier.hide()
        }
        notifyBubbleStateChanged()
    }

    private fun showBubble(
        view: SubsamplingScaleImageView,
        magnifier: BubbleMagnifierView,
        bubble: BubbleBox,
        zoom: Float,
        fitShape: Boolean,
        animateFromCurrent: Boolean = false,
    ) {
        showJob?.cancel()
        prefetchJob?.cancel()
        val activeIndex = bubbleIndex
        showJob = bubbleScope.launch {
            try {
                magnifier.show(
                    view,
                    RectF(bubble.left, bubble.top, bubble.right, bubble.bottom),
                    zoom,
                    fitShape,
                    animateFromCurrent = animateFromCurrent,
                )
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e)
            } finally {
                notifyBubbleStateChanged()
            }
            scheduleAdjacentPrefetch(view, magnifier, activeIndex, zoom, fitShape)
        }
    }

    private fun scheduleAdjacentPrefetch(
        view: SubsamplingScaleImageView,
        magnifier: BubbleMagnifierView,
        currentIndex: Int,
        zoom: Float,
        fitShape: Boolean,
    ) {
        val list = bubbles ?: return
        if (!isPageActive || isEditingBubbles) return
        val targets = buildList {
            if (currentIndex + 1 in list.indices) add(list[currentIndex + 1])
            if (currentIndex - 1 in list.indices) add(list[currentIndex - 1])
        }
        if (targets.isEmpty()) return
        prefetchJob?.cancel()
        prefetchJob = bubbleScope.launch {
            for (target in targets) {
                if (!isPageActive || isEditingBubbles || !view.isReady) break
                try {
                    magnifier.prefetch(view, RectF(target.left, target.top, target.right, target.bottom), zoom, fitShape)
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun prepareBubbleMagnifier(imageBytes: ByteArray) {
        val overlay = bubbleOverlay ?: BubbleOverlayView(context).also {
            it.onEditTapBubble = ::handleEditTapBubble
            it.onEditAddBubble = ::handleEditAddBubble
            it.onEditSelectBubble = ::handleEditSelectBubble
            it.onEditBeginAdjust = ::handleEditBeginAdjust
            it.onEditAdjustBubble = ::handleEditAdjustBubble
            addView(it, MATCH_PARENT, MATCH_PARENT)
            bubbleOverlay = it
        }
        val magnifier = bubbleMagnifier ?: BubbleMagnifierView(context).also {
            addView(it, MATCH_PARENT, MATCH_PARENT)
            bubbleMagnifier = it
        }
        overlay.bringToFront()
        magnifier.bringToFront()
        magnifier.setImage(imageBytes)
        pageImageBytes = imageBytes
        bubbleIndex = NO_BUBBLE
        detectedBubbles = null
        hasCustomBubbleEdits = false

        bubbles = null
        detectionJob?.cancel()
        prefetchJob?.cancel()
        detectionJob = bubbleScope.launch {
            val chapterId = bubbleChapterId
            val pageKey = bubblePageKey
            val saved = if (chapterId > 0L && pageKey != null) {
                BubbleEditStore.load(context, chapterId, pageKey)
            } else {
                null
            }
            if (saved != null) {
                bubbles = saved
                hasCustomBubbleEdits = true
            } else {
                val cached = if (chapterId > 0L && pageKey != null) {
                    BubbleDetectionCache.load(context, chapterId, pageKey)
                } else {
                    null
                }
                if (cached != null) {
                    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(imageBytes, 0, imageBytes.size, opts)
                    val pageHeight = opts.outHeight.takeIf { it > 0 } ?: 1000
                    val sorted = BubbleLayout.sortReadingOrder(cached, bubbleRightToLeft, pageHeight)
                    detectedBubbles = sorted
                    bubbles = sorted
                    hasCustomBubbleEdits = false
                } else {
                    // First-time scan for this page: show the animated Loading indicator while ONNX runs
                    isDetectingBubbles = true
                    syncBubbleOverlay()
                    notifyBubbleStateChanged()
                    var detectionSucceeded = false
                    val detected = try {
                        withContext(Dispatchers.Default) {
                            BubbleDetector.detect(context, imageBytes, bubbleRightToLeft)
                        }.also { detectionSucceeded = true }
                    } catch (e: Throwable) {
                        logcat(LogPriority.ERROR, e)
                        emptyList()
                    }
                    if (detectionSucceeded && chapterId > 0L && pageKey != null) {
                        BubbleDetectionCache.save(context, chapterId, pageKey, detected)
                    }
                    detectedBubbles = detected
                    bubbles = detected
                    hasCustomBubbleEdits = false
                }
            }
            isDetectingBubbles = false
            syncBubbleOverlay()
            tryShowPendingInitialBubble()
            notifyBubbleStateChanged()
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        bubbleScope.cancel()
    }

    open fun onPageSelected(forward: Boolean) {
        isPageActive = true
        if (bubbleReading) {
            pendingInitialBubble = if (forward) InitialBubble.FIRST else InitialBubble.LAST
            syncBubbleOverlay()
            tryShowPendingInitialBubble()
            notifyBubbleStateChanged()
        }
        with(pageView as? SubsamplingScaleImageView) {
            if (this == null) return
            if (isReady) {
                landscapeZoom(forward)
            } else {
                setOnImageEventListener(
                    object : SubsamplingScaleImageView.DefaultOnImageEventListener() {
                        override fun onReady() {
                            setupZoom(config)
                            landscapeZoom(forward)
                            this@ReaderPageImageView.onImageLoaded()
                        }

                        override fun onImageLoadError(e: Exception) {
                            this@ReaderPageImageView.onImageLoadError(e)
                        }
                    },
                )
            }
        }
    }

    private fun SubsamplingScaleImageView.landscapeZoom(forward: Boolean) {
        if (
            config != null &&
            config!!.landscapeZoom &&
            config!!.minimumScaleType == SCALE_TYPE_CENTER_INSIDE &&
            sWidth > sHeight &&
            scale == minScale
        ) {
            handler?.postDelayed(500) {
                val point = when (config!!.zoomStartPosition) {
                    ZoomStartPosition.LEFT -> if (forward) PointF(0F, 0F) else PointF(sWidth.toFloat(), 0F)
                    ZoomStartPosition.RIGHT -> if (forward) PointF(sWidth.toFloat(), 0F) else PointF(0F, 0F)
                    ZoomStartPosition.CENTER -> center
                }

                val targetScale = height.toFloat() / sHeight.toFloat()
                (animateScaleAndCenter(targetScale, point) ?: return@postDelayed)
                    .withDuration(500)
                    .withEasing(EASE_IN_OUT_QUAD)
                    .withInterruptible(true)
                    .start()
            }
        }
    }

    fun setImage(drawable: Drawable, config: Config) {
        this.config = config
        if (drawable is Animatable) {
            prepareAnimatedImageView()
            setAnimatedImage(drawable, config)
        } else {
            prepareNonAnimatedImageView()
            setNonAnimatedImage(drawable, config)
        }
    }

    fun setImage(source: BufferedSource, isAnimated: Boolean, config: Config) {
        this.config = config
        if (isAnimated) {
            prepareAnimatedImageView()
            setAnimatedImage(source, config)
        } else if (isWebtoon) {
            prepareStripImageView()
            setStripImage(source, config)
        } else {
            prepareNonAnimatedImageView()
            setNonAnimatedImage(source, config)
        }
    }

    fun recycle() {
        stripRequest?.dispose()
        stripRequest = null
        pageView?.let {
            when (it) {
                is SubsamplingScaleImageView -> it.recycle()
                is AppCompatImageView -> it.dispose()
                is WebtoonStripImageView -> it.recycle()
            }
            it.isVisible = false
        }
    }

    /**
     * Check if the image can be panned to the left
     */
    fun canPanLeft(): Boolean = canPan { it.left }

    /**
     * Check if the image can be panned to the right
     */
    fun canPanRight(): Boolean = canPan { it.right }

    /**
     * Check whether the image can be panned.
     * @param fn a function that returns the direction to check for
     */
    private fun canPan(fn: (RectF) -> Float): Boolean {
        (pageView as? SubsamplingScaleImageView)?.let { view ->
            RectF().let {
                view.getPanRemaining(it)
                return fn(it) > 1
            }
        }
        return false
    }

    /**
     * Pans the image to the left by a screen's width worth.
     */
    fun panLeft() {
        pan { center, view -> center.also { it.x -= view.width / view.scale } }
    }

    /**
     * Pans the image to the right by a screen's width worth.
     */
    fun panRight() {
        pan { center, view -> center.also { it.x += view.width / view.scale } }
    }

    /**
     * Pans the image.
     * @param fn a function that computes the new center of the image
     */
    private fun pan(fn: (PointF, SubsamplingScaleImageView) -> PointF) {
        (pageView as? SubsamplingScaleImageView)?.let { view ->

            val target = fn(view.center ?: return, view)
            view.animateCenter(target)!!
                .withEasing(EASE_OUT_QUAD)
                .withDuration(250)
                .withInterruptible(true)
                .start()
        }
    }

    private fun prepareNonAnimatedImageView() {
        if (pageView is BubbleAwareScaleImageView) return
        removeView(pageView)

        pageView = BubbleAwareScaleImageView(context).apply {
            setDoubleTapZoomStyle(SubsamplingScaleImageView.ZOOM_FOCUS_CENTER)
            setPanLimit(SubsamplingScaleImageView.PAN_LIMIT_INSIDE)
            setMinimumTileDpi(180)
            setOnStateChangedListener(
                object : SubsamplingScaleImageView.OnStateChangedListener {
                    override fun onScaleChanged(newScale: Float, origin: Int) {
                        this@ReaderPageImageView.onScaleChanged(newScale)
                    }

                    override fun onCenterChanged(newCenter: PointF?, origin: Int) {
                        dismissMagnifier()
                        bubbleOverlay?.refresh()
                    }
                },
            )
            setOnClickListener { this@ReaderPageImageView.onViewClicked() }
        }
        addView(pageView, MATCH_PARENT, MATCH_PARENT)
        bubbleOverlay?.bringToFront()
        bubbleMagnifier?.bringToFront()
        applyPageColorFilter()
    }

    private fun SubsamplingScaleImageView.setupZoom(config: Config?) {
        // 5x zoom
        maxScale = scale * MAX_ZOOM_SCALE
        doubleTapTargetScale = scale * 2
        setDoubleTapZoomScale(doubleTapTargetScale)

        when (config?.zoomStartPosition) {
            ZoomStartPosition.LEFT -> setScaleAndCenter(scale, PointF(0F, 0F))
            ZoomStartPosition.RIGHT -> setScaleAndCenter(scale, PointF(sWidth.toFloat(), 0F))
            ZoomStartPosition.CENTER -> setScaleAndCenter(scale, center)
            null -> {}
        }
    }

    @IgnorableReturnValue
    private fun setNonAnimatedImage(
        data: Any,
        config: Config,
    ) = (pageView as? SubsamplingScaleImageView)?.apply {
        setDoubleTapZoomDuration(config.zoomDuration.getSystemScaledDuration())
        setMinimumScaleType(config.minimumScaleType)
        setMinimumDpi(1) // Just so that very small image will be fit for initial load
        setCropBorders(config.cropBorders)
        setOnImageEventListener(
            object : SubsamplingScaleImageView.DefaultOnImageEventListener() {
                override fun onReady() {
                    setupZoom(config)
                    if (isVisibleOnScreen()) landscapeZoom(true)
                    this@ReaderPageImageView.onImageLoaded()
                }

                override fun onImageLoadError(e: Exception) {
                    this@ReaderPageImageView.onImageLoadError(e)
                }
            },
        )

        when (data) {
            is BitmapDrawable -> {
                setImage(ImageSource.bitmap(data.bitmap))
                isVisible = true
            }
            is BufferedSource -> {
                // Read ahead of the view, which consumes the source
                if (bubbleReading) prepareBubbleMagnifier(data.peek().readByteArray())
                setImage(ImageSource.inputStream(data.inputStream()))
                isVisible = true
            }
            else -> {
                throw IllegalArgumentException("Not implemented for class ${data::class.simpleName}")
            }
        }
    }

    private fun prepareStripImageView() {
        if (pageView is WebtoonStripImageView) return
        removeView(pageView)

        pageView = WebtoonStripImageView(context)
        addView(pageView, MATCH_PARENT, WRAP_CONTENT)
        applyPageColorFilter()
    }

    private fun setStripImage(data: BufferedSource, config: Config) {
        val view = pageView as? WebtoonStripImageView ?: return
        view.onReload = { requestStrips(view, data, config, isReload = true) }
        requestStrips(view, data, config, isReload = false)
    }

    private fun requestStrips(view: WebtoonStripImageView, data: BufferedSource, config: Config, isReload: Boolean) {
        // A recycled view is reused for another page, where a request still running for the old one must not land
        stripRequest?.dispose()
        stripRequest = ImageRequest.Builder(context)
            // Peeking leaves the data whole for decoding again after the strips were freed off screen
            .data(data.peek())
            .memoryCachePolicy(CachePolicy.DISABLED)
            .diskCachePolicy(CachePolicy.DISABLED)
            .target(
                onSuccess = { result ->
                    view.setImage(result as ImageDecoder.StripsImage)
                    if (!isReload) {
                        view.isVisible = true
                        onImageLoaded()
                    }
                },
            )
            .listener(
                onError = { _, result ->
                    onImageLoadError(result.throwable)
                },
            )
            .size(ViewSizeResolver(this))
            .precision(Precision.INEXACT)
            .cropBorders(config.cropBorders)
            .webtoonStrips(true)
            .crossfade(false)
            .build()
            .let(context.imageLoader::enqueue)
    }

    private fun prepareAnimatedImageView() {
        if (pageView is AppCompatImageView) return
        removeView(pageView)

        pageView = if (isWebtoon) {
            AppCompatImageView(context)
        } else {
            PhotoView(context)
        }.apply {
            adjustViewBounds = true

            if (this is PhotoView) {
                setScaleLevels(1F, 2F, MAX_ZOOM_SCALE)
                // Force 2 scale levels on double tap
                setOnDoubleTapListener(
                    object : GestureDetector.SimpleOnGestureListener() {
                        override fun onDoubleTap(e: MotionEvent): Boolean {
                            if (scale > 1F) {
                                setScale(1F, e.x, e.y, true)
                            } else {
                                setScale(2F, e.x, e.y, true)
                            }
                            return true
                        }

                        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                            this@ReaderPageImageView.onViewClicked()
                            return super.onSingleTapConfirmed(e)
                        }
                    },
                )
                setOnScaleChangeListener { _, _, _ ->
                    this@ReaderPageImageView.onScaleChanged(scale)
                }
            }
        }
        addView(pageView, MATCH_PARENT, MATCH_PARENT)
        applyPageColorFilter()
    }

    @IgnorableReturnValue
    private fun setAnimatedImage(
        data: Any,
        config: Config,
    ) = (pageView as? AppCompatImageView)?.apply {
        if (this is PhotoView) {
            setZoomTransitionDuration(config.zoomDuration.getSystemScaledDuration())
        }

        val request = ImageRequest.Builder(context)
            .data(data)
            .memoryCachePolicy(CachePolicy.DISABLED)
            .diskCachePolicy(CachePolicy.DISABLED)
            .target(
                onSuccess = { result ->
                    val drawable = result.asDrawable(context.resources)
                    setImageDrawable(drawable)
                    (drawable as? Animatable)?.start()
                    isVisible = true
                    this@ReaderPageImageView.onImageLoaded()
                },
            )
            .listener(
                onError = { _, result ->
                    onImageLoadError(result.throwable)
                },
            )
            .crossfade(false)
            .build()
        context.imageLoader.enqueue(request)
    }

    private fun Int.getSystemScaledDuration(): Int {
        return (this * context.animatorDurationScale).toInt().coerceAtLeast(1)
    }

    /**
     * All of the config except [zoomDuration] will only be used for non-animated image.
     */
    data class Config(
        val zoomDuration: Int,
        val minimumScaleType: Int = SCALE_TYPE_CENTER_INSIDE,
        val cropBorders: Boolean = false,
        val zoomStartPosition: ZoomStartPosition = ZoomStartPosition.CENTER,
        val landscapeZoom: Boolean = false,
    )

    enum class ZoomStartPosition {
        LEFT,
        CENTER,
        RIGHT,
    }

    private enum class InitialBubble {
        FIRST,
        LAST,
    }

    private data class EditSnapshot(
        val boxes: List<BubbleBox>,
        val reorder: List<Int>,
    )

    /**
     * Keeps pinch-zoom and pan always enabled, but suppresses the built-in double-tap trigger on a quick second
     * single-finger tap while a speech bubble is active so [Pager] can distinguish a double tap (page zoom) from a
     * triple tap (hide/show bubble magnifier).
     */
    private inner class BubbleAwareScaleImageView(context: Context) : SubsamplingScaleImageView(context) {
        private val doubleTapTimeout = ViewConfiguration.getDoubleTapTimeout().toLong()
        private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
        private var lastTapUpTime = 0L
        private var downX = 0f
        private var downY = 0f
        private var moved = false
        private var deferredDoubleTap = false

        fun consumeDeferredDoubleTap(): Boolean {
            val result = deferredDoubleTap
            deferredDoubleTap = false
            return result
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.x
                    downY = event.y
                    moved = false
                    deferredDoubleTap = false
                    if (
                        event.pointerCount == 1 &&
                        shouldDeferDoubleTap() &&
                        lastTapUpTime != 0L &&
                        event.eventTime - lastTapUpTime <= doubleTapTimeout + 50L
                    ) {
                        deferredDoubleTap = true
                        isZoomEnabled = false
                        return try {
                            super.onTouchEvent(event)
                        } finally {
                            isZoomEnabled = true
                        }
                    }
                }
                MotionEvent.ACTION_MOVE -> {
                    if (abs(event.x - downX) > touchSlop || abs(event.y - downY) > touchSlop) {
                        moved = true
                    }
                }
                MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> {
                    moved = true
                    deferredDoubleTap = false
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        lastTapUpTime = event.eventTime
                    } else {
                        lastTapUpTime = 0L
                        deferredDoubleTap = false
                    }
                }
            }
            return super.onTouchEvent(event)
        }
    }
}

private const val MAX_ZOOM_SCALE = 5F
private const val NO_BUBBLE = -1
private const val DEFAULT_BUBBLE_ZOOM = 2.5F
