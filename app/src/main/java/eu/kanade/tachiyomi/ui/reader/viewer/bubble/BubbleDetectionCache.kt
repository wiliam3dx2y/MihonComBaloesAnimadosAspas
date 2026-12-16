package eu.kanade.tachiyomi.ui.reader.viewer.bubble

import android.content.Context
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences.BubbleDetectorModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import logcat.LogPriority
import org.json.JSONArray
import org.json.JSONObject
import tachiyomi.core.common.util.system.logcat
import java.io.File

/**
 * Caches automatic speech-bubble detections on disk per detector model, chapter, and page so revisiting a page
 * (or reopening a chapter) skips ONNX inference and opens immediately.
 */
object BubbleDetectionCache {

    private const val DIR_NAME = "bubble_detection_cache"

    private val lock = Any()
    private val cache = mutableMapOf<String, MutableMap<String, List<BubbleBox>>>()

    suspend fun load(
        context: Context,
        model: BubbleDetectorModel,
        chapterId: Long,
        pageKey: String,
    ): List<BubbleBox>? {
        return withContext(Dispatchers.IO) {
            synchronized(lock) {
                loadBucketLocked(context, model, chapterId)[pageKey]
            }
        }
    }

    suspend fun save(
        context: Context,
        model: BubbleDetectorModel,
        chapterId: Long,
        pageKey: String,
        boxes: List<BubbleBox>,
    ) {
        withContext(Dispatchers.IO) {
            synchronized(lock) {
                val bucket = loadBucketLocked(context, model, chapterId)
                bucket[pageKey] = boxes.toList()
                writeBucketLocked(context, model, chapterId, bucket)
            }
        }
    }

    private fun bucketKey(model: BubbleDetectorModel, chapterId: Long): String = "${model.name}_$chapterId"

    private fun bucketFile(context: Context, model: BubbleDetectorModel, chapterId: Long): File {
        val dir = File(context.cacheDir, DIR_NAME)
        if (!dir.exists()) dir.mkdirs()
        return File(dir, "${model.name.lowercase()}_ch_$chapterId.json")
    }

    private fun loadBucketLocked(
        context: Context,
        model: BubbleDetectorModel,
        chapterId: Long,
    ): MutableMap<String, List<BubbleBox>> {
        val bKey = bucketKey(model, chapterId)
        cache[bKey]?.let { return it }

        val map = mutableMapOf<String, List<BubbleBox>>()
        val file = bucketFile(context, model, chapterId)
        if (file.isFile) {
            try {
                val root = JSONObject(file.readText())
                val keys = root.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val array = root.optJSONArray(key) ?: continue
                    val boxes = ArrayList<BubbleBox>(array.length())
                    for (i in 0 until array.length()) {
                        val obj = array.optJSONObject(i) ?: continue
                        boxes += BubbleBox(
                            left = obj.optDouble("l", 0.0).toFloat(),
                            top = obj.optDouble("t", 0.0).toFloat(),
                            right = obj.optDouble("r", 0.0).toFloat(),
                            bottom = obj.optDouble("b", 0.0).toFloat(),
                        )
                    }
                    map[key] = boxes
                }
            } catch (e: Throwable) {
                logcat(LogPriority.ERROR, e) { "Failed to read bubble detection cache for $bKey" }
            }
        }
        cache[bKey] = map
        return map
    }

    private fun writeBucketLocked(
        context: Context,
        model: BubbleDetectorModel,
        chapterId: Long,
        map: Map<String, List<BubbleBox>>,
    ) {
        val file = bucketFile(context, model, chapterId)
        try {
            val root = JSONObject()
            for ((pageKey, boxes) in map) {
                val array = JSONArray()
                for (box in boxes) {
                    array.put(
                        JSONObject().apply {
                            put("l", box.left.toDouble())
                            put("t", box.top.toDouble())
                            put("r", box.right.toDouble())
                            put("b", box.bottom.toDouble())
                        },
                    )
                }
                root.put(pageKey, array)
            }
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(root.toString())
            if (!tmp.renameTo(file)) {
                file.writeText(root.toString())
                tmp.delete()
            }
        } catch (e: Throwable) {
            logcat(LogPriority.ERROR, e) { "Failed to write bubble detection cache for ${bucketKey(model, chapterId)}" }
        }
    }
}
