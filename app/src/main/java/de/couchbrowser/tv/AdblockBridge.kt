package de.couchbrowser.tv

import android.webkit.JavascriptInterface
import org.json.JSONArray

/**
 * Small read-only bridge for generic class/id cosmetic lookups from the
 * document-start runtime. The page only receives selectors that actually
 * match classes/ids present in its DOM; no browser capabilities are exposed.
 * Calls are token-gated so unrelated page scripts cannot invoke the native
 * engine directly.
 */
class AdblockBridge(
    private val blocker: AdBlocker,
    private val expectedToken: String
) {

    @JavascriptInterface
    fun hidden(
        token: String?,
        classesJson: String?,
        idsJson: String?,
        exceptionsJson: String?
    ): String {
        if (token != expectedToken) return "[]"
        val classes = parseStrings(classesJson, MAX_ITEMS, MAX_NAME_LENGTH)
        val ids = parseStrings(idsJson, MAX_ITEMS, MAX_NAME_LENGTH)
        if (classes.isEmpty() && ids.isEmpty()) return "[]"
        val exceptions = parseStrings(exceptionsJson, MAX_EXCEPTIONS, MAX_SELECTOR_LENGTH)
        return blocker.hiddenSelectors(classes, ids, exceptions)
    }

    private fun parseStrings(raw: String?, maxItems: Int, maxLength: Int): Array<String> {
        if (raw.isNullOrBlank() || raw.length > MAX_JSON_LENGTH) return emptyArray()
        return try {
            val array = JSONArray(raw)
            val count = minOf(array.length(), maxItems)
            val out = ArrayList<String>(count)
            for (i in 0 until count) {
                val value = array.optString(i)
                if (value.isEmpty()) continue
                out.add(if (value.length > maxLength) value.substring(0, maxLength) else value)
            }
            out.toTypedArray()
        } catch (_: Exception) {
            emptyArray()
        }
    }

    private companion object {
        const val MAX_ITEMS = 12000
        const val MAX_EXCEPTIONS = 2048
        const val MAX_NAME_LENGTH = 256
        const val MAX_SELECTOR_LENGTH = 1024
        const val MAX_JSON_LENGTH = 2_000_000
    }
}
