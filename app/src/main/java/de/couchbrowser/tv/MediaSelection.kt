package de.couchbrowser.tv

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.net.URI

internal data class CapturedMedia(
    val url: String,
    val at: Long,
    val sourceUrl: String = ""
)

internal data class DomMediaCandidate(
    val url: String,
    val frameUrl: String = "",
    val framePath: List<Int> = emptyList(),
    val tag: String = "video",
    val durationSec: Double = 0.0,
    val isLive: Boolean = false,
    val currentTime: Double = 0.0,
    val paused: Boolean = true,
    val ended: Boolean = false,
    val readyState: Int = 0,
    val networkState: Int = 0,
    val hasError: Boolean = false,
    val visible: Boolean = false,
    val area: Double = 0.0,
    val viewportArea: Double = 0.0,
    val videoWidth: Int = 0,
    val videoHeight: Int = 0
)

internal data class MediaQuerySnapshot(
    val selectedFramePath: List<Int> = emptyList(),
    val selectedFrameUrls: List<String> = emptyList(),
    val items: List<DomMediaCandidate> = emptyList()
)

internal data class MediaOption(
    val url: String,
    val fromDom: Boolean,
    val frameUrl: String = "",
    val framePath: List<Int> = emptyList(),
    val inSelectedFrame: Boolean = false,
    val tag: String = "video",
    val durationSec: Double = 0.0,
    val isLive: Boolean = false,
    val paused: Boolean = true,
    val ended: Boolean = false,
    val readyState: Int = 0,
    val hasError: Boolean = false,
    val visible: Boolean = false,
    val area: Double = 0.0,
    val viewportArea: Double = 0.0,
    val videoWidth: Int = 0,
    val videoHeight: Int = 0,
    val capturedAt: Long = 0L,
    val sourceUrl: String = "",
    val priority: Int = 0
)

internal data class PageVideoState(val t: Double, val paused: Boolean)

/** Pure stream-selection and page state helpers used by the native player handoff. */
internal object MediaSelection {

    private val DIRECT_MEDIA_EXTENSIONS = setOf(
        "mp4", "m4v", "webm", "mkv", "mov", "flv", "avi", "3gp", "ogv"
    )

