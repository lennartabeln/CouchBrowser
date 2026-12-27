package de.couchbrowser.tv

import android.content.Context
import org.json.JSONArray
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

/**
 * Ad and tracker blocker.
 *
 * The primary engine is Brave's adblock-rust (network rules, cosmetic hiding,
 * scriptlets and redirect resources), compiled from combined AdGuard/HaGeZi/
 * StevenBlack domain lists and EasyList/EasyPrivacy/uBlock Origin/Brave lists,
 * including EasyList Cookie, AdGuard Cookie Notices and Brave's cookie-consent
 * script redirect resources. A compact hosts fallback remains active until the
 * cached engine has loaded or if the native library is unavailable on the current ABI.
 */
class AdBlocker(context: Context) {

    private val appContext: Context = context.applicationContext ?: context
    private val prefs = appContext.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val adblockDir = File(appContext.filesDir, "adblock")
    private val listsDir = File(adblockDir, "lists")
    private val cacheFile = File(adblockDir, "engine.dat")
    private val hostsFile = File(adblockDir, "hosts.hosts")
    private val legacyHostsFile = File(appContext.filesDir, USER_FILE)
    private val engineLock = Any()
    private val started = java.util.concurrent.atomic.AtomicBoolean(false)
    private val initialLoadDone = CountDownLatch(1)

    private val engine = AdblockEngine.empty()

    data class UpdateResult(
        val ok: Boolean,
        val rules: Int,
        val sources: Int,
        val error: String?
    )

    @Volatile
    private var hosts: Set<String> = emptySet()

    @Volatile
    private var cachedRuleCount: Int = prefs.getInt(KEY_RULE_COUNT, 0)

    @Volatile
    var enabled: Boolean = prefs.getBoolean(KEY_ENABLED, true)
        private set

    init {
        loadBuiltInHosts()
    }

    val engineReady: Boolean
        get() = engine.ready

    val ruleCount: Int
        get() = if (engine.ready) cachedRuleCount.coerceAtLeast(hosts.size) else hosts.size

    fun lastUpdateTime(): Long = prefs.getLong(KEY_LAST_UPDATE, 0L)

    fun isUpdateDue(now: Long = System.currentTimeMillis()): Boolean {
        val last = lastUpdateTime()
        return last <= 0L || now - last >= UPDATE_INTERVAL_MS
    }

    /**
     * True when the 24-hour update interval elapsed, or when the native engine
     * is supported but neither a cached engine nor stored lists exist yet.
     */
    fun needsUpdate(now: Long = System.currentTimeMillis()): Boolean {
        if (!enabled) return false
        if (prefs.getInt(KEY_FILTER_CONFIG_VERSION, 0) != FILTER_CONFIG_VERSION) return true
        if (isUpdateDue(now)) return true
        if (!AdblockNative.available) return false
        val cached = cacheFile.isFile && cacheFile.length() > 0L
        return !cached && storedListFiles().isEmpty()
    }

    fun setEnabled(value: Boolean) {
        enabled = value
        prefs.edit().putBoolean(KEY_ENABLED, value).apply()
    }

    /**
     * Loads the cached engine and downloaded hosts fallback off the main thread.
     * On a first start without cache, the bundled seed filters are unpacked and
     * compiled before the first page request is allowed through.
     * Callbacks run on a background thread; the caller posts UI updates itself.
     */
    fun start(onChanged: () -> Unit = {}) {
        if (!started.compareAndSet(false, true)) return
        Thread {
            try {
                var loaded = loadCachedEngine()
                if (loaded) {
                    if (cachedRuleCount <= 0) {
                        val stored = storedListFiles()
                        if (stored.isNotEmpty()) {
                            val rules = countRules(stored)
                            cachedRuleCount = rules
                            prefs.edit().putInt(KEY_RULE_COUNT, rules).apply()
                        }
                    }
                    notifyChanged(onChanged)
                }
                if (!loaded && AdblockNative.available) {
                    for (attempt in 0..1) {
                        if (attempt == 0 && storedListFiles().isEmpty()) {
                            seedFromAssets()
                        }
                        if (rebuildEngineFromStoredLists()) {
                            loaded = true
                            notifyChanged(onChanged)
                            break
                        }
                        if (attempt == 0 && storedListFiles().isNotEmpty()) {
                            // Stored lists from an older install may be corrupt;
                            // replace them with the bundled seed once.
                            clearStoredLists()
                        }
                    }
                }
                loadDownloadedHosts()
                notifyChanged(onChanged)
            } catch (_: Throwable) {
            } finally {
                initialLoadDone.countDown()
            }
        }.apply {
            name = "adblock-load"
            isDaemon = true
        }.start()
    }

