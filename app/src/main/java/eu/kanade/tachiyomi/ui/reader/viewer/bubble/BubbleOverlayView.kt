package eu.kanade.tachiyomi.ui.reader.viewer.bubble

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import com.davemorrissey.labs.subscaleview.SubsamplingScaleImageView
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Draws numbered bounding boxes over detected speech bubbles (matching the visual layout of green boxes with
 * numbered badges) and handles direct touch interactions when bubble editing mode is active.
 */
class BubbleOverlayView(context: Context) : View(context) {

    private val density = resources.displayMetrics.density
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    private var pageView: SubsamplingScaleImageView? = null
    private var boxes: List<BubbleBox> = emptyList()
    private var selectedIndex: Int = -1
    private var isEditing: Boolean = false
    private var editTool: BubbleEditTool = BubbleEditTool.REORDER
    private var reorderSelection: List<Int> = emptyList()

    /** Called when a bubble is tapped in REORDER or DELETE edit mode. */
    var onEditTapBubble: ((Int) -> Unit)? = null

    /** Called when a new bubble rectangle is drawn in ADD edit mode (in image source coordinates). */
    var onEditAddBubble: ((BubbleBox) -> Unit)? = null

    private val boxRect = RectF()
    private val badgeRect = RectF()

    private var dragActive = false
    private var dragStartX = 0f
    private var dragStartY = 0f
    private var dragCurrentX = 0f
    private var dragCurrentY = 0f

    private var tapDownX = 0f
    private var tapDownY = 0f
    private var tapMoved = false

