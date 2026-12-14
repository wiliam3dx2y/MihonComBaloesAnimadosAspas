package eu.kanade.tachiyomi.ui.reader.viewer.pager

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ViewConfiguration
import androidx.viewpager.widget.DirectionalViewPager
import eu.kanade.tachiyomi.ui.reader.viewer.GestureDetectorWithLongTap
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
        val handled = super.dispatchTouchEvent(ev)
        if (isGestureDetectorEnabled) {
            trackMultiTap(ev)
            gestureDetector.onTouchEvent(ev)
        }
        return handled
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
