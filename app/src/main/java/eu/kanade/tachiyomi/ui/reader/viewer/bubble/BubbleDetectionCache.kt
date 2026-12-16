package eu.kanade.tachiyomi.ui.reader.viewer.bubble

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import logcat.LogPriority
import org.json.JSONArray
import org.json.JSONObject
import tachiyomi.core.common.util.system.logcat
import java.io.File

/**
 * Caches automatic RT-DETR v4 speech-bubble detections on disk per chapter and page so revisiting a page
 * (or reopening a chapter) skips ONNX inference and opens immediately.
 */
object BubbleDetectionCache {

    private const val DIR_NAME = "bubble_detection_cache"

    private val lock = Any()
    private val cache = mutableMapOf<Long, MutableMap<String, List<BubbleBox>>>()

    suspend fun load(
        context: Context,
        chapterId: Long,
        pageKey: String,
    ): List<BubbleBox>? {
        return withContext(Dispatchers.IO) {
            synchronized(lock) {
                loadChapterLocked(context, chapterId)[pageKey]
            }
        }
    }

    suspend fun save(
        context: Context,
        chapterId: Long,
        pageKey: String,
        boxes: List<BubbleBox>,
    ) {
        withContext(Dispatchers.IO) {
            synchronized(lock) {
                val chapterMap = loadChapterLocked(context, chapterId)
                chapterMap[pageKey] = boxes.toList()
                writeChapterLocked(context, chapterId, chapterMap)
            }
        }
    }

    private fun chapterFile(context: Context, chapterId: Long): File {
        val dir = File(context.cacheDir, DIR_NAME)
        if (!dir.exists()) dir.mkdirs()
        return File(dir, "rtdetr_v4_ch_$chapterId.json")
    }

    private fun loadChapterLocked(
        context: Context,
        chapterId: Long,
    ): MutableMap<String, List<BubbleBox>> {
        cache[chapterId]?.let { return it }

        val map = mutableMapOf<String, List<BubbleBox>>()
        val file = chapterFile(context, chapterId)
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
                logcat(LogPriority.ERROR, e) { "Failed to read bubble detection cache for chapter $chapterId" }
            }
        }
        cache[chapterId] = map
        return map
    }

    private fun writeChapterLocked(
        context: Context,
        chapterId: Long,
        map: Map<String, List<BubbleBox>>,
    ) {
        val file = chapterFile(context, chapterId)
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
            logcat(LogPriority.ERROR, e) { "Failed to write bubble detection cache for chapter $chapterId" }
        }
    }
}
