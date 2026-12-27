package de.couchbrowser.tv

import android.webkit.WebResourceRequest

/**
 * WebView does not expose the request resource type directly. Chromium sends
 * `Sec-Fetch-Dest`, and older requests can be classified via `Accept` and the
 * URL path. The result is the request type syntax understood by adblock-rust.
 */
internal object RequestTypes {

    fun of(request: WebResourceRequest, url: String): String {
        if (request.isForMainFrame) return "document"
        return classify(false, url, request.requestHeaders.orEmpty())
    }

    fun classify(
        isForMainFrame: Boolean,
        url: String,
        headers: Map<String, String>
    ): String {
        if (isForMainFrame) return "document"

        header(headers, "Sec-Fetch-Dest")?.let { dest ->
            fromFetchDest(dest)?.let { return it }
        }

        header(headers, "Accept")?.let { accept ->
            fromAccept(accept)?.let { return it }
        }

        return fromExtension(url)
    }

    private fun header(headers: Map<String, String>, name: String): String? {
        for ((key, value) in headers) {
            if (key.equals(name, ignoreCase = true)) return value
        }
        return null
    }

    private fun fromFetchDest(raw: String): String? {
        val dest = raw.trim().lowercase()
        return when (dest) {
            "script", "worker", "sharedworker", "serviceworker" -> "script"
            "style" -> "stylesheet"
            "image" -> "image"
            "font" -> "font"
            "audio", "video", "track" -> "media"
            "iframe", "frame" -> "sub_frame"
            "document" -> "document"
            "empty" -> "xmlhttprequest"
            "object", "embed" -> "object"
            "manifest" -> "other"
            "report" -> "csp_report"
            else -> null
        }
    }

    private fun fromAccept(raw: String): String? {
        val accept = raw.trim().lowercase()
        return when {
            accept.startsWith("text/css") -> "stylesheet"
            accept.startsWith("image/") || accept.contains("image/webp") -> "image"
            accept.contains("text/html") -> "sub_frame"
            accept.startsWith("audio/") || accept.startsWith("video/") -> "media"
            accept.startsWith("font/") || accept.contains("application/font") ||
                accept.contains("application/vnd.ms-fontobject") -> "font"
            accept.contains("javascript") || accept.contains("ecmascript") -> "script"
            accept.contains("application/json") || accept.contains("text/event-stream") ->
                "xmlhttprequest"
            else -> null
        }
    }

    private fun fromExtension(url: String): String {
        val withoutFragment = url.substringBefore('#')
        val withoutQuery = withoutFragment.substringBefore('?')
        val schemeEnd = withoutQuery.indexOf("://")
        val pathStart = if (schemeEnd >= 0) {
            withoutQuery.indexOf('/', schemeEnd + 3)
        } else {
            withoutQuery.indexOf('/')
        }
        val path = if (pathStart >= 0) withoutQuery.substring(pathStart) else ""
        val slash = path.lastIndexOf('/')
        val dot = path.lastIndexOf('.')
        if (dot <= slash || dot < 0) return "xmlhttprequest"
        val ext = path.substring(dot + 1).lowercase()
        if (ext.length > 6) return "xmlhttprequest"
        return when (ext) {
            "js", "mjs" -> "script"
            "css" -> "stylesheet"
            "png", "jpg", "jpeg", "gif", "webp", "svg", "ico", "bmp", "avif" -> "image"
            "woff", "woff2", "ttf", "otf", "eot" -> "font"
            "mp4", "webm", "m4a", "mp3", "ogg", "m3u8", "mpd", "ts", "m4s", "aac",
            "mkv", "mov" -> "media"
            "swf" -> "object"
            "html", "htm" -> "sub_frame"
            "json", "xml" -> "xmlhttprequest"
            else -> "xmlhttprequest"
        }
    }
}
