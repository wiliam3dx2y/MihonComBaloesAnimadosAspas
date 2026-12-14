package eu.kanade.tachiyomi.ui.reader.viewer.bubble

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import java.nio.FloatBuffer
import kotlin.math.max

/**
 * Finds the speech bubbles of a page with the YOLOX-tiny of https://huggingface.co/drmzero/ascon-bubble, which is
 * Apache-2.0 licensed and kept in the app's assets.
 */
object BubbleDetector {

    private const val MODEL_ASSET = "ascon-bubble-tiny-int8.onnx"

    // What the detector's padding is made of: grey, as in the images it was trained on
    private const val PADDING_VALUE = 114f

    private var session: OrtSession? = null

    /**
     * Returns the bubbles of the page whose encoded image is [imageBytes], in the order they are read and in pixels
     * of that image. This takes a moment, so it doesn't belong on the main thread.
     */
    fun detect(context: Context, imageBytes: ByteArray, rightToLeft: Boolean): List<BubbleBox> {
        val session = session(context)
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
    private fun session(context: Context): OrtSession {
        session?.let { return it }
        val model = context.applicationContext.assets.open(MODEL_ASSET).use { it.readBytes() }
        val options = OrtSession.SessionOptions().apply { setIntraOpNumThreads(2) }
        return OrtEnvironment.getEnvironment().createSession(model, options).also { session = it }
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
     * The piece shrunk to fit the detector's square and put in its top left corner, as three planes of blue, green
     * and red values from 0 to 255, with grey around it.
     */
    private fun pieceToInput(decoder: BitmapRegionDecoder, piece: Piece): FloatArray {
        val size = BubbleLayout.PIECE_SIZE
        val (scaledWidth, scaledHeight) = BubbleLayout.scaledSize(piece)

        // Decodes at the largest reduction that leaves the piece at least as big as the detector's square
        var sampleSize = 1
        val longSide = max(piece.right - piece.left, piece.bottom - piece.top)
        while (longSide / (sampleSize * 2) >= size) sampleSize *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        val region = decoder.decodeRegion(Rect(piece.left, piece.top, piece.right, piece.bottom), options)
        val scaled = if (region.width == scaledWidth && region.height == scaledHeight) {
            region
        } else {
            Bitmap.createScaledBitmap(region, scaledWidth, scaledHeight, true)
        }

        val pixels = IntArray(scaledWidth * scaledHeight)
        scaled.getPixels(pixels, 0, scaledWidth, 0, 0, scaledWidth, scaledHeight)

        val plane = size * size
        val input = FloatArray(3 * plane) { PADDING_VALUE }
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
