package de.couchbrowser.tv

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject

data class Bookmark(val title: String, val url: String)

/** Speichert Lesezeichen als JSON in den SharedPreferences. */
class BookmarkStore(context: Context) {

    private val prefs = context.getSharedPreferences("bookmarks", Context.MODE_PRIVATE)
    private val items = ArrayList<Bookmark>()

    init {
        if (prefs.contains(KEY_ITEMS)) {
            load()
        } else {
            items.addAll(DEFAULT_BOOKMARKS)
            persist()
        }
    }

    fun all(): List<Bookmark> = items.toList()

    fun contains(url: String): Boolean {
        val k = key(url)
        return items.any { key(it.url) == k }
    }

    /** Fuegt ein Lesezeichen hinzu (true) oder entfernt es (false). */
    fun toggle(title: String?, url: String): Boolean {
        val k = key(url)
        val existing = items.firstOrNull { key(it.url) == k }
        if (existing != null) {
            items.remove(existing)
            persist()
            return false
        }
        items.add(0, Bookmark(cleanTitle(title, url), url.trim()))
        persist()
        return true
    }

    fun remove(url: String) {
        val k = key(url)
        if (items.removeAll { key(it.url) == k }) {
            persist()
        }
    }

    private fun cleanTitle(title: String?, url: String): String {
        val normalized = title?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
        if (normalized.isNotEmpty()) return normalized.take(80)
        val host = Uri.parse(url).host?.removePrefix("www.")
        return host?.takeIf { it.isNotEmpty() } ?: url.take(80)
    }

    private fun key(url: String): String =
        url.trim().substringBefore('#').trimEnd('/').lowercase()

    private fun load() {
        try {
            val array = JSONArray(prefs.getString(KEY_ITEMS, "[]"))
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val url = obj.optString("url").trim()
                val title = obj.optString("title").trim()
                if (url.isNotEmpty()) {
                    items.add(Bookmark(title.ifEmpty { url }, url))
                }
            }
        } catch (_: Exception) {
            items.clear()
        }
    }

    private fun persist() {
        val array = JSONArray()
        for (item in items) {
            array.put(
                JSONObject()
                    .put("title", item.title)
                    .put("url", item.url)
            )
        }
        prefs.edit().putString(KEY_ITEMS, array.toString()).apply()
    }

    companion object {
        private const val KEY_ITEMS = "items"

        private val DEFAULT_BOOKMARKS = listOf(
            Bookmark("ARD Mediathek", "https://www.ardmediathek.de/"),
            Bookmark("ZDFmediathek", "https://www.zdf.de/"),
            Bookmark("YouTube", "https://www.youtube.com/tv"),
            Bookmark("Netflix", "https://www.netflix.com/"),
            Bookmark("Prime Video", "https://www.primevideo.com/"),
            Bookmark("Disney+", "https://www.disneyplus.com/")
        )
    }
}
