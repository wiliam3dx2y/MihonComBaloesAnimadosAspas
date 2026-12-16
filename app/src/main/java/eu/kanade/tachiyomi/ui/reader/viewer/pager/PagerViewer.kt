package eu.kanade.tachiyomi.ui.reader.viewer.pager

import android.content.Context
import android.graphics.ColorFilter
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams
import android.widget.FrameLayout
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidColorFilter
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.children
import androidx.core.view.isGone
import androidx.core.view.isVisible
import androidx.viewpager.widget.ViewPager
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import eu.kanade.tachiyomi.ui.reader.model.ChapterTransition
import eu.kanade.tachiyomi.ui.reader.model.InsertPage
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.tachiyomi.ui.reader.model.ViewerChapters
import eu.kanade.tachiyomi.ui.reader.setting.GeneralSettings
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.ui.reader.viewer.LocalPageColorFilter
import eu.kanade.tachiyomi.ui.reader.viewer.PagedSettings
import eu.kanade.tachiyomi.ui.reader.viewer.ReaderPageImageView.ZoomStartPosition
import eu.kanade.tachiyomi.ui.reader.viewer.Viewer
import eu.kanade.tachiyomi.ui.reader.viewer.bubble.BubbleEditTool
import eu.kanade.tachiyomi.ui.reader.viewer.bubble.BubbleUiState
import eu.kanade.tachiyomi.ui.reader.viewer.collectChanges
import eu.kanade.tachiyomi.ui.reader.viewer.mouseWheelInput
import eu.kanade.tachiyomi.ui.reader.viewer.position
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import mihon.app.di.appGraph
import tachiyomi.core.common.util.system.logcat
import kotlin.math.min

/**
 * Implementation of a [Viewer] to display pages with a [ViewPager].
 */
@Suppress("LeakingThis")
abstract class PagerViewer(val activity: ReaderActivity) : Viewer {

    val graph by lazy { activity.appGraph }
    val downloadManager by lazy { graph.downloadManager }

    private val scope = MainScope()

    /**
     * View pager used by this viewer. It's abstract to implement L2R, R2L and vertical pagers on
     * top of this class.
     */
    val pager = createPager()

    private val settingsViewModel = activity.settingsViewModel

    /**
     * Settings every paged viewer uses, like scale mode on images or tap zones.
     */
    val paged: PagedSettings
        get() = settingsViewModel.paged.value

    /**
     * Settings only the pager viewers use, like splitting double pages.
     */
    val simplePaged: SimplePagedSettings
        get() = settingsViewModel.simplePaged.value

    /**
     * Settings shared by every viewer, like allow taps or page transitions.
     */
    val general: GeneralSettings
        get() = settingsViewModel.general.value

    val imageZoomType: ZoomStartPosition
        get() = paged.page.zoomStart.position(
            auto = when (this) {
                is L2RPagerViewer -> ZoomStartPosition.LEFT
                is R2LPagerViewer -> ZoomStartPosition.RIGHT
                else -> ZoomStartPosition.CENTER
            },
        )

    private val pagerItems = PagerItems(isReversed = this is R2LPagerViewer)

    /**
     * Adapter of the pager.
     */
    private val adapter = PagerViewerAdapter(this, pagerItems)

    var lastPageForward = true
        private set

    /** True while the user has manually hidden the bubble magnifier (via 3-tap or menu button). */
    var isBubbleMagnifierPaused = false

    private val _bubbleUiState = MutableStateFlow(BubbleUiState())
    val bubbleUiState: StateFlow<BubbleUiState> = _bubbleUiState.asStateFlow()

    private val tracker = PagerPageTracker(activity, pagerItems, ::setChaptersInternal) { page, forward ->
        lastPageForward = forward
        val holder = getPageHolder(page)
        holder?.onPageSelected(forward)
        refreshBubbleUiState(holder)
    }

