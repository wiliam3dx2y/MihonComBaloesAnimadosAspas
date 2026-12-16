package eu.kanade.tachiyomi.ui.reader.viewer.bubble

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** A box in pixels of a page's image. */
data class BubbleBox(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width get() = right - left
    val height get() = bottom - top
    val area get() = max(0f, width) * max(0f, height)
    val centerX get() = (left + right) / 2
    val centerY get() = (top + bottom) / 2

    fun overlapArea(other: BubbleBox): Float {
        val overlapWidth = min(right, other.right) - max(left, other.left)
        val overlapHeight = min(bottom, other.bottom) - max(top, other.top)
        return max(0f, overlapWidth) * max(0f, overlapHeight)
    }
}

enum class DetectionKind { BUBBLE, TEXT_IN_BUBBLE, TEXT_FREE }

class Detection(val box: BubbleBox, val score: Float, val kind: DetectionKind)

/**
 * Post-processing and reading-order sorting for detected speech bubbles and captions (independent of Android views).
 */
object BubbleLayout {

    private const val OVERLAP_IOU = 0.5f
    private const val NESTED_SHARE = 0.7f
    private const val CAPTION_SHARE = 0.5f
    private const val MIN_GAP_OF_HEIGHT = 0.004f
    private const val ROW_SHARE = 0.4f
    private const val STACKED_WIDTH_SHARE = 0.65f

    /**
     * Keeps the surest of overlapping boxes of the same kind and clamps boxes within [pageWidth] x [pageHeight].
     */
    fun suppressOverlaps(detections: List<Detection>, pageWidth: Int, pageHeight: Int): List<Detection> {
        val kept = mutableListOf<Detection>()
        for (kind in DetectionKind.entries) {
            val ofKind = detections.filter { it.kind == kind }.sortedByDescending { it.score }
            val keptOfKind = mutableListOf<Detection>()
            for (candidate in ofKind) {
                val overlapsKept = keptOfKind.any { intersectionOverUnion(it.box, candidate.box) > OVERLAP_IOU }
                if (!overlapsKept) keptOfKind += candidate
            }
            kept += keptOfKind
        }
        return kept.map {
            val box = it.box
            Detection(
                BubbleBox(
                    max(0f, box.left),
                    max(0f, box.top),
                    min(pageWidth.toFloat(), box.right),
                    min(pageHeight.toFloat(), box.bottom),
                ),
                it.score,
                it.kind,
            )
        }
    }

    /**
     * The bubbles of a page in the order they are read: speech bubbles, and the boxes of text on their own that
     * have no bubble around them, such as captions. Lettering outside any bubble, like titles and sound effects,
     * is left out. [rightToLeft] is for manga, which is read from the right.
     */
    fun readingOrder(detections: List<Detection>, rightToLeft: Boolean, pageHeight: Int): List<BubbleBox> {
        val bubbles = detections.filter { it.kind == DetectionKind.BUBBLE }.map { it.box }
        val captions = detections
            .filter { it.kind == DetectionKind.TEXT_IN_BUBBLE }
            .map { it.box }
            .filter { text -> bubbles.none { it.overlapArea(text) / text.area > CAPTION_SHARE } }

        val all = bubbles + captions
        // A smaller box mostly inside a larger one is the detector seeing the same bubble twice
        val units = all.filter { box ->
            all.none { other -> other.area > box.area && other.overlapArea(box) / box.area > NESTED_SHARE }
        }
        return sortReadingOrder(units, rightToLeft, pageHeight)
    }

    /**
     * Sorts [boxes] into reading order: top-right first for manga ([rightToLeft] = true) or top-left first for
     * western comics/HQs ([rightToLeft] = false).
     */
    fun sortReadingOrder(boxes: List<BubbleBox>, rightToLeft: Boolean, pageHeight: Int): List<BubbleBox> {
        return cutAndSort(boxes, rightToLeft, max(2f, pageHeight * MIN_GAP_OF_HEIGHT))
    }

    private fun intersectionOverUnion(a: BubbleBox, b: BubbleBox): Float {
        val intersection = a.overlapArea(b)
        val union = a.area + b.area - intersection
        return if (union > 0f) intersection / union else 0f
    }

    private fun cutAndSort(boxes: List<BubbleBox>, rightToLeft: Boolean, minGap: Float): List<BubbleBox> {
        if (boxes.size <= 1) return boxes

        val bandCuts = emptyBands(boxes.map { it.top to it.bottom }, minGap)
        if (bandCuts.isNotEmpty()) {
            val meanCenter = boxes.map { it.centerY }.average().toFloat()
            val cut = bandCuts.minBy { abs(it - meanCenter) }
            val above = boxes.filter { it.centerY < cut }
            val below = boxes.filter { it.centerY >= cut }
            if (above.isNotEmpty() && below.isNotEmpty()) {
                return cutAndSort(above, rightToLeft, minGap) + cutAndSort(below, rightToLeft, minGap)
            }
        }

        val columnCuts = emptyBands(boxes.map { it.left to it.right }, minGap)
        if (columnCuts.isNotEmpty()) {
            val meanCenter = boxes.map { it.centerX }.average().toFloat()
            val cut = columnCuts.minBy { abs(it - meanCenter) }
            val before = boxes.filter { it.centerX < cut }
            val after = boxes.filter { it.centerX >= cut }
            if (before.isNotEmpty() && after.isNotEmpty()) {
                val (first, second) = if (rightToLeft) after to before else before to after
                return cutAndSort(first, rightToLeft, minGap) + cutAndSort(second, rightToLeft, minGap)
            }
        }

        return sortInRows(boxes, rightToLeft)
    }

    private fun sortInRows(boxes: List<BubbleBox>, rightToLeft: Boolean): List<BubbleBox> {
        val rows = mutableListOf<MutableList<BubbleBox>>()
        for (box in boxes.sortedBy { it.top }) {
            val lastRow = rows.lastOrNull()
            val sameRow = lastRow != null &&
                lastRow.any { sharedHeight(it, box) > ROW_SHARE } &&
                lastRow.none { sharedWidth(it, box) > STACKED_WIDTH_SHARE }
            if (sameRow) {
                lastRow += box
            } else {
                rows += mutableListOf(box)
            }
        }
        return rows.flatMap { row ->
            if (rightToLeft) row.sortedByDescending { it.centerX } else row.sortedBy { it.centerX }
        }
    }

    private fun sharedHeight(a: BubbleBox, b: BubbleBox): Float {
        val shared = max(0f, min(a.bottom, b.bottom) - max(a.top, b.top))
        val lower = min(a.height, b.height)
        return if (lower > 0f) shared / lower else 0f
    }

    private fun sharedWidth(a: BubbleBox, b: BubbleBox): Float {
        val shared = max(0f, min(a.right, b.right) - max(a.left, b.left))
        val narrower = min(a.width, b.width)
        return if (narrower > 0f) shared / narrower else 0f
    }

    private fun emptyBands(spans: List<Pair<Float, Float>>, minGap: Float): List<Float> {
        val sorted = spans.sortedBy { it.first }
        val cuts = mutableListOf<Float>()
        var reach = sorted.first().second
        for ((start, end) in sorted.drop(1)) {
            if (start - reach >= minGap) cuts += (reach + start) / 2
            reach = max(reach, end)
        }
        return cuts
    }
}
