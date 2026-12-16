package eu.kanade.tachiyomi.ui.reader.viewer.bubble

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.nio.FloatBuffer
import java.nio.LongBuffer
import kotlin.math.min

/**
 * Finds the speech bubbles and captions of a page on-device using the Apache-2.0 RT-DETR v4-s INT8 model from
 * https://huggingface.co/ogkalu/comic-text-and-bubble-detector bundled in the app's assets.
 */
object BubbleDetector {

    private const val MODEL_ASSET = "ogkalu-detector-v4-s-int8.onnx"
    private const val INPUT_SIZE = 640
    private const val MIN_SCORE = 0.35f

    private var session: OrtSession? = null

    /**
     * Returns the bubbles of the page whose encoded image is [imageBytes], in the order they are read and in pixels
     * of that image. This takes a moment, so it doesn't belong on the main thread.
     */
    fun detect(context: Context, imageBytes: ByteArray, rightToLeft: Boolean): List<BubbleBox> {
        val session = session(context)

        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(imageBytes, 0, imageBytes.size, boundsOpts)
        val width = boundsOpts.outWidth
        val height = boundsOpts.outHeight
        if (width <= 0 || height <= 0) return emptyList()

        // Decode downsampled close to 640px for fast, low-memory resize
        var sampleSize = 1
        while (min(width, height) / (sampleSize * 2) >= INPUT_SIZE) {
            sampleSize *= 2
        }
        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        val decoded = BitmapFactory.decodeByteArray(imageBytes, 0, imageBytes.size, decodeOpts) ?: return emptyList()
        val resized = if (decoded.width == INPUT_SIZE && decoded.height == INPUT_SIZE) {
            decoded
        } else {
            Bitmap.createScaledBitmap(decoded, INPUT_SIZE, INPUT_SIZE, true).also {
                decoded.recycle()
            }
        }

        val input = try {
            bitmapToRgbNormalizedNchw(resized)
        } finally {
            resized.recycle()
        }

        val env = OrtEnvironment.getEnvironment()
        val imgShape = longArrayOf(1, 3, INPUT_SIZE.toLong(), INPUT_SIZE.toLong())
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
                        if (score < MIN_SCORE) continue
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

    @Synchronized
    private fun session(context: Context): OrtSession {
        session?.let { return it }
        val bytes = context.applicationContext.assets.open(MODEL_ASSET).use { it.readBytes() }
        val options = OrtSession.SessionOptions().apply { setIntraOpNumThreads(2) }
        return OrtEnvironment.getEnvironment().createSession(bytes, options).also { session = it }
    }
}
