package de.couchbrowser.tv

import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write

/**
 * Thread-safe handle to one compiled adblock-rust engine.
 *
 * `shouldInterceptRequest` runs on WebView network threads while filter updates
 * swap in a new engine on a background thread. The read lock keeps the active
 * handle alive until in-flight queries finish; the write lock frees the old one.
 */
internal class AdblockEngine private constructor(handle: Long) {

    private val lock = ReentrantReadWriteLock()

    @Volatile
    private var handle: Long = handle

    val ready: Boolean
        get() = handle != 0L

    /** Returns "", "B" for block, or "R<data-url>" for a resource redirect. */
    fun check(url: String, sourceUrl: String, requestType: String, method: String): String =
        lock.read {
            val h = handle
            if (h == 0L) return@read ""
            try {
                AdblockNative.nativeCheck(h, url, sourceUrl, requestType, method)
            } catch (_: Throwable) {
                ""
            }
        }

    fun cosmetic(url: String): String = lock.read {
        val h = handle
        if (h == 0L) return@read ""
        try {
            AdblockNative.nativeCosmetic(h, url)
        } catch (_: Throwable) {
            ""
        }
    }

    fun hiddenSelectors(
        classes: Array<String>,
        ids: Array<String>,
        exceptions: Array<String>
    ): String = lock.read {
        val h = handle
        if (h == 0L) return@read "[]"
        try {
            AdblockNative.nativeHiddenSelectors(h, classes, ids, exceptions)
        } catch (_: Throwable) {
            "[]"
        }
    }

    fun swap(other: AdblockEngine) {
        val incoming = other.detach()
        if (incoming == 0L) return
        lock.write {
            val old = handle
            handle = incoming
            if (old != 0L) AdblockNative.nativeFree(old)
        }
    }

    private fun detach(): Long = lock.write {
        val current = handle
        handle = 0L
        current
    }

    fun close() {
        lock.write {
            if (handle != 0L) {
                try {
                    AdblockNative.nativeFree(handle)
                } catch (_: Throwable) {
                }
                handle = 0L
            }
        }
    }

    companion object {
        fun empty(): AdblockEngine = AdblockEngine(0L)

        fun build(listPaths: Array<String>, resourcesPath: String, cachePath: String): AdblockEngine? {
            if (!AdblockNative.available) return null
            val handle = try {
                AdblockNative.nativeBuild(listPaths, resourcesPath, cachePath)
            } catch (_: Throwable) {
                0L
            }
            return if (handle == 0L) null else AdblockEngine(handle)
        }

        fun load(cachePath: String, resourcesPath: String): AdblockEngine? {
            if (!AdblockNative.available) return null
            val handle = try {
                AdblockNative.nativeLoad(cachePath, resourcesPath)
            } catch (_: Throwable) {
                0L
            }
            return if (handle == 0L) null else AdblockEngine(handle)
        }
    }
}
