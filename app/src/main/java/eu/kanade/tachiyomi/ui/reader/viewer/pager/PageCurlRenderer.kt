package eu.kanade.tachiyomi.ui.reader.viewer.pager

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * Hardware-accelerated realistic paper page-curl renderer for horizontal [Pager] transitions.
 *
 * Draws the underneath page stationary, clips the turning page along a dynamic fold crease that
 * responds to the user's touch Y position, and reflects the peeled sheet onto the curled-back
 * paper flap with subtle artwork bleed-through, cylindrical specular lighting, and cast shadows.
 */
internal class PageCurlRenderer(private val density: Float) {

    private val viewportRect = RectF()
    private val frontViewportPath = Path()
    private val revealedViewportPath = Path()
    private val frontPagePath = Path()
    private val revealedBottomPath = Path()
    private val flapPath = Path()
    private val shiftedFlapPath = Path()
    private val reflectionMatrix = Matrix()
    private val shiftMatrix = Matrix()
    private val matrixValues = FloatArray(9)
    private val shadowOffsetsDp = floatArrayOf(11f, 6f, 2.5f)
    private val shadowAlphas = floatArrayOf(16f, 30f, 48f)

    // Reusable polygon vertex buffers (max 8 vertices after single half-plane clip of a quad)
    private val srcX = FloatArray(4)
    private val srcY = FloatArray(4)
    private val polyX = FloatArray(8)
    private val polyY = FloatArray(8)
    private val peeledX = FloatArray(8)
    private val peeledY = FloatArray(8)
    private val flapX = FloatArray(8)
    private val flapY = FloatArray(8)