    private val pagerListener = object : ViewPager.SimpleOnPageChangeListener() {
        override fun onPageSelected(position: Int) {
            if (!activity.isScrollingThroughPages) {
                activity.hideMenu()
            }
            pager.children.filterIsInstance<PagerPageHolder>().forEach { it.hideBubble() }
            tracker.onPageChange(position)
            refreshBubbleUiState(currentHolder())
        }

        override fun onPageScrollStateChanged(state: Int) {
            tracker.isIdle = state == ViewPager.SCROLL_STATE_IDLE
        }
    }

    init {
        pager.isVisible = false // Don't layout the pager yet
        pager.layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        pager.isFocusable = false
        pager.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        pager.offscreenPageLimit = 1
        pager.id = R.id.reader_pager
        pager.isReversed = this is R2LPagerViewer
        pager.pageCurlEnabled = general.usePageTransitions && settingsViewModel.preferences.pageCurl.get()
        pager.adapter = adapter
        pager.addOnPageChangeListener(pagerListener)
        pager.tapListener = { event ->
            val holder = currentHolder()
            val selectedByTap = holder != null && bubbleReading && (bubbleShowNumbers || bubbleTapToZoom) &&
                holder.selectBubbleAt(
                    viewX = event.x + pager.scrollX - holder.left,
                    viewY = event.y + pager.scrollY - holder.top,
                    zoom = bubbleZoom,
                    fitShape = bubbleFitShape,
                )
            if (!selectedByTap) {
                val viewPosition = IntArray(2)
                pager.getLocationOnScreen(viewPosition)
                val viewPositionRelativeToWindow = IntArray(2)
                pager.getLocationInWindow(viewPositionRelativeToWindow)
                val pos = Offset(
                    (event.rawX - viewPosition[0] + viewPositionRelativeToWindow[0]) / pager.width,
                    (event.rawY - viewPosition[1] + viewPositionRelativeToWindow[1]) / pager.height,
                )
                activity.onViewerTap(pos)
            }
        }
        pager.doubleTapListener = { ev ->
            val holder = currentHolder()
            if (holder != null) {
                holder.doubleTapZoom(
                    x = ev.x + pager.scrollX - holder.left,
                    y = ev.y + pager.scrollY - holder.top,
                )
            }
        }
        pager.tripleTapListener = { toggleBubble() }
        pager.consumeDeferredDoubleTap = { currentHolder()?.consumeDeferredDoubleTap() == true }
        pager.longTapListener = f@{
            if (activity.viewModel.state.value.menuVisible || general.longTapEnabled) {
                val item = adapter.items.getOrNull(pager.currentItem)
                if (item is ReaderPage) {
                    activity.onPageLongTap(item)
                    return@f true
                }
            }
            false
        }

        settingsViewModel.general.collectChanges(scope) { old, new ->
            pager.pageCurlEnabled = new.usePageTransitions && settingsViewModel.preferences.pageCurl.get()
            if (old != null && old.theme != new.theme) {
                refreshAdapter()
            }
        }
        settingsViewModel.preferences.pageCurl.changes()
            .drop(1)
            .onEach { enabled ->
                pager.pageCurlEnabled = general.usePageTransitions && enabled
            }
            .launchIn(scope)
        settingsViewModel.simplePaged.collectChanges(scope) { old, new ->
            if (old != null) {
                refreshAdapter()
            }
            if (old?.dualPageSplit != new.dualPageSplit && !new.dualPageSplit) {
                cleanupPageSplit()
            }
        }
        settingsViewModel.paged.collectChanges(scope) { old, new ->
            if (old != null && old.page != new.page) {
                refreshAdapter()
            }
        }
        settingsViewModel.preferences.bubbleShowNumbers.changes()
            .drop(1)
            .onEach { show ->
                pager.children.filterIsInstance<PagerPageHolder>().forEach { it.showBubbleNumbers = show }
            }
            .launchIn(scope)
        settingsViewModel.preferences.bubbleTapToZoom.changes()
            .drop(1)
            .onEach { enabled ->
                pager.children.filterIsInstance<PagerPageHolder>().forEach { it.tapBubbleToZoom = enabled }
            }
            .launchIn(scope)
        settingsViewModel.preferences.bubbleReading.changes()
            .drop(1)
            .onEach {
                refreshAdapter()
                refreshBubbleUiState(currentHolder())
            }
            .launchIn(scope)
        settingsViewModel.preferences.bubbleReadingDirection.changes()
            .drop(1)
            .onEach { direction ->
                val rightToLeft = direction == ReaderPreferences.BubbleReadingDirection.MANGA
                pager.children.filterIsInstance<PagerPageHolder>().forEach {
                    it.updateBubbleRightToLeft(rightToLeft, bubbleZoom, bubbleFitShape)
                }
            }
            .launchIn(scope)
        settingsViewModel.preferences.readerThematicBackground.changes()
            .drop(1)
            .onEach { enabled ->
                if (enabled) {
                    pager.children.filterIsInstance<PagerPageHolder>().forEach {
                        it.pageBackground = null
                        it.background = null
                    }
                } else if (general.automaticBackground) {
                    refreshAdapter()
                }
            }
            .launchIn(scope)
    }

