package de.couchbrowser.tv

import org.json.JSONArray
import org.json.JSONObject

/**
 * Builds the document-start script for one site from the adblock-rust cosmetic
 * result. Scriptlets and hide selectors are embedded directly so page CSP
 * `unsafe-eval` restrictions cannot prevent them from running. Generic
 * class/id selectors are queried on demand through the native bridge.
 */
internal object AdblockScript {

    fun build(
        runtimeJs: String,
        cosmeticJson: String,
        bridgeName: String,
        bridgeToken: String
    ): String {
        if (cosmeticJson.isBlank() || runtimeJs.isBlank()) return ""
        val cosmetic = try {
            JSONObject(cosmeticJson)
        } catch (_: Exception) {
            return ""
        }
        val hide = cosmetic.optJSONArray("hide_selectors") ?: JSONArray()
        val exceptions = cosmetic.optJSONArray("exceptions") ?: JSONArray()
        val procedural = cosmetic.optJSONArray("procedural") ?: JSONArray()
        val scriptlets = cosmetic.optString("injected_script")
        val genericHide = cosmetic.optBoolean("generichide", false)
        val genericOn = !genericHide

        if (hide.length() == 0 && procedural.length() == 0 &&
            scriptlets.isBlank() && !genericOn
        ) {
            return ""
        }

        val config = JSONObject()
            .put("hide", hide)
            .put("exceptions", exceptions)
            .put("procedural", procedural)
            .put("generichide", genericHide)
            .toString()

        val script = StringBuilder(runtimeJs.length + scriptlets.length + config.length + 512)
        script.append("(function(){")
        script.append("if(window.__couchAdblock)return;")
        script.append("var p=location.protocol;")
        script.append("if(p!=='http:'&&p!=='https:')return;")
        script.append("window.__couchAdblock=true;")
        if (scriptlets.isNotBlank()) {
            script.append("try{\n")
            script.append(escapeLineSeparators(scriptlets))
            script.append("\n}catch(e){}")
        }
        script.append("var __cb=window[")
        script.append(JSONObject.quote(bridgeName))
        script.append("];var __ct=")
        script.append(JSONObject.quote(bridgeToken))
        script.append(";function __ch(c,i,e){try{if(!__cb||typeof __cb.hidden!=='function')")
        script.append("return '[]';return __cb.hidden(__ct,c,i,e);}catch(x){return '[]';}}")
        script.append(runtimeJs)
        script.append("\ntry{couchAdblockRuntime(")
        script.append(escapeLineSeparators(config))
        script.append(",__ch);}catch(e){}})();")
        return script.toString()
    }

    private fun escapeLineSeparators(text: String): String =
        text.replace("\u2028", "\\u2028").replace("\u2029", "\\u2029")
}
