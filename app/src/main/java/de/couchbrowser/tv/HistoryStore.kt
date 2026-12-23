package de.couchbrowser.tv

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject

data class HistoryEntry(
    val title: String,
    val url: String,
    val visitedAt: Long
)

/** Persists browsing history across app restarts as JSON in SharedPreferences. */
class HistoryStore(context: Context) {

    private val prefs = context.getSharedPreferences("history", Context.MODE_PRIVATE)
    private val entries = ArrayList<HistoryEntry>()

    init {
        load()
    }

    fun all(): List<HistoryEntry> = entries.toList()

    fun isEmpty(): Boolean = entries.isEmpty()

    /** Records a visited page; consecutive visits of the same URL update the entry. */
    fun record(title: String?, url: String, now: Long = System.currentTimeMillis()) {
        val cleanUrl = url.trim()
        if (!cleanUrl.startsWith("http://") && !cleanUrl.startsWith("https://")) return
        if (cleanUrl.startsWith("https://couchbrowser.local") ||
            cleanUrl.startsWith("http://couchbrowser.local")
        ) return
        val cleanTitle = cleanTitle(title, cleanUrl)
        val top = entries.firstOrNull()
        if (top != null && top.url == cleanUrl) {
            entries[0] = HistoryEntry(
                title = if (cleanTitle != cleanTitle(cleanUrl, cleanUrl)) cleanTitle else top.title,
                url = cleanUrl,
                visitedAt = now
            )
            persist()
            return
        }
        entries.add(0, HistoryEntry(cleanTitle, cleanUrl, now))
        if (entries.size > MAX_ENTRIES) {
            while (entries.size > MAX_ENTRIES) entries.removeAt(entries.lastIndex)
        }
        persist()
    }

    fun clear() {
        entries.clear()
        persist()
    }

    private fun cleanTitle(title: String?, url: String): String {
        val normalized = title?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
        if (normalized.isNotEmpty()) return normalized.take(120)
        val host = try { Uri.parse(url).host?.removePrefix("www.") } catch (_: Exception) { null }
        return host?.takeIf { it.isNotEmpty() } ?: url.take(120)
    }

    private fun load() {
        try {
            val array = JSONArray(prefs.getString(KEY_ITEMS, "[]"))
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val url = obj.optString("url").trim()
                val title = obj.optString("title").trim()
                val time = obj.optLong("time", 0L)
                if (url.startsWith("http://") || url.startsWith("https://")) {
                    entries.add(HistoryEntry(title.ifEmpty { url }, url, time))
                }
            }
        } catch (_: Exception) {
            entries.clear()
        }
    }

    private fun persist() {
        val array = JSONArray()
        for (entry in entries) {
            array.put(
                JSONObject()
                    .put("title", entry.title)
                    .put("url", entry.url)
                    .put("time", entry.visitedAt)
            )
        }
        prefs.edit().putString(KEY_ITEMS, array.toString()).apply()
    }

    companion object {
        private const val KEY_ITEMS = "items"
        private const val MAX_ENTRIES = 500
    }
}