    private val PLACEHOLDER_NAME_TOKENS = setOf(
        "stub", "placeholder", "dummy", "blank", "novideo", "no-video", "no_video"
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

    /**
     * Parses the cross-frame media snapshot collected by BridgeScript.
     * evaluateJavascript may return the JSON string wrapped as a JSON string.
     */
    fun parseMediaQuery(raw: String?): MediaQuerySnapshot {
        return try {
            var value: Any? = JSONTokener(raw ?: "{}").nextValue()
            if (value is String) value = JSONTokener(value).nextValue()
            val obj = value as? JSONObject ?: return MediaQuerySnapshot()
            val selected = obj.optJSONObject("selected")
            val selectedPath = parsePath(selected?.optJSONArray("path"))
            val selectedUrls = ArrayList<String>()
            val urlArray = selected?.optJSONArray("urls")
            if (urlArray != null) {
                for (i in 0 until urlArray.length()) {
                    val u = urlArray.optString(i, "")
                    if (u.isNotBlank()) selectedUrls.add(u)
                }
            }
            val items = ArrayList<DomMediaCandidate>()
            val array = obj.optJSONArray("items")
            if (array != null) {
                for (i in 0 until array.length()) {
                    val item = array.optJSONObject(i) ?: continue
                    val url = item.optString("url", "")
                    if (url.isBlank()) continue
                    items.add(
                        DomMediaCandidate(
                            url = url,
                            frameUrl = item.optString("frameUrl", ""),
                            framePath = parsePath(item.optJSONArray("framePath")),
                            tag = item.optString("tag", "video").ifBlank { "video" },
                            durationSec = finiteNonNegative(item.optDouble("duration", 0.0)),
                            isLive = item.optBoolean("live", false),
                            currentTime = finiteNonNegative(item.optDouble("currentTime", 0.0)),
                            paused = item.optBoolean("paused", true),
                            ended = item.optBoolean("ended", false),
                            readyState = item.optInt("readyState", 0).coerceAtLeast(0),
                            networkState = item.optInt("networkState", 0).coerceAtLeast(0),
                            hasError = item.optBoolean("hasError", false),
                            visible = item.optBoolean("visible", false),
                            area = finiteNonNegative(item.optDouble("area", 0.0)),
                            viewportArea = finiteNonNegative(item.optDouble("viewportArea", 0.0)),
                            videoWidth = item.optInt("videoWidth", 0).coerceAtLeast(0),
                            videoHeight = item.optInt("videoHeight", 0).coerceAtLeast(0)
                        )
                    )
                }
            }
            MediaQuerySnapshot(selectedPath, selectedUrls, items)
        } catch (_: Exception) {
            MediaQuerySnapshot()
        }
    }

    /**
     * Combines DOM video/audio elements from all frames with captured network
     * streams, removes duplicates, and ranks the best candidate first. Videos in
     * the currently selected iframe are strongly preferred; visibly playing,
     * loaded videos outrank broken placeholders and very short preview clips.
     */
    fun rankMediaOptions(
        snapshot: MediaQuerySnapshot,
        captured: List<CapturedMedia>,
        nowElapsedMs: Long = 0L
    ): List<MediaOption> {
        val byUrl = LinkedHashMap<String, MediaOption>()
        for (item in snapshot.items) {
            if (!isPlayableMediaUrl(item.url)) continue
            val isManifest = item.tag.equals("manifest", ignoreCase = true)
            val inSelected = isFrameInSelectedPath(item.framePath, snapshot.selectedFramePath) ||
                matchesSelectedFrameUrl(item.frameUrl, snapshot.selectedFrameUrls)
            val option = MediaOption(
                url = item.url,
                fromDom = !isManifest,
                frameUrl = item.frameUrl,
                framePath = item.framePath,
                inSelectedFrame = inSelected,
                tag = item.tag,
                durationSec = item.durationSec,
                isLive = item.isLive,
                paused = item.paused,
                ended = item.ended,
                readyState = item.readyState,
                hasError = item.hasError,
                visible = item.visible,
                area = item.area,
                viewportArea = item.viewportArea,
                videoWidth = item.videoWidth,
                videoHeight = item.videoHeight
            )
            val existing = byUrl[item.url]
            byUrl[item.url] = if (existing == null) option else mergeDomOptions(existing, option)
        }
        for (entry in captured) {
            if (!isPlayableMediaUrl(entry.url)) continue
            val inSelected = matchesSelectedFrameUrl(entry.sourceUrl, snapshot.selectedFrameUrls)
            val existing = byUrl[entry.url]
            if (existing != null) {
                byUrl[entry.url] = existing.copy(
                    capturedAt = maxOf(existing.capturedAt, entry.at),
                    sourceUrl = existing.sourceUrl.ifBlank { entry.sourceUrl },
                    inSelectedFrame = existing.inSelectedFrame || inSelected
                )
            } else {
                byUrl[entry.url] = MediaOption(
                    url = entry.url,
                    fromDom = false,
                    frameUrl = entry.sourceUrl,
                    inSelectedFrame = inSelected,
                    capturedAt = entry.at,
                    sourceUrl = entry.sourceUrl
                )
            }
        }
        val newestCapturedAt = captured
            .filter { isPlayableMediaUrl(it.url) }
            .maxOfOrNull { it.at } ?: 0L
        val options = byUrl.values.map {
            it.copy(priority = mediaOptionPriority(it, nowElapsedMs, newestCapturedAt))
        }
        val ranked = options.sortedWith(
            compareBy<MediaOption> { it.priority }
                .thenByDescending { it.capturedAt }
                .thenBy { it.url }
        )
        val withoutDerived = collapseDerivedHlsPlaylists(ranked)
        val withoutPlaceholders = withoutDerived.filterNot { isPlaceholderOption(it) }
        return if (withoutPlaceholders.isNotEmpty()) withoutPlaceholders else ranked
    }

    /**
     * HLS master playlists reference video variant and audio rendition
     * playlists (for example master.m3u8 -> index-v1.m3u8 + index-a1.m3u8).
     * Those child playlists are requested by the page as well and would
     * otherwise appear as separate candidates (video-only / audio-only). If a
     * master-like playlist exists for a host/directory, hide its non-master
     * HLS siblings in that directory.
     */
    private fun collapseDerivedHlsPlaylists(options: List<MediaOption>): List<MediaOption> {
        val masterDirs = HashSet<String>()
        for (option in options) {
            if (isMasterPlaylistUrl(option.url)) {
                val key = hlsDirectoryKey(option.url)
                if (key.isNotEmpty()) masterDirs.add(key)
            }
        }
        if (masterDirs.isEmpty()) return options
        return options.filter { option ->
            if (!isHlsPlaylistUrl(option.url) || isMasterPlaylistUrl(option.url)) {
                return@filter true
            }
            val key = hlsDirectoryKey(option.url)
            key.isEmpty() || key !in masterDirs
        }
    }

    private fun isHlsPlaylistUrl(url: String): Boolean {
        val path = urlPath(url)
        return path.endsWith(".m3u8") || path.endsWith(".m3u")
    }

    private fun isMasterPlaylistUrl(url: String): Boolean =
        isHlsPlaylistUrl(url) && mediaCandidateScore(url) == 0

    private fun hlsDirectoryKey(url: String): String {
        val dir = urlPath(url).substringBeforeLast('/', "")
        return try {
            val uri = URI(url)
            val scheme = uri.scheme?.lowercase() ?: return dir
            val host = uri.host?.lowercase() ?: return dir
            val port = if (uri.port > 0 && uri.port != 80 && uri.port != 443) {
                ":" + uri.port
            } else {
                ""
            }
            "$scheme://$host$port$dir"
        } catch (_: Exception) {
            dir
        }
    }

    /**
     * Placeholder/stub players (unloaded or errored DOM media, hidden short
     * clips such as ok.ru's stub.mp4, or clearly named placeholder files) are
     * omitted from the picker when at least one real candidate remains. They
     * stay available as a fallback if they are the only thing on the page.
     */
    fun isPlaceholderOption(option: MediaOption): Boolean {
        if (option.isLive) return false
        val path = urlPath(option.url)
        val name = path.substringAfterLast('/').substringBeforeLast('.')
        val tokens = name.split('-', '_', '.', ' ').filter { it.isNotBlank() }
        if (tokens.any { it in PLACEHOLDER_NAME_TOKENS }) return true
        if (option.fromDom) {
            if (option.hasError || option.readyState <= 0) return true
            if (isShortClip(option) && !option.visible) return true
        }
        return false
    }

    private fun mergeDomOptions(a: MediaOption, b: MediaOption): MediaOption {
        val preferred = if (domOptionQuality(b) > domOptionQuality(a)) b else a
        val other = if (preferred === a) b else a
        return preferred.copy(
            inSelectedFrame = a.inSelectedFrame || b.inSelectedFrame,
            paused = a.paused && b.paused,
            readyState = maxOf(a.readyState, b.readyState),
            hasError = a.hasError && b.hasError,
            visible = a.visible || b.visible,
            area = maxOf(a.area, b.area),
            viewportArea = maxOf(a.viewportArea, b.viewportArea),
            durationSec = maxOf(a.durationSec, b.durationSec),
            isLive = a.isLive || b.isLive,
            videoWidth = maxOf(a.videoWidth, b.videoWidth),
            videoHeight = maxOf(a.videoHeight, b.videoHeight),
            capturedAt = maxOf(a.capturedAt, b.capturedAt),
            sourceUrl = other.sourceUrl.ifBlank { preferred.sourceUrl }
        )
    }

    private fun domOptionQuality(option: MediaOption): Int {
        var quality = 0
        if (option.readyState > 0) quality += 100
        if (!option.hasError) quality += 50
        if (!option.paused && !option.ended) quality += 40
        if (option.visible) quality += 20
        if (!isShortClip(option) && (option.isLive || option.durationSec > 6.0)) quality += 20
        return quality
    }

    /**
     * Short preview/placeholder clips (finite positive duration up to 6 s) are
     * deprioritized and labeled in the picker. Livestreams are never classified
     * as short clips: many report Infinity (no finite duration), and ones with a
     * finite sliding-window duration are marked live by the bridge.
     */
    fun isShortClip(option: MediaOption): Boolean =
        !option.isLive && option.durationSec > 0.0 && option.durationSec <= 6.0

    private fun mediaOptionPriority(
        option: MediaOption,
        nowElapsedMs: Long,
        newestCapturedAt: Long
    ): Int {
        var score = mediaCandidateScore(option.url) * 10
        if (option.inSelectedFrame) {
            // A selected iframe wins strongly when it holds a real/loaded
            // stream, but an unloaded placeholder there must not outrank a
            // real stream elsewhere.
            val viable = !option.fromDom || option.isLive || option.readyState > 0 ||
                option.durationSec > 0.0 || option.videoWidth > 0 || option.videoHeight > 0
            score -= if (viable) 1000 else 180
        }
        if (option.capturedAt > 0L && newestCapturedAt > option.capturedAt + 5000L &&
            mediaCandidateScore(option.url) <= 1
        ) {
            score += 90
        }
        if (option.fromDom) {
            if (option.hasError) score += 650
            if (option.readyState <= 0) score += 550
            if (option.ended) score += 30
            if (isShortClip(option)) {
                score += 240
            } else if (!option.isLive && option.durationSec > 0.0 &&
                option.durationSec <= 15.0
            ) {
                score += 25
            }
            if (!option.paused && option.readyState > 0 && !option.ended) score -= 150
            if (option.visible) score -= 30 else score += 45
            val ratio = if (option.viewportArea > 0.0) {
                option.area / option.viewportArea
            } else {
                0.0
            }
            if (option.visible && ratio >= 0.12) score -= 80
            else if (option.area > 0.0 && ratio < 0.03) score += 50
            if (!option.isLive) {
                if (option.durationSec >= 60.0) score -= 35
                else if (option.durationSec >= 10.0) score -= 15
            }
            if (option.videoWidth >= 640 || option.videoHeight >= 360) score -= 15
            if (option.tag.equals("audio", ignoreCase = true) &&
                option.videoWidth == 0 && option.videoHeight == 0
            ) {
                score += 20
            }
        } else if (option.capturedAt > 0L && nowElapsedMs > 0L) {
            val age = nowElapsedMs - option.capturedAt
            if (age < 0L) score -= 20
            else if (age <= 15_000L) score -= 45
            else if (age > 90_000L) score += 50
        }
        return score
    }

    private fun isFrameInSelectedPath(framePath: List<Int>, selectedPath: List<Int>): Boolean {
        if (selectedPath.isEmpty() || framePath.size < selectedPath.size) return false
        for (i in selectedPath.indices) {
            if (selectedPath[i] < 0 || framePath[i] != selectedPath[i]) return false
        }
        return true
    }

    private fun matchesSelectedFrameUrl(url: String, selectedUrls: List<String>): Boolean {
        if (url.isBlank()) return false
        val normalized = normalizeFrameUrl(url)
        if (normalized.isBlank()) return false
        for (selected in selectedUrls) {
            val target = normalizeFrameUrl(selected)
            if (target.isNotBlank() && normalized == target) return true
        }
        return false
    }

    private fun normalizeFrameUrl(url: String): String {
        return try {
            val uri = URI(url)
            val scheme = uri.scheme?.lowercase() ?: return ""
            val host = uri.host?.lowercase() ?: return ""
            val port = if (uri.port > 0 && uri.port != 80 && uri.port != 443) {
                ":" + uri.port
            } else {
                ""
            }
            val path = (uri.rawPath ?: "").trimEnd('/')
            "$scheme://$host$port$path"
        } catch (_: Exception) {
            ""
        }
    }

    private fun parsePath(array: JSONArray?): List<Int> {
        if (array == null) return emptyList()
        val out = ArrayList<Int>()
        for (i in 0 until array.length()) {
            out.add(array.optInt(i, -1))
        }
        return out
    }

    private fun finiteNonNegative(value: Double): Double =
        if (value.isFinite() && value > 0.0) value else 0.0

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

    fun parsePageVideoState(raw: String?, preferredUrl: String? = null): PageVideoState? {
        return try {
            var text = raw ?: "[]"
            val parsed = JSONTokener(text).nextValue()
            if (parsed is String) text = parsed
            val arr = JSONArray(text)
            val preferred = preferredUrl?.trim().orEmpty()
            var best: PageVideoState? = null
            var bestScore = -1.0
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val t = obj.optDouble("t", -1.0)
                if (!t.isFinite() || t < 0.0) continue
                val duration = obj.optDouble("d", 0.0).let {
                    if (it.isFinite() && it > 0.0) it else 0.0
                }
                val ended = obj.optBoolean("ended", false)
                val visible = obj.optBoolean("visible", false)
                var paused = obj.optBoolean("paused", true)
                val area = obj.optDouble("area", 0.0).let { if (it.isFinite() && it > 0.0) it else 1.0 }
                val url = obj.optString("url", "").trim()
                val matchesPreferred = preferred.isNotEmpty() && url == preferred
                var tValue = t
                if (ended || (duration > 0.0 && tValue >= duration)) {
                    // Restart finished players instead of handing ExoPlayer a
                    // position at the very end, which would close it immediately.
                    tValue = 0.0
                    paused = true
                }
                var score = area
                if (visible) score *= 2.0
                if (!paused) score *= 1.5
                if (ended) score *= 0.1
                if (matchesPreferred) score += 1_000_000_000_000.0
                if (score > bestScore) {
                    bestScore = score
                    best = PageVideoState(tValue, paused)
                }
            }
            best
        } catch (_: Exception) {
            null
        }
    }
}