    private val normalStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.parseColor("#16A34A")
        strokeWidth = 2f * density
    }

    private val selectedStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.parseColor("#2563EB")
        strokeWidth = 3f * density
    }

    private val selectedFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(38, 37, 99, 235)
    }

    private val deleteStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.parseColor("#DC2626")
        strokeWidth = 2.5f * density
    }

    private val deleteFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(36, 220, 38, 38)
    }

    private val unpickedEditFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(20, 22, 163, 74)
    }

    private val dragStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.parseColor("#F59E0B")
        strokeWidth = 2.5f * density
        pathEffect = DashPathEffect(floatArrayOf(8f * density, 5f * density), 0f)
    }

    private val dragFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(46, 245, 158, 11)
    }

    private val normalBadgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#16A34A")
    }

    private val selectedBadgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#2563EB")
    }

    private val deleteBadgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#DC2626")
    }

    private val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 13f * density
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }

    init {
        visibility = INVISIBLE
    }

    fun update(
        pageView: SubsamplingScaleImageView?,
        boxes: List<BubbleBox>,
        selectedIndex: Int,
        visible: Boolean,
        isEditing: Boolean,
        editTool: BubbleEditTool,
        reorderSelection: List<Int>,
    ) {
        this.pageView = pageView
        this.boxes = boxes
        this.selectedIndex = selectedIndex
        this.isEditing = isEditing
        this.editTool = editTool
        this.reorderSelection = reorderSelection
        if (!isEditing || editTool != BubbleEditTool.ADD) {
            dragActive = false
        }
        visibility = if (visible) VISIBLE else INVISIBLE
        if (visible) {
            invalidate()
        }
    }

    fun refresh() {
        if (visibility == VISIBLE) {
            invalidate()
        }
    }

    /**
     * Finds the index of the bubble hit at [viewX], [viewY] (in this view's coordinates), optionally checking number
     * badges first when [includeBadges] is true and preferring the smallest overlapping box. Returns -1 if no bubble
     * was hit.
     */
    fun findBubbleAt(viewX: Float, viewY: Float, includeBadges: Boolean = true): Int {
        val view = pageView ?: return -1
        if (!view.isReady || boxes.isEmpty()) return -1

        if (includeBadges) {
            val badgePadding = 6f * density
            // Check number badges first so tapping a badge is always reliable even on tiny or overlapping boxes
            for (i in boxes.indices) {
                if (!computeBoxRect(view, boxes[i], boxRect)) continue
                computeBadgeRect(boxRect, labelFor(i), badgeRect)
                if (
                    viewX >= badgeRect.left - badgePadding &&
                    viewX <= badgeRect.right + badgePadding &&
                    viewY >= badgeRect.top - badgePadding &&
                    viewY <= badgeRect.bottom + badgePadding
                ) {
                    return i
                }
            }
        }

        // First try an exact hit inside a box, preferring the smallest overlapping box
        var bestIndex = -1
        var bestArea = Float.MAX_VALUE
        for (i in boxes.indices) {
            if (!computeBoxRect(view, boxes[i], boxRect)) continue
            if (boxRect.contains(viewX, viewY)) {
                val area = boxRect.width() * boxRect.height()
                if (area < bestArea) {
                    bestArea = area
                    bestIndex = i
                }
            }
        }
        if (bestIndex >= 0) return bestIndex

        // Fallback with a small touch margin for tiny bubbles
        val boxPadding = 4f * density
        for (i in boxes.indices) {
            if (!computeBoxRect(view, boxes[i], boxRect)) continue
            if (
                viewX >= boxRect.left - boxPadding &&
                viewX <= boxRect.right + boxPadding &&
                viewY >= boxRect.top - boxPadding &&
                viewY <= boxRect.bottom + boxPadding
            ) {
                val area = boxRect.width() * boxRect.height()
                if (area < bestArea) {
                    bestArea = area
                    bestIndex = i
                }
            }
        }
        return bestIndex
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEditing || visibility != VISIBLE) return false

        if (editTool == BubbleEditTool.ADD) {
            return handleAddTouch(event)
        }
        return handleTapEditTouch(event)
    }

    private fun handleTapEditTouch(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                tapDownX = event.x
                tapDownY = event.y
                tapMoved = false
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (hypot((event.x - tapDownX).toDouble(), (event.y - tapDownY).toDouble()) > touchSlop) {
                    tapMoved = true
                }
                return true
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                tapMoved = true
                return true
            }
            MotionEvent.ACTION_UP -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                if (!tapMoved) {
                    val hit = findBubbleAt(event.x, event.y)
                    if (hit >= 0) {
                        onEditTapBubble?.invoke(hit)
                    }
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                tapMoved = true
                return true
            }
        }
        return true
    }

    private fun handleAddTouch(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                dragActive = true
                dragStartX = event.x
                dragStartY = event.y
                dragCurrentX = event.x
                dragCurrentY = event.y
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (dragActive) {
                    dragCurrentX = event.x.coerceIn(0f, width.toFloat())
                    dragCurrentY = event.y.coerceIn(0f, height.toFloat())
                    invalidate()
                }
                return true
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                dragActive = false
                invalidate()
                return true
            }
            MotionEvent.ACTION_UP -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                if (dragActive) {
                    dragActive = false
                    val left = min(dragStartX, dragCurrentX)
                    val top = min(dragStartY, dragCurrentY)
                    val right = max(dragStartX, dragCurrentX)
                    val bottom = max(dragStartY, dragCurrentY)
                    val minSide = MIN_NEW_BOX_DP * density
                    if (right - left >= minSide && bottom - top >= minSide) {
                        val view = pageView
                        if (view != null && view.isReady) {
                            val srcTL = view.viewToSourceCoord(left, top)
                            val srcBR = view.viewToSourceCoord(right, bottom)
                            if (srcTL != null && srcBR != null) {
                                val sW = view.sWidth.toFloat()
                                val sH = view.sHeight.toFloat()
                                val box = BubbleBox(
                                    left = min(srcTL.x, srcBR.x).coerceIn(0f, sW),
                                    top = min(srcTL.y, srcBR.y).coerceIn(0f, sH),
                                    right = max(srcTL.x, srcBR.x).coerceIn(0f, sW),
                                    bottom = max(srcTL.y, srcBR.y).coerceIn(0f, sH),
                                )
                                if (box.width > 4f && box.height > 4f) {
                                    onEditAddBubble?.invoke(box)
                                }
                            }
                        }
                    }
                    invalidate()
                }
                return true
            }
        }
        return true
    }

    override fun onDraw(canvas: Canvas) {
        val view = pageView ?: return
        if (!view.isReady) return

        val badgeRadius = 4f * density

        for (i in boxes.indices) {
            if (!computeBoxRect(view, boxes[i], boxRect)) continue

            val reorderPos = if (isEditing && editTool == BubbleEditTool.REORDER) {
                reorderSelection.indexOf(i)
            } else {
                -1
            }

            val fillPaint: Paint?
            val strokePaint: Paint
            val badgePaint: Paint

            when {
                isEditing && editTool == BubbleEditTool.DELETE -> {
                    fillPaint = deleteFillPaint
                    strokePaint = deleteStrokePaint
                    badgePaint = deleteBadgePaint
                }
                isEditing && editTool == BubbleEditTool.REORDER && reorderPos >= 0 -> {
                    fillPaint = selectedFillPaint
                    strokePaint = selectedStrokePaint
                    badgePaint = selectedBadgePaint
                }
                isEditing && editTool == BubbleEditTool.REORDER -> {
                    fillPaint = unpickedEditFillPaint
                    strokePaint = normalStrokePaint
                    badgePaint = normalBadgePaint
                }
                !isEditing && i == selectedIndex -> {
                    fillPaint = selectedFillPaint
                    strokePaint = selectedStrokePaint
                    badgePaint = selectedBadgePaint
                }
                else -> {
                    fillPaint = null
                    strokePaint = normalStrokePaint
                    badgePaint = normalBadgePaint
                }
            }

            if (fillPaint != null) {
                canvas.drawRect(boxRect, fillPaint)
            }
            canvas.drawRect(boxRect, strokePaint)

            val label = labelFor(i)
            computeBadgeRect(boxRect, label, badgeRect)
            canvas.drawRoundRect(badgeRect, badgeRadius, badgeRadius, badgePaint)

            val fm = badgeTextPaint.fontMetrics
            val textY = badgeRect.centerY() - (fm.ascent + fm.descent) / 2f
            canvas.drawText(label, badgeRect.centerX(), textY, badgeTextPaint)
        }

        if (dragActive) {
            val left = min(dragStartX, dragCurrentX)
            val top = min(dragStartY, dragCurrentY)
            val right = max(dragStartX, dragCurrentX)
            val bottom = max(dragStartY, dragCurrentY)
            canvas.drawRect(left, top, right, bottom, dragFillPaint)
            canvas.drawRect(left, top, right, bottom, dragStrokePaint)
        }
    }

    private fun labelFor(index: Int): String {
        if (isEditing) {
            return when (editTool) {
                BubbleEditTool.REORDER -> {
                    val pos = reorderSelection.indexOf(index)
                    if (pos >= 0) "${pos + 1}" else "${index + 1}"
                }
                BubbleEditTool.DELETE -> "×${index + 1}"
                BubbleEditTool.ADD -> "${index + 1}"
            }
        }
        return "${index + 1}"
    }

    private fun computeBoxRect(view: SubsamplingScaleImageView, box: BubbleBox, out: RectF): Boolean {
        val tl = view.sourceToViewCoord(box.left, box.top) ?: return false
        val br = view.sourceToViewCoord(box.right, box.bottom) ?: return false
        out.set(min(tl.x, br.x), min(tl.y, br.y), max(tl.x, br.x), max(tl.y, br.y))
        return true
    }

    private fun computeBadgeRect(box: RectF, label: String, out: RectF) {
        val textWidth = badgeTextPaint.measureText(label)
        val minW = 22f * density
        val badgeH = 22f * density
        val badgeW = max(minW, textWidth + 10f * density)
        val left = box.left.coerceIn(0f, max(0f, width - badgeW))
        val top = box.top.coerceIn(0f, max(0f, height - badgeH))
        out.set(left, top, left + badgeW, top + badgeH)
    }

    private companion object {
        const val MIN_NEW_BOX_DP = 16f
    }
}
