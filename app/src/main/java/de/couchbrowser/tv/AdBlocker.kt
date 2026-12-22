package de.couchbrowser.tv

import android.content.Context
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Domain-based ad and tracking blocker.
 *
 * Rules are provided as a hosts file or a simple domain list (one domain per line).
 * A compact list is built into assets/blocklist.txt; via the UI an additional
 * large hosts list (AdAway, fallback StevenBlack) can be downloaded.
 */
class AdBlocker(context: Context) {

    private val context: Context = context.applicationContext ?: context

    data class UpdateResult(
        val ok: Boolean,
        val downloaded: Int,
        val total: Int,
        val error: String?
    )

    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    @Volatile
    private var hosts: Set<String> = emptySet()

    @Volatile
    var enabled: Boolean = prefs.getBoolean(KEY_ENABLED, true)
        private set

    init {
        reload()
    }

    val ruleCount: Int
        get() = hosts.size

    fun lastUpdateTime(): Long = prefs.getLong(KEY_LAST_UPDATE, 0L)

    fun isUpdateDue(now: Long = System.currentTimeMillis()): Boolean {
        val last = lastUpdateTime()
        return last <= 0L || now - last >= UPDATE_INTERVAL_MS
    }

    fun setEnabled(value: Boolean) {
        enabled = value
        prefs.edit().putBoolean(KEY_ENABLED, value).apply()
    }

    /** Reloads the built-in list and the downloaded additional rules. */
    fun reload() {
        val all = HashSet<String>(8192)
        try {
            context.assets.open("blocklist.txt").bufferedReader().useLines { parse(it, all) }
        } catch (_: Exception) {
            // Without the built-in list, the blocker continues with the additional rules.
        }
        try {
            val file = File(context.filesDir, USER_FILE)
            if (file.exists() && file.length() < 25L * 1024 * 1024) {
                file.bufferedReader().useLines { parse(it, all) }
            }
        } catch (_: Exception) {
        }
        hosts = all
    }

    fun isBlocked(host: String?): Boolean {
        if (!enabled || host.isNullOrEmpty()) return false
        var candidate = host.lowercase().trimEnd('.')
        while (candidate.isNotEmpty()) {
            if (hosts.contains(candidate)) return true
            val dot = candidate.indexOf('.')
            if (dot < 0) return false
            candidate = candidate.substring(dot + 1)
        }
        return false
    }

    /**
     * Downloads a hosts list from the network and replaces the stored additional rules.
     * Blocking - call from a background thread.
     */
    @Synchronized
    fun updateFromNetwork(): UpdateResult {
        var lastError: String? = null
        val merged = HashSet<String>()

        for (url in FILTER_URLS) {
            try {
                val text = httpGet(url)
                val parsed = HashSet<String>()
                parse(text.lineSequence(), parsed)
                if (parsed.size < 100) {
                    lastError = "List from $url was unusable"
                    continue
                }
                merged.addAll(parsed)
                break
            } catch (e: Exception) {
                lastError = e.message ?: e.javaClass.simpleName
            }
        }

        if (merged.isEmpty()) {
            return UpdateResult(false, 0, ruleCount, lastError ?: "Unknown error")
        }

        return try {
            val dest = File(context.filesDir, USER_FILE)
            val tmp = File(context.filesDir, "$USER_FILE.tmp")
            tmp.bufferedWriter().use { writer ->
                for (domain in merged) {
                    writer.write(domain)
                    writer.newLine()
                }
            }
            if (!tmp.renameTo(dest)) {
                dest.delete()
                if (!tmp.renameTo(dest)) {
                    dest.writeText(merged.joinToString("\n"))
                    tmp.delete()
                }
            }
            reload()
            prefs.edit().putLong(KEY_LAST_UPDATE, System.currentTimeMillis()).apply()
            UpdateResult(true, merged.size, ruleCount, null)
        } catch (e: Exception) {
            UpdateResult(false, 0, ruleCount, e.message ?: e.javaClass.simpleName)
        }
    }

    private fun parse(lines: Sequence<String>, out: MutableSet<String>) {
        for (raw in lines) {
            val line = raw.substringBefore('#').trim()
            if (line.isEmpty()) continue
            val tokens = line.split(WHITESPACE)
            val domain = when {
                tokens.size >= 2 && tokens[0] in HOSTS_PREFIXES -> tokens[1]
                tokens.size == 1 && tokens[0].contains('.') && !tokens[0][0].isDigit() -> tokens[0]
                else -> continue
            }.lowercase().trimEnd('.')
            if (domain.length <= 253 && VALID_DOMAIN.matches(domain)) {
                out.add(domain)
            }
        }
    }

    private fun httpGet(url: String): String {
        var current = URL(url)
        var redirects = 0
        while (true) {
            if (!current.protocol.equals("https", ignoreCase = true)) {
                throw IOException("Insecure URL")
            }
            val connection = (current.openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 30_000
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "CouchBrowser/1.0 (Android TV)")
                setRequestProperty("Accept", "text/plain,*/*")
            }
            try {
                val code = connection.responseCode
                if (code in 300..399) {
                    val location = connection.getHeaderField("Location")
                    if (location.isNullOrBlank() || redirects >= MAX_REDIRECTS) {
                        throw IOException("HTTP $code")
                    }
                    val next = URL(current, location)
                    if (!next.protocol.equals("https", ignoreCase = true)) {
                        throw IOException("Insecure redirect")
                    }
                    current = next
                    redirects++
                    continue
                }
                if (code !in 200..299) throw IOException("HTTP $code")
                val limit = 30 * 1024 * 1024
                val bytes = connection.inputStream.use { input ->
                    val out = ByteArrayOutputStream()
                    val buffer = ByteArray(16 * 1024)
                    var total = 0
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        total += read
                        if (total > limit) throw IOException("List is too large")
                        out.write(buffer, 0, read)
                    }
                    out.toByteArray()
                }
                return String(bytes, Charsets.UTF_8)
            } finally {
                connection.disconnect()
            }
        }
    }

    companion object {
        const val KEY_ENABLED = "adblock_enabled"
        const val USER_FILE = "filter_hosts.txt"
        const val KEY_LAST_UPDATE = "adblock_last_update"
        const val UPDATE_INTERVAL_MS = 24L * 60 * 60 * 1000

        private const val MAX_REDIRECTS = 5

        private val FILTER_URLS = listOf(
            "https://adaway.org/hosts.txt",
            "https://raw.githubusercontent.com/StevenBlack/hosts/master/hosts"
        )

        private val HOSTS_PREFIXES = setOf("0.0.0.0", "127.0.0.1", "::", "::1")
        private val WHITESPACE = Regex("\\s+")
        private val VALID_DOMAIN = Regex(
            "^[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?)+$"
        )
    }
}
