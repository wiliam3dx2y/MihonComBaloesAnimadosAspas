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
import kotlin.math.roundToInt

/**
 * Draws one speech bubble of a page enlarged over the bubble's own place with smooth zoom-in/zoom-out animations
 * and a soft 3D drop shadow following the bubble's real contour (or subtle rounded corners for rectangular captions),
 * leaving the zoom of the page itself alone. Uses a tiny per-page LRU cache + background pre-rendering so transitions
 * between adjacent bubbles start in 0 ms with zero flash.
 */
class BubbleMagnifierView(context: Context) : View(context) {

    private val density = resources.displayMetrics.density

    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
    }

    private val shadowBounds = RectF()

    private val decoderLock = Any()
    private var decoder: BitmapRegionDecoder? = null

    private val cacheLock = Any()
    private val renderCache = object : LinkedHashMap<RenderCacheKey, RenderedBubble>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<RenderCacheKey, RenderedBubble>): Boolean {
            return size > MAX_CACHE_ENTRIES
        }
    }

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
        clearCache()
        synchronized(decoderLock) {
            decoder?.recycle()
            decoder = BitmapRegionDecoder.newInstance(bytes, 0, bytes.size)
        }
        hide(animate = false)
    }

    /** Clears the per-page rendered bubble LRU cache (e.g., when leaving the page or editing boxes). */
    fun clearCache() {
        synchronized(cacheLock) {
            renderCache.clear()
        }
    }

    /** Returns true if [viewX], [viewY] falls inside the currently shown magnified bubble. */
    fun containsActiveBubble(viewX: Float, viewY: Float): Boolean {
        val layer = currentLayer ?: return false
        return layer.drawBounds.contains(viewX, viewY) || layer.targetBounds.contains(viewX, viewY)
    }

    /**
     * Shows [bubble], in pixels of the page's image, enlarged [zoom] times around its place on [pageView].
     * When [animateFromCurrent] is true (live zoom adjustment), smoothly morphs the currently shown bubble to the
     * new size instead of popping out and back in.
     */
    suspend fun show(
        pageView: SubsamplingScaleImageView,
        bubble: RectF,
        zoom: Float,
        fitShape: Boolean,
        animateFromCurrent: Boolean = false,
    ) {
        val geometry = computeGeometry(pageView, bubble, zoom, fitShape) ?: return

        val morphFromBounds = if (animateFromCurrent && currentLayer != null) {
            RectF(currentLayer!!.drawBounds)
        } else {
            null
        }

        if (morphFromBounds == null) {
            // Immediately start shrinking the previous bubble back into the page while preparing the next one
            beginExitCurrent()
        }

        val cached = synchronized(cacheLock) { renderCache[geometry.cacheKey] }
        val bubbleResult = cached ?: withContext(Dispatchers.Default) {
            renderAndCache(geometry)
        } ?: return

        val startRect = morphFromBounds ?: geometry.originRect
        val incoming = BubbleLayer(
            rendered = bubbleResult,
            startBounds = startRect,
            targetBounds = geometry.destRect,
            progress = 0f,
            keepFullShadow = morphFromBounds != null,
        )
        currentLayer = incoming
        visibility = VISIBLE
        startEnterAnimation(incoming, isLiveResize = morphFromBounds != null)
    }

    /**
     * Pre-renders [bubble] off the main thread and stores it in the small per-page LRU cache so the next/previous
     * bubble opens in 0 ms without waiting for region decoding or shadow generation.
     */
    suspend fun prefetch(pageView: SubsamplingScaleImageView, bubble: RectF, zoom: Float, fitShape: Boolean) {
        val geometry = computeGeometry(pageView, bubble, zoom, fitShape) ?: return
        val alreadyCached = synchronized(cacheLock) { renderCache.containsKey(geometry.cacheKey) }
        if (alreadyCached) return
        withContext(Dispatchers.Default) {
            renderAndCache(geometry)
        }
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
            clearCache()
            hide(animate = false)
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        enterAnimator?.cancel()
        enterAnimator = null
        exitAnimator?.cancel()
        exitAnimator = null
        clearCache()
        synchronized(decoderLock) {
            decoder?.recycle()
            decoder = null
        }
        currentLayer = null
        exitingLayer = null
    }

    private fun computeGeometry(
        pageView: SubsamplingScaleImageView,
        bubble: RectF,
        zoom: Float,
        fitShape: Boolean,
    ): BubbleGeometry? {
        val (imgW, imgH) = synchronized(decoderLock) {
            val d = decoder ?: return null
            d.width to d.height
        }
        val viewWidth = if (width > 0) width else pageView.width
        val viewHeight = if (height > 0) height else pageView.height
        if (viewWidth <= 0 || viewHeight <= 0) return null

        val room = if (fitShape) max(bubble.width(), bubble.height()) * SHAPE_ROOM else 0f
        val region = Rect(
            floor(bubble.left - room).toInt().coerceAtLeast(0),
            floor(bubble.top - room).toInt().coerceAtLeast(0),
            ceil(bubble.right + room).toInt().coerceAtMost(imgW),
            ceil(bubble.bottom + room).toInt().coerceAtMost(imgH),
        )
        if (region.isEmpty) return null

        val topLeft = pageView.sourceToViewCoord(region.left.toFloat(), region.top.toFloat()) ?: return null
        val bottomRight = pageView.sourceToViewCoord(region.right.toFloat(), region.bottom.toFloat()) ?: return null
        val originalWidth = bottomRight.x - topLeft.x
        val originalHeight = bottomRight.y - topLeft.y
        if (originalWidth <= 0f || originalHeight <= 0f) return null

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
        val key = RenderCacheKey(
            regionLeft = region.left,
            regionTop = region.top,
            regionRight = region.right,
            regionBottom = region.bottom,
            drawnWidthBucket = (destRect.width() / 16f).roundToInt(),
            fitShape = fitShape,
        )
        return BubbleGeometry(region, originRect, destRect, fitShape, key)
    }

    private fun renderAndCache(geometry: BubbleGeometry): RenderedBubble? {
        synchronized(cacheLock) {
            renderCache[geometry.cacheKey]?.let { return it }
        }
        val rendered = renderBubble(
            region = geometry.region,
            drawnWidth = geometry.destRect.width(),
            drawnHeight = geometry.destRect.height(),
            fitShape = geometry.fitShape,
        ) ?: return null
        synchronized(cacheLock) {
            renderCache[geometry.cacheKey] = rendered
        }
        return rendered
    }

    private fun startEnterAnimation(layer: BubbleLayer, isLiveResize: Boolean) {
        enterAnimator?.cancel()
        layer.progress = 0f
        layer.updateDrawBounds()
        enterAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = if (isLiveResize) LIVE_RESIZE_DURATION_MS else POP_ANIM_DURATION_MS
            interpolator = if (isLiveResize) DecelerateInterpolator(1.8f) else OvershootInterpolator(POP_OVERSHOOT)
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
        exitingLayer?.let { drawLayer(canvas, it) }
        currentLayer?.let { drawLayer(canvas, it) }
    }

    private fun drawLayer(canvas: Canvas, layer: BubbleLayer) {
        val item = layer.rendered
        val bounds = layer.drawBounds
        val t = layer.progress.coerceIn(0f, 1f)

        // Keep the bubble itself 100% opaque so the dark drop shadow underneath NEVER bleeds through as a dark flash.
        // Only the drop shadow fades in/out smoothly with elevation (0 when resting on the page, full when popped out).
        val elevation = if (layer.keepFullShadow) 1f else t
        val shadowAlpha = (255 * elevation).toInt()

        if (shadowAlpha > 0) {
            val padX = bounds.width() * item.shadowPadXFrac
            val padY = bounds.height() * item.shadowPadYFrac
            val offsetY = SHADOW_OFFSET_Y_DP * density * elevation
            shadowBounds.set(
                bounds.left - padX,
                bounds.top - padY + offsetY,
                bounds.right + padX,
                bounds.bottom + padY + offsetY,
            )
            shadowPaint.alpha = shadowAlpha
            canvas.drawBitmap(item.shadow, null, shadowBounds, shadowPaint)
        }

        bitmapPaint.alpha = 255
        canvas.drawBitmap(item.bitmap, null, bounds, bitmapPaint)
    }

    private fun renderBubble(
        region: Rect,
        drawnWidth: Float,
        drawnHeight: Float,
        fitShape: Boolean,
    ): RenderedBubble? {
        val picture = decodeLocked(region, (region.width() / drawnWidth.coerceAtLeast(1f)).toInt()) ?: return null

        if (fitShape) {
            val small = decodeLocked(region, max(1, max(region.width(), region.height()) / SHAPE_PICTURE_SIDE))
            if (small != null) {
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
        }

        val cornerPx = (RECT_CORNER_DP * density) * (picture.width / drawnWidth.coerceAtLeast(1f))
        val rounded = applyRoundedCorners(picture, cornerPx)
        picture.recycle()

        val maskW = min(SHAPE_PICTURE_SIDE, max(32, (drawnWidth / 3f).toInt()))
        val maskH = max(32, (maskW * (drawnHeight / drawnWidth.coerceAtLeast(1f))).toInt()).coerceAtMost(SHAPE_PICTURE_SIDE)
        val rectAlpha = buildRoundedRectAlpha(maskW, maskH, cornerPx * (maskW.toFloat() / rounded.width.coerceAtLeast(1)))
        val (shadow, padXFrac, padYFrac) = buildShadowFromAlpha(rectAlpha, maskW, maskH)
        return RenderedBubble(rounded, shadow, padXFrac, padYFrac)
    }

    private fun decodeLocked(region: Rect, sampleSize: Int): Bitmap? {
        synchronized(decoderLock) {
            val d = decoder ?: return null
            if (d.isRecycled) return null
            val options = BitmapFactory.Options().apply { inSampleSize = max(1, sampleSize) }
            return d.decodeRegion(region, options)
        }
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

    private fun buildShadowFromAlpha(alphaMask: IntArray, w: Int, h: Int): Triple<Bitmap, Float, Float> {
        val blurRadius = max(3, (min(w, h) * SHADOW_BLUR_SHARE).toInt().coerceIn(3, 12))
        val pad = blurRadius * 2 + 2
        val sw = w + 2 * pad
        val sh = h + 2 * pad

        val buf = IntArray(sw * sh)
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

    private fun fitCenter(center: Float, half: Float, size: Float, margin: Float): Float {
        val min = margin + half
        val max = size - margin - half
        return if (min > max) size / 2 else center.coerceIn(min, max)
    }

    private data class RenderCacheKey(
        val regionLeft: Int,
        val regionTop: Int,
        val regionRight: Int,
        val regionBottom: Int,
        val drawnWidthBucket: Int,
        val fitShape: Boolean,
    )

    private class BubbleGeometry(
        val region: Rect,
        val originRect: RectF,
        val destRect: RectF,
        val fitShape: Boolean,
        val cacheKey: RenderCacheKey,
    )

    private class BubbleLayer(
        val rendered: RenderedBubble,
        val startBounds: RectF,
        val targetBounds: RectF,
        var progress: Float = 0f,
        val keepFullShadow: Boolean = false,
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
        const val MAX_CACHE_ENTRIES = 4

        const val POP_ANIM_DURATION_MS = 185L
        const val LIVE_RESIZE_DURATION_MS = 135L
        const val EXIT_ANIM_DURATION_MS = 150L
        const val POP_OVERSHOOT = 0.28f

        const val RECT_CORNER_DP = 6f
        const val SHADOW_OFFSET_Y_DP = 5f
        const val SHADOW_BLUR_SHARE = 0.07f
        const val SHADOW_OPACITY = 165
    }
}