    override fun destroy() {
        super.destroy()
        scope.cancel()
    }

    /**
     * Creates a new ViewPager.
     */
    abstract fun createPager(): Pager

    /** The page images' colours, for holders made later - see [LocalPageColorFilter]. */
    var pageColorFilter: ColorFilter? = null
        private set

    @Composable
    override fun Content(modifier: Modifier) {
        val filter = LocalPageColorFilter.current
        val pageFilter = remember(filter) { filter?.asAndroidColorFilter() }
        SideEffect {
            pageColorFilter = pageFilter
            // The pager keeps every page it holds as a child.
            pager.children.filterIsInstance<PagerPageHolder>().forEach { it.pageColorFilter = pageFilter }
        }
        AndroidView(
            factory = { context -> DisallowInterceptBarrier(context).apply { addView(pager) } },
            modifier = modifier.mouseWheelInput(this),
        )
    }

    override fun zoomBy(factor: Float, focus: Offset) {
        val holder = (tracker.currentPage as? ReaderPage)?.let(::getPageHolder) ?: return
        holder.zoomBy(
            factor = factor,
            x = focus.x + pager.scrollX - holder.left,
            y = focus.y + pager.scrollY - holder.top,
        )
    }

    /**
     * Returns the PagerPageHolder for the provided page
     */
    private fun getPageHolder(page: ReaderPage): PagerPageHolder? =
        pager.children
            .filterIsInstance(PagerPageHolder::class.java)
            .firstOrNull { it.item == page }

    /**
     * Tells this viewer to set the given [chapters] as active. If the pager is currently idle,
     * it sets the chapters immediately, otherwise they are saved and set when it becomes idle.
     */
    override fun setChapters(chapters: ViewerChapters) {
        tracker.setChapters(chapters)
    }

    /**
     * Sets the active [chapters] on this pager.
     */
    private fun setChaptersInternal(chapters: ViewerChapters) {
        // Remove listener so the change in item doesn't trigger it
        pager.removeOnPageChangeListener(pagerListener)

        val forceTransition = general.alwaysShowChapterTransition ||
            adapter.items.getOrNull(pager.currentItem) is ChapterTransition
        adapter.setChapters(chapters, forceTransition)

        // Layout the pager once a chapter is being set
        if (pager.isGone) {
            logcat { "Pager first layout" }
            val pages = chapters.currChapter.pages ?: return
            moveToPage(pages[min(chapters.currChapter.requestedPage, pages.lastIndex)])
            pager.isVisible = true
        }

        pager.addOnPageChangeListener(pagerListener)
        // Manually call onPageChange to update the UI
        tracker.onPageChange(pager.currentItem)
    }

