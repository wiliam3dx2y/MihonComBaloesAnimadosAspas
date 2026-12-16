package eu.kanade.tachiyomi.ui.reader.viewer.bubble

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import com.davemorrissey.labs.subscaleview.SubsamplingScaleImageView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Draws one speech bubble of a page enlarged over the bubble's own place with a smooth pop-out zoom animation and a
 * soft 3D drop shadow following the bubble's real shape (or subtle rounded corners for rectangular captions), leaving
 * the zoom of the page itself alone. It never takes touches: the pager underneath keeps handling them.
 */
class BubbleMagnifierView(context: Context) : View(context) {

    private val density = resources.displayMetrics.density

    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
    }

    private val shadowBounds = RectF()

    private var decoder: BitmapRegionDecoder? = null
    private var currentLayer: BubbleLayer? = null
    private var exitingLayer: BubbleLayer? = null
    private var enterAnimator: ValueAnimator? = null
    private var exitAnimator: ValueAnimator? = null

    /** True when a bubble is actively shown or animating in (false once hidden or animating out). */
    val isShowing: Boolean
        get() = currentLayer != null

    init {
        visibility = INVISIBLE
    }

    /** Sets the encoded image of the page, which the enlarged bubbles are decoded from at full resolution. */
    fun setImage(bytes: ByteArray) {
        decoder?.recycle()
        decoder = BitmapRegionDecoder.newInstance(bytes, 0, bytes.size)
        hide(animate = false)
    }

    /**
     * Shows [bubble], in pixels of the page's image, enlarged [zoom] times around its place on [pageView], or less
     * if it would not fit the screen. Any previously visible bubble smoothly zooms back out to its original spot
     * while the new one pops in.
     */
    suspend fun show(pageView: SubsamplingScaleImageView, bubble: RectF, zoom: Float, fitShape: Boolean) {
        val imageDecoder = decoder ?: return
        val viewWidth = if (width > 0) width else pageView.width
        val viewHeight = if (height > 0) height else pageView.height
        if (viewWidth <= 0 || viewHeight <= 0) return

        // Immediately start shrinking the previous bubble back into the page while decoding the next one
        beginExitCurrent()

        // A little room around the bubble, so its whole outline is in the picture
        val room = if (fitShape) max(bubble.width(), bubble.height()) * SHAPE_ROOM else 0f
        val region = Rect(
            floor(bubble.left - room).toInt().coerceAtLeast(0),
            floor(bubble.top - room).toInt().coerceAtLeast(0),
            ceil(bubble.right + room).toInt().coerceAtMost(imageDecoder.width),
            ceil(bubble.bottom + room).toInt().coerceAtMost(imageDecoder.height),
        )
        if (region.isEmpty) return

        val topLeft = pageView.sourceToViewCoord(region.left.toFloat(), region.top.toFloat()) ?: return
        val bottomRight = pageView.sourceToViewCoord(region.right.toFloat(), region.bottom.toFloat()) ?: return
        val originalWidth = bottomRight.x - topLeft.x
        val originalHeight = bottomRight.y - topLeft.y
        if (originalWidth <= 0f || originalHeight <= 0f) return

        val margin = MARGIN_DP * density
        val fittingZoom = minOf(
            zoom,
            (viewWidth - 2 * margin) / originalWidth,
            (viewHeight - 2 * margin) / originalHeight,
        ).coerceAtLeast(1f)
        val halfWidth = originalWidth * fittingZoom / 2
        val halfHeight = originalHeight * fittingZoom / 2
        val centerX = fitCenter((topLeft.x + bottomRight.x) / 2, halfWidth, viewWidth.toFloat(), margin)
        val centerY = fitCenter((topLeft.y + bottomRight.y) / 2, halfHeight, viewHeight.toFloat(), margin)

        val originRect = RectF(topLeft.x, topLeft.y, bottomRight.x, bottomRight.y)
        val destRect = RectF(centerX - halfWidth, centerY - halfHeight, centerX + halfWidth, centerY + halfHeight)

        val bubbleResult = withContext(Dispatchers.Default) {
            renderBubble(imageDecoder, region, destRect.width(), destRect.height(), fitShape)
        }

        val incoming = BubbleLayer(bubbleResult, originRect, destRect, progress = 0f)
        currentLayer = incoming
        visibility = VISIBLE
        startEnterAnimation(incoming)
    }

    fun hide(animate: Boolean = false) {
        if (animate && currentLayer != null && visibility == VISIBLE) {
            beginExitCurrent()
            return
        }
        enterAnimator?.cancel()
        enterAnimator = null
        exitAnimator?.cancel()
        exitAnimator = null
        currentLayer = null
        exitingLayer = null
        visibility = INVISIBLE
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        if (oldw > 0 && oldh > 0) {
            // The page is laid out again, so the bubble is no longer where it was
            hide(animate = false)
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        enterAnimator?.cancel()
        enterAnimator = null
        exitAnimator?.cancel()
        exitAnimator = null
        decoder?.recycle()
        decoder = null
        currentLayer = null
        exitingLayer = null
    }

    private fun startEnterAnimation(layer: BubbleLayer) {
        enterAnimator?.cancel()
        layer.progress = 0f
        layer.updateDrawBounds()
        enterAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = POP_ANIM_DURATION_MS
            interpolator = OvershootInterpolator(POP_OVERSHOOT)
            addUpdateListener { animator ->
                if (currentLayer !== layer) return@addUpdateListener
                layer.progress = animator.animatedValue as Float
                layer.updateDrawBounds()
                invalidate()
            }
            start()
        }
    }

    private fun beginExitCurrent() {
        val outgoing = currentLayer ?: return
        enterAnimator?.cancel()
        enterAnimator = null
        exitAnimator?.cancel()
        exitAnimator = null

        currentLayer = null
        exitingLayer = outgoing

        val fromProgress = outgoing.progress.coerceIn(0f, 1f)
        val scaledDuration = max(60L, (EXIT_ANIM_DURATION_MS * fromProgress).toLong())
        var cancelled = false
        exitAnimator = ValueAnimator.ofFloat(fromProgress, 0f).apply {
            duration = scaledDuration
            interpolator = DecelerateInterpolator(1.6f)
            addUpdateListener { animator ->
                if (exitingLayer !== outgoing) return@addUpdateListener
                outgoing.progress = animator.animatedValue as Float
                outgoing.updateDrawBounds()
                invalidate()
            }
            addListener(
                object : AnimatorListenerAdapter() {
                    override fun onAnimationCancel(animation: Animator) {
                        cancelled = true
                    }

                    override fun onAnimationEnd(animation: Animator) {
                        if (cancelled) return
                        if (exitingLayer === outgoing) {
                            exitingLayer = null
                            if (currentLayer == null) {
                                visibility = INVISIBLE
                            }
                            invalidate()
                        }
                    }
                },
            )
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        exitingLayer?.let { drawLayer(canvas, it, isExiting = true) }
        currentLayer?.let { drawLayer(canvas, it, isExiting = false) }
    }

    private fun drawLayer(canvas: Canvas, layer: BubbleLayer, isExiting: Boolean) {
        val item = layer.rendered
        val bounds = layer.drawBounds
        val t = layer.progress.coerceIn(0f, 1f)
        val fade = if (isExiting) {
            (t * 1.4f).coerceIn(0f, 1f)
        } else {
            (t * 3f).coerceIn(0.35f, 1f)
        }
        val alpha = (255 * fade).toInt()
        if (alpha <= 0) return

        val padX = bounds.width() * item.shadowPadXFrac
        val padY = bounds.height() * item.shadowPadYFrac
        val offsetY = SHADOW_OFFSET_Y_DP * density * t
        shadowBounds.set(
            bounds.left - padX,
            bounds.top - padY + offsetY,
            bounds.right + padX,
            bounds.bottom + padY + offsetY,
        )

        shadowPaint.alpha = alpha
        canvas.drawBitmap(item.shadow, null, shadowBounds, shadowPaint)

        bitmapPaint.alpha = alpha
        canvas.drawBitmap(item.bitmap, null, bounds, bitmapPaint)
    }

    /**
     * Decodes [region] at sharp resolution, applies either the bubble's RGB contour mask (when [fitShape] is on and a
     * valid contour is found) or subtle rounded corners for rectangular captions, and generates a matching soft 3D
     * drop shadow bitmap off the main thread.
     */
    private fun renderBubble(
        decoder: BitmapRegionDecoder,
        region: Rect,
        drawnWidth: Float,
        drawnHeight: Float,
        fitShape: Boolean,
    ): RenderedBubble {
        val picture = decode(decoder, region, (region.width() / drawnWidth.coerceAtLeast(1f)).toInt())

        if (fitShape) {
            val small = decode(decoder, region, max(1, max(region.width(), region.height()) / SHAPE_PICTURE_SIDE))
            val smallW = small.width
            val smallH = small.height
            val pixels = IntArray(smallW * smallH)
            small.getPixels(pixels, 0, smallW, 0, 0, smallW, smallH)
            small.recycle()

            val alphaMask = BubbleShape.maskAlpha(pixels, smallW, smallH)
            if (alphaMask != null) {
                val maskBitmap = Bitmap.createBitmap(smallW, smallH, Bitmap.Config.ARGB_8888)
                val maskPixels = IntArray(alphaMask.size) { (alphaMask[it] shl 24) or 0x00FFFFFF }
                maskBitmap.setPixels(maskPixels, 0, smallW, 0, 0, smallW, smallH)

                val shaped = Bitmap.createBitmap(picture.width, picture.height, Bitmap.Config.ARGB_8888)
                Canvas(shaped).apply {
                    drawBitmap(picture, 0f, 0f, null)
                    drawBitmap(maskBitmap, null, Rect(0, 0, picture.width, picture.height), maskPaint)
                }
                maskBitmap.recycle()
                picture.recycle()

                val (shadow, padXFrac, padYFrac) = buildShadowFromAlpha(alphaMask, smallW, smallH)
                return RenderedBubble(shaped, shadow, padXFrac, padYFrac)
            }
        }

        // Rectangular caption or fitShape disabled: apply subtle rounded corners + matching drop shadow
        val cornerPx = (RECT_CORNER_DP * density) * (picture.width / drawnWidth.coerceAtLeast(1f))
        val rounded = applyRoundedCorners(picture, cornerPx)
        picture.recycle()

        val maskW = min(SHAPE_PICTURE_SIDE, max(32, (drawnWidth / 3f).toInt()))
        val maskH = max(32, (maskW * (drawnHeight / drawnWidth.coerceAtLeast(1f))).toInt()).coerceAtMost(SHAPE_PICTURE_SIDE)
        val rectAlpha = buildRoundedRectAlpha(maskW, maskH, cornerPx * (maskW.toFloat() / rounded.width.coerceAtLeast(1)))
        val (shadow, padXFrac, padYFrac) = buildShadowFromAlpha(rectAlpha, maskW, maskH)
        return RenderedBubble(rounded, shadow, padXFrac, padYFrac)
    }

    private fun applyRoundedCorners(src: Bitmap, radius: Float): Bitmap {
        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val rect = RectF(0f, 0f, src.width.toFloat(), src.height.toFloat())
        canvas.drawRoundRect(rect, radius, radius, paint)
        paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
        canvas.drawBitmap(src, 0f, 0f, paint)
        return out
    }

    private fun buildRoundedRectAlpha(w: Int, h: Int, radius: Float): IntArray {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
        canvas.drawRoundRect(RectF(0f, 0f, w.toFloat(), h.toFloat()), radius, radius, paint)
        val pixels = IntArray(w * h)
        bmp.getPixels(pixels, 0, w, 0, 0, w, h)
        bmp.recycle()
        return IntArray(pixels.size) { (pixels[it] ushr 24) and 0xFF }
    }

    /**
     * Generates a soft blurred shadow bitmap from [alphaMask] (size [w] x [h]) using a fast 2-pass separable box blur.
     */
    private fun buildShadowFromAlpha(alphaMask: IntArray, w: Int, h: Int): Triple<Bitmap, Float, Float> {
        val blurRadius = max(3, (min(w, h) * SHADOW_BLUR_SHARE).toInt().coerceIn(3, 12))
        val pad = blurRadius * 2 + 2
        val sw = w + 2 * pad
        val sh = h + 2 * pad

        var buf = IntArray(sw * sh)
        for (y in 0 until h) {
            val srcRow = y * w
            val dstRow = (y + pad) * sw + pad
            for (x in 0 until w) {
                buf[dstRow + x] = (alphaMask[srcRow + x] * SHADOW_OPACITY) / 255
            }
        }

        val tmp = IntArray(sw * sh)
        repeat(2) {
            boxBlurHorizontal(buf, tmp, sw, sh, blurRadius)
            boxBlurVertical(tmp, buf, sw, sh, blurRadius)
        }

        val shadowPixels = IntArray(sw * sh) { (buf[it].coerceIn(0, 255) shl 24) }
        val shadowBitmap = Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888)
        shadowBitmap.setPixels(shadowPixels, 0, sw, 0, 0, sw, sh)
        return Triple(shadowBitmap, pad.toFloat() / w, pad.toFloat() / h)
    }

    private fun boxBlurHorizontal(src: IntArray, dst: IntArray, w: Int, h: Int, radius: Int) {
        val window = radius * 2 + 1
        for (y in 0 until h) {
            val row = y * w
            var sum = src[row] * (radius + 1)
            for (i in 1..radius) {
                sum += src[row + min(i, w - 1)]
            }
            for (x in 0 until w) {
                dst[row + x] = sum / window
                val addIdx = min(x + radius + 1, w - 1)
                val subIdx = max(x - radius, 0)
                sum += src[row + addIdx] - src[row + subIdx]
            }
        }
    }

    private fun boxBlurVertical(src: IntArray, dst: IntArray, w: Int, h: Int, radius: Int) {
        val window = radius * 2 + 1
        for (x in 0 until w) {
            var sum = src[x] * (radius + 1)
            for (i in 1..radius) {
                sum += src[min(i, h - 1) * w + x]
            }
            for (y in 0 until h) {
                dst[y * w + x] = sum / window
                val addIdx = min(y + radius + 1, h - 1)
                val subIdx = max(y - radius, 0)
                sum += src[addIdx * w + x] - src[subIdx * w + x]
            }
        }
    }

    private fun decode(decoder: BitmapRegionDecoder, region: Rect, sampleSize: Int): Bitmap {
        val options = BitmapFactory.Options().apply { inSampleSize = max(1, sampleSize) }
        return decoder.decodeRegion(region, options)
    }

    private fun fitCenter(center: Float, half: Float, size: Float, margin: Float): Float {
        val min = margin + half
        val max = size - margin - half
        return if (min > max) size / 2 else center.coerceIn(min, max)
    }

    private class BubbleLayer(
        val rendered: RenderedBubble,
        val startBounds: RectF,
        val targetBounds: RectF,
        var progress: Float = 0f,
    ) {
        val drawBounds = RectF(startBounds)

        fun updateDrawBounds() {
            val t = progress
            drawBounds.set(
                startBounds.left + (targetBounds.left - startBounds.left) * t,
                startBounds.top + (targetBounds.top - startBounds.top) * t,
                startBounds.right + (targetBounds.right - startBounds.right) * t,
                startBounds.bottom + (targetBounds.bottom - startBounds.bottom) * t,
            )
        }
    }

    private data class RenderedBubble(
        val bitmap: Bitmap,
        val shadow: Bitmap,
        val shadowPadXFrac: Float,
        val shadowPadYFrac: Float,
    )

    private companion object {
        const val MARGIN_DP = 8
        const val SHAPE_ROOM = 0.06f
        const val SHAPE_PICTURE_SIDE = 220

        const val POP_ANIM_DURATION_MS = 190L
        const val EXIT_ANIM_DURATION_MS = 155L
        const val POP_OVERSHOOT = 0.32f

        const val RECT_CORNER_DP = 6f
        const val SHADOW_OFFSET_Y_DP = 5f
        const val SHADOW_BLUR_SHARE = 0.07f
        const val SHADOW_OPACITY = 165
    }
}
