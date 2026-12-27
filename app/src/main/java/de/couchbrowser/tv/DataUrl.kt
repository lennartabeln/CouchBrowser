package de.couchbrowser.tv

import java.io.ByteArrayOutputStream
import java.net.URLDecoder

internal data class DataUrlPayload(
    val mimeType: String,
    val charset: String?,
    val bytes: ByteArray
)

/** Decodes the `data:` URLs returned by adblock-rust for `$redirect` resources. */
internal object DataUrl {

    fun decode(url: String): DataUrlPayload? {
        if (!url.startsWith("data:", ignoreCase = true)) return null
        val comma = url.indexOf(',')
        if (comma < 5) return null
        val meta = url.substring(5, comma)
        val body = url.substring(comma + 1)
        val parts = meta.split(';')
        val rawMime = parts.firstOrNull()?.trim().orEmpty()
        val mime = if (rawMime.contains('/')) rawMime.lowercase() else "text/plain"
        var charset: String? = null
        var base64 = false
        for (part in parts.drop(1)) {
            val token = part.trim()
            if (token.equals("base64", ignoreCase = true)) {
                base64 = true
            } else if (token.startsWith("charset=", ignoreCase = true)) {
                charset = token.substringAfter('=').trim().trim('"').ifBlank { null }
            }
        }
        val bytes = if (base64) decodeBase64(body) else decodePercent(body)
        bytes ?: return null
        if (charset == null && isTextual(mime)) charset = "utf-8"
        return DataUrlPayload(mime, charset, bytes)
    }

    private fun isTextual(mime: String): Boolean =
        mime.startsWith("text/") ||
            mime == "application/javascript" ||
            mime == "application/json" ||
            mime == "application/xml" ||
            mime.endsWith("+xml") ||
            mime.endsWith("+json")

    private fun decodePercent(body: String): ByteArray? = try {
        // URLDecoder treats '+' as space, which is wrong inside a data URL.
        URLDecoder.decode(body.replace("+", "%2B"), "UTF-8").toByteArray(Charsets.UTF_8)
    } catch (_: Exception) {
        null
    }

    private fun decodeBase64(body: String): ByteArray? {
        val out = ByteArrayOutputStream(body.length * 3 / 4 + 3)
        var buffer = 0
        var bits = 0
        for (ch in body) {
            if (ch == '=') break
            if (ch.isWhitespace()) continue
            val value = if (ch.code < BASE64_TABLE.size) BASE64_TABLE[ch.code] else -1
            if (value < 0) return null
            buffer = ((buffer shl 6) or value) and 0xFFFFFF
            bits += 6
            if (bits >= 8) {
                bits -= 8
                out.write((buffer shr bits) and 0xFF)
            }
        }
        return out.toByteArray()
    }

    private val BASE64_TABLE = IntArray(128) { -1 }.also { table ->
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
        for (i in alphabet.indices) table[alphabet[i].code] = i
        table['-'.code] = 62
        table['_'.code] = 63
    }
}