    /**
     * Tells this viewer to move to the given [page].
     */
    override fun moveToPage(page: ReaderPage) {
        val position = adapter.items.indexOf(page)
        if (position != -1) {
            val currentPosition = pager.currentItem
            val isScrubbing = activity.isScrollingThroughPages
            pager.suppressPageCurl = isScrubbing || kotlin.math.abs(position - currentPosition) > 1
            pager.setCurrentItem(position, !isScrubbing && general.usePageTransitions)
            if (isScrubbing) {
                pager.suppressPageCurl = false
            }
            // manually call onPageChange since ViewPager listener is not triggered in this case
            if (currentPosition == position) {
                tracker.onPageChange(position)
            }
        } else {
            logcat { "Page $page not found in adapter" }
        }
    }

    /**
     * Whether pages run right to left, so moving forward goes left.
     */
    protected open val isReversed = false

    override fun moveForward() {
        if (moveBubble(1)) return
        if (isReversed) moveLeft() else moveRight()
    }

    override fun moveBackward() {
        if (moveBubble(-1)) return
        if (isReversed) moveRight() else moveLeft()
    }

    /** Jumps directly to the next page, skipping remaining bubbles on the current page. */
    fun moveToNextPage() {
        if (isReversed) moveLeft() else moveRight()
    }

    /** Jumps directly to the previous page, skipping remaining bubbles on the current page. */
    fun moveToPreviousPage() {
        if (isReversed) moveRight() else moveLeft()
    }

    /** Whether the thematic Manga/HQ background is shown behind the page margins. */
    val thematicBackground: Boolean
        get() = settingsViewModel.preferences.readerThematicBackground.get()

    /** Whether pages are read bubble by bubble, which a holder made later needs to know. */
    val bubbleReading: Boolean
        get() = settingsViewModel.preferences.bubbleReading.get()

    /** Whether speech bubbles are ordered right-to-left (Manga) instead of left-to-right (Comic/HQ). */
    val bubbleRightToLeft: Boolean
        get() = settingsViewModel.preferences.bubbleReadingDirection.get() ==
            ReaderPreferences.BubbleReadingDirection.MANGA

    /**
     * Magnifies the bubble [step] places on the current page, if bubble reading is on. False when there is none
     * that way, so the move goes on to the next page.
     */
    private fun moveBubble(step: Int): Boolean {
        if (!bubbleReading) return false
        val holder = currentHolder() ?: return false
        return holder.moveBubble(step, bubbleZoom, bubbleFitShape)
    }

    /** Hides the magnified bubble, to see the page under it, or shows it again. */
    fun toggleBubble() {
        if (!bubbleReading) return
        val handled = currentHolder()?.toggleBubble(bubbleZoom, bubbleFitShape) == true
        if (!handled) {
            isBubbleMagnifierPaused = !isBubbleMagnifierPaused
        }
    }

    /** Jumps directly to bubble [index] (0-based) on the current page. */
    fun selectBubble(index: Int) {
        if (!bubbleReading) return
        val _ = currentHolder()?.selectBubble(index, bubbleZoom, bubbleFitShape)
    }

    fun toggleShowBubbleNumbers() {
        val pref = settingsViewModel.preferences.bubbleShowNumbers
        pref.set(!pref.get())
    }

    /** Adjusts bubble zoom in real time by [deltaPercent] (e.g. -50 or +50 for 0.5x steps) within 1.5x..4.0x. */
    fun adjustBubbleZoom(deltaPercent: Int) {
        val pref = settingsViewModel.preferences.bubbleZoom
        val current = pref.get()
        val updated = (current + deltaPercent).coerceIn(150, 400)
        if (updated == current) return
        pref.set(updated)
        currentHolder()?.refreshMagnifierZoom(updated / 100f, bubbleFitShape)
    }

