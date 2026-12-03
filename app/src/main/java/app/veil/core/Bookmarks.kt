package app.veil.core

import android.content.Context
import androidx.compose.runtime.mutableStateListOf
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class Bookmark(val title: String, val url: String, val folder: String = "")

/** Ordinary bookmarks, shown on the home page. Saved only when you tap the star. */
class Bookmarks(context: Context) {
    private val file = File(context.filesDir, "bookmarks.json")
    val items = mutableStateListOf<Bookmark>()
    val folders: List<String> get() = items.map { it.folder.trim() }.filter { it.isNotEmpty() }.distinct().sorted()

    init {
        runCatching {
            if (file.exists()) {
                val arr = JSONArray(file.readText())
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    items += Bookmark(o.getString("t"), o.getString("u"), o.optString("f", ""))
                }
            }
        }
    }

    fun contains(url: String) = items.any { it.url == url }

    fun restore(list: List<Bookmark>) {
        val previous = items.toList()
        items.clear(); items.addAll(list.distinctBy { it.url })
        try { save() } catch (e: Exception) { items.clear(); items.addAll(previous); throw e }
    }

    fun toggle(title: String, url: String): Boolean {
        val existing = items.firstOrNull { it.url == url }
        if (existing != null) items.remove(existing) else items.add(0, Bookmark(title.ifBlank { url }, url))
        save()
        return existing == null
    }

    fun update(old: Bookmark, title: String, url: String, folder: String = old.folder) {
        val i = items.indexOf(old)
        if (i < 0) return
        items[i] = Bookmark(title, url, folder.trim())
        save()
    }

    fun remove(b: Bookmark) {
        items.remove(b)
        save()
    }

    private fun save() {
        val arr = JSONArray()
        items.forEach {
            val o = JSONObject().put("t", it.title).put("u", it.url)
            if (it.folder.isNotEmpty()) o.put("f", it.folder)
            arr.put(o)
        }
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(arr.toString())
        check(tmp.renameTo(file))
    }
}
