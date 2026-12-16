package eu.kanade.tachiyomi.ui.reader.viewer.bubble

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Finds the pixels that belong to a speech bubble or colored caption box inside a cropped region, returning a
 * smooth anti-aliased alpha mask (0..255) so surrounding artwork can be left transparent.
 *
 * Uses dominant RGB color clustering in the center of the crop rather than grayscale brightness alone, so it
 * handles white manga bubbles, colored western comic captions (yellow/pink/blue/green), dark bubbles with white
 * text, and bubbles clipped against up to two panel edges.
 */
object BubbleShape {

    private const val CENTER_START = 0.25f
    private const val CENTER_END = 0.75f

    // Weighted RGB distance squared threshold: 2*dr^2 + 4*dg^2 + 3*db^2 <= 9 * COLOR_TOLERANCE^2
    private const val COLOR_TOLERANCE = 50
    private const val COLOR_DIST_SQ_LIMIT = 9 * COLOR_TOLERANCE * COLOR_TOLERANCE

    // The outline is dilated up to this share of the crop's shorter side to capture the inked border
    private const val OUTLINE_SHARE = 0.025f
    private const val MIN_OUTLINE = 2

    // Accept shapes clipped on up to 2 panel edges, rejecting only when the fill leaks into the page background
    private const val EDGE_LEAK_THRESHOLD = 0.35f
    private const val MAX_LEAKED_EDGES = 2
    private const val MAX_TOTAL_BORDER_SHARE = 0.42f
    private const val MIN_AREA_SHARE = 0.25f
    private const val MAX_AREA_SHARE = 0.96f

    /**
     * Returns an alpha array (values 0..255, length [width] * [height]) for the bubble centered in [pixels] (ARGB),
     * or null when no valid bubble/caption contour is found there.
     */
    fun maskAlpha(pixels: IntArray, width: Int, height: Int): IntArray? {
        if (width < 8 || height < 8) return null

        val centerLeft = (width * CENTER_START).toInt()
        val centerRight = (width * CENTER_END).toInt()
        val centerTop = (height * CENTER_START).toInt()
        val centerBottom = (height * CENTER_END).toInt()
        if (centerRight <= centerLeft || centerBottom <= centerTop) return null

        val (bgR, bgG, bgB) = dominantBackgroundColor(pixels, width, centerLeft, centerRight, centerTop, centerBottom)

        val isPaper = BooleanArray(pixels.size) { index ->
            val pixel = pixels[index]
            val dr = ((pixel shr 16) and 0xFF) - bgR
            val dg = ((pixel shr 8) and 0xFF) - bgG
            val db = (pixel and 0xFF) - bgB
            2 * dr * dr + 4 * dg * dg + 3 * db * db <= COLOR_DIST_SQ_LIMIT
        }

        val inside = BooleanArray(pixels.size)
        val queue = IntArray(pixels.size)
        var queued = 0
        for (y in centerTop until centerBottom) {
            for (x in centerLeft until centerRight) {
                val index = y * width + x
                if (isPaper[index] && !inside[index]) {
                    inside[index] = true
                    queue[queued++] = index
                }
            }
        }
        if (queued == 0) return null
        spread(queue, queued, inside, width, height) { isPaper[it] }

        // Flood from outer edges to mark everything outside the bubble; enclosed lettering stays inside
        val outside = BooleanArray(pixels.size)
        queued = 0
        for (x in 0 until width) {
            for (y in intArrayOf(0, height - 1)) {
                val index = y * width + x
                if (!inside[index] && !outside[index]) {
                    outside[index] = true
                    queue[queued++] = index
                }
            }
        }
        for (y in 0 until height) {
            for (x in intArrayOf(0, width - 1)) {
                val index = y * width + x
                if (!inside[index] && !outside[index]) {
                    outside[index] = true
                    queue[queued++] = index
                }
            }
        }
        spread(queue, queued, outside, width, height) { !inside[it] }

        val shape = BooleanArray(pixels.size) { !outside[it] }
        val outlineThickness = max(MIN_OUTLINE, (min(width, height) * OUTLINE_SHARE).roundToInt())
        addOutline(shape, isPaper, width, height, outlineThickness)

        if (!isValidBubbleShape(shape, width, height)) return null

        return featherAlpha(shape, width, height)
    }

