package eu.kanade.tachiyomi.ui.reader.viewer.bubble

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences.BubbleDetectorModel
import java.nio.FloatBuffer
import java.nio.LongBuffer
import kotlin.math.max
import kotlin.math.min

/**
 * Finds the speech bubbles of a page on-device using ONNX Runtime. Supports two Apache-2.0 models bundled in assets:
 * - RT-DETR v4-s INT8 from https://huggingface.co/ogkalu/comic-text-and-bubble-detector (default, full-page 640x640)
 * - YOLOX-tiny INT8 from https://huggingface.co/drmzero/ascon-bubble (faster tiled 448x448 fallback)
 */
object BubbleDetector {

    private const val RTDETR_ASSET = "ogkalu-detector-v4-s-int8.onnx"
    private const val RTDETR_INPUT_SIZE = 640
    private const val RTDETR_MIN_SCORE = 0.35f

    private const val YOLOX_ASSET = "ascon-bubble-tiny-int8.onnx"
    private const val YOLOX_PADDING_VALUE = 114f

    private var rtdetrSession: OrtSession? = null
    private var yoloxSession: OrtSession? = null

    /**
     * Returns the bubbles of the page whose encoded image is [imageBytes], in the order they are read and in pixels
     * of that image. This takes a moment, so it doesn't belong on the main thread.
     */
    fun detect(
        context: Context,
        imageBytes: ByteArray,
        rightToLeft: Boolean,
        model: BubbleDetectorModel = BubbleDetectorModel.RTDETR_V4,
    ): List<BubbleBox> {
        return when (model) {
            BubbleDetectorModel.RTDETR_V4 -> detectWithRtDetr(context, imageBytes, rightToLeft)
            BubbleDetectorModel.YOLOX_TINY -> detectWithYolox(context, imageBytes, rightToLeft)
        }
    }

    private fun detectWithRtDetr(context: Context, imageBytes: ByteArray, rightToLeft: Boolean): List<BubbleBox> {
        val session = sessionFor(context, BubbleDetectorModel.RTDETR_V4)

        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(imageBytes, 0, imageBytes.size, boundsOpts)
        val width = boundsOpts.outWidth
        val height = boundsOpts.outHeight
        if (width <= 0 || height <= 0) return emptyList()

        // Decode downsampled close to 640px for fast, low-memory resize
        var sampleSize = 1
        while (min(width, height) / (sampleSize * 2) >= RTDETR_INPUT_SIZE) {
            sampleSize *= 2
        }
        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        val decoded = BitmapFactory.decodeByteArray(imageBytes, 0, imageBytes.size, decodeOpts) ?: return emptyList()
        val resized = if (decoded.width == RTDETR_INPUT_SIZE && decoded.height == RTDETR_INPUT_SIZE) {
            decoded
        } else {
            Bitmap.createScaledBitmap(decoded, RTDETR_INPUT_SIZE, RTDETR_INPUT_SIZE, true).also {
                decoded.recycle()
            }
        }

        val input = try {
            bitmapToRgbNormalizedNchw(resized)
        } finally {
            resized.recycle()
        }

        val env = OrtEnvironment.getEnvironment()
        val imgShape = longArrayOf(1, 3, RTDETR_INPUT_SIZE.toLong(), RTDETR_INPUT_SIZE.toLong())
        val sizeShape = longArrayOf(1, 2)
        // Graph verified: orig_target_sizes is tiled [w, h, w, h] directly onto [x1, y1, x2, y2]
        val origSizes = longArrayOf(width.toLong(), height.toLong())

        val detections = mutableListOf<Detection>()
        OnnxTensor.createTensor(env, FloatBuffer.wrap(input), imgShape).use { imgTensor ->
            OnnxTensor.createTensor(env, LongBuffer.wrap(origSizes), sizeShape).use { sizeTensor ->
                val inputs = mapOf(
                    "images" to imgTensor,
                    "orig_target_sizes" to sizeTensor,
                )
                session.run(inputs).use { result ->
                    val labelsBuf = (result.get("labels").get() as OnnxTensor).longBuffer
                    val boxesBuf = (result.get("boxes").get() as OnnxTensor).floatBuffer
                    val scoresBuf = (result.get("scores").get() as OnnxTensor).floatBuffer

                    val count = scoresBuf.remaining()
                    val labels = LongArray(labelsBuf.remaining()).also { labelsBuf.get(it) }
                    val boxes = FloatArray(boxesBuf.remaining()).also { boxesBuf.get(it) }
                    val scores = FloatArray(count).also { scoresBuf.get(it) }

                    for (i in 0 until count) {
                        val score = scores[i]
                        if (score < RTDETR_MIN_SCORE) continue
                        val kindIdx = labels.getOrNull(i)?.toInt() ?: continue
                        val kind = DetectionKind.entries.getOrNull(kindIdx) ?: continue
                        val base = i * 4
                        if (base + 3 >= boxes.size) break
                        val x1 = boxes[base]
                        val y1 = boxes[base + 1]
                        val x2 = boxes[base + 2]
                        val y2 = boxes[base + 3]
                        if (x2 <= x1 || y2 <= y1) continue
                        detections += Detection(
                            box = BubbleBox(x1, y1, x2, y2),
                            score = score,
                            kind = kind,
                        )
                    }
                }
            }
        }

        return BubbleLayout.readingOrder(
            BubbleLayout.suppressOverlaps(detections, width, height),
            rightToLeft,
            height,
        )
    }

