package de.couchbrowser.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AdblockScriptTest {

    private val runtime = "function couchAdblockRuntime(cfg, hiddenFn){return cfg;}"

    @Test
    fun embedsSelectorsScriptletsAndBridge() {
        val cosmetic = """
            {
              "hide_selectors": [".ad-banner", "#video-ads"],
              "exceptions": [".allowed"],
              "procedural": [{"selector":[{"type":"css-selector","arg":".x"}],"action":{"type":"remove"}}],
              "injected_script": "window.__scriptletRan = true;",
              "generichide": false
            }
        """.trimIndent()
        val script = AdblockScript.build(runtime, cosmetic, "__bridge", "secret-token")
        assertTrue(script.contains("window.__scriptletRan = true;"))
        assertTrue(script.contains(".ad-banner"))
        assertTrue(script.contains("#video-ads"))
        assertTrue(script.contains(".allowed"))
        assertTrue(script.contains("couchAdblockRuntime("))
        assertTrue(script.contains("\"__bridge\""))
        assertTrue(script.contains("\"secret-token\""))
        assertTrue(script.contains("__cb.hidden"))
        assertTrue(script.contains("\"generichide\":false"))
    }

    @Test
    fun skipsEmptyNonGenericConfiguration() {
        val cosmetic = """
            {
              "hide_selectors": [],
              "exceptions": [],
              "procedural": [],
              "injected_script": "",
              "generichide": true
            }
        """.trimIndent()
        assertEquals("", AdblockScript.build(runtime, cosmetic, "__bridge", "token"))
    }

    @Test
    fun rejectsBlankOrInvalidInput() {
        assertEquals("", AdblockScript.build(runtime, "", "__bridge", "token"))
        assertEquals("", AdblockScript.build(runtime, "{", "__bridge", "token"))
        assertEquals("", AdblockScript.build("", "{}", "__bridge", "token"))
    }
}
