package eu.kanade.tachiyomi.ui.reader.viewer.bubble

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

    private val startBounds = RectF()
    private val targetBounds = RectF()
    private val drawBounds = RectF()
    private val shadowBounds = RectF()

    private var decoder: BitmapRegionDecoder? = null
    private var rendered: RenderedBubble? = null
    private var popAnimator: ValueAnimator? = null
    private var animProgress = 1f

    init {
        visibility = INVISIBLE
    }

    /** Sets the encoded image of the page, which the enlarged bubbles are decoded from at full resolution. */
    fun setImage(bytes: ByteArray) {
        decoder?.recycle()
        decoder = BitmapRegionDecoder.newInstance(bytes, 0, bytes.size)
        hide()
    }

    /**
     * Shows [bubble], in pixels of the page's image, enlarged [zoom] times around its place on [pageView], or less
     * if it would not fit the screen. A bubble the enlargement would push off the screen is moved back just far
     * enough to fit. With [fitShape], only the bubble itself is drawn, not the page around it, when its outline can
     * be found.
     */
    suspend fun show(pageView: SubsamplingScaleImageView, bubble: RectF, zoom: Float, fitShape: Boolean) {
        val imageDecoder = decoder ?: return
        val viewWidth = if (width > 0) width else pageView.width
        val viewHeight = if (height > 0) height else pageView.height
        if (viewWidth <= 0 || viewHeight <= 0) return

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

        startBounds.set(originRect)
        targetBounds.set(destRect)
        rendered = bubbleResult
        visibility = VISIBLE
        startPopAnimation()
    }

    fun hide() {
        popAnimator?.cancel()
        popAnimator = null
        rendered = null
        visibility = INVISIBLE
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        if (oldw > 0 && oldh > 0) {
            // The page is laid out again, so the bubble is no longer where it was
            hide()
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        popAnimator?.cancel()
        popAnimator = null
        decoder?.recycle()
        decoder = null
        rendered = null
    }

    private fun startPopAnimation() {
        popAnimator?.cancel()
        animProgress = 0f
        drawBounds.set(startBounds)
        popAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = POP_ANIM_DURATION_MS
            interpolator = OvershootInterpolator(POP_OVERSHOOT)
            addUpdateListener { animator ->
                val t = animator.animatedValue as Float
                animProgress = t
                drawBounds.set(
                    lerp(startBounds.left, targetBounds.left, t),
                    lerp(startBounds.top, targetBounds.top, t),
                    lerp(startBounds.right, targetBounds.right, t),
                    lerp(startBounds.bottom, targetBounds.bottom, t),
                )
                invalidate()
            }
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        val item = rendered ?: return
        val fade = (animProgress * 3f).coerceIn(0.35f, 1f)
        val shadowAlpha = (255 * fade).toInt()
        val bubbleAlpha = (255 * fade).toInt()

        val padX = drawBounds.width() * item.shadowPadXFrac
        val padY = drawBounds.height() * item.shadowPadYFrac
        val offsetY = SHADOW_OFFSET_Y_DP * density * animProgress.coerceIn(0f, 1f)
        shadowBounds.set(
            drawBounds.left - padX,
            drawBounds.top - padY + offsetY,
            drawBounds.right + padX,
            drawBounds.bottom + padY + offsetY,
        )

        shadowPaint.alpha = shadowAlpha
        canvas.drawBitmap(item.shadow, null, shadowBounds, shadowPaint)

        bitmapPaint.alpha = bubbleAlpha
        canvas.drawBitmap(item.bitmap, null, drawBounds, bitmapPaint)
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

    private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t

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

        const val POP_ANIM_DURATION_MS = 185L
        const val POP_OVERSHOOT = 0.35f

        const val RECT_CORNER_DP = 6f
        const val SHADOW_OFFSET_Y_DP = 5f
        const val SHADOW_BLUR_SHARE = 0.07f
        const val SHADOW_OPACITY = 165
    }
}