    private fun bitmapToRgbNormalizedNchw(bitmap: Bitmap): FloatArray {
        val w = bitmap.width
        val h = bitmap.height
        val plane = w * h
        val pixels = IntArray(plane)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        val out = FloatArray(3 * plane)
        val inv255 = 1f / 255f
        for (i in 0 until plane) {
            val p = pixels[i]
            out[i] = ((p shr 16) and 0xFF) * inv255
            out[plane + i] = ((p shr 8) and 0xFF) * inv255
            out[2 * plane + i] = (p and 0xFF) * inv255
        }
        return out
    }

    private fun detectWithYolox(context: Context, imageBytes: ByteArray, rightToLeft: Boolean): List<BubbleBox> {
        val session = sessionFor(context, BubbleDetectorModel.YOLOX_TINY)
        val decoder = BitmapRegionDecoder.newInstance(imageBytes, 0, imageBytes.size)
        try {
            val width = decoder.width
            val height = decoder.height
            val detections = BubbleLayout.pieces(width, height).flatMap { piece ->
                BubbleLayout.decode(detectInPiece(session, decoder, piece), piece)
            }
            return BubbleLayout.readingOrder(
                BubbleLayout.suppressOverlaps(detections, width, height),
                rightToLeft,
                height,
            )
        } finally {
            decoder.recycle()
        }
    }

    @Synchronized
    private fun sessionFor(context: Context, model: BubbleDetectorModel): OrtSession {
        return when (model) {
            BubbleDetectorModel.RTDETR_V4 -> rtdetrSession ?: createSession(context, RTDETR_ASSET).also {
                rtdetrSession = it
            }
            BubbleDetectorModel.YOLOX_TINY -> yoloxSession ?: createSession(context, YOLOX_ASSET).also {
                yoloxSession = it
            }
        }
    }

    private fun createSession(context: Context, assetName: String): OrtSession {
        val bytes = context.applicationContext.assets.open(assetName).use { it.readBytes() }
        val options = OrtSession.SessionOptions().apply { setIntraOpNumThreads(2) }
        return OrtEnvironment.getEnvironment().createSession(bytes, options)
    }

    private fun detectInPiece(session: OrtSession, decoder: BitmapRegionDecoder, piece: Piece): FloatArray {
        val input = pieceToInput(decoder, piece)
        val shape = longArrayOf(1, 3, BubbleLayout.PIECE_SIZE.toLong(), BubbleLayout.PIECE_SIZE.toLong())
        OnnxTensor.createTensor(OrtEnvironment.getEnvironment(), FloatBuffer.wrap(input), shape).use { tensor ->
            session.run(mapOf(session.inputNames.first() to tensor)).use { result ->
                val output = (result[0] as OnnxTensor).floatBuffer
                return FloatArray(output.remaining()).also { output.get(it) }
            }
        }
    }

    /**
     * The piece shrunk to fit the YOLOX detector's square and put in its top left corner, as three planes of blue,
     * green and red values from 0 to 255, with grey around it.
     */
    private fun pieceToInput(decoder: BitmapRegionDecoder, piece: Piece): FloatArray {
        val size = BubbleLayout.PIECE_SIZE
        val (scaledWidth, scaledHeight) = BubbleLayout.scaledSize(piece)

        var sampleSize = 1
        val longSide = max(piece.right - piece.left, piece.bottom - piece.top)
        while (longSide / (sampleSize * 2) >= size) sampleSize *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        val region = decoder.decodeRegion(Rect(piece.left, piece.top, piece.right, piece.bottom), options)
        val scaled = if (region.width == scaledWidth && region.height == scaledHeight) {
            region
        } else {
            Bitmap.createScaledBitmap(region, scaledWidth, scaledHeight, true).also {
                region.recycle()
            }
        }

        val pixels = IntArray(scaledWidth * scaledHeight)
        try {
            scaled.getPixels(pixels, 0, scaledWidth, 0, 0, scaledWidth, scaledHeight)
        } finally {
            scaled.recycle()
        }

        val plane = size * size
        val input = FloatArray(3 * plane) { YOLOX_PADDING_VALUE }
        for (y in 0 until scaledHeight) {
            for (x in 0 until scaledWidth) {
                val pixel = pixels[y * scaledWidth + x]
                val index = y * size + x
                input[index] = (pixel and 0xFF).toFloat()
                input[plane + index] = ((pixel shr 8) and 0xFF).toFloat()
                input[2 * plane + index] = ((pixel shr 16) and 0xFF).toFloat()
            }
        }
        return input
    }
}