    /**
     * Finds the dominant background RGB color in the center of the bubble using a 4-bit-per-channel color histogram,
     * averaging the exact RGB values of pixels in and immediately adjacent to the peak bucket.
     */
    private fun dominantBackgroundColor(
        pixels: IntArray,
        width: Int,
        left: Int,
        right: Int,
        top: Int,
        bottom: Int,
    ): Triple<Int, Int, Int> {
        val hist = IntArray(4096)
        for (y in top until bottom) {
            val row = y * width
            for (x in left until right) {
                val p = pixels[row + x]
                val r4 = (p shr 20) and 0x0F
                val g4 = (p shr 12) and 0x0F
                val b4 = (p shr 4) and 0x0F
                hist[(r4 shl 8) or (g4 shl 4) or b4]++
            }
        }

        var peakBin = 0
        var peakCount = -1
        for (bin in hist.indices) {
            if (hist[bin] > peakCount) {
                peakCount = hist[bin]
                peakBin = bin
            }
        }

        val pr = (peakBin shr 8) and 0x0F
        val pg = (peakBin shr 4) and 0x0F
        val pb = peakBin and 0x0F

        var sumR = 0L
        var sumG = 0L
        var sumB = 0L
        var count = 0L
        for (y in top until bottom) {
            val row = y * width
            for (x in left until right) {
                val p = pixels[row + x]
                val r = (p shr 16) and 0xFF
                val g = (p shr 8) and 0xFF
                val b = p and 0xFF
                val r4 = r shr 4
                val g4 = g shr 4
                val b4 = b shr 4
                if (kotlin.math.abs(r4 - pr) <= 1 && kotlin.math.abs(g4 - pg) <= 1 && kotlin.math.abs(b4 - pb) <= 1) {
                    sumR += r
                    sumG += g
                    sumB += b
                    count++
                }
            }
        }

        return if (count > 0L) {
            Triple((sumR / count).toInt(), (sumG / count).toInt(), (sumB / count).toInt())
        } else {
            Triple((pr shl 4) + 8, (pg shl 4) + 8, (pb shl 4) + 8)
        }
    }

    private inline fun spread(
        queue: IntArray,
        queued: Int,
        marked: BooleanArray,
        width: Int,
        height: Int,
        allowed: (Int) -> Boolean,
    ) {
        var head = 0
        var tail = queued
        while (head < tail) {
            val index = queue[head++]
            val x = index % width
            val y = index / width
            if (x > 0) tail = visit(index - 1, marked, queue, tail, allowed)
            if (x < width - 1) tail = visit(index + 1, marked, queue, tail, allowed)
            if (y > 0) tail = visit(index - width, marked, queue, tail, allowed)
            if (y < height - 1) tail = visit(index + width, marked, queue, tail, allowed)
        }
    }

    private inline fun visit(
        index: Int,
        marked: BooleanArray,
        queue: IntArray,
        tail: Int,
        allowed: (Int) -> Boolean,
    ): Int {
        if (marked[index] || !allowed(index)) return tail
        marked[index] = true
        queue[tail] = index
        return tail + 1
    }

    /** Dilates into non-background pixels adjacent to the shape to include the bubble's inked outline. */
    private fun addOutline(shape: BooleanArray, isPaper: BooleanArray, width: Int, height: Int, thickness: Int) {
        repeat(thickness) {
            val added = mutableListOf<Int>()
            for (index in shape.indices) {
                if (shape[index] || isPaper[index]) continue
                val x = index % width
                val y = index / width
                val touchesShape = (x > 0 && shape[index - 1]) ||
                    (x < width - 1 && shape[index + 1]) ||
                    (y > 0 && shape[index - width]) ||
                    (y < height - 1 && shape[index + width])
                if (touchesShape) added += index
            }
            added.forEach { shape[it] = true }
        }
    }

    private fun isValidBubbleShape(shape: BooleanArray, width: Int, height: Int): Boolean {
        var topHits = 0
        var bottomHits = 0
        var leftHits = 0
        var rightHits = 0

        for (x in 0 until width) {
            if (shape[x]) topHits++
            if (shape[(height - 1) * width + x]) bottomHits++
        }
        for (y in 0 until height) {
            if (shape[y * width]) leftHits++
            if (shape[y * width + width - 1]) rightHits++
        }

        var leakedEdges = 0
        if (topHits.toFloat() / width > EDGE_LEAK_THRESHOLD) leakedEdges++
        if (bottomHits.toFloat() / width > EDGE_LEAK_THRESHOLD) leakedEdges++
        if (leftHits.toFloat() / height > EDGE_LEAK_THRESHOLD) leakedEdges++
        if (rightHits.toFloat() / height > EDGE_LEAK_THRESHOLD) leakedEdges++

        val perimeter = 2 * (width + height)
        val totalBorderShare = (topHits + bottomHits + leftHits + rightHits).toFloat() / perimeter
        val areaShare = shape.count { it }.toFloat() / shape.size

        return leakedEdges <= MAX_LEAKED_EDGES &&
            totalBorderShare < MAX_TOTAL_BORDER_SHARE &&
            areaShare in MIN_AREA_SHARE..MAX_AREA_SHARE
    }

    /** Applies a subtle 3x3 smoothing pass on the boolean mask for crisp, anti-aliased bubble edges. */
    private fun featherAlpha(shape: BooleanArray, width: Int, height: Int): IntArray {
        val alpha = IntArray(shape.size)
        for (y in 0 until height) {
            val y0 = max(0, y - 1)
            val y1 = min(height - 1, y + 1)
            val row = y * width
            for (x in 0 until width) {
                val x0 = max(0, x - 1)
                val x1 = min(width - 1, x + 1)
                var hits = 0
                var total = 0
                for (ny in y0..y1) {
                    val nRow = ny * width
                    for (nx in x0..x1) {
                        if (shape[nRow + nx]) hits++
                        total++
                    }
                }
                // Keep interior solid 255 and smooth only boundary pixels
                val center = shape[row + x]
                alpha[row + x] = when {
                    hits == total -> 255
                    hits == 0 -> 0
                    center -> (160 + (95 * hits) / total).coerceAtMost(255)
                    else -> (140 * hits) / total
                }
            }
        }
        return alpha
    }
}
