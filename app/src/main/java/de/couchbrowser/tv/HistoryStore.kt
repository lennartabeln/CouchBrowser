package de.couchbrowser.tv

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI

data class HistoryEntry(
    val title: String,
    val url: String,
    val visitedAt: Long
)

/** Pure history rules (recording, filtering, labels) used by [HistoryStore] and the UI. */
internal object HistoryPolicy {
    const val MAX_ENTRIES = 500

    fun cleanUrl(url: String): String? {
        val clean = url.trim()
        if (!clean.startsWith("http://") && !clean.startsWith("https://")) return null
        if (clean.startsWith("https://couchbrowser.local") ||
            clean.startsWith("http://couchbrowser.local")
        ) return null
        return clean
    }

    fun cleanTitle(title: String?, url: String): String {
        val normalized = title?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
        if (normalized.isNotEmpty()) return normalized.take(120)
        val host = try { URI(url).host?.removePrefix("www.") } catch (_: Exception) { null }
        return host?.takeIf { it.isNotEmpty() } ?: url.take(120)
    }

    fun record(entries: MutableList<HistoryEntry>, title: String?, url: String, now: Long) {
        val cleanUrl = cleanUrl(url) ?: return
        val cleanTitle = cleanTitle(title, cleanUrl)
        val fallbackTitle = cleanTitle(null, cleanUrl)
        val top = entries.firstOrNull()
        if (top != null && top.url == cleanUrl) {
            entries[0] = HistoryEntry(
                title = if (cleanTitle != fallbackTitle) cleanTitle else top.title,
                url = cleanUrl,
                visitedAt = now
            )
            return
        }
        entries.add(0, HistoryEntry(cleanTitle, cleanUrl, now))
        while (entries.size > MAX_ENTRIES) entries.removeAt(entries.lastIndex)
    }

    fun filter(entries: List<HistoryEntry>, query: String): List<HistoryEntry> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return entries
        return entries.filter {
            it.title.lowercase().contains(q) || it.url.lowercase().contains(q)
        }
    }

    fun label(entry: HistoryEntry, currentUrl: String?): String {
        val title = entry.title.trim()
        val host = try { URI(entry.url).host.orEmpty() } catch (_: Exception) { "" }
        val path = try { URI(entry.url).path?.takeIf { it != "/" }.orEmpty() } catch (_: Exception) { "" }
        val compactUrl = if (host.isNotBlank()) host + path else entry.url
        var label = if (title.isNotEmpty() && title != entry.url) "$title — $compactUrl" else compactUrl
        if (label.length > 90) label = label.take(87) + "…"
        return if (currentUrl != null && sameUrl(entry.url, currentUrl)) "▶ $label" else label
    }

    private fun sameUrl(a: String, b: String): Boolean =
        a.trim().substringBefore('#').trimEnd('/')
            .equals(b.trim().substringBefore('#').trimEnd('/'), ignoreCase = true)
}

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
        val before = entries.size
        HistoryPolicy.record(entries, title, url, now)
        if (entries.size != before || HistoryPolicy.cleanUrl(url) != null) persist()
    }

    fun clear() {
        entries.clear()
        persist()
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
    }
}