    private val paperBasePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.rgb(234, 231, 224)
    }

    private val paperWashPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(182, 245, 243, 238)
    }

    private val flapEdgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.1f * density
    }

    private val flapShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val gradientPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    /**
     * Renders a single frame of the page curl inside [canvas] (which is in [Pager.dispatchDraw]
     * scroll-offset coordinates).
     *
     * @param topChild The page currently turning away (peeling off).
     * @param bottomChild The destination page revealed stationary underneath.
     * @param topPageRect Display bounds of [topChild]'s comic page inside viewport `[0..w, 0..h]`.
     * @param bottomPageRect Display bounds of [bottomChild]'s comic page inside viewport `[0..w, 0..h]`.
     * @param progress Normalized turn progress in `(0f, 1f)` (`0` = flat [topChild], `1` = fully turned).
     * @param curlFromRight True for L2R comics (right edge peels left), false for R2L manga (left edge peels right).
     * @param touchY Vertical grab coordinate in viewport pixels `[0..h]`.
     */
    fun draw(
        canvas: Canvas,
        viewportWidth: Int,
        viewportHeight: Int,
        scrollX: Int,
        scrollY: Int,
        topChild: View,
        bottomChild: View,
        topPageRect: RectF,
        bottomPageRect: RectF,
        progress: Float,
        curlFromRight: Boolean,
        touchY: Float,
        drawChildAt: (Canvas, View) -> Unit,
    ) {
        val w = viewportWidth.toFloat()
        val h = viewportHeight.toFloat()
        if (w <= 0f || h <= 0f) return

        val p = progress.coerceIn(0f, 1f)
        viewportRect.set(0f, 0f, w, h)

        val pageL = topPageRect.left
        val pageT = topPageRect.top
        val pageR = topPageRect.right
        val pageB = topPageRect.bottom
        val pw = (pageR - pageL).coerceAtLeast(1f)
        val ph = (pageB - pageT).coerceAtLeast(1f)

        // Fold line center sweeps smoothly across the comic page from peeling edge to spine
        val mx = if (curlFromRight) pageR - pw * p else pageL + pw * p
        val my = (pageT + pageB) * 0.5f

        // Smooth tilt based on vertical grab position; tapers cleanly to 0 at p=0 and p=1
        val sinP = sin(PI * p).toFloat().coerceIn(0f, 1f)
        val yNorm = ((touchY - pageT) / ph).coerceIn(0f, 1f)
        val tiltBias = (yNorm - 0.5f) * 2f // -1 (top) .. +1 (bottom)
        val angle = tiltBias * MAX_TILT_RAD * sinP

        // Unit normal N = (nx, ny) pointing from unpeeled front of topChild toward revealed bottomChild
        val cosA = cos(angle)
        val sinA = sin(angle)
        val nx = if (curlFromRight) cosA else -cosA
        val ny = sinA

        // Visual intensity curve: crisp early appearance, smooth fade at endpoints
        val strength = sinP.pow(0.65f).coerceIn(0f, 1f)

        // Build viewport half-plane clips so full pages & chapter transition cards never get wrongly cropped
        val frontViewportCount = clipRectToHalfPlane(viewportRect, mx, my, nx, ny, keepNegative = true, polyX, polyY)
        buildPath(frontViewportPath, polyX, polyY, frontViewportCount)

        val revealedViewportCount = clipRectToHalfPlane(viewportRect, mx, my, nx, ny, keepNegative = false, polyX, polyY)
        buildPath(revealedViewportPath, polyX, polyY, revealedViewportCount)

        // Build exact page-sheet polygons so thematic background margins stay clean and undisturbed
        val frontPageCount = clipRectToHalfPlane(topPageRect, mx, my, nx, ny, keepNegative = true, polyX, polyY)
        buildPath(frontPagePath, polyX, polyY, frontPageCount)

        val revealedBottomCount = clipRectToHalfPlane(bottomPageRect, mx, my, nx, ny, keepNegative = false, polyX, polyY)
        buildPath(revealedBottomPath, polyX, polyY, revealedBottomCount)

        val peeledCount = clipRectToHalfPlane(topPageRect, mx, my, nx, ny, keepNegative = false, peeledX, peeledY)

        // Reflect peeled polygon across fold line to get the curled-back paper flap
        var maxFlapDist = 0f
        for (i in 0 until peeledCount) {
            val px = peeledX[i]
            val py = peeledY[i]
            val d = (px - mx) * nx + (py - my) * ny
            if (d > maxFlapDist) maxFlapDist = d
            flapX[i] = px - 2f * d * nx
            flapY[i] = py - 2f * d * ny
        }
        buildPath(flapPath, flapX, flapY, peeledCount)

        // Enter viewport coordinate space [0..w, 0..h]
        canvas.save()
        canvas.translate(scrollX.toFloat(), scrollY.toFloat())

        // 1. Draw underneath page (bottomChild) stationary inside the revealed half-plane
        if (revealedViewportCount >= 3) {
            canvas.save()
            canvas.clipPath(revealedViewportPath)
            drawStationaryChild(canvas, bottomChild, drawChildAt)
            canvas.restore()
        }

        // 2. Cast shadow from the lifted paper roll onto the underneath page
        if (revealedBottomCount >= 3 && strength > 0.01f) {
            val shadowWidth = min(pw * 0.24f, 92f * density) * (0.35f + 0.65f * strength)
            if (shadowWidth > 1f) {
                gradientPaint.shader = LinearGradient(
                    mx,
                    my,
                    mx + nx * shadowWidth,
                    my + ny * shadowWidth,
                    intArrayOf(
                        Color.argb((140 * strength).toInt().coerceIn(0, 255), 0, 0, 0),
                        Color.argb((74 * strength).toInt().coerceIn(0, 255), 0, 0, 0),
                        Color.argb((20 * strength).toInt().coerceIn(0, 255), 0, 0, 0),
                        Color.TRANSPARENT,
                    ),
                    floatArrayOf(0f, 0.28f, 0.68f, 1f),
                    Shader.TileMode.CLAMP,
                )
                canvas.save()
                canvas.clipPath(revealedBottomPath)
                canvas.drawPath(revealedBottomPath, gradientPaint)
                canvas.restore()
            }
        }

        // 3. Draw unpeeled front of turning page (topChild) stationary inside the front half-plane
        if (frontViewportCount >= 3) {
            canvas.save()
            canvas.clipPath(frontViewportPath)
            drawStationaryChild(canvas, topChild, drawChildAt)

            // 4. Subtle curvature shading on front of topChild just before the fold crease
            if (frontPageCount >= 3 && strength > 0.01f) {
                val bendWidth = 20f * density
                gradientPaint.shader = LinearGradient(
                    mx - nx * bendWidth,
                    my - ny * bendWidth,
                    mx,
                    my,
                    intArrayOf(
                        Color.TRANSPARENT,
                        Color.argb((16 * strength).toInt().coerceIn(0, 255), 0, 0, 0),
                        Color.argb((44 * strength).toInt().coerceIn(0, 255), 0, 0, 0),
                    ),
                    floatArrayOf(0f, 0.65f, 1f),
                    Shader.TileMode.CLAMP,
                )
                canvas.save()
                canvas.clipPath(frontPagePath)
                canvas.drawPath(frontPagePath, gradientPaint)
                canvas.restore()
            }

            // 5. Soft multi-step drop shadow cast by the curled flap onto the unpeeled page
            if (peeledCount >= 3 && maxFlapDist > 1f && strength > 0.01f) {
                drawFlapDropShadow(canvas, nx, ny, strength)
            }
            canvas.restore()
        }

        // 6. Draw the curled-back paper flap with reflected artwork + 3D cylindrical roll lighting
        if (peeledCount >= 3 && maxFlapDist > 1f) {
            computeReflectionMatrix(reflectionMatrix, mx, my, nx, ny)

            canvas.save()
            canvas.clipPath(flapPath)

            // 6a. Opaque paper stock base
            canvas.drawPath(flapPath, paperBasePaint)

            // 6b. Reflected page artwork (gives natural ink bleed-through on back of paper)
            canvas.save()
            canvas.concat(reflectionMatrix)
            drawStationaryChild(canvas, topChild, drawChildAt)
            canvas.restore()

            // 6c. Translucent paper sheet wash so artwork appears softly ghosted through the paper
            canvas.drawPath(flapPath, paperWashPaint)

            // 6d. Cylindrical roll lighting: crease shadow -> bright glossy highlight -> outer roll shade
            val rollWidth = min(maxFlapDist, max(48f * density, pw * 0.18f)).coerceAtLeast(8f)
            gradientPaint.shader = LinearGradient(
                mx,
                my,
                mx - nx * rollWidth,
                my - ny * rollWidth,
                intArrayOf(
                    Color.argb((96 * strength).toInt().coerceIn(0, 255), 0, 0, 0),
                    Color.argb((14 * strength).toInt().coerceIn(0, 255), 0, 0, 0),
                    Color.argb((118 * strength).toInt().coerceIn(0, 255), 255, 255, 255),
                    Color.argb((10 * strength).toInt().coerceIn(0, 255), 0, 0, 0),
                    Color.argb((34 * strength).toInt().coerceIn(0, 255), 0, 0, 0),
                ),
                floatArrayOf(0f, 0.18f, 0.42f, 0.78f, 1f),
                Shader.TileMode.CLAMP,
            )
            canvas.drawPath(flapPath, gradientPaint)

            canvas.restore()

            // 6e. Crisp subtle paper edge rim so the flap silhouette reads cleanly on white panels
            flapEdgePaint.color = Color.argb((78 * strength).toInt().coerceIn(0, 255), 110, 108, 102)
            canvas.drawPath(flapPath, flapEdgePaint)
        }

        canvas.restore()
    }

    private fun drawStationaryChild(
        canvas: Canvas,
        child: View,
        drawChildAt: (Canvas, View) -> Unit,
    ) {
        canvas.save()
        canvas.translate(-child.left.toFloat(), -child.top.toFloat())
        drawChildAt(canvas, child)
        canvas.restore()
    }

    private fun drawFlapDropShadow(canvas: Canvas, nx: Float, ny: Float, strength: Float) {
        // Three stepped translucent silhouettes along -N simulate a soft GPU-friendly drop shadow
        for (i in shadowOffsetsDp.indices) {
            val dist = shadowOffsetsDp[i] * density * (0.4f + 0.6f * strength)
            shiftMatrix.setTranslate(-nx * dist, -ny * dist)
            shiftedFlapPath.set(flapPath)
            shiftedFlapPath.transform(shiftMatrix)
            flapShadowPaint.color = Color.argb((shadowAlphas[i] * strength).toInt().coerceIn(0, 255), 0, 0, 0)
            canvas.drawPath(shiftedFlapPath, flapShadowPaint)
        }
    }

    /**
     * Sutherland-Hodgman clip of [rect] against the half-plane defined by point `(mx, my)` and
     * unit normal `(nx, ny)`.
     *
     * @param keepNegative When true, keeps `(x - mx)*nx + (y - my)*ny <= 0`; otherwise keeps `>= 0`.
     * @return Number of output vertices written into [outX] / [outY].
     */
    private fun clipRectToHalfPlane(
        rect: RectF,
        mx: Float,
        my: Float,
        nx: Float,
        ny: Float,
        keepNegative: Boolean,
        outX: FloatArray,
        outY: FloatArray,
    ): Int {
        srcX[0] = rect.left
        srcY[0] = rect.top
        srcX[1] = rect.right
        srcY[1] = rect.top
        srcX[2] = rect.right
        srcY[2] = rect.bottom
        srcX[3] = rect.left
        srcY[3] = rect.bottom

        var count = 0
        var prevX = srcX[3]
        var prevY = srcY[3]
        var prevD = (prevX - mx) * nx + (prevY - my) * ny
        var prevInside = if (keepNegative) prevD <= 0f else prevD >= 0f

        for (i in 0 until 4) {
            val curX = srcX[i]
            val curY = srcY[i]
            val curD = (curX - mx) * nx + (curY - my) * ny
            val curInside = if (keepNegative) curD <= 0f else curD >= 0f

            if (curInside != prevInside) {
                val denom = prevD - curD
                if (denom != 0f) {
                    val t = (prevD / denom).coerceIn(0f, 1f)
                    outX[count] = prevX + (curX - prevX) * t
                    outY[count] = prevY + (curY - prevY) * t
                    count++
                }
            }
            if (curInside) {
                outX[count] = curX
                outY[count] = curY
                count++
            }

            prevX = curX
            prevY = curY
            prevD = curD
            prevInside = curInside
        }
        return count
    }

    private fun buildPath(path: Path, xs: FloatArray, ys: FloatArray, count: Int) {
        path.reset()
        if (count < 3) return
        path.moveTo(xs[0], ys[0])
        for (i in 1 until count) {
            path.lineTo(xs[i], ys[i])
        }
        path.close()
    }

    private fun computeReflectionMatrix(out: Matrix, mx: Float, my: Float, nx: Float, ny: Float) {
        val dot = mx * nx + my * ny
        matrixValues[0] = 1f - 2f * nx * nx
        matrixValues[1] = -2f * nx * ny
        matrixValues[2] = 2f * nx * dot
        matrixValues[3] = -2f * nx * ny
        matrixValues[4] = 1f - 2f * ny * ny
        matrixValues[5] = 2f * ny * dot
        matrixValues[6] = 0f
        matrixValues[7] = 0f
        matrixValues[8] = 1f
        out.setValues(matrixValues)
    }

    companion object {
        /** Max fold crease tilt (~15°) when peeling near the top or bottom page corner. */
        private const val MAX_TILT_RAD = 0.26f
    }
}
