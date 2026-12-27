package de.couchbrowser.tv

import org.junit.Assert.assertEquals
import org.junit.Test

class RequestTypesTest {

    @Test
    fun mainFrameIsAlwaysDocument() {
        assertEquals(
            "document",
            RequestTypes.classify(true, "https://example.com/page", emptyMap())
        )
        assertEquals(
            "document",
            RequestTypes.classify(
                true,
                "https://example.com/app.js",
                mapOf("Sec-Fetch-Dest" to "script")
            )
        )
    }

    @Test
    fun fetchDestinationTakesPriority() {
        assertEquals(
            "script",
            RequestTypes.classify(
                false,
                "https://cdn.example.com/asset",
                mapOf("sec-fetch-dest" to "script")
            )
        )
        assertEquals(
            "sub_frame",
            RequestTypes.classify(
                false,
                "https://player.example.com/embed",
                mapOf("Sec-Fetch-Dest" to "iframe")
            )
        )
        assertEquals(
            "xmlhttprequest",
            RequestTypes.classify(
                false,
                "https://example.com/api",
                mapOf("Sec-Fetch-Dest" to "empty")
            )
        )
        assertEquals(
            "stylesheet",
            RequestTypes.classify(
                false,
                "https://example.com/theme",
                mapOf("Sec-Fetch-Dest" to "style")
            )
        )
    }

    @Test
    fun acceptHeaderAndExtensionAreFallbacks() {
        assertEquals(
            "stylesheet",
            RequestTypes.classify(
                false,
                "https://example.com/style",
                mapOf("Accept" to "text/css,*/*;q=0.1")
            )
        )
        assertEquals(
            "image",
            RequestTypes.classify(
                false,
                "https://example.com/pixel",
                mapOf("Accept" to "image/webp,image/*,*/*;q=0.8")
            )
        )
        assertEquals(
            "font",
            RequestTypes.classify(false, "https://example.com/f.woff2", emptyMap())
        )
        assertEquals(
            "media",
            RequestTypes.classify(false, "https://example.com/live/seg.ts?token=1", emptyMap())
        )
        assertEquals(
            "script",
            RequestTypes.classify(false, "https://example.com/main.mjs", emptyMap())
        )
        assertEquals(
            "xmlhttprequest",
            RequestTypes.classify(false, "https://example.com", emptyMap())
        )
    }
}
