package eu.kanade.tachiyomi.ui.reader.viewer.bubble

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
import com.davemorrissey.labs.subscaleview.SubsamplingScaleImageView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max

/**
 * Draws one speech bubble of a page enlarged over the bubble's own place, like a magnifying glass, leaving the zoom
 * of the page itself alone. It never takes touches: the pager underneath keeps handling them.
 */
class BubbleMagnifierView(context: Context) : View(context) {

    private val density = resources.displayMetrics.density

    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val maskPaint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
    }

    private val magnifiedBounds = RectF()

    private var decoder: BitmapRegionDecoder? = null
    private var magnified: Bitmap? = null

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
        val bounds = RectF(centerX - halfWidth, centerY - halfHeight, centerX + halfWidth, centerY + halfHeight)

        val picture = withContext(Dispatchers.Default) { pictureOf(imageDecoder, region, bounds.width(), fitShape) }

        magnifiedBounds.set(bounds)
        magnified = picture
        visibility = VISIBLE
        invalidate()
    }

    fun hide() {
        magnified = null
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
        decoder?.recycle()
        decoder = null
        magnified = null
    }

    override fun onDraw(canvas: Canvas) {
        val bitmap = magnified ?: return
        canvas.drawBitmap(bitmap, null, magnifiedBounds, bitmapPaint)
    }

    /**
     * The [region] of the image, decoded to be at least [drawnWidth] pixels wide so the text stays sharp, and with
     * everything but the bubble made transparent if [fitShape] is on and the bubble's outline is found.
     */
    private fun pictureOf(decoder: BitmapRegionDecoder, region: Rect, drawnWidth: Float, fitShape: Boolean): Bitmap {
        val picture = decode(decoder, region, (region.width() / drawnWidth).toInt())
        if (!fitShape) return picture

        // The outline is looked for in a smaller picture, which is quicker, and smoothed out when it is enlarged
        val small = decode(decoder, region, max(1, max(region.width(), region.height()) / SHAPE_PICTURE_SIDE))
        val pixels = IntArray(small.width * small.height)
        small.getPixels(pixels, 0, small.width, 0, 0, small.width, small.height)
        val shape = BubbleShape.mask(pixels, small.width, small.height) ?: return picture

        val mask = Bitmap.createBitmap(small.width, small.height, Bitmap.Config.ARGB_8888)
        val maskPixels = IntArray(shape.size) { if (shape[it]) OPAQUE else TRANSPARENT }
        mask.setPixels(maskPixels, 0, small.width, 0, 0, small.width, small.height)

        val shaped = Bitmap.createBitmap(picture.width, picture.height, Bitmap.Config.ARGB_8888)
        Canvas(shaped).apply {
            drawBitmap(picture, 0f, 0f, null)
            drawBitmap(mask, null, Rect(0, 0, picture.width, picture.height), maskPaint)
        }
        return shaped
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

    private companion object {
        const val MARGIN_DP = 8

        // The share of the bubble's longer side kept around it when only the bubble is drawn
        const val SHAPE_ROOM = 0.06f

        // How many pixels the picture the outline is looked for in has on its longer side, about
        const val SHAPE_PICTURE_SIDE = 240

        const val OPAQUE = -0x1
        const val TRANSPARENT = 0
    }
}
