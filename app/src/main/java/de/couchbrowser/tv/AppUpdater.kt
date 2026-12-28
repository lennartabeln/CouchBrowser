package de.couchbrowser.tv

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Checks the project's GitHub releases for a newer version and downloads the
 * release APK. Network access is blocking; call from a background thread.
 */
class AppUpdater(context: Context) {

    private val context: Context = context.applicationContext ?: context

    data class Release(
        val versionName: String,
        val tagName: String,
        val notes: String,
        val apkUrl: String,
        val apkName: String,
        val apkSize: Long,
        val apkSha256: String,
        val htmlUrl: String
    )

    data class VersionNotes(
        val versionName: String,
        val notes: String
    )

    data class CheckResult(
        val ok: Boolean,
        val release: Release?,
        val error: String?
    )

    data class DownloadResult(
        val ok: Boolean,
        val file: File?,
        val error: String?
    )

    fun currentVersionName(): String = try {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "0"
    } catch (_: Exception) {
        "0"
    }

    /** Returns ok=true, release=null when the installed version is up to date. */
    fun checkForUpdate(): CheckResult {
        return try {
            val connection = openConnection(RELEASES_API_URL, "application/vnd.github+json")
            try {
                val code = connection.responseCode
                if (code == 404) {
                    return CheckResult(false, null, "No published release found")
                }
                if (code !in 200..299) {
                    return CheckResult(false, null, "HTTP $code")
                }
                val body = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                val array = JSONArray(body)
                if (array.length() == 0) {
                    return CheckResult(false, null, "No published release found")
                }
                var hadPublished = false
                var latestVersion = ""
                var latestTag = ""
                var latestJson: JSONObject? = null
                val published = ArrayList<VersionNotes>()
                for (i in 0 until array.length()) {
                    val json = array.optJSONObject(i) ?: continue
                    if (json.optBoolean("draft", false) || json.optBoolean("prerelease", false)) {
                        continue
                    }
                    hadPublished = true
                    val tag = json.optString("tag_name").trim()
                    val version = tag.removePrefix("v").removePrefix("V").trim()
                    if (version.isEmpty()) continue
                    published.add(VersionNotes(version, json.optString("body").trim()))
                    if (latestJson == null || compareVersions(version, latestVersion) > 0) {
                        latestJson = json
                        latestVersion = version
                        latestTag = tag
                    }
                }
                val latest = latestJson
                if (latest == null) {
                    if (hadPublished) {
                        return CheckResult(false, null, "Release has no version tag")
                    }
                    return CheckResult(true, null, null)
                }
                val assets = latest.optJSONArray("assets")
                var apkUrl: String? = null
                var apkName = ""
                var apkSize = 0L
                var apkSha256 = ""
                var fallbackUrl: String? = null
                var fallbackName = ""
                var fallbackSize = 0L
                var fallbackSha256 = ""
                if (assets != null) {
                    for (i in 0 until assets.length()) {
                        val asset = assets.optJSONObject(i) ?: continue
                        val name = asset.optString("name")
                        val url = asset.optString("browser_download_url")
                        if (!name.endsWith(".apk", ignoreCase = true) || url.isBlank()) continue
                        val size = asset.optLong("size", 0L)
                        val sha256 = parseSha256Digest(asset.optString("digest"))
                        // Prefer the stable asset name used by the release workflow.
                        if (name.equals("CouchBrowser.apk", ignoreCase = true)) {
                            apkUrl = url
                            apkName = name
                            apkSize = size
                            apkSha256 = sha256
                            break
                        }
                        if (fallbackUrl == null) {
                            fallbackUrl = url
                            fallbackName = name
                            fallbackSize = size
                            fallbackSha256 = sha256
                        }
                    }
                }
                if (apkUrl == null) {
                    apkUrl = fallbackUrl
                    apkName = fallbackName
                    apkSize = fallbackSize
                    apkSha256 = fallbackSha256
                }
                if (apkUrl == null) {
                    return CheckResult(false, null, "The latest release does not contain an APK")
                }
                if (!apkUrl.startsWith("https://", ignoreCase = true)) {
                    return CheckResult(false, null, "Release APK URL is not HTTPS")
                }
                if (apkSha256.isEmpty()) {
                    return CheckResult(false, null, "Release asset has no SHA-256 digest")
                }

                val currentVersion = currentVersionName()
                val newer = compareVersions(latestVersion, currentVersion) > 0
                if (!newer) return CheckResult(true, null, null)
                val release = Release(
                    versionName = latestVersion,
                    tagName = latestTag,
                    notes = combineReleaseNotes(published, currentVersion, latestVersion),
                    apkUrl = apkUrl,
                    apkName = apkName,
                    apkSize = apkSize,
                    apkSha256 = apkSha256,
                    htmlUrl = latest.optString("html_url")
                )
                CheckResult(true, release, null)
            } finally {
                connection.disconnect()
            }
        } catch (e: Exception) {
            CheckResult(false, null, e.message ?: e.javaClass.simpleName)
        }
    }

    fun updateFile(): File {
        val dir = File(context.cacheDir, "updates")
        if (!dir.exists()) dir.mkdirs()
        return File(dir, "CouchBrowser-update.apk")
    }

