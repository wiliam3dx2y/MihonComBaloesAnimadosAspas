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
 * Persists manual bubble edits (reordering, additions, deletions) per chapter and page under the app's private
 * storage so corrections survive reopening the chapter.
 */
object BubbleEditStore {

    private const val DIR_NAME = "bubble_edits"

    private val lock = Any()
    private val chapterCache = mutableMapOf<Long, MutableMap<String, List<BubbleBox>>>()

    suspend fun load(context: Context, chapterId: Long, pageKey: String): List<BubbleBox>? {
        return withContext(Dispatchers.IO) {
            synchronized(lock) {
                loadChapterLocked(context, chapterId)[pageKey]
            }
        }
    }

    suspend fun save(context: Context, chapterId: Long, pageKey: String, bubbles: List<BubbleBox>) {
        withContext(Dispatchers.IO) {
            synchronized(lock) {
                val chapterMap = loadChapterLocked(context, chapterId)
                chapterMap[pageKey] = bubbles.toList()
                writeChapterLocked(context, chapterId, chapterMap)
            }
        }
    }

    suspend fun clear(context: Context, chapterId: Long, pageKey: String) {
        withContext(Dispatchers.IO) {
            synchronized(lock) {
                val chapterMap = loadChapterLocked(context, chapterId)
                if (chapterMap.remove(pageKey) != null) {
                    writeChapterLocked(context, chapterId, chapterMap)
                }
            }
        }
    }

    private fun chapterFile(context: Context, chapterId: Long): File {
        val dir = File(context.filesDir, DIR_NAME)
        if (!dir.exists()) dir.mkdirs()
        return File(dir, "ch_$chapterId.json")
    }

    private fun loadChapterLocked(context: Context, chapterId: Long): MutableMap<String, List<BubbleBox>> {
        chapterCache[chapterId]?.let { return it }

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
                logcat(LogPriority.ERROR, e) { "Failed to read bubble edits for chapter $chapterId" }
            }
        }
        chapterCache[chapterId] = map
        return map
    }

    private fun writeChapterLocked(context: Context, chapterId: Long, map: Map<String, List<BubbleBox>>) {
        val file = chapterFile(context, chapterId)
        if (map.isEmpty()) {
            file.delete()
            return
        }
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
            logcat(LogPriority.ERROR, e) { "Failed to write bubble edits for chapter $chapterId" }
        }
    }
}
