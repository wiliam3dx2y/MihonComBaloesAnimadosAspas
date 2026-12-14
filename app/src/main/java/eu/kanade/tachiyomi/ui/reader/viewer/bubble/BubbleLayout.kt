package eu.kanade.tachiyomi.ui.reader.viewer.bubble

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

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

/** A part of the page, in pixels of its image, that the detector looks at in one go. */
data class Piece(val left: Int, val top: Int, val right: Int, val bottom: Int)

/**
 * The parts of finding speech bubbles that don't touch Android: cutting a page into pieces for the detector, reading
 * its output, and putting the bubbles in reading order. The detector is the YOLOX-tiny of
 * https://huggingface.co/drmzero/ascon-bubble.
 */
object BubbleLayout {

    /** The side of the square the detector takes. */
    const val PIECE_SIZE = 448

    /** The number of anchors the detector gives a score and a box for, and the values it gives for each. */
    const val ANCHORS = 4116
    const val VALUES_PER_ANCHOR = 8

    private const val MIN_SCORE = 0.4f
    private const val OVERLAP_IOU = 0.5f
    private const val PIECE_OVERLAP = 0.5f
    private const val SINGLE_PIECE_RATIO = 1.15f
    private const val NESTED_SHARE = 0.7f
    private const val CAPTION_SHARE = 0.5f
    private const val MIN_GAP_OF_HEIGHT = 0.004f
    private const val ROW_SHARE = 0.4f
    private const val STACKED_WIDTH_SHARE = 0.65f

    /**
     * Cuts a page into squares of its shorter side along its longer one, each overlapping the one before by half, so
     * the text keeps its size when a piece is shrunk to [PIECE_SIZE]. A page that is nearly square is one piece.
     */
    fun pieces(width: Int, height: Int): List<Piece> {
        val side = min(width, height)
        val length = max(width, height)
        if (length <= side * SINGLE_PIECE_RATIO) return listOf(Piece(0, 0, width, height))

        val step = (side * (1 - PIECE_OVERLAP)).toInt()
        val pieces = mutableListOf<Piece>()
        var position = 0
        while (true) {
            val end = min(position + side, length)
            val start = max(0, end - side)
            pieces += if (height >= width) Piece(0, start, width, end) else Piece(start, 0, end, height)
            if (end >= length) break
            position += step
        }
        return pieces
    }

    /** The scale a [piece] is shrunk or enlarged by to fit in the detector's square, keeping its proportions. */
    fun scaleOf(piece: Piece): Float = PIECE_SIZE.toFloat() / max(piece.right - piece.left, piece.bottom - piece.top)

    /** The size [piece] has once scaled, which is the part of the square that holds the image. */
    fun scaledSize(piece: Piece): Pair<Int, Int> {
        val scale = scaleOf(piece)
        return Pair(
            ((piece.right - piece.left) * scale).roundToInt(),
            ((piece.bottom - piece.top) * scale).roundToInt(),
        )
    }

    /**
     * Reads the detector's [output] for [piece]: for each anchor, the centre, width and height of a box in the
     * detector's square, how sure it is of there being anything, then a score for each of the three kinds. The
     * boxes it returns are in pixels of the page's image.
     */
    fun decode(output: FloatArray, piece: Piece): List<Detection> {
        val scale = scaleOf(piece)
        val detections = mutableListOf<Detection>()
        for (anchor in 0 until ANCHORS) {
            val row = anchor * VALUES_PER_ANCHOR
            val objectness = output[row + 4]
            var bestKind = 0
            var bestKindScore = output[row + 5]
            for (kind in 1..2) {
                if (output[row + 5 + kind] > bestKindScore) {
                    bestKind = kind
                    bestKindScore = output[row + 5 + kind]
                }
            }
            val score = objectness * bestKindScore
            if (score < MIN_SCORE) continue

            val centerX = output[row]
            val centerY = output[row + 1]
            val halfWidth = output[row + 2] / 2
            val halfHeight = output[row + 3] / 2
            detections += Detection(
                box = BubbleBox(
                    left = (centerX - halfWidth) / scale + piece.left,
                    top = (centerY - halfHeight) / scale + piece.top,
                    right = (centerX + halfWidth) / scale + piece.left,
                    bottom = (centerY + halfHeight) / scale + piece.top,
                ),
                score = score,
                kind = DetectionKind.entries[bestKind],
            )
        }
        return detections
    }

    /**
     * Keeps the surest of the boxes of one kind that overlap too much, which the pieces overlapping each other and
     * the detector itself both give. [pageWidth] and [pageHeight] bring boxes that stick out back onto the page.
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

    /**
     * Splits the boxes where a band across the page, or a column down it, holds none, the way panels are laid out:
     * bands first, from the top, then columns, from the right or the left, each cut the same way in turn.
     */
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

    /**
     * Puts boxes that no band or column separates in rows from the top, boxes that share enough of their height
     * being in one row, and each row from the right or from the left.
     */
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

    /** How much of the lower of the two heights the boxes share, from 0 to 1. */
    private fun sharedHeight(a: BubbleBox, b: BubbleBox): Float {
        val shared = max(0f, min(a.bottom, b.bottom) - max(a.top, b.top))
        val lower = min(a.height, b.height)
        return if (lower > 0f) shared / lower else 0f
    }

    /** How much of the narrower of the two widths the boxes share, from 0 to 1. */
    private fun sharedWidth(a: BubbleBox, b: BubbleBox): Float {
        val shared = max(0f, min(a.right, b.right) - max(a.left, b.left))
        val narrower = min(a.width, b.width)
        return if (narrower > 0f) shared / narrower else 0f
    }

    /** The middles of the gaps, at least [minGap] wide, between the [spans] that none of them crosses. */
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