    /**
     * WebView request threads wait until the engine (from cache or the bundled
     * seed filters) is ready, so the first page is already fully filtered.
     */
    fun awaitInitialLoad() {
        if (!started.get()) return
        try {
            initialLoadDone.await()
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    /**
     * Background workers use this before a network update so they never race the
     * initial cache load and swap an older engine in after the update finished.
     */
    fun awaitInitialLoadComplete() {
        if (!started.get()) return
        try {
            initialLoadDone.await()
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    private fun notifyChanged(onChanged: () -> Unit) {
        try {
            onChanged()
        } catch (_: Exception) {
        }
    }

    private fun loadBuiltInHosts() {
        val all = HashSet<String>(256)
        try {
            appContext.assets.open("blocklist.txt").bufferedReader().useLines { parse(it, all) }
        } catch (_: Exception) {
        }
        hosts = all
    }

    private fun loadDownloadedHosts() {
        val all = HashSet<String>(16384)
        try {
            appContext.assets.open("blocklist.txt").bufferedReader().useLines { parse(it, all) }
        } catch (_: Exception) {
        }
        for (file in listOf(legacyHostsFile, hostsFile)) {
            try {
                if (file.isFile && file.length() in 1..MAX_FALLBACK_HOSTS_BYTES) {
                    file.bufferedReader().useLines { parse(it, all) }
                }
            } catch (_: Exception) {
            }
        }
        hosts = all
    }

    private fun loadCachedEngine(): Boolean {
        if (!AdblockNative.available) return false
        val resources = resourcesFileIn(listsDir).takeIf { it.isFile }?.absolutePath.orEmpty()
        val loaded = AdblockEngine.load(cacheFile.absolutePath, resources)
        if (loaded == null) {
            // A stale or corrupt cache from another native version must not keep
            // the fallback active forever; stored lists can rebuild it.
            if (cacheFile.isFile) cacheFile.delete()
            return false
        }
        engine.swap(loaded)
        return true
    }

    private fun rebuildEngineFromStoredLists(): Boolean {
        if (!AdblockNative.available) return false
        val listFiles = storedListFiles()
        if (listFiles.isEmpty()) return false
        synchronized(engineLock) {
            if (engine.ready) return true
            val resources = resourcesFileIn(listsDir).takeIf { it.isFile }?.absolutePath.orEmpty()
            val built = AdblockEngine.build(
                listFiles.map { it.absolutePath }.toTypedArray(),
                resources,
                cacheFile.absolutePath
            ) ?: return false
            var rules = cachedRuleCount
            if (rules <= 0) rules = countRules(listFiles)
            engine.swap(built)
            cachedRuleCount = rules
            prefs.edit().putInt(KEY_RULE_COUNT, rules).apply()
            return true
        }
    }

    /** Unpacks the bundled filter lists used to build the engine on first start. */
    private fun seedFromAssets(): Boolean {
        val tmpDir = File(adblockDir, "seed.tmp")
        tmpDir.deleteRecursively()
        if (!tmpDir.mkdirs()) return false
        try {
            appContext.assets.open(SEED_ASSET).use { input ->
                ZipInputStream(input).use { zip ->
                    var entry = zip.nextEntry
                    while (entry != null) {
                        val name = entry.name
                        if (!entry.isDirectory && name in SEED_FILES) {
                            val destination = File(tmpDir, name)
                            destination.outputStream().buffered().use { output ->
                                zip.copyTo(output)
                            }
                        }
                        zip.closeEntry()
                        entry = zip.nextEntry
                    }
                }
            }
            for (source in FILTER_SOURCES) {
                val file = File(tmpDir, source.fileName)
                if (!file.isFile || file.length() < MIN_LIST_BYTES) return false
            }
            val resources = File(tmpDir, "resources.json")
            if (!resources.isFile || resources.length() < MIN_RESOURCES_BYTES ||
                !looksLikeJsonArray(resources)
            ) {
                return false
            }
            return replaceDirectory(listsDir, tmpDir)
        } catch (_: Throwable) {
            return false
        } finally {
            if (tmpDir.exists()) tmpDir.deleteRecursively()
        }
    }

    private fun clearStoredLists() {
        if (listsDir.exists()) listsDir.deleteRecursively()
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
     * Returns "", "B" (block) or "R<data-url>" (redirect resource) for a request.
     * Falls back to the hosts set while the native engine is unavailable.
     */
    fun checkRequest(
        url: String,
        sourceUrl: String = url,
        requestType: String = "document",
        method: String = "GET"
    ): String {
        if (!enabled) return ""
        if (engine.ready) {
            return engine.check(url, sourceUrl, requestType, method)
        }
        return if (isBlocked(hostOf(url))) "B" else ""
    }

    fun blocksNavigation(url: String): Boolean =
        checkRequest(url, url, "document", "GET").isNotEmpty()

    fun cosmeticForUrl(url: String): String {
        if (!enabled || !engine.ready) return ""
        return engine.cosmetic(url)
    }

    fun hiddenSelectors(
        classes: Array<String>,
        ids: Array<String>,
        exceptions: Array<String>
    ): String {
        if (!enabled || !engine.ready) return "[]"
        return engine.hiddenSelectors(classes, ids, exceptions)
    }

    /**
     * Downloads all filter lists, compiles a fresh engine and swaps it in.
     * Previous filters stay active if the update fails. Call from a background thread.
     */
    @Synchronized
    fun updateFromNetwork(): UpdateResult {
        if (!AdblockNative.available) return updateFallbackHosts()
        val tmpDir = File(adblockDir, "lists.tmp")
        try {
            if (!adblockDir.isDirectory && !adblockDir.mkdirs()) {
                return UpdateResult(false, 0, 0, "Storage unavailable")
            }
            tmpDir.deleteRecursively()
            if (!tmpDir.mkdirs()) {
                return UpdateResult(false, 0, 0, "Storage unavailable")
            }

            val errors = ConcurrentLinkedQueue<String>()
            val pool = Executors.newFixedThreadPool(DOWNLOAD_THREADS)
            try {
                val listFutures = FILTER_SOURCES.map { spec ->
                    pool.submit(Callable {
                        val destination = File(tmpDir, spec.fileName)
                        try {
                            val bytes = downloadToFile(spec.url, destination, MAX_LIST_BYTES)
                            if (bytes < MIN_LIST_BYTES) throw IOException("Empty list")
                            spec.fileName to true
                        } catch (e: Exception) {
                            destination.delete()
                            errors.add("${spec.fileName}: ${e.message ?: e.javaClass.simpleName}")
                            spec.fileName to false
                        }
                    })
                }
                val resourcesFuture = pool.submit(Callable {
                    val destination = File(tmpDir, "resources.json")
                    try {
                        val bytes = downloadToFile(RESOURCES_URL, destination, MAX_RESOURCES_BYTES)
                        if (bytes < MIN_RESOURCES_BYTES || !looksLikeJsonArray(destination)) {
                            throw IOException("Invalid resources")
                        }
                        true
                    } catch (e: Exception) {
                        destination.delete()
                        errors.add("resources: ${e.message ?: e.javaClass.simpleName}")
                        false
                    }
                })

                val downloadedCount = listFutures.count {
                    try {
                        it.get(90, TimeUnit.SECONDS).second
                    } catch (_: Exception) {
                        false
                    }
                }
                try {
                    resourcesFuture.get(90, TimeUnit.SECONDS)
                } catch (_: Exception) {
                }

                val listFiles = FILTER_SOURCES
                    .map { File(tmpDir, it.fileName) }
                    .filter { it.isFile && it.length() >= MIN_LIST_BYTES }
                if (listFiles.isEmpty() || downloadedCount == 0) {
                    return UpdateResult(
                        false,
                        0,
                        0,
                        errors.peek() ?: "All filter downloads failed"
                    )
                }

                val rules = countRules(listFiles)
                if (rules < MIN_RULE_COUNT) {
                    return UpdateResult(false, 0, 0, "Filter lists were unusable")
                }

                val stagedResources = File(tmpDir, "resources.json")
                if (!stagedResources.isFile) {
                    val oldResources = resourcesFileIn(listsDir)
                    if (oldResources.isFile) {
                        try {
                            oldResources.copyTo(stagedResources, overwrite = true)
                        } catch (_: Exception) {
                        }
                    }
                }
                val resourcesPath = stagedResources.takeIf { it.isFile }?.absolutePath.orEmpty()

                synchronized(engineLock) {
                    val newCache = File(adblockDir, "engine.dat.new")
                    newCache.delete()
                    val built = AdblockEngine.build(
                        listFiles.map { it.absolutePath }.toTypedArray(),
                        resourcesPath,
                        newCache.absolutePath
                    )
                    if (built == null) {
                        newCache.delete()
                        return UpdateResult(false, 0, 0, "Engine could not compile filters")
                    }
                    if (!replaceDirectory(listsDir, tmpDir)) {
                        built.close()
                        newCache.delete()
                        return UpdateResult(false, 0, 0, "Could not store filter lists")
                    }
                    if (!moveReplacing(newCache, cacheFile)) {
                        built.close()
                        return UpdateResult(false, 0, 0, "Could not store engine cache")
                    }
                    installFallbackHosts()
                    engine.swap(built)
                    cachedRuleCount = rules
                    prefs.edit()
                        .putInt(KEY_RULE_COUNT, rules)
                        .putLong(KEY_LAST_UPDATE, System.currentTimeMillis())
                        .putInt(KEY_FILTER_CONFIG_VERSION, FILTER_CONFIG_VERSION)
                        .apply()
                    loadDownloadedHosts()
                    return UpdateResult(true, rules, downloadedCount, null)
                }
            } finally {
                pool.shutdownNow()
            }
        } catch (e: Exception) {
            return UpdateResult(false, 0, 0, e.message ?: e.javaClass.simpleName)
        } finally {
            if (tmpDir.exists()) tmpDir.deleteRecursively()
        }
    }

    private fun updateFallbackHosts(): UpdateResult {
        var lastError: String? = null
        if (!adblockDir.isDirectory && !adblockDir.mkdirs()) {
            return UpdateResult(false, 0, 0, "Storage unavailable")
        }
        for (url in LEGACY_FILTER_URLS) {
            val tmp = File(adblockDir, "hosts.fallback.tmp")
            try {
                downloadToFile(url, tmp, MAX_LIST_BYTES)
                val parsed = HashSet<String>()
                tmp.bufferedReader().useLines { parse(it, parsed) }
                if (parsed.size < 100) {
                    lastError = "List from $url was unusable"
                    tmp.delete()
                    continue
                }
                if (!moveReplacing(tmp, hostsFile)) {
                    lastError = "Could not store filter list"
                    continue
                }
                loadDownloadedHosts()
                prefs.edit().putLong(KEY_LAST_UPDATE, System.currentTimeMillis()).apply()
                return UpdateResult(true, parsed.size, 1, null)
            } catch (e: Exception) {
                lastError = e.message ?: e.javaClass.simpleName
                tmp.delete()
            }
        }
        return UpdateResult(false, 0, 0, lastError ?: "Unknown error")
    }

    private fun installFallbackHosts() {
        val source = File(listsDir, "stevenblack.hosts")
        if (!source.isFile) return
        val tmp = File(adblockDir, "hosts.hosts.tmp")
        try {
            source.copyTo(tmp, overwrite = true)
            moveReplacing(tmp, hostsFile)
        } catch (_: Exception) {
            tmp.delete()
        }
    }

    private fun resourcesFileIn(dir: File): File = File(dir, "resources.json")

    private fun storedListFiles(): List<File> {
        if (!listsDir.isDirectory) return emptyList()
        val files = listsDir.listFiles() ?: return emptyList()
        return files.filter {
            it.isFile && (it.name.endsWith(".txt") || it.name.endsWith(".hosts")) &&
                it.length() >= MIN_LIST_BYTES
        }.sortedBy { it.name }
    }

    private fun parse(lines: Sequence<String>, out: MutableSet<String>) {
        for (raw in lines) {
            val line = raw.substringBefore('#').trim()
            if (line.isEmpty()) continue
            val tokens = line.split(WHITESPACE)
            val domain = when {
                tokens.size >= 2 && tokens[0] in HOSTS_PREFIXES -> tokens[1]
                tokens.size == 1 && tokens[0].startsWith("||") &&
                    tokens[0].endsWith("^") && !tokens[0].startsWith("@@") ->
                    tokens[0].substring(2, tokens[0].length - 1)
                tokens.size == 1 && tokens[0].contains('.') && !tokens[0][0].isDigit() -> tokens[0]
                else -> continue
            }.lowercase().trimEnd('.')
            if (domain.length <= 253 && VALID_DOMAIN.matches(domain)) {
                out.add(domain)
            }
        }
    }

    private fun hostOf(url: String): String? {
        val schemeEnd = url.indexOf("://")
        if (schemeEnd < 0) return null
        val start = schemeEnd + 3
        var end = url.length
        for (i in start until url.length) {
            val c = url[i]
            if (c == '/' || c == '?' || c == '#') {
                end = i
                break
            }
        }
        var authority = url.substring(start, end)
        val at = authority.lastIndexOf('@')
        if (at >= 0) authority = authority.substring(at + 1)
        if (authority.startsWith("[")) {
            val close = authority.indexOf(']')
            if (close < 0) return null
            return authority.substring(0, close + 1)
        }
        val colon = authority.indexOf(':')
        if (colon >= 0) authority = authority.substring(0, colon)
        return authority.lowercase().trimEnd('.')
    }

    private fun downloadToFile(url: String, destination: File, maxBytes: Long): Long {
        var current = URL(url)
        var redirects = 0
        while (true) {
            if (!current.protocol.equals("https", ignoreCase = true)) {
                throw IOException("Insecure URL")
            }
            val connection = (current.openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 60_000
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "CouchBrowser/1.0 (Android TV)")
                setRequestProperty("Accept", "text/plain,application/json,*/*")
                setRequestProperty("Accept-Encoding", "identity")
            }
            val part = File(destination.parentFile, destination.name + ".part")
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
                var total = 0L
                connection.inputStream.use { input ->
                    part.outputStream().buffered(16 * 1024).use { output ->
                        val buffer = ByteArray(16 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            total += read
                            if (total > maxBytes) throw IOException("List is too large")
                            output.write(buffer, 0, read)
                        }
                    }
                }
                if (!moveReplacing(part, destination)) {
                    throw IOException("Could not write file")
                }
                return total
            } catch (e: Exception) {
                part.delete()
                throw e
            } finally {
                connection.disconnect()
            }
        }
    }

    private fun looksLikeJsonArray(file: File): Boolean {
        try {
            file.inputStream().use { input ->
                var read = 0
                while (read < 64) {
                    val b = input.read()
                    if (b < 0) return false
                    if (b == 0xEF || b == 0xBB || b == 0xBF || b == ' '.code ||
                        b == '\n'.code || b == '\r'.code || b == '\t'.code
                    ) {
                        read++
                        continue
                    }
                    return b == '['.code
                }
            }
        } catch (_: Exception) {
        }
        return false
    }

    private fun countRules(files: List<File>): Int {
        var total = 0
        for (file in files) {
            try {
                file.bufferedReader().useLines { lines ->
                    for (raw in lines) {
                        val line = raw.trim()
                        if (line.isEmpty()) continue
                        if (line.startsWith("!") || line.startsWith("[") ||
                            line.startsWith("#") || line.startsWith("@@")
                        ) {
                            continue
                        }
                        total++
                    }
                }
            } catch (_: Exception) {
            }
        }
        return total
    }

    private fun replaceDirectory(finalDir: File, stagedDir: File): Boolean {
        if (finalDir.exists() && !finalDir.deleteRecursively()) return false
        if (stagedDir.renameTo(finalDir)) return true
        return try {
            stagedDir.copyRecursively(finalDir, overwrite = true)
            stagedDir.deleteRecursively()
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun moveReplacing(source: File, destination: File): Boolean {
        if (source.renameTo(destination)) return true
        return try {
            source.copyTo(destination, overwrite = true)
            source.delete()
            true
        } catch (_: Exception) {
            false
        }
    }

    companion object {
        const val KEY_ENABLED = "adblock_enabled"
        const val USER_FILE = "filter_hosts.txt"
        const val KEY_LAST_UPDATE = "adblock_last_update"
        const val UPDATE_INTERVAL_MS = 24L * 60 * 60 * 1000

        private const val KEY_RULE_COUNT = "adblock_rule_count"
        private const val KEY_FILTER_CONFIG_VERSION = "adblock_filter_config_version"
        private const val FILTER_CONFIG_VERSION = 2
        private const val SEED_ASSET = "adblock_seed.zip"
        private const val MAX_REDIRECTS = 5
        private const val DOWNLOAD_THREADS = 4
        private const val MIN_LIST_BYTES = 64L
        private const val MIN_RESOURCES_BYTES = 256L
        private const val MIN_RULE_COUNT = 100
        private const val MAX_LIST_BYTES = 16L * 1024 * 1024
        private const val MAX_RESOURCES_BYTES = 8L * 1024 * 1024
        private const val MAX_FALLBACK_HOSTS_BYTES = 25L * 1024 * 1024
        private const val RESOURCES_URL =
            "https://raw.githubusercontent.com/brave/adblock-resources/master/dist/resources.json"

        private data class Source(val fileName: String, val url: String)

        private val FILTER_SOURCES = listOf(
            Source(
                "adguard-dns.txt",
                "https://adguardteam.github.io/AdGuardSDNSFilter/Filters/filter.txt"
            ),
            Source(
                "hagezi-pro.txt",
                "https://raw.githubusercontent.com/hagezi/dns-blocklists/main/adblock/pro.txt"
            ),
            Source(
                "hagezi-light.txt",
                "https://raw.githubusercontent.com/hagezi/dns-blocklists/main/adblock/light.txt"
            ),
            Source(
                "stevenblack.hosts",
                "https://raw.githubusercontent.com/StevenBlack/hosts/master/hosts"
            ),
            Source("easylist.txt", "https://easylist.to/easylist/easylist.txt"),
            Source("easyprivacy.txt", "https://easylist.to/easylist/easyprivacy.txt"),
            Source(
                "ubo-filters.txt",
                "https://raw.githubusercontent.com/uBlockOrigin/uAssets/master/filters/filters.txt"
            ),
            Source(
                "ubo-general.txt",
                "https://raw.githubusercontent.com/uBlockOrigin/uAssets/master/filters/filters-general.txt"
            ),
            Source(
                "ubo-2024.txt",
                "https://raw.githubusercontent.com/uBlockOrigin/uAssets/master/filters/filters-2024.txt"
            ),
            Source(
                "ubo-2025.txt",
                "https://raw.githubusercontent.com/uBlockOrigin/uAssets/master/filters/filters-2025.txt"
            ),
            Source(
                "ubo-2026.txt",
                "https://raw.githubusercontent.com/uBlockOrigin/uAssets/master/filters/filters-2026.txt"
            ),
            Source(
                "ubo-quick-fixes.txt",
                "https://raw.githubusercontent.com/uBlockOrigin/uAssets/master/filters/quick-fixes.txt"
            ),
            Source(
                "ubo-unbreak.txt",
                "https://raw.githubusercontent.com/uBlockOrigin/uAssets/master/filters/unbreak.txt"
            ),
            Source(
                "ubo-badware.txt",
                "https://raw.githubusercontent.com/uBlockOrigin/uAssets/master/filters/badware.txt"
            ),
            Source(
                "ubo-privacy.txt",
                "https://raw.githubusercontent.com/uBlockOrigin/uAssets/master/filters/privacy.txt"
            ),
            Source(
                "ubo-resource-abuse.txt",
                "https://raw.githubusercontent.com/uBlockOrigin/uAssets/master/filters/resource-abuse.txt"
            ),
            Source(
                "brave-specific.txt",
                "https://raw.githubusercontent.com/brave/adblock-lists/master/brave-lists/brave-specific.txt"
            ),
            Source(
                "brave-firstparty.txt",
                "https://raw.githubusercontent.com/brave/adblock-lists/master/brave-lists/brave-firstparty.txt"
            ),
            Source(
                "brave-android.txt",
                "https://raw.githubusercontent.com/brave/adblock-lists/master/brave-lists/brave-android-specific.txt"
            ),
            Source(
                "brave-sugarcoat.txt",
                "https://raw.githubusercontent.com/brave/adblock-lists/master/brave-lists/brave-sugarcoat.txt"
            ),
            Source(
                "brave-social.txt",
                "https://raw.githubusercontent.com/brave/adblock-lists/master/brave-lists/brave-social.txt"
            ),
            Source(
                "easylist-cookie.txt",
                "https://secure.fanboy.co.nz/fanboy-cookiemonster.txt"
            ),
            Source(
                "adguard-cookies.txt",
                "https://raw.githubusercontent.com/AdguardTeam/FiltersRegistry/master/filters/filter_18_Annoyances_Cookies/filter.txt"
            ),
            Source(
                "brave-cookie-exceptions.txt",
                "https://raw.githubusercontent.com/brave/adblock-lists/master/brave-lists/brave-cookie-notice-blocker-exceptions.txt"
            ),
            Source(
                "brave-elc-resources.txt",
                "https://raw.githubusercontent.com/brave/adblock-lists/master/brave-lists/brave-elc-resources.txt"
            )
        )

        private val SEED_FILES: Set<String> =
            (FILTER_SOURCES.map { it.fileName } + "resources.json").toSet()

        private val LEGACY_FILTER_URLS = listOf(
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