    fun startBubbleEditing() {
        if (!bubbleReading) return
        val _ = currentHolder()?.startBubbleEditing()
    }

    fun setBubbleEditTool(tool: BubbleEditTool) {
        currentHolder()?.setBubbleEditTool(tool)
    }

    fun undoBubbleEdit() {
        currentHolder()?.undoBubbleEdit()
    }

    fun resetBubblesToAuto() {
        currentHolder()?.resetBubblesToAuto()
    }

    fun saveBubbleEdits() {
        currentHolder()?.saveBubbleEdits(bubbleZoom, bubbleFitShape)
    }

    fun cancelBubbleEditing() {
        currentHolder()?.cancelBubbleEditing(bubbleZoom, bubbleFitShape)
    }

    fun onHolderBubbleStateChanged(holder: PagerPageHolder) {
        if (holder == currentHolder()) {
            refreshBubbleUiState(holder)
        }
    }

    private fun refreshBubbleUiState(holder: PagerPageHolder?) {
        val state = if (bubbleReading && holder != null) holder.bubbleUiState() else BubbleUiState()
        _bubbleUiState.value = state
        pager.setGestureDetectorEnabled(!state.isEditing)
    }

    val bubbleZoom: Float
        get() = settingsViewModel.preferences.bubbleZoom.get() / 100f

    val bubbleFitShape: Boolean
        get() = settingsViewModel.preferences.bubbleFitShape.get()

    val bubbleShowNumbers: Boolean
        get() = settingsViewModel.preferences.bubbleShowNumbers.get()

    val bubbleTapToZoom: Boolean
        get() = settingsViewModel.preferences.bubbleTapToZoom.get()

    fun isCurrentPage(page: ReaderPage): Boolean = tracker.currentPage == page

    private fun currentHolder() = (tracker.currentPage as? ReaderPage)?.let(::getPageHolder)

    /**
     * Moves to the page at the right.
     */
    private fun moveRight() {
        if (pager.currentItem != adapter.count - 1) {
            val holder = (tracker.currentPage as? ReaderPage)?.let(::getPageHolder)
            if (holder != null && paged.navigateToPan && holder.canPanRight()) {
                holder.panRight()
            } else {
                holder?.hideBubble()
                pager.suppressPageCurl = false
                pager.setCurrentItem(pager.currentItem + 1, general.usePageTransitions)
            }
        }
    }

    /**
     * Moves to the page at the left.
     */
    private fun moveLeft() {
        if (pager.currentItem != 0) {
            val holder = (tracker.currentPage as? ReaderPage)?.let(::getPageHolder)
            if (holder != null && paged.navigateToPan && holder.canPanLeft()) {
                holder.panLeft()
            } else {
                holder?.hideBubble()
                pager.suppressPageCurl = false
                pager.setCurrentItem(pager.currentItem - 1, general.usePageTransitions)
            }
        }
    }

    /**
     * Resets the adapter in order to recreate all the views. Used when a image configuration is
     * changed.
     */
    private fun refreshAdapter() {
        val currentItem = pager.currentItem
        adapter.refresh()
        pager.adapter = adapter
        pager.setCurrentItem(currentItem, false)
    }

    fun onPageSplit(currentPage: ReaderPage, newPage: InsertPage) {
        activity.runOnUiThread {
            // Need to insert on UI thread else images will go blank
            adapter.onPageSplit(currentPage, newPage)
        }
    }

    private fun cleanupPageSplit() {
        adapter.cleanupPageSplit()
    }
}

/**
 * Keeps [requestDisallowInterceptTouchEvent] from reaching Compose. Its interop filter cancels the
 * gesture when a child re-allows intercepting mid-drag, which stops a zoomed page from handing the
 * drag to the pager at its edge.
 */
private class DisallowInterceptBarrier(context: Context) : FrameLayout(context) {
    override fun requestDisallowInterceptTouchEvent(disallowIntercept: Boolean) = Unit
}
