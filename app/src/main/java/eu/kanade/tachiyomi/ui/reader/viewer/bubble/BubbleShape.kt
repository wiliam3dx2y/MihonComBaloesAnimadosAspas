package eu.kanade.tachiyomi.ui.reader.viewer.bubble

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Finds the pixels that belong to a speech bubble in an image of it, so the rest can be left out when it is drawn. */
object BubbleShape {

    // The bubble's own colour is taken from the middle of the image, and its paper is whatever stays this close to it
    private const val CENTER_START = 0.3f
    private const val CENTER_END = 0.7f
    private const val PAPER_TOLERANCE = 45

    // The outline is as thick as this share of the image's shorter side, at most
    private const val OUTLINE_SHARE = 0.03f
    private const val MIN_OUTLINE = 2

    // A shape that leaks out of the image or fills very little of it was not a closed bubble
    private const val MAX_BORDER_SHARE = 0.03f
    private const val MIN_AREA_SHARE = 0.35f
    private const val MAX_AREA_SHARE = 0.97f

    /**
     * Returns, for each pixel of [pixels] (ARGB, [width] by [height]), whether it is inside the bubble in the
     * middle of the image or on its outline, or null when no closed bubble is found there. The bubble has to sit
     * inside the image with a little room around it.
     */
    fun mask(pixels: IntArray, width: Int, height: Int): BooleanArray? {
        val brightness = IntArray(pixels.size) { index ->
            val pixel = pixels[index]
            (299 * ((pixel shr 16) and 0xFF) + 587 * ((pixel shr 8) and 0xFF) + 114 * (pixel and 0xFF)) / 1000
        }

        val centerLeft = (width * CENTER_START).toInt()
        val centerRight = (width * CENTER_END).toInt()
        val centerTop = (height * CENTER_START).toInt()
        val centerBottom = (height * CENTER_END).toInt()
        if (centerRight <= centerLeft || centerBottom <= centerTop) return null

        val paper = paperBrightness(brightness, width, centerLeft, centerRight, centerTop, centerBottom)
        val isPaper = BooleanArray(pixels.size) { abs(brightness[it] - paper) <= PAPER_TOLERANCE }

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
        spread(queue, queued, inside, width, height) { isPaper[it] }

        // Whatever the paper does not reach but is walled in by it, like the letters, is part of the bubble too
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

        addOutline(shape, isPaper, width, height, max(MIN_OUTLINE, (min(width, height) * OUTLINE_SHARE).roundToInt()))

        return shape.takeIf { isClosedBubble(it, width, height) }
    }

    /** The brightness of the paper: the middle of the brighter half of the pixels in the centre. */
    private fun paperBrightness(
        brightness: IntArray,
        width: Int,
        left: Int,
        right: Int,
        top: Int,
        bottom: Int,
    ): Int {
        val center = IntArray((right - left) * (bottom - top))
        var count = 0
        for (y in top until bottom) {
            for (x in left until right) center[count++] = brightness[y * width + x]
        }
        center.sort()
        return center[center.size / 2 + (center.size - center.size / 2) / 2]
    }

    /** Marks every pixel that [allowed] lets through and that touches a marked one, from the [queue] of those first. */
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

    /** Takes in the dark pixels within [thickness] of the shape, which are the bubble's outline. */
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

    private fun isClosedBubble(shape: BooleanArray, width: Int, height: Int): Boolean {
        var onBorder = 0
        for (x in 0 until width) {
            if (shape[x]) onBorder++
            if (shape[(height - 1) * width + x]) onBorder++
        }
        for (y in 0 until height) {
            if (shape[y * width]) onBorder++
            if (shape[y * width + width - 1]) onBorder++
        }
        val perimeter = 2 * (width + height)
        val areaShare = shape.count { it }.toFloat() / shape.size
        return onBorder < MAX_BORDER_SHARE * perimeter && areaShare > MIN_AREA_SHARE && areaShare < MAX_AREA_SHARE
    }
}