    /**
     * Downloads the release APK into the cache directory. [onProgress] receives
     * (downloadedBytes, totalBytes) from the calling background thread; total can be 0.
     */
    fun downloadApk(
        release: Release,
        onProgress: (downloaded: Long, total: Long) -> Unit = { _, _ -> }
    ): DownloadResult {
        val dest = updateFile()
        val tmp = File(dest.parentFile, dest.name + ".part")
        return try {
            tmp.delete()
            val connection = openConnection(release.apkUrl, "application/octet-stream, */*")
            try {
                val code = connection.responseCode
                if (code !in 200..299) return DownloadResult(false, null, "HTTP $code")
                val headerLength = connection.getHeaderField("Content-Length")
                    ?.trim()
                    ?.toLongOrNull()
                    ?: 0L
                val total = if (headerLength > 0L) headerLength else release.apkSize
                var downloaded = 0L
                var lastPercent = -1
                val digest = MessageDigest.getInstance("SHA-256")
                onProgress(0L, total)
                connection.inputStream.use { input ->
                    tmp.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            output.write(buffer, 0, read)
                            digest.update(buffer, 0, read)
                            downloaded += read
                            if (downloaded > MAX_DOWNLOAD_BYTES) {
                                throw IOException("Update file is too large")
                            }
                            val percent = if (total > 0L) {
                                ((downloaded * 100L) / total).toInt()
                            } else {
                                -1
                            }
                            if (percent != lastPercent) {
                                lastPercent = percent
                                onProgress(downloaded, total)
                            }
                        }
                    }
                }
                if (downloaded <= 0L) throw IOException("Downloaded file is empty")
                if (tmp.length() < 1024L) throw IOException("Downloaded file is invalid")
                if (total > 0L && downloaded != total) {
                    throw IOException("Download size mismatch")
                }
                if (release.apkSize > 0L && downloaded != release.apkSize) {
                    throw IOException("Download size does not match release metadata")
                }
                val actualSha256 = digest.digest().joinToString("") { "%02x".format(it) }
                if (!actualSha256.equals(release.apkSha256, ignoreCase = true)) {
                    throw IOException("SHA-256 verification failed")
                }
                if (dest.exists()) dest.delete()
                if (!tmp.renameTo(dest)) {
                    tmp.copyTo(dest, overwrite = true)
                    tmp.delete()
                }
                DownloadResult(true, dest, null)
            } finally {
                connection.disconnect()
            }
        } catch (e: Exception) {
            tmp.delete()
            DownloadResult(false, null, e.message ?: e.javaClass.simpleName)
        }
    }

    private fun openConnection(url: String, accept: String): HttpURLConnection {
        var current = URL(url)
        var redirects = 0
        while (true) {
            if (!current.protocol.equals("https", ignoreCase = true)) {
                throw IOException("Insecure URL")
            }
            val connection = (current.openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 15_000
                readTimeout = 30_000
                setRequestProperty(
                    "User-Agent",
                    "CouchBrowser/${currentVersionName()} (Android TV)"
                )
                setRequestProperty("Accept", accept)
            }
            val code = connection.responseCode
            if (code in 300..399) {
                val location = connection.getHeaderField("Location")
                connection.disconnect()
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
            return connection
        }
    }

    companion object {
        internal fun parseSha256Digest(digest: String?): String {
            if (digest == null) return ""
            val value = digest.trim().lowercase()
            if (!value.startsWith("sha256:")) return ""
            val hash = value.substringAfter("sha256:").trim()
            return if (HEX_SHA256.matches(hash)) hash else ""
        }

        const val GITHUB_OWNER = "lennartabeln"
        const val GITHUB_REPO = "CouchBrowser"
        const val RELEASES_API_URL =
            "https://api.github.com/repos/$GITHUB_OWNER/$GITHUB_REPO/releases?per_page=100"
        private const val MAX_REDIRECTS = 5
        private const val MAX_DOWNLOAD_BYTES = 200L * 1024L * 1024L
        private val HEX_SHA256 = Regex("^[0-9a-f]{64}$")

        /** Compares dotted numeric version strings (leading "v" and suffixes are ignored). */
        fun compareVersions(a: String, b: String): Int {
            fun parts(value: String): List<Int> =
                value.trim()
                    .removePrefix("v").removePrefix("V")
                    .substringBefore('-').substringBefore('+')
                    .split('.')
                    .map { it.toIntOrNull() ?: 0 }
            val first = parts(a)
            val second = parts(b)
            val count = maxOf(first.size, second.size)
            for (i in 0 until count) {
                val left = first.getOrElse(i) { 0 }
                val right = second.getOrElse(i) { 0 }
                if (left != right) return left.compareTo(right)
            }
            return 0
        }

        /**
         * Builds a compact changelog covering every release strictly newer than
         * [currentVersion] up to the newest [latestVersion], newest first.
         */
        internal fun combineReleaseNotes(
            entries: List<VersionNotes>,
            currentVersion: String,
            latestVersion: String
        ): String {
            val selected = entries
                .filter { entry ->
                    entry.notes.isNotBlank() &&
                        compareVersions(entry.versionName, currentVersion) > 0 &&
                        compareVersions(entry.versionName, latestVersion) <= 0
                }
                .sortedWith { a, b -> compareVersions(b.versionName, a.versionName) }
            val sections = ArrayList<String>()
            for (entry in selected) {
                val cleaned = cleanReleaseNotes(entry.notes)
                if (cleaned.isNotBlank()) {
                    sections.add("Version ${entry.versionName}\n$cleaned")
                }
            }
            return sections.joinToString("\n\n")
        }

        private fun cleanReleaseNotes(raw: String): String {
            val lines = raw.replace("\r\n", "\n").replace('\r', '\n').trim().lines()
            val kept = lines.filterNot { line ->
                val trimmed = line.trim()
                trimmed.equals("## What's changed", ignoreCase = true) ||
                    trimmed.startsWith("**Full Changelog**") ||
                    Regex(
                        "^Couch Browser .+ is available to existing installs via the in-app updater\\.?$"
                    ).matches(trimmed)
            }
            return kept.joinToString("\n")
                .replace(Regex("\\n{3,}"), "\n\n")
                .trim()
        }
    }
}
