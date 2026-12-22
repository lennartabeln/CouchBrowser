package de.couchbrowser.tv

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject

data class Bookmark(val title: String, val url: String)

/** Stores bookmarks as JSON in SharedPreferences. */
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

    /** Adds a bookmark (true) or removes it (false). */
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

    fun remove(url: String): Boolean = take(url) != null

    /** Removes and returns the bookmark with this URL, if present. */
    fun take(url: String): Bookmark? {
        val k = key(url)
        val index = items.indexOfFirst { key(it.url) == k }
        if (index < 0) return null
        val removed = items.removeAt(index)
        persist()
        return removed
    }

    fun add(bookmark: Bookmark) {
        val k = key(bookmark.url)
        if (items.any { key(it.url) == k }) return
        items.add(0, bookmark)
        persist()
    }

    fun find(url: String): Bookmark? {
        val k = key(url)
        return items.firstOrNull { key(it.url) == k }
    }

    fun indexOf(url: String): Int {
        val k = key(url)
        return items.indexOfFirst { key(it.url) == k }
    }

    /** Moves a bookmark by [delta] positions (negative = left/up, positive = right/down). */
    fun move(url: String, delta: Int): Boolean {
        val index = indexOf(url)
        if (index < 0) return false
        val target = (index + delta).coerceIn(0, items.size - 1)
        if (target == index) return false
        val item = items.removeAt(index)
        items.add(target, item)
        persist()
        return true
    }

    fun moveToFront(url: String): Boolean {
        val index = indexOf(url)
        if (index <= 0) return false
        val item = items.removeAt(index)
        items.add(0, item)
        persist()
        return true
    }

    /** Applies the given URL order, keeping any bookmarks not present in [urls] at the end. */
    fun reorder(urls: List<String>): Boolean {
        val byKey = items.associateBy { key(it.url) }
        val ordered = ArrayList<Bookmark>(items.size)
        val used = HashSet<String>()
        for (url in urls) {
            val k = key(url)
            val bookmark = byKey[k] ?: continue
            if (used.add(k)) ordered.add(bookmark)
        }
        for (bookmark in items) {
            if (used.add(key(bookmark.url))) ordered.add(bookmark)
        }
        if (ordered.size != items.size) return false
        items.clear()
        items.addAll(ordered)
        persist()
        return true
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
            Bookmark("Movies / TV / Anime • freemediaheckyeah", "https://fmhy.net/video"),
            Bookmark("Serien Online gratis ansehen & streamen - Kostenloses Streaming | SerienStream", "https://serienstream.to/"),
            Bookmark("Filme kostenlos streamen – Filmo", "https://filmo.to/")
        )
    }
}
