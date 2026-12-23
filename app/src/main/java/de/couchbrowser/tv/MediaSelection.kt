package de.couchbrowser.tv

import org.json.JSONArray
import org.json.JSONTokener
import java.net.URI

internal data class CapturedMedia(val url: String, val at: Long)

internal data class PageVideoState(val t: Double, val paused: Boolean)

/** Pure stream-selection and page state helpers used by the native player handoff. */
internal object MediaSelection {

    private val DIRECT_MEDIA_EXTENSIONS = setOf(
        "mp4", "m4v", "webm", "mkv", "mov", "flv", "avi", "3gp", "ogv"
    )

    fun urlPath(url: String): String {
        return try {
            URI(url).path?.lowercase() ?: ""
        } catch (_: Exception) {
            val noQuery = url.substringBefore('#').substringBefore('?')
            val scheme = noQuery.indexOf("://")
            val start = if (scheme >= 0) {
                val slash = noQuery.indexOf('/', scheme + 3)
                if (slash >= 0) slash else return ""
            } else {
                0
            }
            noQuery.substring(start).lowercase()
        }
    }

    fun mediaCandidateScore(url: String): Int {
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            return 99
        }
        val path = urlPath(url)
        val name = path.substringAfterLast('/')
        val ext = path.substringAfterLast('.', "")
        if (ext == "ts" || ext == "m4s") return 99
        if (name.startsWith("init") || path.contains("init-") ||
            path.contains("segment") || path.contains("frag")
        ) return 50
        if (ext == "m3u8" || ext == "mpd" || ext == "m3u") {
            if (name.contains("master") || name.contains("manifest") || path.contains("master")) return 0
            return 1
        }
        if (ext in DIRECT_MEDIA_EXTENSIONS) {
            return 2
        }
        return 3
    }

    fun isPlayableMediaUrl(url: String): Boolean = mediaCandidateScore(url) < 50

    fun chooseMediaCandidate(
        jsCandidates: List<String>,
        captured: List<CapturedMedia>
    ): String? {
        val jsPlayable = jsCandidates.filter { isPlayableMediaUrl(it) }
        val ordered = captured.asReversed()
        val playable = ordered.filter { isPlayableMediaUrl(it.url) }
        val manifests = playable.filter { mediaCandidateScore(it.url) <= 1 }
        val newestPlayableAt = playable.maxOfOrNull { it.at } ?: 0L
        val newestManifestAt = manifests.maxOfOrNull { it.at } ?: 0L
        val manifestsStale = manifests.isNotEmpty() &&
            newestPlayableAt - newestManifestAt > 5000L
        val filtered = if (manifests.isNotEmpty() && !manifestsStale) {
            val recentManifestUrls = manifests
                .filter { newestManifestAt - it.at <= 5000L }
                .map { it.url }
                .toHashSet()
            playable.filter {
                mediaCandidateScore(it.url) > 1 || recentManifestUrls.contains(it.url)
            }
        } else if (manifestsStale) {
            playable.filter { mediaCandidateScore(it.url) > 1 }
        } else {
            playable
        }
        // Rank direct JS candidates and captured stream URLs together so an
        // unrelated preview/video in the top document cannot outrank the
        // iframe's captured manifest just because it came from JS.
        val combined = ArrayList<String>(jsPlayable.size + filtered.size)
        combined.addAll(jsPlayable)
        for (entry in filtered) combined.add(entry.url)
        if (combined.isEmpty()) {
            return playable.firstOrNull()?.url
        }
        return combined.minByOrNull { mediaCandidateScore(it) }
    }

    fun isPageVideoReady(state: PageVideoState?): Boolean =
        state != null && state.t > 0.1

    fun parsePageVideoState(raw: String?): PageVideoState? {
        return try {
            var text = raw ?: "[]"
            val parsed = JSONTokener(text).nextValue()
            if (parsed is String) text = parsed
            val arr = JSONArray(text)
            var best: PageVideoState? = null
            var bestScore = -1.0
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val t = obj.optDouble("t", -1.0)
                if (!t.isFinite() || t < 0.0) continue
                val visible = obj.optBoolean("visible", false)
                val paused = obj.optBoolean("paused", true)
                val area = obj.optDouble("area", 0.0).let { if (it.isFinite() && it > 0.0) it else 1.0 }
                var score = area
                if (visible) score *= 2.0
                if (!paused) score *= 1.5
                if (score > bestScore) {
                    bestScore = score
                    best = PageVideoState(t, paused)
                }
            }
            best
        } catch (_: Exception) {
            null
        }
    }
}
