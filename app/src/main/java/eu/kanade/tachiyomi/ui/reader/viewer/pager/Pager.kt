package eu.kanade.tachiyomi.ui.reader.viewer.pager

import android.content.Context
import android.graphics.Canvas
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import android.widget.Scroller
import androidx.viewpager.widget.DirectionalViewPager
import androidx.viewpager.widget.ViewPager
import eu.kanade.tachiyomi.ui.reader.viewer.GestureDetectorWithLongTap
import eu.kanade.tachiyomi.ui.reader.viewer.ReaderPageImageView
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Pager implementation that listens for tap and long tap and allows temporarily disabling touch
 * events in order to work with child views that need to disable touch events on this parent. The
 * pager can also be declared to be vertical by creating it with [isHorizontal] to false.
 */
open class Pager(
    context: Context,
    isHorizontal: Boolean = true,
) : DirectionalViewPager(context, isHorizontal) {

    /**
     * Tap listener function to execute when a tap is detected.
     */
    var tapListener: ((MotionEvent) -> Unit)? = null

    /**
     * Confirmed double tap listener, invoked when the page view deferred its own double-tap zoom
     * to distinguish a double tap from a triple tap and no third tap followed.
     */
    var doubleTapListener: ((MotionEvent) -> Unit)? = null

    /**
     * Triple tap listener function to execute when three quick taps are detected.
     */
    var tripleTapListener: ((MotionEvent) -> Unit)? = null

    /**
     * Returns whether the active page deferred its built-in double-tap zoom for the current tap.
     */
    var consumeDeferredDoubleTap: () -> Boolean = { false }

    /**
     * Long tap listener function to execute when a long tap is detected.
     */
    var longTapListener: ((MotionEvent) -> Boolean)? = null

    /**
     * Enables the realistic curled-paper page-turn effect on horizontal transitions.
     */
    var pageCurlEnabled: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    /**
     * True for Right-to-Left (Manga) reading direction where pages turn from left to right.
     */
    var isReversed: Boolean = false

    /**
     * Temporarily suppresses page-curl rendering during fast page-slider scrubbing.
     */
    var suppressPageCurl: Boolean = false

    private val pageCurlRenderer = PageCurlRenderer(resources.displayMetrics.density)
    private val topCurlRect = RectF()
    private val bottomCurlRect = RectF()
    private var lastTouchY: Float = -1f
    private var curlFromUserDrag: Boolean = false

    init {
        installPageCurlScroller()
        addOnPageChangeListener(
            object : ViewPager.SimpleOnPageChangeListener() {
                override fun onPageScrollStateChanged(state: Int) {
                    when (state) {
                        ViewPager.SCROLL_STATE_DRAGGING -> curlFromUserDrag = true
                        ViewPager.SCROLL_STATE_IDLE -> {
                            curlFromUserDrag = false
                            suppressPageCurl = false
                        }
                    }
                }
            },
        )
    }

    private fun installPageCurlScroller() {
        runCatching {
            val field = DirectionalViewPager::class.java.getDeclaredField("mScroller")
            field.isAccessible = true
            field.set(this, PageCurlScroller(context))
        }
    }

    private inner class PageCurlScroller(context: Context) : Scroller(context, DecelerateInterpolator(1.35f)) {
        override fun startScroll(startX: Int, startY: Int, dx: Int, dy: Int, duration: Int) {
            val targetDuration = if (pageCurlEnabled && isHorizontal() && !suppressPageCurl) {
                val fraction = if (width > 0) (abs(dx).toFloat() / width).coerceIn(0.25f, 1f) else 1f
                (380f * fraction).toInt().coerceIn(160, 420)
            } else {
                duration
            }
            super.startScroll(startX, startY, dx, dy, targetDuration)
        }

        override fun startScroll(startX: Int, startY: Int, dx: Int, dy: Int) {
            startScroll(startX, startY, dx, dy, 250)
        }
    }

    private val tapHandler = Handler(Looper.getMainLooper())
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val doubleTapSlop = ViewConfiguration.get(context).scaledDoubleTapSlop
    private val multiTapTimeout = ViewConfiguration.getDoubleTapTimeout().toLong()

    private var tapCount = 0
    private var lastTapUpTime = 0L
    private var anchorX = 0f
    private var anchorY = 0f
    private var downX = 0f
    private var downY = 0f
    private var tapInvalidated = false
    private var suppressedSingleTapDownTime = Long.MIN_VALUE

    private var pendingDoubleTapEvent: MotionEvent? = null
    private val pendingDoubleTapRunnable = Runnable {
        val ev = pendingDoubleTapEvent ?: return@Runnable
        pendingDoubleTapEvent = null
        tapCount = 0
        try {
            doubleTapListener?.invoke(ev)
        } finally {
            ev.recycle()
        }
    }

    /**
     * Gesture listener that implements tap and long tap events.
     */
    private val gestureListener = object : GestureDetectorWithLongTap.Listener() {
        override fun onSingleTapConfirmed(ev: MotionEvent): Boolean {
            if (ev.downTime <= suppressedSingleTapDownTime) {
                return true
            }
            tapListener?.invoke(ev)
            return true
        }

        override fun onLongTapConfirmed(ev: MotionEvent) {
            val listener = longTapListener
            if (listener != null && listener.invoke(ev)) {
                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            }
        }
    }

    /**
     * Gesture detector which handles motion events.
     */
    private val gestureDetector = GestureDetectorWithLongTap(context, gestureListener)

    /**
     * Whether the gesture detector is currently enabled.
     */
    private var isGestureDetectorEnabled = true

    /**
     * Dispatches a touch event.
     */
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> lastTouchY = ev.y
            MotionEvent.ACTION_MOVE -> if (ev.pointerCount == 1) {
                lastTouchY = if (lastTouchY < 0f) ev.y else (lastTouchY * 0.7f + ev.y * 0.3f)
            }
        }
        val handled = super.dispatchTouchEvent(ev)
        if (isGestureDetectorEnabled) {
            trackMultiTap(ev)
            gestureDetector.onTouchEvent(ev)
        }
        return handled
    }

    override fun dispatchDraw(canvas: Canvas) {
        if (!pageCurlEnabled || !isHorizontal() || suppressPageCurl || width <= 0 || height <= 0) {
            super.dispatchDraw(canvas)
            return
        }

        val w = width
        val sx = scrollX
        var leftChild: View? = null
        var rightChild: View? = null
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child.visibility == View.GONE) continue
            if (child.left < sx && child.right > sx) {
                leftChild = child
            } else if (child.left > sx && child.left < sx + w) {
                rightChild = child
            }
        }

        if (leftChild == null || rightChild == null) {
            super.dispatchDraw(canvas)
            return
        }

        val offset = ((sx - leftChild.left).toFloat() / w).coerceIn(0f, 1f)
        if (offset <= 0.001f || offset >= 0.999f) {
            super.dispatchDraw(canvas)
            return
        }

        val topChild = if (isReversed) rightChild else leftChild
        val bottomChild = if (isReversed) leftChild else rightChild
        val curlFromRight = !isReversed
        val progress = if (isReversed) 1f - offset else offset

        val topHasRect = (topChild as? ReaderPageImageView)?.getPageDisplayRect(topCurlRect) == true
        if (!topHasRect) {
            topCurlRect.set(0f, 0f, width.toFloat(), height.toFloat())
        }
        val bottomHasRect = (bottomChild as? ReaderPageImageView)?.getPageDisplayRect(bottomCurlRect) == true
        if (!bottomHasRect) {
            bottomCurlRect.set(0f, 0f, width.toFloat(), height.toFloat())
        }

        val touchY = if (curlFromUserDrag && lastTouchY >= 0f) {
            lastTouchY
        } else {
            topCurlRect.top + topCurlRect.height() * 0.74f
        }

        val drawTime = drawingTime
        pageCurlRenderer.draw(
            canvas = canvas,
            viewportWidth = width,
            viewportHeight = height,
            scrollX = scrollX,
            scrollY = scrollY,
            topChild = topChild,
            bottomChild = bottomChild,
            topPageRect = topCurlRect,
            bottomPageRect = bottomCurlRect,
            progress = progress,
            curlFromRight = curlFromRight,
            touchY = touchY,
            drawChildAt = { c, child -> drawChild(c, child, drawTime) },
        )
    }

    private fun trackMultiTap(ev: MotionEvent) {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                cancelPendingDoubleTap()
                downX = ev.x
                downY = ev.y
                tapInvalidated = false

                val withinWindow = tapCount > 0 &&
                    ev.eventTime - lastTapUpTime <= multiTapTimeout &&
                    hypot((ev.x - anchorX).toDouble(), (ev.y - anchorY).toDouble()) <= doubleTapSlop
                if (!withinWindow) {
                    tapCount = 0
                    anchorX = ev.x
                    anchorY = ev.y
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (!tapInvalidated &&
                    hypot((ev.x - downX).toDouble(), (ev.y - downY).toDouble()) > touchSlop
                ) {
                    tapInvalidated = true
                    tapCount = 0
                    cancelPendingDoubleTap()
                }
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> {
                tapInvalidated = true
                tapCount = 0
                cancelPendingDoubleTap()
            }
            MotionEvent.ACTION_UP -> {
                if (tapInvalidated) return
                tapCount++
                lastTapUpTime = ev.eventTime
                when (tapCount) {
                    2 -> {
                        if (consumeDeferredDoubleTap()) {
                            schedulePendingDoubleTap(ev)
                        }
                    }
                    3 -> {
                        cancelPendingDoubleTap()
                        val _ = consumeDeferredDoubleTap()
                        tapCount = 0
                        lastTapUpTime = 0L
                        suppressedSingleTapDownTime = ev.downTime
                        tripleTapListener?.invoke(ev)
                    }
                }
            }
        }
    }

    private fun schedulePendingDoubleTap(ev: MotionEvent) {
        cancelPendingDoubleTap()
        pendingDoubleTapEvent = MotionEvent.obtain(ev)
        tapHandler.postDelayed(pendingDoubleTapRunnable, multiTapTimeout)
    }

    private fun cancelPendingDoubleTap() {
        tapHandler.removeCallbacks(pendingDoubleTapRunnable)
        pendingDoubleTapEvent?.recycle()
        pendingDoubleTapEvent = null
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        cancelPendingDoubleTap()
    }

    /**
     * Whether the given [ev] should be intercepted. Only used to prevent crashes when child
     * views manipulate [requestDisallowInterceptTouchEvent].
     */
    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        return try {
            super.onInterceptTouchEvent(ev)
        } catch (e: IllegalArgumentException) {
            false
        }
    }

    /**
     * Handles a touch event. Only used to prevent crashes when child views manipulate
     * [requestDisallowInterceptTouchEvent].
     */
    override fun onTouchEvent(ev: MotionEvent): Boolean {
        return try {
            super.onTouchEvent(ev)
        } catch (e: NullPointerException) {
            false
        } catch (e: IndexOutOfBoundsException) {
            false
        } catch (e: IllegalArgumentException) {
            false
        }
    }

    /**
     * Executes the given key event when this pager has focus. Just do nothing because the reader
     * already dispatches key events to the viewer and has more control than this method.
     */
    override fun executeKeyEvent(event: KeyEvent): Boolean {
        // Disable viewpager's default key event handling
        return false
    }

    /**
     * Enables or disables the gesture detector.
     */
    fun setGestureDetectorEnabled(enabled: Boolean) {
        isGestureDetectorEnabled = enabled
    }
}
